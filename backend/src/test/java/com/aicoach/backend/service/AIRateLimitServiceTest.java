package com.aicoach.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AIRateLimitServiceTest {

        private AIRateLimitService service;
        private MutableClock clock;

        private static final long USER = 1L;

        private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

        private static class MutableClock extends Clock {

                private Instant now;
                private final ZoneId zone;

                MutableClock(Instant now, ZoneId zone) {
                        this.now = now;
                        this.zone = zone;
                }

                void advanceSeconds(long seconds) {
                        now = now.plusSeconds(seconds);
                }

                @Override
                public ZoneId getZone() {
                        return zone;
                }

                @Override
                public Clock withZone(ZoneId zone) {
                        return new MutableClock(now, zone);
                }

                @Override
                public Instant instant() {
                        return now;
                }
        }

        @BeforeEach
        void setUp() {

                clock = new MutableClock(
                                Instant.parse("2026-12-15T00:00:00Z"),
                                ZONE);

                service = new AIRateLimitService(clock);
        }

        private void assertBlocked(
                        long userId,
                        AIRateLimitService.Feature feature) {

                ResponseStatusException error = assertThrows(
                                ResponseStatusException.class,
                                () -> service.checkAndConsume(
                                                userId, feature));

                assertEquals(
                                429,
                                error.getStatusCode().value());
        }

        private void consume(
                        AIRateLimitService.Feature feature,
                        int count) {

                for (int i = 0; i < count; i++) {
                        service.checkAndConsume(USER, feature);
                }
        }

        @Test
        void codeLimit() {

                consume(AIRateLimitService.Feature.CODE, 5);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.CODE);
        }

        @Test
        void feedbackLimit() {

                consume(AIRateLimitService.Feature.FEEDBACK, 5);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.FEEDBACK);
        }

        @Test
        void personalProblemLimit() {

                consume(
                                AIRateLimitService.Feature.PERSONAL_PROBLEM,
                                2);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.PERSONAL_PROBLEM);
        }

        @Test
        void learningCoachLimit() {

                consume(
                                AIRateLimitService.Feature.LEARNING_COACH,
                                3);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.LEARNING_COACH);
        }

        @Test
        void adminProblemLimit() {

                consume(
                                AIRateLimitService.Feature.ADMIN_PROBLEM,
                                3);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.ADMIN_PROBLEM);
        }

        @Test
        void usersAreIndependent() {

                consume(AIRateLimitService.Feature.CODE, 5);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.CODE);

                assertDoesNotThrow(() -> service.checkAndConsume(
                                2L,
                                AIRateLimitService.Feature.CODE));
        }

        @Test
        void featuresAreIndependent() {

                consume(AIRateLimitService.Feature.CODE, 5);

                assertDoesNotThrow(() -> service.checkAndConsume(
                                USER,
                                AIRateLimitService.Feature.FEEDBACK));
        }

        @Test
        void blockedBeforeOneMinute() {

                consume(AIRateLimitService.Feature.CODE, 5);

                clock.advanceSeconds(59);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.CODE);
        }

        @Test
        void allowedAfterOneMinute() {

                consume(AIRateLimitService.Feature.CODE, 5);

                clock.advanceSeconds(60);

                assertDoesNotThrow(() -> service.checkAndConsume(
                                USER,
                                AIRateLimitService.Feature.CODE));
        }

        @Test
        void dailyLimitAcrossFeatures() {

                for (int i = 0; i < 5; i++) {

                        consume(
                                        AIRateLimitService.Feature.CODE,
                                        5);

                        consume(
                                        AIRateLimitService.Feature.FEEDBACK,
                                        5);

                        clock.advanceSeconds(60);
                }

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.PERSONAL_PROBLEM);
        }

        @Test
        void dailyLimitResetsNextDay() {

                for (int i = 0; i < 10; i++) {

                        consume(
                                        AIRateLimitService.Feature.CODE,
                                        5);

                        clock.advanceSeconds(60);
                }

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.CODE);

                clock.advanceSeconds(86400);

                assertDoesNotThrow(() -> service.checkAndConsume(
                                USER,
                                AIRateLimitService.Feature.CODE));
        }

        @Test
        void midnightCannotBypassMinuteLimit() {

                clock = new MutableClock(
                                Instant.parse("2026-12-15T14:59:50Z"),
                                ZONE);

                service = new AIRateLimitService(clock);

                consume(AIRateLimitService.Feature.CODE, 5);

                clock.advanceSeconds(20);

                assertBlocked(
                                USER,
                                AIRateLimitService.Feature.CODE);

                clock.advanceSeconds(40);

                assertDoesNotThrow(() -> service.checkAndConsume(
                                USER,
                                AIRateLimitService.Feature.CODE));
        }

        @Test
        void nullUserRejected() {

                ResponseStatusException error = assertThrows(
                                ResponseStatusException.class,
                                () -> service.checkAndConsume(
                                                null,
                                                AIRateLimitService.Feature.CODE));

                assertEquals(
                                401,
                                error.getStatusCode().value());
        }

        @Test
        void nullFeatureRejected() {

                ResponseStatusException error = assertThrows(
                                ResponseStatusException.class,
                                () -> service.checkAndConsume(
                                                USER, null));

                assertEquals(
                                400,
                                error.getStatusCode().value());
        }

        @Test
        void concurrentRequestsCannotBypassLimit()
                        throws Exception {

                ExecutorService executor = Executors.newFixedThreadPool(10);

                AtomicInteger accepted = new AtomicInteger();
                AtomicInteger blocked = new AtomicInteger();

                CountDownLatch start = new CountDownLatch(1);

                try {

                        Future<?>[] futures = new Future<?>[20];

                        for (int i = 0; i < 20; i++) {

                                futures[i] = executor.submit(() -> {

                                        start.await();

                                        try {

                                                service.checkAndConsume(
                                                                USER,
                                                                AIRateLimitService.Feature.CODE);

                                                accepted.incrementAndGet();

                                        } catch (ResponseStatusException error) {

                                                assertEquals(
                                                                429,
                                                                error.getStatusCode().value());

                                                blocked.incrementAndGet();
                                        }

                                        return null;
                                });
                        }

                        start.countDown();

                        for (Future<?> future : futures) {
                                future.get(10, TimeUnit.SECONDS);
                        }

                        assertEquals(5, accepted.get());
                        assertEquals(15, blocked.get());

                } finally {
                        executor.shutdownNow();
                }
        }
}