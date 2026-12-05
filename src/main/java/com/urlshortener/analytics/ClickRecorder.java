package com.urlshortener.analytics;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.domain.UrlClick;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.StampedLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Aggregates click counts in memory using {@link LongAdder} buckets and flushes
 * batched updates to PostgreSQL on a schedule. Keeps {@code url_clicks} history
 * bounded per flush window while preserving exact {@code click_count} totals.
 */
@Service
public class ClickRecorder {

    private static final Logger log = LoggerFactory.getLogger(ClickRecorder.class);

    private final ShortUrlRepository shortUrls;
    private final UrlClickRepository clicks;
    private final TransactionTemplate transactionTemplate;
    private final int maxPendingEntries;
    private final int maxSamplesPerFlush;
    private final Counter droppedBufferCounter;
    private final Counter flushErrorsCounter;
    private final Counter discardedCounter;
    private final Counter flushedCounter;
    private final ConcurrentHashMap<Long, PendingBucket> pending = new ConcurrentHashMap<>();

    @Autowired
    public ClickRecorder(
            ShortUrlRepository shortUrls,
            UrlClickRepository clicks,
            PlatformTransactionManager transactionManager,
            UrlShortenerProperties properties,
            MeterRegistry meterRegistry
    ) {
        this(shortUrls, clicks, new TransactionTemplate(transactionManager), properties, meterRegistry);
    }

    ClickRecorder(
            ShortUrlRepository shortUrls,
            UrlClickRepository clicks,
            TransactionTemplate transactionTemplate,
            UrlShortenerProperties properties,
            MeterRegistry meterRegistry
    ) {
        this.shortUrls = shortUrls;
        this.clicks = clicks;
        this.transactionTemplate = transactionTemplate;
        this.maxPendingEntries = properties.analytics().maxPendingEntries();
        this.maxSamplesPerFlush = properties.analytics().maxClickSamplesPerFlush();
        this.droppedBufferCounter = Counter.builder("url_shortener.clicks.dropped")
                .tag("reason", "buffer_full")
                .description("Clicks dropped because the in-memory bucket map reached capacity")
                .register(meterRegistry);
        this.flushErrorsCounter = Counter.builder("url_shortener.clicks.flush_errors")
                .description("Failed click batch flushes re-queued for retry")
                .register(meterRegistry);
        this.discardedCounter = Counter.builder("url_shortener.clicks.discarded")
                .description("Clicks discarded during flush because the target URL was deleted or missing")
                .register(meterRegistry);
        this.flushedCounter = Counter.builder("url_shortener.clicks.flushed")
                .description("Clicks successfully flushed to PostgreSQL")
                .register(meterRegistry);
    }

    public void record(long shortUrlId, Instant clickedAt) {
        while (true) {
            PendingBucket bucket = pending.get(shortUrlId);
            if (bucket == null) {
                if (pending.size() >= maxPendingEntries) {
                    droppedBufferCounter.increment();
                    return;
                }
                bucket = pending.computeIfAbsent(shortUrlId, id -> new PendingBucket());
            }
            if (bucket.tryAdd(clickedAt, maxSamplesPerFlush)) {
                return;
            }
        }
    }

    public long pendingCount(long shortUrlId) {
        PendingBucket bucket = pending.get(shortUrlId);
        return bucket == null ? 0L : bucket.count.sum();
    }

    public Instant pendingLastAccessedAt(long shortUrlId) {
        PendingBucket bucket = pending.get(shortUrlId);
        if (bucket == null) {
            return null;
        }
        long millis = bucket.maxClickedAtMillis.get();
        return millis > 0L ? Instant.ofEpochMilli(millis) : null;
    }

    @Scheduled(fixedDelayString = "${url-shortener.analytics.flush-interval:5s}")
    @PreDestroy
    public void flush() {
        for (Map.Entry<Long, PendingBucket> entry : pending.entrySet()) {
            long id = entry.getKey();
            PendingBucket bucket = entry.getValue();

            DrainedBatch batch = bucket.drain();
            if (batch == null) {
                pending.computeIfPresent(id, (k, existing) ->
                        existing == bucket && existing.retireIfIdle() ? null : existing);
                continue;
            }

            try {
                boolean persisted = Boolean.TRUE.equals(
                        transactionTemplate.execute(status ->
                                flushSingle(id, batch.delta(), batch.lastAccessed(), batch.samples()))
                );
                if (persisted) {
                    flushedCounter.increment(batch.delta());
                } else {
                    discardedCounter.increment(batch.delta());
                }
            } catch (RuntimeException ex) {
                flushErrorsCounter.increment();
                requeue(id, batch.delta(), batch.lastAccessed(), batch.samples());
                log.warn("Failed to flush {} aggregated clicks for url id {}; re-queued for retry",
                        batch.delta(), id, ex);
            }
        }
    }

