package com.urlshortener.security;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.InvalidAliasException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class CustomAliasValidator {

    private static final Pattern ALLOWED = Pattern.compile("^[0-9A-Za-z_-]+$");

    private final int minLength;
    private final int maxLength;
    private final Set<String> reserved;

    public CustomAliasValidator(UrlShortenerProperties properties) {
        this.minLength = properties.shortCode().minCustomAliasLength();
        this.maxLength = properties.shortCode().maxCustomAliasLength();
        this.reserved = properties.validation().reservedAliases().stream()
                .map(alias -> alias.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    public String validate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidAliasException("Custom alias is required when provided");
        }
        String alias = raw.trim();
        if (alias.length() < minLength || alias.length() > maxLength) {
            throw new InvalidAliasException(
                    "Custom alias must be between " + minLength + " and " + maxLength + " characters"
            );
        }
        if (!ALLOWED.matcher(alias).matches()) {
            throw new InvalidAliasException("Custom alias may contain letters, digits, '_' and '-' only");
        }
        if (reserved.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new InvalidAliasException("Custom alias is reserved");
        }
        return alias;
    }
}
