package com.urlshortener.service;

import java.time.Instant;

public record ShortenCommand(String url, String customAlias, Instant expiresAt) {
}
