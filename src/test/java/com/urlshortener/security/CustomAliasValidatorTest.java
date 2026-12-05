package com.urlshortener.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.urlshortener.TestFixtures;
import com.urlshortener.domain.InvalidAliasException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CustomAliasValidatorTest {

    private CustomAliasValidator validator;

    @BeforeEach
    void setUp() {
        validator = new CustomAliasValidator(TestFixtures.properties());
    }

    @Test
    void acceptsValidAlias() {
        assertThat(validator.validate("docs")).isEqualTo("docs");
    }

    @Test
    void rejectsReserved() {
        assertThatThrownBy(() -> validator.validate("api"))
                .isInstanceOf(InvalidAliasException.class);
    }

    @Test
    void rejectsTooShort() {
        assertThatThrownBy(() -> validator.validate("ab"))
                .isInstanceOf(InvalidAliasException.class);
    }

    @Test
    void rejectsIllegalCharacters() {
        assertThatThrownBy(() -> validator.validate("doc/s"))
                .isInstanceOf(InvalidAliasException.class);
    }
}
