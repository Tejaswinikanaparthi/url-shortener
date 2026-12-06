package com.urlshortener.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.api.dto.ShortenRequest;
import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.api.dto.UrlStatsResponse;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=1000",
        "url-shortener.rate-limit.redirect-per-minute=1000",
        "url-shortener.rate-limit.key-prefix=rl:it-delete-stats:"
})
class DeleteAndStatsIntegrationTest {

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
    void redirectThenDeleteInvalidatesCache() throws InterruptedException {
        String original = "https://example.com/del-" + UUID.randomUUID();
        ResponseEntity<ShortenResponse> created = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, null, null),
                ShortenResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ShortenResponse body = created.getBody();
        String code = body.code();
        String token = body.deleteToken();

        ResponseEntity<Void> before = http.exchange("/" + code, HttpMethod.GET, null, Void.class);
        assertThat(before.getStatusCode()).isEqualTo(HttpStatus.FOUND);

        waitForClickCount(code);

        ResponseEntity<UrlStatsResponse> stats = http.getForEntity(
                "/api/urls/" + code + "/stats",
                UrlStatsResponse.class);
        assertThat(stats.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stats.getBody()).isNotNull();
        assertThat(stats.getBody().clickCount()).isGreaterThanOrEqualTo(1);
        assertThat(stats.getBody().recentClicks()).isNotEmpty();

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Delete-Token", token);
        ResponseEntity<Void> deleted = http.exchange(
                "/api/urls/" + code,
                HttpMethod.DELETE,
                new HttpEntity<>(headers),
                Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<Void> after = http.exchange("/" + code, HttpMethod.GET, null, Void.class);
        assertThat(after.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void wrongDeleteTokenDoesNotRemoveMapping() {
        String original = "https://example.com/keep-" + UUID.randomUUID();
        ResponseEntity<ShortenResponse> created = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, null, null),
                ShortenResponse.class);
        String code = created.getBody().code();

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Delete-Token", "not-the-token");
        ResponseEntity<String> forbidden = http.exchange(
                "/api/urls/" + code,
                HttpMethod.DELETE,
                new HttpEntity<>(headers),
                String.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<Void> stillLive = http.exchange("/" + code, HttpMethod.GET, null, Void.class);
        assertThat(stillLive.getStatusCode()).isEqualTo(HttpStatus.FOUND);
    }

    private void waitForClickCount(String code) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(10);

        while (Instant.now().isBefore(deadline)) {
            UrlStatsResponse stats = http.getForEntity(
                    "/api/urls/" + code + "/stats",
                    UrlStatsResponse.class).getBody();

            if (stats != null
                    && stats.clickCount() >= 1
                    && !stats.recentClicks().isEmpty()) {
                return;
            }

            Thread.sleep(100);
        }

        throw new AssertionError("Click was not persisted within 10 seconds");
    }
}
