package com.urlshortener.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.urlshortener.TestFixtures;
import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.InvalidUrlException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TargetUrlValidatorTest {

    private TargetUrlValidator validator;

    @BeforeEach
    void setUp() {
        validator = new TargetUrlValidator(TestFixtures.properties());
    }

    @Test
    void acceptsHttpsAndNormalizesHostAndScheme() {
        assertThat(validator.normalizeAndValidate("HTTPS://Example.COM/a/b?x=1"))
                .isEqualTo("https://example.com/a/b?x=1");
    }

    @Test
    void preservesQueryParametersAndFragmentsDuringNormalization() {
        assertThat(validator.normalizeAndValidate("HTTPS://Example.COM:443/docs/guide?tab=api&v=2#auth-flow"))
                .isEqualTo("https://example.com/docs/guide?tab=api&v=2#auth-flow");
        assertThat(validator.normalizeAndValidate("https://Example.COM/page#top"))
                .isEqualTo("https://example.com/page#top");
        assertThat(validator.normalizeAndValidate("https://example.com/search?q=a%20b#sec%201"))
                .isEqualTo("https://example.com/search?q=a%20b#sec%201");
    }

    @Test
    void rejectsJavascriptScheme() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("javascript:alert(1)"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsFtp() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("ftp://files.example.com/a"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsCredentials() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("https://user:pass@example.com/secret"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsLocalhostAndLoopback() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://localhost/admin"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://localhost./admin"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://127.0.0.1/admin"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsPrivateAndSpecialUseIpv4() {
        for (String blocked : List.of(
                "http://0.0.0.1/",
                "http://10.0.0.5/",
                "http://100.64.0.1/",
                "http://100.127.255.254/",
                "http://169.254.169.254/latest/meta-data",
                "http://172.16.0.1/",
                "http://192.0.2.1/",
                "http://192.168.1.1/",
                "http://198.18.0.1/",
                "http://198.51.100.1/",
                "http://203.0.113.1/",
                "http://224.0.0.1/",
                "http://255.255.255.255/"
        )) {
            assertThatThrownBy(() -> validator.normalizeAndValidate(blocked))
                    .as("Expected %s to be rejected", blocked)
                    .isInstanceOf(InvalidUrlException.class);
        }
    }

    @Test
    void rejectsSpecialUseAndMappedIpv6() {
        for (String blocked : List.of(
                "http://[::1]/",
                "http://[::]/",
                "http://[::ffff:127.0.0.1]/",
                "http://[::ffff:7f00:1]/",
                "http://[::ffff:100.64.0.1]/",
                "http://[fc00::1]/",
                "http://[fd12:3456::1]/",
                "http://[fe80::1]/",
                "http://[ff02::1]/",
                "http://[2001:db8::1]/",
                "http://[2002:7f00:1::1]/"
        )) {
            assertThatThrownBy(() -> validator.normalizeAndValidate(blocked))
                    .as("Expected %s to be rejected", blocked)
                    .isInstanceOf(InvalidUrlException.class);
        }
    }

    @Test
    void rejectsObfuscatedNumericIpv4Hosts() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://2130706433/"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://0x7f.0.0.1/"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> validator.normalizeAndValidate("http://127.1/"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void allowsPublicIpLiterals() {
        assertThat(validator.normalizeAndValidate("https://8.8.8.8/dns"))
                .isEqualTo("https://8.8.8.8/dns");
        assertThat(validator.normalizeAndValidate("https://[2606:4700:4700::1111]/"))
                .isEqualTo("https://[2606:4700:4700::1111]/");
    }

    @Test
    void rejectsConfiguredBlockedDomainsAndSubdomains() {
        assertThatThrownBy(() -> validator.normalizeAndValidate("https://bit.ly/3xyz"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> validator.normalizeAndValidate("https://phish.evil.example/login"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsSelfDomainLoops() {
        UrlShortenerProperties props = new UrlShortenerProperties(
                "https://sho.rt",
                new UrlShortenerProperties.ShortCode("0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ", 4, 16),
                new UrlShortenerProperties.Cache(Duration.ofHours(1), "url:", Duration.ofSeconds(30)),
                new UrlShortenerProperties.Validation(2048, List.of("api"), List.of(), true),
                new UrlShortenerProperties.RateLimit(30, 300, Duration.ofMinutes(1), "rl:", false),
                new UrlShortenerProperties.Analytics(Duration.ofSeconds(5), 50_000, 10),
                new UrlShortenerProperties.Purge(true, "0 0 3 * * *", Duration.ofDays(30), Duration.ofDays(90), 1000)
        );
        TargetUrlValidator selfValidator = new TargetUrlValidator(props);

        assertThatThrownBy(() -> selfValidator.normalizeAndValidate("https://sho.rt/abc"))
                .isInstanceOf(InvalidUrlException.class);
        assertThatThrownBy(() -> selfValidator.normalizeAndValidate("https://www.sho.rt/abc"))
                .isInstanceOf(InvalidUrlException.class);
        assertThat(selfValidator.normalizeAndValidate("https://notsho.rt/abc"))
                .isEqualTo("https://notsho.rt/abc");
    }

    @Test
    void neverRequiresNetwork() {
        assertThat(validator.normalizeAndValidate("https://this-host-does-not-exist.invalid/path"))
                .startsWith("https://this-host-does-not-exist.invalid");
    }
}
