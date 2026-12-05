package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class AliasTakenException extends UrlShortenerException {

    public AliasTakenException(String alias) {
        super("ALIAS_TAKEN", HttpStatus.CONFLICT, "Custom alias already in use: " + alias);
    }
}
