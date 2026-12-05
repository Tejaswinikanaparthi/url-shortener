package com.urlshortener.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.urlshortener.config.UrlShortenerProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Cache-aside store for the redirect path. Redis is never the source of truth:
 * a miss or a Redis outage falls through to PostgreSQL.
 *
 * Eviction writes a short-lived delete tombstone checked atomically in {@link #put}
 * so an in-flight cache miss cannot repopulate a just-deleted short code.
 */
@Component
public class RedisRedirectCache implements RedirectCache {

    private static final Logger log = LoggerFactory.getLogger(RedisRedirectCache.class);
    private static final String TOMBSTONE_SUFFIX = "del:";

    private static final DefaultRedisScript<Long> PUT_UNLESS_TOMBSTONED = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> EVICT_WITH_TOMBSTONE = new DefaultRedisScript<>();

    static {
        PUT_UNLESS_TOMBSTONED.setResultType(Long.class);
        PUT_UNLESS_TOMBSTONED.setScriptText("""
                if redis.call('EXISTS', KEYS[2]) == 1 then
                  return 0
                end
                redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
                return 1
                """);

        EVICT_WITH_TOMBSTONE.setResultType(Long.class);
        EVICT_WITH_TOMBSTONE.setScriptText("""
                redis.call('DEL', KEYS[1])
                redis.call('SET', KEYS[2], '1', 'PX', ARGV[1])
                return 1
                """);
    }

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final String keyPrefix;
    private final Duration deleteTombstoneTtl;

    public RedisRedirectCache(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            UrlShortenerProperties properties
    ) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.keyPrefix = properties.cache().keyPrefix();
        this.deleteTombstoneTtl = properties.cache().deleteTombstoneTtl();
    }

    @Override
    public Optional<CachedRedirect> get(String code) {
        try {
            String json = redis.opsForValue().get(key(code));
            if (json == null || json.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, CachedRedirect.class));
        } catch (Exception ex) {
            log.warn("Redis GET failed for code {}; falling back to database", code, ex);
            return Optional.empty();
        }
    }

    @Override
    public void put(String code, CachedRedirect value, Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        long ttlMillis = Math.max(1L, ttl.toMillis());
        try {
            String payload = objectMapper.writeValueAsString(value);
            redis.execute(
                    PUT_UNLESS_TOMBSTONED,
                    List.of(key(code), tombstoneKey(code)),
                    payload,
                    String.valueOf(ttlMillis)
            );
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize cache payload", ex);
        } catch (Exception ex) {
            log.warn("Redis SET failed for code {}", code, ex);
        }
    }

    @Override
    public void evict(String code) {
        try {
            long tombstoneMillis = deleteTombstoneTtl.toMillis();
            if (tombstoneMillis > 0) {
                redis.execute(
                        EVICT_WITH_TOMBSTONE,
                        List.of(key(code), tombstoneKey(code)),
                        String.valueOf(tombstoneMillis)
                );
            } else {
                redis.delete(key(code));
            }
        } catch (Exception ex) {
            log.warn("Redis DEL failed for code {}", code, ex);
        }
    }

    private String key(String code) {
        return keyPrefix + code;
    }

    private String tombstoneKey(String code) {
        return keyPrefix + TOMBSTONE_SUFFIX + code;
    }
}
