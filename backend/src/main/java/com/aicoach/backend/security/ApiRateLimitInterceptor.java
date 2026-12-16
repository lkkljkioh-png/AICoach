package com.aicoach.backend.security;

import com.aicoach.backend.service.ApiRateLimitService;
import com.aicoach.backend.service.ApiRateLimitService.Feature;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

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

        if (request.getRequestURI().startsWith("/api/rankings")) {
            limiter.checkAndConsume(Feature.RANKING, "ip:" + request.getRemoteAddr());
            return true;
        }

        if (!"POST".equalsIgnoreCase(
                request.getMethod())) {

            return true;
        }

        String path = request.getRequestURI();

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

        } else if (path.matches("/api/problems/\\d+/run")) {

            limiter.checkAndConsume(
                    Feature.RUN, userKey);

        } else if (path.matches("/api/problems/\\d+/submit")) {

            if (userId != null) {
                limiter.checkAndConsume(
                        Feature.SUBMIT, userKey);
            }

        } else if (path.matches(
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