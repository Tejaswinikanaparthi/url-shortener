package com.urlshortener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.urlshortener.analytics.ClickRecorder;
import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.api.dto.UrlResponse;
import com.urlshortener.api.dto.UrlStatsResponse;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.service.Base62Encoder;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=1000",
        "url-shortener.rate-limit.redirect-per-minute=1000"
})
class RedirectAndLifecycleIntegrationTest {

    private static final HttpClient NO_REDIRECT_HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Base62Encoder base62;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ClickRecorder clickRecorder;

    @MockitoSpyBean
    private ShortUrlRepository shortUrlRepositorySpy;

    @MockitoSpyBean
    private StringRedisTemplate redisSpy;

    @Test
    void autoCodeSkipsPreClaimedCustomAliasCollision() {
        Long currentNext = jdbc.queryForObject("SELECT nextval('short_urls_id_seq')", Long.class);
        long baseSeq = Math.max(currentNext + 1, 238_328L);
        jdbc.queryForObject("SELECT setval('short_urls_id_seq', ?, false)", Long.class, baseSeq);

        String collidingCode = base62.encode(baseSeq + 1);
        String expectedCode = base62.encode(baseSeq + 2);

        ResponseEntity<ShortenResponse> aliasRes = postShorten(
                "{\"url\":\"https://example.com/colliding-" + UUID.randomUUID()
                        + "\",\"customAlias\":\"" + collidingCode + "\"}"
        );
        assertThat(aliasRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(aliasRes.getBody().code()).isEqualTo(collidingCode);

        ResponseEntity<ShortenResponse> autoRes = postShorten(
                "{\"url\":\"https://example.com/auto-after-collision-" + UUID.randomUUID() + "\"}"
        );
        assertThat(autoRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(autoRes.getBody().code()).isEqualTo(expectedCode);
    }

    @Test
    void redirectCacheMissThenHitThenDeleteEviction() throws Exception {
        String target = "https://example.com/cache-flow-" + UUID.randomUUID();
        ShortenResponse created = postShorten("{\"url\":\"" + target + "\"}").getBody();
        assertThat(created).isNotNull();
        String code = created.code();

        double missesBefore = meterRegistry.counter("url_shortener.cache.misses").count();
        double hitsBefore = meterRegistry.counter("url_shortener.cache.hits").count();

        HttpResponse<Void> first = getNoFollow("/" + code);
        assertThat(first.statusCode()).isEqualTo(302);
        assertThat(first.headers().firstValue("Location")).contains(target);
        assertThat(meterRegistry.counter("url_shortener.cache.misses").count()).isEqualTo(missesBefore + 1);
        assertThat(meterRegistry.counter("url_shortener.cache.hits").count()).isEqualTo(hitsBefore);
        assertThat(redisSpy.hasKey("url:" + code)).isTrue();
        verify(shortUrlRepositorySpy, times(1)).findByShortCode(code);

        HttpResponse<Void> second = getNoFollow("/" + code);
        assertThat(second.statusCode()).isEqualTo(302);
        assertThat(meterRegistry.counter("url_shortener.cache.hits").count()).isEqualTo(hitsBefore + 1);
        assertThat(meterRegistry.counter("url_shortener.cache.misses").count()).isEqualTo(missesBefore + 1);
        // Second redirect served from Redis: still only 1 DB lookup total.
        verify(shortUrlRepositorySpy, times(1)).findByShortCode(code);

        HttpHeaders deleteHeaders = new HttpHeaders();
        deleteHeaders.set("X-Delete-Token", created.deleteToken());
        ResponseEntity<Void> deleted = rest.exchange(
                "http://localhost:" + port + "/api/urls/" + code,
                HttpMethod.DELETE,
                new HttpEntity<>(deleteHeaders),
                Void.class
        );
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(redisSpy.hasKey("url:" + code)).isFalse();

        HttpResponse<Void> afterDelete = getNoFollow("/" + code);
        assertThat(afterDelete.statusCode()).isEqualTo(404);
    }

    @Test
    void expiredUrlReturns410AndMetadataShowsExpired() throws Exception {
        Instant expiresAt = Instant.now().plusMillis(350);
        ShortenResponse created = postShorten(
                "{\"url\":\"https://example.com/exp-" + UUID.randomUUID()
                        + "\",\"expiresAt\":\"" + expiresAt + "\"}"
        ).getBody();
        assertThat(created).isNotNull();

        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    HttpResponse<Void> redirectRes = getNoFollow("/" + created.code());
                    assertThat(redirectRes.statusCode()).isEqualTo(410);
                });

        ResponseEntity<UrlResponse> meta = rest.getForEntity(
                "http://localhost:" + port + "/api/urls/" + created.code(),
                UrlResponse.class
        );
        assertThat(meta.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(meta.getBody()).isNotNull();
        assertThat(meta.getBody().expired()).isTrue();
    }

    @Test
    void invalidCodeFormatReturns404() throws Exception {
        assertThat(getNoFollow("/bad!code").statusCode()).isEqualTo(404);
        assertThat(getNoFollow("/abcdefghijklmnopq").statusCode()).isEqualTo(404);
    }

    @Test
    void redisOutageFallsBackToPostgresForRedirect() throws Exception {
        String target = "https://example.com/outage-" + UUID.randomUUID();
        ShortenResponse created = postShorten("{\"url\":\"" + target + "\"}").getBody();
        assertThat(created).isNotNull();

        doThrow(new RedisConnectionFailureException("Simulated Redis outage"))
                .when(redisSpy).opsForValue();

        HttpResponse<Void> res = getNoFollow("/" + created.code());
        assertThat(res.statusCode()).isEqualTo(302);
        assertThat(res.headers().firstValue("Location")).contains(target);
    }

    @Test
    void redirectsFlushAggregatedClicksToStats() throws Exception {
        ShortenResponse created = postShorten(
                "{\"url\":\"https://example.com/stats-flush-" + UUID.randomUUID() + "\"}"
        ).getBody();
        assertThat(created).isNotNull();

        assertThat(getNoFollow("/" + created.code()).statusCode()).isEqualTo(302);
        assertThat(getNoFollow("/" + created.code()).statusCode()).isEqualTo(302);

        clickRecorder.flush();

        ResponseEntity<UrlStatsResponse> stats = rest.getForEntity(
                "http://localhost:" + port + "/api/urls/" + created.code() + "/stats",
                UrlStatsResponse.class
        );
        assertThat(stats.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stats.getBody()).isNotNull();
        assertThat(stats.getBody().clickCount()).isEqualTo(2L);
        assertThat(stats.getBody().recentClicks()).hasSize(2);
        assertThat(stats.getBody().lastAccessedAt()).isNotNull();
    }

    private ResponseEntity<ShortenResponse> postShorten(String jsonBody) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity(
                "http://localhost:" + port + "/api/urls/shorten",
                new HttpEntity<>(jsonBody, headers),
                ShortenResponse.class
        );
    }

    private HttpResponse<Void> getNoFollow(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        return NO_REDIRECT_HTTP.send(req, HttpResponse.BodyHandlers.discarding());
    }
}
