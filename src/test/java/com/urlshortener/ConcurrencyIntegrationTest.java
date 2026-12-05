package com.urlshortener;

import static org.assertj.core.api.Assertions.assertThat;

import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.persistence.ShortUrlRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "url-shortener.rate-limit.shorten-per-minute=1000",
        "url-shortener.rate-limit.redirect-per-minute=1000"
})
class ConcurrencyIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ShortUrlRepository shortUrls;

    @Test
    void concurrentShortenOfSameUrlProducesSingleRow() throws Exception {
        int threads = 10;
        String targetUrl = "https://example.com/concurrent-same-" + UUID.randomUUID();
        List<ResponseEntity<ShortenResponse>> responses = runConcurrently(threads, i ->
                postShorten("{\"url\":\"" + targetUrl + "\"}"));

        long createdCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .count();
        long reusedCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.OK)
                .count();

        assertThat(createdCount).isEqualTo(1);
        assertThat(reusedCount).isEqualTo(threads - 1);

        Set<String> codes = new HashSet<>();
        for (ResponseEntity<ShortenResponse> r : responses) {
            assertThat(r.getBody()).isNotNull();
            codes.add(r.getBody().code());
        }
        assertThat(codes).hasSize(1);

        Integer rowCount = jdbc.queryForObject(
                "SELECT count(*) FROM short_urls WHERE original_url = ? AND deleted_at IS NULL",
                Integer.class,
                targetUrl
        );
        assertThat(rowCount).isEqualTo(1);
    }

    @Test
    void concurrentShortenOfDifferentUrlsProducesDistinctCodes() throws Exception {
        int threads = 10;
        String batchId = UUID.randomUUID().toString();
        List<ResponseEntity<ShortenResponse>> responses = runConcurrently(threads, i ->
                postShorten("{\"url\":\"https://example.com/distinct-" + batchId + "/" + i + "\"}"));

        Set<String> codes = new HashSet<>();
        for (ResponseEntity<ShortenResponse> r : responses) {
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(r.getBody()).isNotNull();
            codes.add(r.getBody().code());
        }
        assertThat(codes).hasSize(threads);
    }

    @Test
    void concurrentCustomAliasYieldsOneCreatedAndRestConflict() throws Exception {
        int threads = 10;
        String alias = "al" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String batchId = UUID.randomUUID().toString();
        List<ResponseEntity<ShortenResponse>> responses = runConcurrently(threads, i ->
                postShorten("{\"url\":\"https://example.com/alias-" + batchId + "/" + i
                        + "\",\"customAlias\":\"" + alias + "\"}"));

        long createdCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CREATED)
                .count();
        long conflictCount = responses.stream()
                .filter(r -> r.getStatusCode() == HttpStatus.CONFLICT)
                .count();

        assertThat(createdCount).isEqualTo(1);
        assertThat(conflictCount).isEqualTo(threads - 1);
        assertThat(shortUrls.findByShortCode(alias)).isPresent();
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

    @FunctionalInterface
    private interface IndexedTask {
        ResponseEntity<ShortenResponse> run(int index);
    }

    private static List<ResponseEntity<ShortenResponse>> runConcurrently(int threads, IndexedTask task)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<ShortenResponse>>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final int index = i;
                Callable<ResponseEntity<ShortenResponse>> callable = () -> {
                    ready.countDown();
                    start.await();
                    return task.run(index);
                };
                futures.add(pool.submit(callable));
            }
            ready.await();
            start.countDown();
            List<ResponseEntity<ShortenResponse>> results = new ArrayList<>(threads);
            for (Future<ResponseEntity<ShortenResponse>> f : futures) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
