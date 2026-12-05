package com.urlshortener;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.config.UrlShortenerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class UrlShortenerApplicationTests {

    @Autowired
    private UrlShortenerProperties properties;

    @Test
    void contextLoadsAndBindsConfiguration() {
        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.shortCode().alphabet()).hasSize(62);
        assertThat(properties.validation().maxUrlLength()).isEqualTo(2048);
    }
}
