package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class ForbiddenDeleteException extends UrlShortenerException {

    public ForbiddenDeleteException() {
        super("FORBIDDEN", HttpStatus.FORBIDDEN, "Delete token is invalid");
    }
}
