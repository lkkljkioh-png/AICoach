package com.aicoach.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class JudgeCapacityServiceTest {

    @Test
    void initialState() {

        var service = new JudgeCapacityService(3);

        assertEquals(0, service.getActiveCount());
        assertEquals(3, service.getMaxConcurrent());
    }

    @Test
    void acquireIncreasesActiveCount() {

        var service = new JudgeCapacityService(3);

        try (var lease = service.acquire()) {
            assertEquals(1, service.getActiveCount());
        }

        assertEquals(0, service.getActiveCount());
    }

    @Test
    void threeConcurrentExecutionsAllowed() {

        var service = new JudgeCapacityService(3);

        try (
                var a = service.acquire();
                var b = service.acquire();
                var c = service.acquire()
        ) {
            assertEquals(3, service.getActiveCount());
        }

        assertEquals(0, service.getActiveCount());
    }

    @Test
    void fourthExecutionRejected() {

        var service = new JudgeCapacityService(3);

        try (
                var a = service.acquire();
                var b = service.acquire();
                var c = service.acquire()
        ) {

            var error = assertThrows(
                    ResponseStatusException.class,
                    service::acquire);

            assertEquals(503, error.getStatusCode().value());
        }
    }

    @Test
    void slotReleasedAfterClose() {

        var service = new JudgeCapacityService(1);

        try (var lease = service.acquire()) {

            assertThrows(
                    ResponseStatusException.class,
                    service::acquire);
        }

        try (var lease = service.acquire()) {
            assertEquals(1, service.getActiveCount());
        }
    }

    @Test
    void slotReleasedAfterException() {

        var service = new JudgeCapacityService(1);

        assertThrows(
                IllegalStateException.class,
                () -> {

                    try (var lease = service.acquire()) {
                        throw new IllegalStateException("QA test");
                    }
                });

        assertEquals(0, service.getActiveCount());
    }

    @Test
    void doubleCloseDoesNotIncreaseCapacity() {

        var service = new JudgeCapacityService(1);

        var lease = service.acquire();

        lease.close();
        lease.close();

        assertEquals(0, service.getActiveCount());

        try (var next = service.acquire()) {

            assertThrows(
                    ResponseStatusException.class,
                    service::acquire);
        }
    }

    @Test
    void invalidCapacityRejected() {

        assertThrows(
                IllegalArgumentException.class,
                () -> new JudgeCapacityService(0));

        assertThrows(
                IllegalArgumentException.class,
                () -> new JudgeCapacityService(-1));
    }

    @Test
    void concurrentCapacityCannotBeExceeded()
            throws Exception {

        var service = new JudgeCapacityService(3);

        ExecutorService executor =
                Executors.newFixedThreadPool(3);

        CountDownLatch acquired = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);

        try {

            Future<?>[] futures = new Future<?>[3];

            for (int i = 0; i < 3; i++) {

                futures[i] = executor.submit(() -> {

                    try (var lease = service.acquire()) {

                        acquired.countDown();

                        release.await(10, TimeUnit.SECONDS);
                    }

                    return null;
                });
            }

            assertTrue(
                    acquired.await(5, TimeUnit.SECONDS));

            assertEquals(3, service.getActiveCount());

            var error = assertThrows(
                    ResponseStatusException.class,
                    service::acquire);

            assertEquals(503, error.getStatusCode().value());

            release.countDown();

            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }

            assertEquals(0, service.getActiveCount());

        } finally {

            release.countDown();
            executor.shutdownNow();
        }
    }
}