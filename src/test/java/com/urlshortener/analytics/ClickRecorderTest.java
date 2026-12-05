package com.urlshortener.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class ClickRecorderTest {

    private static final TransactionTemplate IMMEDIATE_TX = new TransactionTemplate() {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }

        @Override
        public void executeWithoutResult(Consumer<TransactionStatus> action) {
            action.accept(mock(TransactionStatus.class));
        }
    };

    private static UrlShortenerProperties properties(int maxPending, int maxSamples) {
        return new UrlShortenerProperties(
                "http://localhost:8080",
                new UrlShortenerProperties.ShortCode("0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ", 4, 16),
                new UrlShortenerProperties.Cache(Duration.ofHours(1), "url:", Duration.ofSeconds(30)),
                new UrlShortenerProperties.Validation(2048, List.of(), List.of(), true),
                new UrlShortenerProperties.RateLimit(30, 300, Duration.ofMinutes(1), "rl:", false),
                new UrlShortenerProperties.Analytics(Duration.ofSeconds(5), maxPending, maxSamples),
                new UrlShortenerProperties.Purge(true, "0 0 3 * * *", Duration.ofDays(30), Duration.ofDays(90), 1000)
        );
    }

    @Test
    void aggregatesClicksAndBoundsSampledHistoryOnFlush() {
        ShortUrlRepository shortUrls = mock(ShortUrlRepository.class);
        UrlClickRepository clicks = mock(UrlClickRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClickRecorder recorder = new ClickRecorder(shortUrls, clicks, IMMEDIATE_TX, properties(100, 2), registry);

        Instant t1 = Instant.parse("2026-06-01T00:00:01Z");
        Instant t2 = Instant.parse("2026-06-01T00:00:05Z");
        Instant t3 = Instant.parse("2026-06-01T00:00:03Z");

        recorder.record(42L, t1);
        recorder.record(42L, t2);
        recorder.record(42L, t3);
        recorder.record(42L, t1);
        recorder.record(42L, t2);

        assertThat(recorder.pendingCount(42L)).isEqualTo(5L);
        assertThat(recorder.pendingLastAccessedAt(42L)).isEqualTo(t2);

        when(shortUrls.addClicks(42L, 5L, t2)).thenReturn(1);
        when(shortUrls.getReferenceById(42L)).thenReturn(mock(ShortUrl.class));

        recorder.flush();

        verify(shortUrls).addClicks(42L, 5L, t2);
        ArgumentCaptor<List> savedClicks = ArgumentCaptor.forClass(List.class);
        verify(clicks).saveAll(savedClicks.capture());
        assertThat(savedClicks.getValue()).hasSize(2);
        assertThat(recorder.pendingCount(42L)).isZero();
        assertThat(registry.counter("url_shortener.clicks.flushed").count()).isEqualTo(5.0);
        assertThat(registry.counter("url_shortener.clicks.discarded").count()).isZero();
    }

    @Test
    void requeuesDeltaAndCappedSamplesWhenFlushFailsThenFlushesOnRetry() {
        ShortUrlRepository shortUrls = mock(ShortUrlRepository.class);
        UrlClickRepository clicks = mock(UrlClickRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClickRecorder recorder = new ClickRecorder(shortUrls, clicks, IMMEDIATE_TX, properties(100, 2), registry);

        Instant t1 = Instant.parse("2026-06-01T00:00:01Z");
        Instant t2 = Instant.parse("2026-06-01T00:00:02Z");
        recorder.record(7L, t1);
        recorder.record(7L, t2);
        recorder.record(7L, t2);

        when(shortUrls.addClicks(7L, 3L, t2))
                .thenThrow(new RuntimeException("transient db error"))
                .thenReturn(1);
        when(shortUrls.getReferenceById(7L)).thenReturn(mock(ShortUrl.class));

        recorder.flush();

        assertThat(registry.counter("url_shortener.clicks.flush_errors").count()).isEqualTo(1.0);
        assertThat(registry.counter("url_shortener.clicks.flushed").count()).isZero();
        assertThat(recorder.pendingCount(7L)).isEqualTo(3L);

        // Add one more click before retry; samples remain capped at maxSamples=2.
        Instant t3 = Instant.parse("2026-06-01T00:00:03Z");
        recorder.record(7L, t3);
        when(shortUrls.addClicks(7L, 4L, t3)).thenReturn(1);

        recorder.flush();

        verify(shortUrls).addClicks(7L, 4L, t3);
        ArgumentCaptor<List> savedClicks = ArgumentCaptor.forClass(List.class);
        verify(clicks).saveAll(savedClicks.capture());
        assertThat(savedClicks.getValue()).hasSize(2);
        assertThat(recorder.pendingCount(7L)).isZero();
        assertThat(registry.counter("url_shortener.clicks.flushed").count()).isEqualTo(4.0);
    }

    @Test
    void countsDiscardedWhenTargetUrlIsMissingOrDeleted() {
        ShortUrlRepository shortUrls = mock(ShortUrlRepository.class);
        UrlClickRepository clicks = mock(UrlClickRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClickRecorder recorder = new ClickRecorder(shortUrls, clicks, IMMEDIATE_TX, properties(100, 2), registry);

        Instant now = Instant.parse("2026-06-01T00:00:00Z");
        recorder.record(99L, now);
        recorder.record(99L, now);
        when(shortUrls.addClicks(99L, 2L, now)).thenReturn(0);

        recorder.flush();

        verify(clicks, never()).saveAll(anyList());
        assertThat(registry.counter("url_shortener.clicks.flushed").count()).isZero();
        assertThat(registry.counter("url_shortener.clicks.discarded").count()).isEqualTo(2.0);
    }

    @Test
    void dropsAndCountsClicksWhenPendingBufferIsFull() {
        ShortUrlRepository shortUrls = mock(ShortUrlRepository.class);
        UrlClickRepository clicks = mock(UrlClickRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ClickRecorder recorder = new ClickRecorder(shortUrls, clicks, IMMEDIATE_TX, properties(1, 2), registry);

        Instant now = Instant.parse("2026-06-01T00:00:00Z");
        recorder.record(1L, now);
        recorder.record(2L, now);

        assertThat(recorder.pendingCount(1L)).isEqualTo(1L);
        assertThat(recorder.pendingCount(2L)).isZero();
        assertThat(registry.counter("url_shortener.clicks.dropped", "reason", "buffer_full").count())
                .isEqualTo(1.0);
    }

    @Test
    void concurrentRecordAndFlushPreservesAllClicksAndBoundsSamples() throws Exception {
        ShortUrlRepository shortUrls = mock(ShortUrlRepository.class);
        UrlClickRepository clicks = mock(UrlClickRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        int maxSamples = 5;
        ClickRecorder recorder = new ClickRecorder(shortUrls, clicks, IMMEDIATE_TX, properties(100, maxSamples), registry);

        AtomicLong persistedClicks = new AtomicLong(0L);
        AtomicInteger maxBatchSampleSize = new AtomicInteger(0);
        when(shortUrls.addClicks(anyLong(), anyLong(), any(Instant.class))).thenAnswer(inv -> {
            long delta = inv.getArgument(1);
            assertThat(delta).isPositive();
            persistedClicks.addAndGet(delta);
            return 1;
        });
        when(shortUrls.getReferenceById(1L)).thenReturn(mock(ShortUrl.class));
        when(clicks.saveAll(anyList())).thenAnswer(inv -> {
            List<?> rows = inv.getArgument(0);
            maxBatchSampleSize.accumulateAndGet(rows.size(), Math::max);
            return rows;
        });

        int writers = 6;
        int clicksPerWriter = 500;
        int flushers = 2;
        int flushesPerThread = 25;

        ExecutorService pool = Executors.newFixedThreadPool(writers + flushers);
        CountDownLatch ready = new CountDownLatch(writers + flushers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            Instant base = Instant.parse("2026-06-01T00:00:00Z");
            for (int w = 0; w < writers; w++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int i = 0; i < clicksPerWriter; i++) {
                        recorder.record(1L, base.plusMillis(i));
                    }
                    return null;
                }));
            }
            for (int f = 0; f < flushers; f++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    for (int i = 0; i < flushesPerThread; i++) {
                        recorder.flush();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        recorder.flush();

        long expectedTotal = (long) writers * clicksPerWriter;
        assertThat(persistedClicks.get()).isEqualTo(expectedTotal);
        assertThat(recorder.pendingCount(1L)).isZero();
        assertThat(maxBatchSampleSize.get()).isLessThanOrEqualTo(maxSamples);
        assertThat(registry.counter("url_shortener.clicks.flushed").count()).isEqualTo((double) expectedTotal);
    }
}
