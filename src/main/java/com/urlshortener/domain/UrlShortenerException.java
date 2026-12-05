package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public abstract class UrlShortenerException extends RuntimeException {

    private final String errorCode;
    private final HttpStatus status;

    protected UrlShortenerException(String errorCode, HttpStatus status, String message) {
        super(message);
        this.errorCode = errorCode;
        this.status = status;
    }

    public String errorCode() {
        return errorCode;
    }

    public HttpStatus status() {
        return status;
    }
}
