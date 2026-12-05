package com.urlshortener.cache;

import java.time.Duration;
import java.util.Optional;

public interface RedirectCache {

    Optional<CachedRedirect> get(String code);

    void put(String code, CachedRedirect value, Duration ttl);

    void evict(String code);
}
