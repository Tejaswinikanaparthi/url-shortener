package com.urlshortener.service;

import com.urlshortener.config.UrlShortenerProperties;
import org.springframework.stereotype.Component;

/**
 * Encodes a non-negative integer into the configured Base62 alphabet.
 *
 * Because every {@code id} from {@code short_urls_id_seq} is unique, the
 * encoded string is unique as well. The database unique index on
 * {@code short_code} remains the last line of defense.
 */
@Component
public class Base62Encoder {

    private final String alphabet;
    private final int base;

    public Base62Encoder(UrlShortenerProperties properties) {
        this.alphabet = properties.shortCode().alphabet();
        this.base = alphabet.length();
        if (base < 2) {
            throw new IllegalStateException("url-shortener.short-code.alphabet must have at least 2 characters");
        }
    }

    public String encode(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("Cannot encode a negative id: " + value);
        }
        if (value == 0) {
            return String.valueOf(alphabet.charAt(0));
        }

        StringBuilder encoded = new StringBuilder();
        long remaining = value;
        while (remaining > 0) {
            int digit = (int) (remaining % base);
            encoded.append(alphabet.charAt(digit));
            remaining /= base;
        }
        return encoded.reverse().toString();
    }
}
