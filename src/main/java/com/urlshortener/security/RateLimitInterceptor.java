package com.urlshortener.security;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Create is cheap to abuse (fills Postgres). Redirect is the hot path, so the
 * limit is higher — enough to blunt scrapers, not enough to clip normal users.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final Pattern SHORT_CODE = Pattern.compile("^/[0-9A-Za-z_-]{1,16}$");

    private final RateLimiter rateLimiter;
    private final UrlShortenerProperties.RateLimit settings;

    public RateLimitInterceptor(RateLimiter rateLimiter, UrlShortenerProperties properties) {
        this.rateLimiter = rateLimiter;
        this.settings = properties.rateLimit();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getServletPath();
        String method = request.getMethod();

        if ("POST".equalsIgnoreCase(method) && "/api/urls/shorten".equals(path)) {
            consume("shorten", settings.shortenPerMinute(), clientKey(request));
            return true;
        }

        if ("GET".equalsIgnoreCase(method) && SHORT_CODE.matcher(path).matches()) {
            consume("redirect", settings.redirectPerMinute(), clientKey(request));
        }
        return true;
    }

    private void consume(String bucket, int limit, String client) {
        String key = settings.keyPrefix() + bucket + ":" + client;
        if (!rateLimiter.tryConsume(key, limit, settings.window())) {
            throw new RateLimitExceededException(Math.max(1, settings.window().toSeconds()));
        }
    }

    private String clientKey(HttpServletRequest request) {
        if (settings.trustForwardedHeaders()) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                int comma = forwarded.indexOf(',');
                String first = comma < 0 ? forwarded : forwarded.substring(0, comma);
                return first.trim();
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? "unknown" : remote;
    }
}
