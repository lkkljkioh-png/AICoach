package com.aicoach.backend.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class WebSecurityInterceptorTest {

    private WebSecurityInterceptor interceptor;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {

        interceptor = new WebSecurityInterceptor(
                "http://localhost:5173",
                true);

        response = new MockHttpServletResponse();
    }

    private MockHttpServletRequest request(
            String method,
            String origin) {

        MockHttpServletRequest request = new MockHttpServletRequest(
                method,
                "/api/auth/login");

        if (origin != null) {
            request.addHeader("Origin", origin);
        }

        return request;
    }

    private void assertForbidden(
            MockHttpServletRequest request) {

        var error = assertThrows(
                ResponseStatusException.class,
                () -> interceptor.preHandle(
                        request,
                        response,
                        new Object()));

        assertEquals(403, error.getStatusCode().value());
    }

    @Test
    void trustedOriginAllowed() {

        assertTrue(interceptor.preHandle(
                request("POST", "http://localhost:5173"),
                response,
                new Object()));
    }

    @Test
    void untrustedOriginBlocked() {

        assertForbidden(
                request("POST", "https://untrusted.example"));
    }

    @Test
    void similarOriginBlocked() {

        assertForbidden(
                request("POST",
                        "http://localhost:5173.example.com"));
    }

    @Test
    void nullOriginStringBlocked() {

        assertForbidden(request("POST", "null"));
    }

    @Test
    void missingOriginPostBlocked() {

        assertForbidden(request("POST", null));
    }

    @Test
    void missingOriginPutBlocked() {

        assertForbidden(request("PUT", null));
    }

    @Test
    void missingOriginPatchBlocked() {

        assertForbidden(request("PATCH", null));
    }

    @Test
    void missingOriginDeleteBlocked() {

        assertForbidden(request("DELETE", null));
    }

    @Test
    void getWithoutOriginAllowed() {

        assertTrue(interceptor.preHandle(
                request("GET", null),
                response,
                new Object()));
    }

    @Test
    void trustedPreflightAllowed() {

        assertTrue(interceptor.preHandle(
                request("OPTIONS", "http://localhost:5173"),
                response,
                new Object()));
    }

    @Test
    void untrustedPreflightBlocked() {

        assertForbidden(
                request("OPTIONS", "https://untrusted.example"));
    }

    @Test
    void securityHeadersApplied() {

        interceptor.preHandle(
                request("GET", null),
                response,
                new Object());

        assertEquals(
                "nosniff",
                response.getHeader("X-Content-Type-Options"));

        assertEquals(
                "DENY",
                response.getHeader("X-Frame-Options"));

        assertEquals(
                "no-store",
                response.getHeader("Cache-Control"));

        assertNotNull(
                response.getHeader("Permissions-Policy"));

        assertNotNull(
                response.getHeader("Referrer-Policy"));
    }

    @Test
    void wildcardOriginRejected() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new WebSecurityInterceptor("*", true));
    }

    @Test
    void emptyOriginsRejected() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new WebSecurityInterceptor("", true));
    }

    @Test
    void qaAllowsRequestsWithoutOrigin() {

        var qaInterceptor = new WebSecurityInterceptor(
                "http://localhost:5173",
                false);

        assertTrue(qaInterceptor.preHandle(
                request("POST", null),
                response,
                new Object()));
    }

    @Test
    void qaStillBlocksUntrustedOrigin() {

        var qaInterceptor = new WebSecurityInterceptor(
                "http://localhost:5173",
                false);

        var error = assertThrows(
                ResponseStatusException.class,
                () -> qaInterceptor.preHandle(
                        request("POST", "https://untrusted.example"),
                        response,
                        new Object()));

        assertEquals(403, error.getStatusCode().value());
    }

    @Test
    void multipleTrustedOriginsAllowed() {

        var multipleOrigins = new WebSecurityInterceptor(
                "http://localhost:5173,"
                        + "https://app.example.com",
                true);

        assertTrue(multipleOrigins.preHandle(
                request("POST", "https://app.example.com"),
                response,
                new Object()));
    }
}