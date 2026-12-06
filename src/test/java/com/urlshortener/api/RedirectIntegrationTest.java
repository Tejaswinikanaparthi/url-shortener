package com.urlshortener.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.api.dto.ShortenRequest;
import com.urlshortener.api.dto.ShortenResponse;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=1000",
        "url-shortener.rate-limit.redirect-per-minute=1000",
        "url-shortener.rate-limit.key-prefix=rl:it-redirect:"
})
class RedirectIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @BeforeEach
    void doNotFollowRedirects() {
        http.getRestTemplate().setRequestFactory(new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        });
    }

    @Test
    void shortenThenRedirect() {
        String original = "https://example.com/redir-" + UUID.randomUUID();
        ResponseEntity<ShortenResponse> created = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, null, null),
                ShortenResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String code = created.getBody().code();

        ResponseEntity<Void> redirect = http.exchange(
                "/" + code,
                HttpMethod.GET,
                null,
                Void.class);
        assertThat(redirect.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(redirect.getHeaders().getLocation()).hasToString(original);

        ResponseEntity<Void> cached = http.exchange(
                "/" + code,
                HttpMethod.GET,
                null,
                Void.class);
        assertThat(cached.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(cached.getHeaders().getLocation()).hasToString(original);
    }

    @Test
    void unknownCodeIs404() {
        ResponseEntity<String> response = http.getForEntity("/zzzzzzzzzzzz", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
