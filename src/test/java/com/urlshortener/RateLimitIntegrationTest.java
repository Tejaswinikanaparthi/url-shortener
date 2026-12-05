package com.urlshortener;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.api.dto.ApiError;
import com.urlshortener.api.dto.ShortenResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=2",
        "url-shortener.rate-limit.key-prefix=rl:it-limit:"
})
class RateLimitIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clearRateLimitBucket() {
        var keys = redis.keys("rl:it-limit:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void thirdShortenRequestInWindowReturns429WithRetryAfter() {
        assertThat(postShorten().getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(postShorten().getStatusCode()).isEqualTo(HttpStatus.CREATED);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<ApiError> limited = rest.postForEntity(
                "http://localhost:" + port + "/api/urls/shorten",
                new HttpEntity<>("{\"url\":\"https://example.com/rl-" + UUID.randomUUID() + "\"}", headers),
                ApiError.class
        );

        assertThat(limited.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(limited.getHeaders().getFirst("Retry-After")).isEqualTo("60");
        assertThat(limited.getBody()).isNotNull();
        assertThat(limited.getBody().error()).isEqualTo("RATE_LIMITED");
    }

    private ResponseEntity<ShortenResponse> postShorten() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity(
                "http://localhost:" + port + "/api/urls/shorten",
                new HttpEntity<>("{\"url\":\"https://example.com/rl-" + UUID.randomUUID() + "\"}", headers),
                ShortenResponse.class
        );
    }
}
