package com.aicoach.backend.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

@Service
public class AIRateLimitService {

    private static final int DAILY_LIMIT = 50;
    private static final long MINUTE_MS = 60_000;

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private final Clock clock;

    private final Map<Long, UserUsage> usageMap = new HashMap<>();

    public enum Feature {

        CODE(5),
        FEEDBACK(5),
        PERSONAL_PROBLEM(2),
        LEARNING_COACH(3),
        ADMIN_PROBLEM(3);

        private final int minuteLimit;

        Feature(int minuteLimit) {
            this.minuteLimit = minuteLimit;
        }

        public int getMinuteLimit() {
            return minuteLimit;
        }
    }

    @Autowired
    public AIRateLimitService() {
        this(Clock.system(ZONE));
    }

    public AIRateLimitService(Clock clock) {
        this.clock = clock;
    }

    private static class UserUsage {

        LocalDate date;
        int dailyCount;

        final Map<Feature, Deque<Long>> requests = new EnumMap<>(Feature.class);

        UserUsage(LocalDate date) {
            this.date = date;
        }
    }

    public synchronized void checkAndConsume(
            Long userId,
            Feature feature) {

        if (userId == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "로그인이 필요합니다.");
        }

        if (feature == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "올바른 AI 기능을 선택해 주세요.");
        }

        long now = clock.millis();

        LocalDate today = LocalDate.now(
                clock.withZone(ZONE));

        usageMap.entrySet().removeIf(
                entry -> entry.getValue().date.isBefore(today)
                        && entry.getValue().requests.values()
                                .stream()
                                .allMatch(queue -> queue.isEmpty()
                                        || now - queue.peekLast() >= MINUTE_MS));

        UserUsage usage = usageMap.computeIfAbsent(
                userId,
                id -> new UserUsage(today));

        if (!usage.date.equals(today)) {
            usage.date = today;
            usage.dailyCount = 0;
        }

        Deque<Long> requests = usage.requests.computeIfAbsent(
                feature,
                key -> new ArrayDeque<>());

        while (!requests.isEmpty()
                && now - requests.peekFirst() >= MINUTE_MS) {

            requests.removeFirst();
        }

        if (usage.dailyCount >= DAILY_LIMIT) {

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "오늘의 AI 사용 횟수를 모두 소진했습니다.");
        }

        if (requests.size() >= feature.getMinuteLimit()) {

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "AI 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }

        requests.addLast(now);
        usage.dailyCount++;
    }
}