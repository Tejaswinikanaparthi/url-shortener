package com.urlshortener.service;

import com.urlshortener.domain.ShortUrl;

public record ShortenResult(ShortUrl url, String shortUrl, String deleteToken, boolean reused) {

    public static ShortenResult created(ShortUrl url, String shortUrl, String deleteToken) {
        return new ShortenResult(url, shortUrl, deleteToken, false);
    }

    public static ShortenResult reused(ShortUrl url, String shortUrl) {
        return new ShortenResult(url, shortUrl, null, true);
    }
}