    private void requeue(long shortUrlId, long delta, Instant lastAccessed, List<Instant> samples) {
        while (true) {
            PendingBucket bucket = pending.get(shortUrlId);
            if (bucket == null) {
                if (pending.size() >= maxPendingEntries) {
                    droppedBufferCounter.increment(delta);
                    return;
                }
                bucket = pending.computeIfAbsent(shortUrlId, id -> new PendingBucket());
            }
            if (bucket.tryRequeue(delta, lastAccessed, samples, maxSamplesPerFlush)) {
                return;
            }
        }
    }

    private boolean flushSingle(long id, long delta, Instant lastAccessed, List<Instant> samples) {
        int updated = shortUrls.addClicks(id, delta, lastAccessed);
        if (updated == 0) {
            log.debug("Discard {} clicks; url {} missing or deleted", delta, id);
            return false;
        }
        if (!samples.isEmpty()) {
            ShortUrl ref = shortUrls.getReferenceById(id);
            List<UrlClick> rows = new ArrayList<>(samples.size());
            for (Instant sample : samples) {
                rows.add(new UrlClick(ref, sample));
            }
            clicks.saveAll(rows);
        }
        return true;
    }

    private static final class PendingBucket {
        private final StampedLock lock = new StampedLock();
        private final LongAdder count = new LongAdder();
        private final AtomicLong maxClickedAtMillis = new AtomicLong(0L);
        private final ConcurrentLinkedQueue<Instant> samples = new ConcurrentLinkedQueue<>();
        private final AtomicInteger sampleCount = new AtomicInteger(0);
        private volatile boolean retired = false;

        boolean tryAdd(Instant clickedAt, int maxSamples) {
            long stamp = lock.readLock();
            try {
                if (retired) {
                    return false;
                }
                count.increment();
                maxClickedAtMillis.accumulateAndGet(clickedAt.toEpochMilli(), Math::max);
                addSampleIfRoom(clickedAt, maxSamples);
                return true;
            } finally {
                lock.unlockRead(stamp);
            }
        }

        boolean tryRequeue(long delta, Instant lastAccessed, List<Instant> oldSamples, int maxSamples) {
            long stamp = lock.readLock();
            try {
                if (retired) {
                    return false;
                }
                count.add(delta);
                maxClickedAtMillis.accumulateAndGet(lastAccessed.toEpochMilli(), Math::max);
                for (Instant sample : oldSamples) {
                    if (!addSampleIfRoom(sample, maxSamples)) {
                        break;
                    }
                }
                return true;
            } finally {
                lock.unlockRead(stamp);
            }
        }

        private boolean addSampleIfRoom(Instant clickedAt, int maxSamples) {
            if (sampleCount.get() >= maxSamples) {
                return false;
            }
            if (sampleCount.incrementAndGet() <= maxSamples) {
                samples.add(clickedAt);
                return true;
            }
            sampleCount.decrementAndGet();
            return false;
        }

        DrainedBatch drain() {
            long stamp = lock.writeLock();
            try {
                long delta = count.sumThenReset();
                List<Instant> drained = new ArrayList<>();
                Instant next;
                while ((next = samples.poll()) != null) {
                    drained.add(next);
                }
                sampleCount.set(0);
                if (delta == 0L && drained.isEmpty()) {
                    return null;
                }
                long lastMillis = maxClickedAtMillis.get();
                Instant lastAccessed = lastMillis > 0L ? Instant.ofEpochMilli(lastMillis) : Instant.now();
                return new DrainedBatch(delta, lastAccessed, drained);
            } finally {
                lock.unlockWrite(stamp);
            }
        }

        boolean retireIfIdle() {
            long stamp = lock.writeLock();
            try {
                if (count.sum() == 0L && samples.isEmpty()) {
                    retired = true;
                    return true;
                }
                return false;
            } finally {
                lock.unlockWrite(stamp);
            }
        }
    }

    private record DrainedBatch(long delta, Instant lastAccessed, List<Instant> samples) {
    }
}
