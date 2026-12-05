package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class InvalidAliasException extends UrlShortenerException {

    public InvalidAliasException(String message) {
        super("INVALID_ALIAS", HttpStatus.BAD_REQUEST, message);
    }
}
