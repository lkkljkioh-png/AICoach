package com.aicoach.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

@Service
public class ApiRateLimitService {

    public enum Feature {

        RANKING(60, 60_000),
        LOGIN(10, 60_000),
        SIGNUP(5, 600_000),
        RUN(30, 60_000),
        SUBMIT(15, 60_000),
        COMPARE(10, 60_000),
        PERSONAL_SAVE(3, 60_000),
        ADMIN_SAVE(3, 60_000);

        private final int limit;
        private final long windowMs;

        Feature(int limit, long windowMs) {
            this.limit = limit;
            this.windowMs = windowMs;
        }
    }

    private record RateKey(
            Feature feature,
            String identity) {
    }

    private final Map<RateKey, Deque<Long>> usage = new HashMap<>();

    private long lastCleanup = 0;

    private static final int MAX_KEYS = 100_000;

    public synchronized void checkAndConsume(
            Feature feature,
            String identity) {

        if (feature == null ||
                identity == null ||
                identity.isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "올바른 요청 정보가 필요합니다.");
        }

        long now = System.currentTimeMillis();

        if (now - lastCleanup >= 60_000) {

            cleanup(now);
            lastCleanup = now;
        }

        RateKey key = new RateKey(
                feature, identity);

        if (!usage.containsKey(key)
                && usage.size() >= MAX_KEYS) {

            cleanup(now);

            if (usage.size() >= MAX_KEYS) {

                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "요청이 많습니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        Deque<Long> requests = usage.computeIfAbsent(
                key,
                ignored -> new ArrayDeque<>());

        while (!requests.isEmpty()
                && now - requests.peekFirst() >= feature.windowMs) {

            requests.removeFirst();
        }

        if (requests.size() >= feature.limit) {

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "요청 횟수가 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }

        requests.addLast(now);
    }

    private void cleanup(long now) {

        usage.entrySet().removeIf(entry -> {

            Deque<Long> requests = entry.getValue();

            long windowMs = entry.getKey().feature().windowMs;

            while (!requests.isEmpty()
                    && now - requests.peekFirst() >= windowMs) {

                requests.removeFirst();
            }

            return requests.isEmpty();
        });
    }
}