package com.urlshortener.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

@SpringBootTest
class RedisRedirectCacheTest {

    @Autowired
    private RedisRedirectCache cache;

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void putGetAndEvictWithDeleteTombstone() {
        String code = "rc-" + UUID.randomUUID().toString().substring(0, 8);
        CachedRedirect value = new CachedRedirect(100L, "https://example.com/cache-test", null);

        try {
            cache.put(code, value, Duration.ofMinutes(5));
            assertThat(cache.get(code)).contains(value);

            cache.evict(code);
            assertThat(cache.get(code)).isEmpty();

            // Simulate an in-flight DB read trying to refill after delete: tombstone blocks it.
            cache.put(code, value, Duration.ofMinutes(5));
            assertThat(cache.get(code)).isEmpty();
        } finally {
            redis.delete("url:" + code);
            redis.delete("url:del:" + code);
        }
    }
}
