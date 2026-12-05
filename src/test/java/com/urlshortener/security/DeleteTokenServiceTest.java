package com.urlshortener.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DeleteTokenServiceTest {

    private final DeleteTokenService tokens = new DeleteTokenService();

    @Test
    void hashIsNotTheRawTokenAndMatches() {
        String raw = tokens.generateRawToken();
        String hashed = tokens.hash(raw);

        assertThat(hashed).hasSize(64).isNotEqualTo(raw);
        assertThat(tokens.matches(raw, hashed)).isTrue();
        assertThat(tokens.matches("other", hashed)).isFalse();
        assertThat(tokens.matches(" ", hashed)).isFalse();
    }
}
