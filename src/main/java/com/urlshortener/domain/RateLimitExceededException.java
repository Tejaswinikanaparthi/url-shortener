package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class RateLimitExceededException extends UrlShortenerException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super("RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS, "Too many requests");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
