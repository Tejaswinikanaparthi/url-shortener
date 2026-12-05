package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class MissingDeleteTokenException extends UrlShortenerException {

    public MissingDeleteTokenException() {
        super("UNAUTHORIZED", HttpStatus.UNAUTHORIZED, "X-Delete-Token header is required");
    }
}
