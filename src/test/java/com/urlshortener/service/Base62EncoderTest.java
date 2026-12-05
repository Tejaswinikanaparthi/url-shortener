package com.urlshortener.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.urlshortener.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class Base62EncoderTest {

    private Base62Encoder encoder;

    @BeforeEach
    void setUp() {
        encoder = new Base62Encoder(TestFixtures.properties());
    }

    @Test
    void zeroIsFirstAlphabetCharacter() {
        assertThat(encoder.encode(0)).isEqualTo("0");
    }

    @Test
    void singleDigitValuesMatchAlphabetIndex() {
        assertThat(encoder.encode(10)).isEqualTo("a");
        assertThat(encoder.encode(35)).isEqualTo("z");
        assertThat(encoder.encode(36)).isEqualTo("A");
        assertThat(encoder.encode(61)).isEqualTo("Z");
    }

    @Test
    void sixtyTwoUsesTwoCharacters() {
        assertThat(encoder.encode(62)).isEqualTo("10");
    }

    @Test
    void knownValueRoundTripsThePlaceValues() {
        // 1*(62^2) + 2*62 + 3 = 3971 → "123"
        assertThat(encoder.encode(3971)).isEqualTo("123");
    }

    @Test
    void sequentialIdsProduceDistinctCodes() {
        assertThat(encoder.encode(1)).isNotEqualTo(encoder.encode(2));
        assertThat(encoder.encode(61)).isNotEqualTo(encoder.encode(62));
    }

    @Test
    void negativeIdIsRejected() {
        assertThatThrownBy(() -> encoder.encode(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

}
