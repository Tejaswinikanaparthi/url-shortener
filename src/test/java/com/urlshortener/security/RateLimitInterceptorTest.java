package com.urlshortener.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.urlshortener.TestFixtures;
import com.urlshortener.domain.RateLimitExceededException;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

@ExtendWith(MockitoExtension.class)
class RateLimitInterceptorTest {

    @Mock
    private RateLimiter rateLimiter;

    @Mock
    private HttpServletResponse response;

    private RateLimitInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new RateLimitInterceptor(rateLimiter, TestFixtures.properties());
    }

    @Test
    void shortenIsLimitedPerClient() {
        when(rateLimiter.tryConsume(eq("rl:shorten:10.0.0.1"), eq(30), eq(Duration.ofMinutes(1))))
                .thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/urls/shorten");
        request.setServletPath("/api/urls/shorten");
        request.setRemoteAddr("10.0.0.1");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
    }

    @Test
    void shortenOverLimitThrows429() {
        when(rateLimiter.tryConsume(any(), anyInt(), any())).thenReturn(false);

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/urls/shorten");
        request.setServletPath("/api/urls/shorten");
        request.setRemoteAddr("10.0.0.1");

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOf(RateLimitExceededException.class);
    }

    @Test
    void statsIsNotRateLimited() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/urls/10/stats");
        request.setServletPath("/api/urls/10/stats");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
        verify(rateLimiter, never()).tryConsume(any(), anyInt(), any());
    }

    @Test
    void redirectUsesLooserBucket() {
        when(rateLimiter.tryConsume(eq("rl:redirect:10.0.0.1"), eq(300), eq(Duration.ofMinutes(1))))
                .thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/abc12");
        request.setServletPath("/abc12");
        request.setRemoteAddr("10.0.0.1");

        assertThat(interceptor.preHandle(request, response, new Object())).isTrue();
    }
}
