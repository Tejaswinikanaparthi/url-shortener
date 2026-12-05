package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class UrlExpiredException extends UrlShortenerException {

    public UrlExpiredException(String code) {
        super("GONE", HttpStatus.GONE, "Short URL has expired: " + code);
    }
}
