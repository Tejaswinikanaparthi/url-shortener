package com.urlshortener.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.urlshortener.TestFixtures;
import com.urlshortener.analytics.ClickRecorder;
import com.urlshortener.cache.CachedRedirect;
import com.urlshortener.cache.RedirectCache;
import com.urlshortener.domain.AliasTakenException;
import com.urlshortener.domain.ForbiddenDeleteException;
import com.urlshortener.domain.InvalidExpirationException;
import com.urlshortener.domain.InvalidUrlException;
import com.urlshortener.domain.MissingDeleteTokenException;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.domain.ShortUrlNotFoundException;
import com.urlshortener.domain.UrlAlreadyShortenedException;
import com.urlshortener.domain.UrlClick;
import com.urlshortener.domain.UrlExpiredException;
import com.urlshortener.persistence.ShortUrlRepository;
import com.urlshortener.persistence.UrlClickRepository;
import com.urlshortener.security.CustomAliasValidator;
import com.urlshortener.security.DeleteTokenService;
import com.urlshortener.security.TargetUrlValidator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class UrlServiceTest {

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    @Mock
    private ShortUrlRepository shortUrls;

    @Mock
    private UrlClickRepository clicks;

    @Mock
    private RedirectCache redirectCache;

    @Mock
    private ClickRecorder clickRecorder;

    private DeleteTokenService deleteTokens;
    private UrlService service;

    @BeforeEach
    void setUp() {
        var properties = TestFixtures.properties();
        deleteTokens = new DeleteTokenService();
        service = new UrlService(
                null,
                shortUrls,
                clicks,
                new TargetUrlValidator(properties),
                new CustomAliasValidator(properties),
                deleteTokens,
                new Base62Encoder(properties),
                properties,
                Clock.fixed(NOW, ZoneOffset.UTC),
                redirectCache,
                clickRecorder,
                new SimpleMeterRegistry()
        );
    }

    @Test
    void createsAutoCodeFromSequence() {
        when(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/a"))
                .thenReturn(Optional.empty());
        when(shortUrls.nextId()).thenReturn(62L);
        when(shortUrls.existsByShortCode("10")).thenReturn(false);
        when(shortUrls.save(any(ShortUrl.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ShortenResult result = service.persistShorten(
                new ShortenCommand("https://example.com/a", null, null)
        );

        assertThat(result.reused()).isFalse();
        assertThat(result.url().getShortCode()).isEqualTo("10");
        assertThat(result.shortUrl()).isEqualTo("http://localhost:8080/10");
        assertThat(result.deleteToken()).isNotBlank();
        verify(shortUrls).save(any(ShortUrl.class));
    }

    @Test
    void reusesActiveDuplicate() {
        ShortUrl existing = new ShortUrl(1L, "abc1", "https://example.com/dup", null, "h".repeat(64));
        when(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/dup"))
                .thenReturn(Optional.of(existing));

        ShortenResult result = service.persistShorten(
                new ShortenCommand("https://example.com/dup", null, null)
        );

        assertThat(result.reused()).isTrue();
        assertThat(result.deleteToken()).isNull();
        assertThat(result.url().getShortCode()).isEqualTo("abc1");
        verify(shortUrls, never()).save(any());
    }

    @Test
    void customAliasConflictWhenUrlAlreadyHasDifferentCode() {
        ShortUrl existing = new ShortUrl(1L, "old1", "https://example.com/x", null, "h".repeat(64));
        when(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/x"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.persistShorten(
                new ShortenCommand("https://example.com/x", "newalias", null)
        )).isInstanceOf(UrlAlreadyShortenedException.class);
    }

    @Test
    void rejectsTakenAlias() {
        when(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/y"))
                .thenReturn(Optional.empty());
        when(shortUrls.existsByShortCode("taken")).thenReturn(true);

        assertThatThrownBy(() -> service.persistShorten(
                new ShortenCommand("https://example.com/y", "taken", null)
        )).isInstanceOf(AliasTakenException.class);
    }

    @Test
    void rejectsPastExpiration() {
        assertThatThrownBy(() -> service.persistShorten(
                new ShortenCommand(
                        "https://example.com/z",
                        null,
                        Instant.parse("2020-01-01T00:00:00Z")
                )
        )).isInstanceOf(InvalidExpirationException.class);
    }

    @Test
    void rejectsUnsafeUrlWithoutSaving() {
        assertThatThrownBy(() -> service.persistShorten(
                new ShortenCommand("http://127.0.0.1/secret", null, null)
        )).isInstanceOf(InvalidUrlException.class);
        verify(shortUrls, never()).save(any());
    }

    @Test
    void storesHashedDeleteTokenNotRaw() {
        when(shortUrls.findByOriginalUrlAndDeletedAtIsNull("https://example.com/t"))
                .thenReturn(Optional.empty());
        when(shortUrls.nextId()).thenReturn(1L);
        when(shortUrls.existsByShortCode("1")).thenReturn(false);
        when(shortUrls.save(any(ShortUrl.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ShortenResult result = service.persistShorten(
                new ShortenCommand("https://example.com/t", null, null)
        );

        ArgumentCaptor<ShortUrl> captor = ArgumentCaptor.forClass(ShortUrl.class);
        verify(shortUrls).save(captor.capture());
        assertThat(captor.getValue().getDeleteTokenHash()).isNotEqualTo(result.deleteToken());
        assertThat(captor.getValue().getDeleteTokenHash()).hasSize(64);
    }

    @Test
    void redirectCacheHitDoesNotQueryDatabase() {
        when(redirectCache.get("10")).thenReturn(
                Optional.of(new CachedRedirect(1L, "https://example.com/a", null))
        );

        String location = service.resolveForRedirect("10");

        assertThat(location).isEqualTo("https://example.com/a");
        verify(shortUrls, never()).findByShortCode(any());
        verify(clickRecorder).record(1L, NOW);
    }

    @Test
    void redirectCacheMissLoadsDatabaseAndFillsCache() {
        ShortUrl row = new ShortUrl(5L, "10", "https://example.com/miss", null, "h".repeat(64));
        when(redirectCache.get("10")).thenReturn(Optional.empty());
        when(shortUrls.findByShortCode("10")).thenReturn(Optional.of(row));

        String location = service.resolveForRedirect("10");

        assertThat(location).isEqualTo("https://example.com/miss");
        verify(redirectCache).put(eq("10"), any(CachedRedirect.class), eq(Duration.ofHours(1)));
        verify(clickRecorder).record(5L, NOW);
    }

    @Test
    void redirectUnknownCodeIsNotFound() {
        when(redirectCache.get("nope")).thenReturn(Optional.empty());
        when(shortUrls.findByShortCode("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolveForRedirect("nope"))
                .isInstanceOf(ShortUrlNotFoundException.class);
        verify(clickRecorder, never()).record(anyLong(), any());
    }

    @Test
    void redirectExpiredIsGone() {
        ShortUrl row = new ShortUrl(
                5L,
                "old1",
                "https://example.com/old",
                Instant.parse("2020-01-01T00:00:00Z"),
                "h".repeat(64)
        );
        when(redirectCache.get("old1")).thenReturn(Optional.empty());
        when(shortUrls.findByShortCode("old1")).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.resolveForRedirect("old1"))
                .isInstanceOf(UrlExpiredException.class);
        verify(redirectCache, never()).put(any(), any(), any());
        verify(clickRecorder, never()).record(anyLong(), any());
    }

    @Test
    void deleteRequiresTokenAndEvictsCache() {
        String raw = deleteTokens.generateRawToken();
        ShortUrl row = new ShortUrl(1L, "abc1", "https://example.com/a", null, deleteTokens.hash(raw));
        when(shortUrls.findByShortCode("abc1")).thenReturn(Optional.of(row));
        when(shortUrls.save(any(ShortUrl.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.delete("abc1", raw);

        assertThat(row.isDeleted()).isTrue();
        verify(redirectCache).evict("abc1");
    }

    @Test
    void deleteWithoutTokenIsUnauthorized() {
        assertThatThrownBy(() -> service.delete("abc1", "  "))
                .isInstanceOf(MissingDeleteTokenException.class);
        verify(shortUrls, never()).save(any());
        verify(redirectCache, never()).evict(any());
    }

    @Test
    void deleteWithWrongTokenIsForbidden() {
        ShortUrl row = new ShortUrl(1L, "abc1", "https://example.com/a", null, deleteTokens.hash("correct"));
        when(shortUrls.findByShortCode("abc1")).thenReturn(Optional.of(row));

        assertThatThrownBy(() -> service.delete("abc1", "wrong"))
                .isInstanceOf(ForbiddenDeleteException.class);
        verify(redirectCache, never()).evict(any());
    }

    @Test
    void statsReturnsChronologicalRecentClicks() {
        ShortUrl row = new ShortUrl(9L, "stat", "https://example.com/s", null, "h".repeat(64));
        Instant t1 = Instant.parse("2026-01-01T00:00:00Z");
        Instant t2 = Instant.parse("2026-01-01T00:00:01Z");
        when(shortUrls.findByShortCode("stat")).thenReturn(Optional.of(row));
        when(clicks.findTop100ByShortUrlIdOrderByClickedAtDesc(9L))
                .thenReturn(List.of(new UrlClick(row, t2), new UrlClick(row, t1)));

        UrlStats stats = service.stats("stat");

        assertThat(stats.url()).isSameAs(row);
        assertThat(stats.recentClicks()).containsExactly(t1, t2);
    }
}
