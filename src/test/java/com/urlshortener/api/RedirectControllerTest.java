package com.urlshortener.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.urlshortener.domain.ShortUrlNotFoundException;
import com.urlshortener.domain.UrlExpiredException;
import com.urlshortener.security.RateLimiter;
import com.urlshortener.service.UrlService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = RedirectController.class)
@Import(GlobalExceptionHandler.class)
class RedirectControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private UrlService urlService;

    @MockitoBean
    private RateLimiter rateLimiter;

    @BeforeEach
    void allowRequestsThroughRateLimiter() {
        when(rateLimiter.tryConsume(any(), anyInt(), any())).thenReturn(true);
    }

    @Test
    void redirectsWith302() throws Exception {
        when(urlService.resolveForRedirect("10")).thenReturn("https://example.com/a");

        mvc.perform(get("/10"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://example.com/a"));
    }

    @Test
    void unknownCodeIs404() throws Exception {
        when(urlService.resolveForRedirect("nope")).thenThrow(new ShortUrlNotFoundException("nope"));

        mvc.perform(get("/nope"))
                .andExpect(status().isNotFound());
    }

    @Test
    void expiredCodeIs410() throws Exception {
        when(urlService.resolveForRedirect("old1")).thenThrow(new UrlExpiredException("old1"));

        mvc.perform(get("/old1"))
                .andExpect(status().isGone());
    }
}
