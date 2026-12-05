package com.urlshortener.domain;

import org.springframework.http.HttpStatus;

public class UrlAlreadyShortenedException extends UrlShortenerException {

    public UrlAlreadyShortenedException(String existingCode) {
        super(
                "URL_ALREADY_SHORTENED",
                HttpStatus.CONFLICT,
                "This URL already has short code '" + existingCode + "'"
        );
    }
}
