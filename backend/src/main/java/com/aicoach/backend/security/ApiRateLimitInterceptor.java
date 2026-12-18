package com.aicoach.backend.security;

import com.aicoach.backend.service.ApiRateLimitService;
import com.aicoach.backend.service.ApiRateLimitService.Feature;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

@Component
public class ApiRateLimitInterceptor
        implements HandlerInterceptor {

    private final ApiRateLimitService limiter;

    public ApiRateLimitInterceptor(
            ApiRateLimitService limiter) {

        this.limiter = limiter;
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) {

        Object mapping = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String path = mapping == null ? request.getRequestURI() : mapping.toString();
        if (path.startsWith("/api/rankings")) {
            limiter.checkAndConsume(Feature.RANKING, "ip:" + request.getRemoteAddr());
            return true;
        }

        if (!"POST".equalsIgnoreCase(
                request.getMethod())) {

            return true;
        }

        String ip = request.getRemoteAddr();

        Long userId = getUserId(request);

        String ipKey = "ip:" + ip;

        String userKey = userId == null
                ? ipKey
                : "user:" + userId;

        if ("/api/auth/login".equals(path)) {

            limiter.checkAndConsume(
                    Feature.LOGIN, ipKey);

        } else if ("/api/auth/signup".equals(path)) {

            limiter.checkAndConsume(
                    Feature.SIGNUP, ipKey);

        } else if ("/api/problems/{id}/run".equals(path) || path.matches("/api/problems/\\d+/run")) {

            limiter.checkAndConsume(
                    Feature.RUN, userKey);

        } else if ("/api/problems/{id}/submit".equals(path) || path.matches("/api/problems/\\d+/submit")) {

            if (userId != null) {
                limiter.checkAndConsume(
                        Feature.SUBMIT, userKey);
            }

        } else if ("/api/ai-learning/sessions/{sessionId}/compare".equals(path) || path.matches(
                "/api/ai-learning/sessions/\\d+/compare")) {

            if (userId != null) {
                limiter.checkAndConsume(
                        Feature.COMPARE, userKey);
            }

        } else if ("/api/learning/personalized-problems/save"
                .equals(path)) {

            if (userId != null) {
                limiter.checkAndConsume(
                        Feature.PERSONAL_SAVE, userKey);
            }

        } else if ("/api/admin/problems/save".equals(path)) {

            if (userId != null) {
                limiter.checkAndConsume(
                        Feature.ADMIN_SAVE, userKey);
            }
        }

        return true;
    }

    private Long getUserId(
            HttpServletRequest request) {

        HttpSession session = request.getSession(false);

        if (session != null
                && session.getAttribute("USER_ID") instanceof Long userId) {

            return userId;
        }

        return null;
    }
}
