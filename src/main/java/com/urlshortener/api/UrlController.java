package com.urlshortener.api;

import com.urlshortener.api.dto.ShortenRequest;
import com.urlshortener.api.dto.ShortenResponse;
import com.urlshortener.api.dto.UrlResponse;
import com.urlshortener.api.dto.UrlStatsResponse;
import com.urlshortener.config.UrlShortenerProperties;
import com.urlshortener.domain.ShortUrl;
import com.urlshortener.service.ShortenCommand;
import com.urlshortener.service.ShortenResult;
import com.urlshortener.service.UrlService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/urls")
@Tag(name = "URLs")
public class UrlController {

    private final UrlService urlService;
    private final UrlMapper mapper;
    private final UrlShortenerProperties properties;
    private final Clock clock;

    public UrlController(
            UrlService urlService,
            UrlMapper mapper,
            UrlShortenerProperties properties,
            Clock clock
    ) {
        this.urlService = urlService;
        this.mapper = mapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Operation(summary = "Shorten a long URL", description = "Returns 201 for a new mapping or 200 when reusing an active duplicate.")
    @PostMapping("/shorten")
    public ResponseEntity<ShortenResponse> shorten(@Valid @RequestBody ShortenRequest request) {
        ShortenResult result = urlService.shorten(
                new ShortenCommand(request.url(), request.customAlias(), request.expiresAt())
        );
        ShortenResponse body = mapper.toShortenResponse(result);
        if (result.reused()) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .location(URI.create("/api/urls/" + body.code()))
                .body(body);
    }

    @Operation(summary = "Get mapping metadata")
    @GetMapping("/{code}")
    public UrlResponse get(@PathVariable String code) {
        ShortUrl url = urlService.getActive(code);
        Instant now = clock.instant();
        return mapper.toUrlResponse(url, publicUrl(url.getShortCode()), now);
    }

    @Operation(summary = "Get click stats")
    @GetMapping("/{code}/stats")
    public UrlStatsResponse stats(@PathVariable String code) {
        return mapper.toStatsResponse(urlService.stats(code), publicUrl(code));
    }

    @Operation(summary = "Soft-delete a mapping", description = "Requires X-Delete-Token from the create response.")
    @DeleteMapping("/{code}")
    public ResponseEntity<Void> delete(
            @PathVariable String code,
            @RequestHeader(value = "X-Delete-Token", required = false) String deleteToken
    ) {
        urlService.delete(code, deleteToken);
        return ResponseEntity.noContent().build();
    }

    private String publicUrl(String code) {
        String base = properties.baseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/" + code;
    }
}
