package com.agentforge.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private static MockHttpServletRequest post(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr("203.0.113.10");
        return request;
    }

    @Test
    void blocksAuthRequestsAfterLimitWithRetryAfterHeader() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(new ObjectMapper(), 2);

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/auth/login"), first, new MockFilterChain());
        assertThat(first.getStatus()).isEqualTo(200);

        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/auth/login"), second, new MockFilterChain());
        assertThat(second.getStatus()).isEqualTo(200);

        MockHttpServletResponse third = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/auth/login"), third, new MockFilterChain());
        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(third.getHeader("Retry-After")).isNotNull();
        assertThat(third.getContentAsString()).contains("rate_limited");
    }

    @Test
    void limitsAreSeparatePerClientAddressAndSkipNonAuthPaths() throws Exception {
        RateLimitFilter filter = new RateLimitFilter(new ObjectMapper(), 1);

        MockHttpServletRequest otherClient = post("/api/v1/auth/login");
        otherClient.setRemoteAddr("203.0.113.20");

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/auth/login"), first, new MockFilterChain());
        assertThat(first.getStatus()).isEqualTo(200);

        MockHttpServletResponse other = new MockHttpServletResponse();
        filter.doFilter(otherClient, other, new MockFilterChain());
        assertThat(other.getStatus()).isEqualTo(200);

        // Non-auth requests are not counted or blocked.
        MockHttpServletResponse me = new MockHttpServletResponse();
        MockHttpServletRequest meRequest = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        meRequest.setRemoteAddr("203.0.113.10");
        filter.doFilter(meRequest, me, new MockFilterChain());
        assertThat(me.getStatus()).isEqualTo(HttpServletResponse.SC_OK);

        // A blocked client in the same window is still blocked.
        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/auth/login"), blocked, new MockFilterChain());
        assertThat(blocked.getStatus()).isEqualTo(429);
    }
}
