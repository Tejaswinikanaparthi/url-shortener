package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class InvalidExpirationException extends UrlShortenerException {

    public InvalidExpirationException() {
        super("INVALID_EXPIRATION", HttpStatus.BAD_REQUEST, "expiresAt must be in the future");
    }
}
