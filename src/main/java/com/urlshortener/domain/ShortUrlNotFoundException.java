package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class ShortUrlNotFoundException extends UrlShortenerException {

    public ShortUrlNotFoundException(String code) {
        super("NOT_FOUND", HttpStatus.NOT_FOUND, "No URL found for code: " + code);
    }
}
