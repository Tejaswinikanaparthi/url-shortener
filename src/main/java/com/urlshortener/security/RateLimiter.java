package com.urlshortener.security;

import java.time.Duration;

public interface RateLimiter {

    /**
     * @return true if this call is within {@code limit} for {@code key} in {@code window}
     */
    boolean tryConsume(String key, int limit, Duration window);
}
