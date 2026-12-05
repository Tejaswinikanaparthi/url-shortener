package com.urlshortener.api;

import com.urlshortener.service.UrlService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public short-link entry. Separate from {@code /api/urls} so browsers hit a
 * short path. 302 (not 301) keeps expiry, delete, and destination changes
 * under our control — browsers cache 301 aggressively.
 */
@RestController
@Tag(name = "Redirect")
public class RedirectController {

    private final UrlService urlService;

    public RedirectController(UrlService urlService) {
        this.urlService = urlService;
    }

    @Operation(summary = "Redirect to the original URL", description = "302 Found. Clicks are recorded asynchronously.")
    @GetMapping("/{code:[0-9A-Za-z_-]{1,16}}")
    public ResponseEntity<Void> redirect(@PathVariable String code) {
        String destination = urlService.resolveForRedirect(code);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(destination))
                .build();
    }
}
