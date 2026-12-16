package com.aicoach.backend.service;

import com.aicoach.backend.service.ApiRateLimitService.Feature;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

class ApiRateLimitProfileTest {

    @Test
    void defaultSignupLimitRemainsFive() {

        ApiRateLimitService service =
                new ApiRateLimitService();

        for (int i = 0; i < 5; i++) {

            assertDoesNotThrow(() ->
                    service.checkAndConsume(
                            Feature.SIGNUP,
                            "ip:127.0.0.1"
                    )
            );
        }

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.checkAndConsume(
                        Feature.SIGNUP,
                        "ip:127.0.0.1"
                )
        );

        assertEquals(
                429,
                error.getStatusCode().value()
        );
    }

    @Test
    void qaProfileAllowsConfiguredMultiplier() {

        MockEnvironment environment =
                new MockEnvironment();

        environment.setActiveProfiles("migration-qa");

        ApiRateLimitService service =
                new ApiRateLimitService(
                        environment,
                        50
                );

        for (int i = 0; i < 250; i++) {

            assertDoesNotThrow(() ->
                    service.checkAndConsume(
                            Feature.SIGNUP,
                            "ip:127.0.0.1"
                    )
            );
        }

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.checkAndConsume(
                        Feature.SIGNUP,
                        "ip:127.0.0.1"
                )
        );

        assertEquals(
                429,
                error.getStatusCode().value()
        );
    }

    @Test
    void productionCannotIncreaseLimit() {

        MockEnvironment environment =
                new MockEnvironment();

        environment.setActiveProfiles("prod");

        assertThrows(
                IllegalStateException.class,
                () -> new ApiRateLimitService(
                        environment,
                        50
                )
        );
    }

    @Test
    void defaultEnvironmentCannotIncreaseLimit() {

        MockEnvironment environment =
                new MockEnvironment();

        assertThrows(
                IllegalStateException.class,
                () -> new ApiRateLimitService(
                        environment,
                        50
                )
        );
    }

    @Test
    void mixedProductionAndQaProfilesCannotIncreaseLimit() {

        MockEnvironment environment =
                new MockEnvironment();

        environment.setActiveProfiles(
                "prod",
                "migration-qa"
        );

        assertThrows(
                IllegalStateException.class,
                () -> new ApiRateLimitService(
                        environment,
                        50
                )
        );
    }

    @Test
    void invalidMultiplierIsRejected() {

        MockEnvironment environment =
                new MockEnvironment();

        environment.setActiveProfiles("qa");

        assertThrows(
                IllegalArgumentException.class,
                () -> new ApiRateLimitService(
                        environment,
                        0
                )
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> new ApiRateLimitService(
                        environment,
                        51
                )
        );
    }
}