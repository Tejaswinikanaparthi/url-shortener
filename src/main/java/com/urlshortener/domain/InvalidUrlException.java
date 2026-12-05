package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class InvalidUrlException extends UrlShortenerException {

    public InvalidUrlException(String message) {
        super("INVALID_URL", HttpStatus.BAD_REQUEST, message);
    }
}
