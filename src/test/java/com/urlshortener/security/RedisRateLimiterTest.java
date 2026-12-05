package com.urlshortener.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class RedisRateLimiterTest {

    @Autowired
    private RedisRateLimiter limiter;

    @Test
    void thirdCallInWindowIsDenied() {
        String key = "rl:test:" + UUID.randomUUID();
        Duration window = Duration.ofMinutes(1);

        assertThat(limiter.tryConsume(key, 2, window)).isTrue();
        assertThat(limiter.tryConsume(key, 2, window)).isTrue();
        assertThat(limiter.tryConsume(key, 2, window)).isFalse();
    }
}
