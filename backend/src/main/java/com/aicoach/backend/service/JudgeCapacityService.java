package com.aicoach.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class JudgeCapacityService {

    private final Semaphore permits;
    private final int maxConcurrent;

    public JudgeCapacityService(
            @Value("${aicoach.judge.max-concurrent:3}")
            int maxConcurrent) {

        if (maxConcurrent < 1) {
            throw new IllegalArgumentException(
                    "max-concurrent must be positive");
        }

        this.maxConcurrent = maxConcurrent;
        this.permits = new Semaphore(maxConcurrent);
    }

    public Lease acquire() {

        if (!permits.tryAcquire()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "채점 서버가 혼잡합니다. 잠시 후 다시 시도해 주세요.");
        }

        return new Lease();
    }

    public int getActiveCount() {
        return maxConcurrent - permits.availablePermits();
    }

    public int getMaxConcurrent() {
        return maxConcurrent;
    }

    public final class Lease implements AutoCloseable {

        private final AtomicBoolean closed =
                new AtomicBoolean(false);

        private Lease() {
        }

        @Override
        public void close() {

            if (closed.compareAndSet(false, true)) {
                permits.release();
            }
        }
    }
}