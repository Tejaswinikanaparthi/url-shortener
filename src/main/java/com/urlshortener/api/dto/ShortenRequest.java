package com.urlshortener.api.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;

public record ShortenRequest(
        @NotBlank(message = "must not be blank")
        String url,
        String customAlias,
        Instant expiresAt
) {
}
