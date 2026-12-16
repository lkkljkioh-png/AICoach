package com.aicoach.backend.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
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

    private static final int MAX_KEYS = 100_000;

    private static final int MAX_QA_MULTIPLIER = 50;

    private final Map<RateKey, Deque<Long>> usage = new HashMap<>();

    private final int limitMultiplier;

    private long lastCleanup = 0;

    // 기존 단위 테스트와 기본 요청 제한 정책 유지
    public ApiRateLimitService() {
        this.limitMultiplier = 1;
    }

    // Spring 실행 환경의 요청 제한 설정
    @Autowired
    public ApiRateLimitService(
            Environment environment,
            @Value("${aicoach.rate-limit.qa-multiplier:1}") int configuredMultiplier) {

        if (configuredMultiplier < 1
                || configuredMultiplier > MAX_QA_MULTIPLIER) {

            throw new IllegalArgumentException(
                    "QA 요청 제한 배수는 1 이상 50 이하여야 합니다.");
        }

        boolean qaProfile = environment.acceptsProfiles(
                Profiles.of(
                        "qa",
                        "migration-qa",
                        "baseline-qa"));

        boolean productionProfile = environment.acceptsProfiles(
                Profiles.of("prod", "production"));

        // QA가 아닌 환경에서는 제한 확대 금지
        if (configuredMultiplier != 1
                && (!qaProfile || productionProfile)) {

            throw new IllegalStateException(
                    "QA 요청 제한 배수는 격리 QA 프로필에서만 사용할 수 있습니다.");
        }

        this.limitMultiplier = configuredMultiplier;
    }

    private int effectiveLimit(Feature feature) {
        return feature.limit * limitMultiplier;
    }

    public synchronized void checkAndConsume(
            Feature feature,
            String identity) {

        if (feature == null
                || identity == null
                || identity.isBlank()) {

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
                feature,
                identity);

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

        // 제한 시간을 초과한 기존 요청 기록 제거
        while (!requests.isEmpty()
                && now - requests.peekFirst() >= feature.windowMs) {

            requests.removeFirst();
        }

        // 현재 실행 환경에 맞는 요청 제한 적용
        if (requests.size() >= effectiveLimit(feature)) {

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