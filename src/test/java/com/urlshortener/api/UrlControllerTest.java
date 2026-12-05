package com.urlshortener.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.ForbiddenDeleteException;
import com.urlshortener.domain.InvalidUrlException;
import com.urlshortener.domain.MissingDeleteTokenException;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.security.RateLimiter;
import com.urlshortener.service.ShortenResult;
import com.urlshortener.service.UrlService;
import com.urlshortener.service.UrlStats;
import java.util.List;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = UrlController.class)
@Import({GlobalExceptionHandler.class, UrlMapper.class})
@EnableConfigurationProperties(UrlShortenerProperties.class)
class UrlControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private UrlService urlService;

    @MockitoBean
    private Clock clock;

    @MockitoBean
    private RateLimiter rateLimiter;

    @BeforeEach
    void allowRequestsThroughRateLimiter() {
        when(rateLimiter.tryConsume(any(), anyInt(), any())).thenReturn(true);
    }

    @Test
    void shortenReturns201() throws Exception {
        ShortUrl entity = new ShortUrl(1L, "10", "https://example.com/a", null, "h".repeat(64));
        entityOnCreate(entity);
        when(urlService.shorten(any())).thenReturn(
                ShortenResult.created(entity, "http://localhost:8080/10", "raw-token")
        );

        mvc.perform(post("/api/urls/shorten")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://example.com/a\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("10"))
                .andExpect(jsonPath("$.deleteToken").value("raw-token"))
                .andExpect(jsonPath("$.reused").value(false));
    }

    @Test
    void invalidUrlReturns400() throws Exception {
        when(urlService.shorten(any())).thenThrow(new InvalidUrlException("URL must use http or https"));

        mvc.perform(post("/api/urls/shorten")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"ftp://example.com\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_URL"));
    }

    @Test
    void missingUrlReturns400() throws Exception {
        mvc.perform(post("/api/urls/shorten")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    @Test
    void deleteReturns204() throws Exception {
        mvc.perform(delete("/api/urls/10").header("X-Delete-Token", "secret"))
                .andExpect(status().isNoContent());
        verify(urlService).delete("10", "secret");
    }

    @Test
    void deleteWithoutTokenReturns401() throws Exception {
        doThrow(new MissingDeleteTokenException()).when(urlService).delete(eq("10"), isNull());

        mvc.perform(delete("/api/urls/10"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
    }

    @Test
    void deleteWithWrongTokenReturns403() throws Exception {
        doThrow(new ForbiddenDeleteException()).when(urlService).delete("10", "nope");

        mvc.perform(delete("/api/urls/10").header("X-Delete-Token", "nope"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void statsReturnsClickHistory() throws Exception {
        ShortUrl entity = new ShortUrl(1L, "10", "https://example.com/a", null, "h".repeat(64));
        entityOnCreate(entity);
        Instant clicked = Instant.parse("2026-06-01T00:00:01Z");
        when(urlService.stats("10")).thenReturn(new UrlStats(entity, List.of(clicked)));

        mvc.perform(get("/api/urls/10/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("10"))
                .andExpect(jsonPath("$.clickCount").value(0))
                .andExpect(jsonPath("$.recentClicks[0]").value("2026-06-01T00:00:01Z"));
    }

    private static void entityOnCreate(ShortUrl entity) {
        // createdAt is set on persist; tests that serialize it need a non-null value.
        try {
            var field = ShortUrl.class.getDeclaredField("createdAt");
            field.setAccessible(true);
            field.set(entity, Instant.parse("2026-06-01T00:00:00Z"));
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
