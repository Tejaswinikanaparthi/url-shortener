package com.urlshortener.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.api.dto.ShortenRequest;
import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.api.dto.UrlResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=1000",
        "url-shortener.rate-limit.redirect-per-minute=1000",
        "url-shortener.rate-limit.key-prefix=rl:it-url-shorten:"
})
class UrlShortenIntegrationTest {

    @Autowired
    private TestRestTemplate http;

    @Test
    void shortenGetAndReuse() {
        String original = "https://example.com/it-" + UUID.randomUUID();

        ResponseEntity<ShortenResponse> created = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, null, null),
                ShortenResponse.class
        );

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ShortenResponse body = created.getBody();
        assertThat(body).isNotNull();
        assertThat(body.code()).isNotBlank();
        assertThat(body.deleteToken()).isNotBlank();
        assertThat(body.reused()).isFalse();
        assertThat(body.originalUrl()).isEqualTo(original);

        ResponseEntity<UrlResponse> fetched = http.getForEntity(
                "/api/urls/" + body.code(),
                UrlResponse.class
        );
        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(fetched.getBody()).isNotNull();
        assertThat(fetched.getBody().originalUrl()).isEqualTo(original);

        ResponseEntity<ShortenResponse> again = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, null, null),
                ShortenResponse.class
        );
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getBody()).isNotNull();
        assertThat(again.getBody().reused()).isTrue();
        assertThat(again.getBody().code()).isEqualTo(body.code());
        assertThat(again.getBody().deleteToken()).isNull();
    }

    @Test
    void customAliasConflict() {
        String original = "https://example.com/alias-" + UUID.randomUUID();
        String alias = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        ResponseEntity<ShortenResponse> first = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest(original, alias, null),
                ShortenResponse.class
        );
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<String> second = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest("https://example.com/other-" + UUID.randomUUID(), alias, null),
                String.class
        );
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(second.getBody()).contains("ALIAS_TAKEN");
    }

    @Test
    void localhostIsRejected() {
        ResponseEntity<String> response = http.postForEntity(
                "/api/urls/shorten",
                new ShortenRequest("http://127.0.0.1/admin", null, null),
                String.class
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).contains("INVALID_URL");
    }
}
