package com.aicoach.backend.security;

import com.aicoach.backend.service.ApiRateLimitService;
import com.aicoach.backend.service.ApiRateLimitService.Feature;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class ApiRateLimitTest {

    private ApiRateLimitService service;
    private ApiRateLimitInterceptor interceptor;

    @BeforeEach
    void setUp() {

        service = new ApiRateLimitService();

        interceptor = new ApiRateLimitInterceptor(service);
    }

    private void consume(
            Feature feature,
            String identity,
            int count) {

        for (int i = 0; i < count; i++) {
            service.checkAndConsume(
                    feature, identity);
        }
    }

    private void assertBlocked(
            Feature feature,
            String identity) {

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.checkAndConsume(
                        feature, identity));

        assertEquals(
                429,
                error.getStatusCode().value());
    }

    @Test
    void usesMvcMappingForRateLimitAcrossContextPaths() {
        var request = new MockHttpServletRequest("POST", "/coach/api/problems/1/run");
        request.setContextPath("/coach");
        request.setAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                "/api/problems/{id}/run");
        var response = new MockHttpServletResponse();
        for (int i = 0; i < 30; i++) assertTrue(interceptor.preHandle(request, response, this));
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> interceptor.preHandle(request, response, this)).getStatusCode().value());
    }

    @Test
    void loginLimit() {

        consume(Feature.LOGIN, "ip:127.0.0.1", 10);

        assertBlocked(
                Feature.LOGIN, "ip:127.0.0.1");
    }

    @Test
    void signupLimit() {

        consume(Feature.SIGNUP, "ip:127.0.0.1", 5);

        assertBlocked(
                Feature.SIGNUP, "ip:127.0.0.1");
    }

    @Test
    void runLimit() {

        consume(Feature.RUN, "user:1", 30);

        assertBlocked(
                Feature.RUN, "user:1");
    }

    @Test
    void submitLimit() {

        consume(Feature.SUBMIT, "user:1", 15);

        assertBlocked(
                Feature.SUBMIT, "user:1");
    }

    @Test
    void compareLimit() {

        consume(Feature.COMPARE, "user:1", 10);

        assertBlocked(
                Feature.COMPARE, "user:1");
    }

    @Test
    void personalSaveLimit() {

        consume(Feature.PERSONAL_SAVE, "user:1", 3);

        assertBlocked(
                Feature.PERSONAL_SAVE, "user:1");
    }

    @Test
    void adminSaveLimit() {

        consume(Feature.ADMIN_SAVE, "user:1", 3);

        assertBlocked(
                Feature.ADMIN_SAVE, "user:1");
    }

    @Test
    void differentUsersAreIndependent() {

        consume(Feature.RUN, "user:1", 30);

        assertDoesNotThrow(() -> service.checkAndConsume(
                Feature.RUN, "user:2"));
    }

    @Test
    void differentIpsAreIndependent() {

        consume(Feature.LOGIN, "ip:10.0.0.1", 10);

        assertDoesNotThrow(() -> service.checkAndConsume(
                Feature.LOGIN, "ip:10.0.0.2"));
    }

    @Test
    void featuresAreIndependent() {

        consume(Feature.RUN, "user:1", 30);

        assertDoesNotThrow(() -> service.checkAndConsume(
                Feature.SUBMIT, "user:1"));
    }

    @Test
    void loginInterceptorEnforcesLimit() {

        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/auth/login");

        request.setRemoteAddr("127.0.0.1");

        MockHttpServletResponse response = new MockHttpServletResponse();

        for (int i = 0; i < 10; i++) {

            assertTrue(
                    interceptor.preHandle(
                            request,
                            response,
                            new Object()));
        }

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> interceptor.preHandle(
                        request,
                        response,
                        new Object()));

        assertEquals(
                429,
                error.getStatusCode().value());
    }

    @Test
    void changingProblemIdCannotBypassRunLimit() {

        MockHttpSession session = new MockHttpSession();

        session.setAttribute("USER_ID", 1L);

        for (int i = 1; i <= 30; i++) {

            MockHttpServletRequest request = new MockHttpServletRequest(
                    "POST",
                    "/api/problems/" + i + "/run");

            request.setSession(session);

            assertTrue(interceptor.preHandle(
                    request,
                    new MockHttpServletResponse(),
                    new Object()));
        }

        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/problems/999/run");

        request.setSession(session);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> interceptor.preHandle(
                        request,
                        new MockHttpServletResponse(),
                        new Object()));

        assertEquals(
                429,
                error.getStatusCode().value());
    }

    @Test
    void spoofedForwardedIpCannotBypassLoginLimit() {

        for (int i = 0; i < 10; i++) {

            MockHttpServletRequest request = new MockHttpServletRequest(
                    "POST", "/api/auth/login");

            request.setRemoteAddr("127.0.0.1");

            request.addHeader(
                    "X-Forwarded-For",
                    "10.0.0." + i);

            assertTrue(interceptor.preHandle(
                    request,
                    new MockHttpServletResponse(),
                    new Object()));
        }

        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/auth/login");

        request.setRemoteAddr("127.0.0.1");

        request.addHeader(
                "X-Forwarded-For",
                "192.168.0.99");

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> interceptor.preHandle(
                        request,
                        new MockHttpServletResponse(),
                        new Object()));

        assertEquals(
                429,
                error.getStatusCode().value());
    }

    @Test
    void getRequestsAreNotLimited() {

        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/problems");

        for (int i = 0; i < 100; i++) {

            assertTrue(interceptor.preHandle(
                    request,
                    new MockHttpServletResponse(),
                    new Object()));
        }
    }
}
