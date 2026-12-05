package com.urlshortener.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables scheduled background jobs (batched click flushing and retention purge).
 * {@code ClickRecorder.record()} updates in-memory {@code LongAdder} buckets directly
 * on the calling thread, so no separate async executor pool is needed.
 */
@Configuration
@EnableScheduling
public class AsyncConfig {
}
