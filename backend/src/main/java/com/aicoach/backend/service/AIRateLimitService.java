package com.aicoach.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

@Service
public class AIRateLimitService {

    private static final int MINUTE_LIMIT = 5;
    private static final int DAILY_LIMIT = 50;

    private static final long MINUTE_MS = 60_000;

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private final Map<Long, UserUsage> usageMap = new HashMap<>();

    public enum Feature {
        CODE,
        FEEDBACK
    }

    private static class UserUsage {

        LocalDate date = LocalDate.now(ZONE);

        int dailyCount = 0;

        final Deque<Long> codeRequests = new ArrayDeque<>();

        final Deque<Long> feedbackRequests = new ArrayDeque<>();
    }

    public synchronized void checkAndConsume(
            Long userId,
            Feature feature) {

        if (userId == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "로그인이 필요합니다.");
        }

        long now = System.currentTimeMillis();

        LocalDate today = LocalDate.now(ZONE);

        // 이전 날짜의 사용자 기록 정리
        usageMap.entrySet().removeIf(entry -> entry.getValue().date.isBefore(today));

        UserUsage usage = usageMap.computeIfAbsent(
                userId,
                id -> new UserUsage());

        Deque<Long> requests = feature == Feature.CODE
                ? usage.codeRequests
                : usage.feedbackRequests;

        while (!requests.isEmpty()
                && now - requests.peekFirst() >= MINUTE_MS) {

            requests.removeFirst();
        }

        if (usage.dailyCount >= DAILY_LIMIT) {

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "오늘의 AI 사용 횟수를 모두 소진했습니다.");
        }

        if (requests.size() >= MINUTE_LIMIT) {

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "AI 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.");
        }

        requests.addLast(now);

        usage.dailyCount++;
    }
}