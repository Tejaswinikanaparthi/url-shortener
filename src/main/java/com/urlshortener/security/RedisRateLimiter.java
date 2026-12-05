package com.urlshortener.security;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Fixed-window counter: INCR + EXPIRE in one Lua script so a crash cannot
 * leave a key that never expires. Shared Redis means every Spring instance
 * sees the same counts (required for a stateless horizontally scaled app).
 */
@Component
public class RedisRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    private static final DefaultRedisScript<Long> INCR_WITH_TTL = new DefaultRedisScript<>();

    static {
        INCR_WITH_TTL.setResultType(Long.class);
        INCR_WITH_TTL.setScriptText("""
                local n = redis.call('INCR', KEYS[1])
                if n == 1 then
                  redis.call('EXPIRE', KEYS[1], ARGV[1])
                end
                return n
                """);
    }

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean tryConsume(String key, int limit, Duration window) {
        try {
            Long count = redis.execute(
                    INCR_WITH_TTL,
                    List.of(key),
                    String.valueOf(Math.max(1, window.toSeconds()))
            );
            return count != null && count <= limit;
        } catch (RuntimeException ex) {
            log.warn("Rate-limit Redis call failed for key {}; allowing request", key, ex);
            return true;
        }
    }
}
