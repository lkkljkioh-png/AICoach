package com.aicoach.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class WebSecurityInterceptor implements HandlerInterceptor {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final Set<String> allowedOrigins;
    private final boolean requireOrigin;

    public WebSecurityInterceptor(
            @Value("${aicoach.security.allowed-origins:http://localhost:5173}") String origins,

            @Value("${aicoach.security.require-origin:false}") boolean requireOrigin) {

        this.allowedOrigins = Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .collect(Collectors.toUnmodifiableSet());

        this.requireOrigin = requireOrigin;

        if (allowedOrigins.isEmpty()
                || allowedOrigins.contains("*")) {

            throw new IllegalArgumentException(
                    "허용 Origin을 명시적으로 설정해야 합니다.");
        }
    }

    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) {

        response.setHeader(
                "X-Content-Type-Options", "nosniff");

        response.setHeader(
                "X-Frame-Options", "DENY");

        response.setHeader(
                "Referrer-Policy",
                "strict-origin-when-cross-origin");

        response.setHeader(
                "Permissions-Policy",
                "camera=(), microphone=(), geolocation=()");

        response.setHeader(
                "Cache-Control", "no-store");

        String origin = request.getHeader("Origin");

        if (origin != null
                && !allowedOrigins.contains(origin)) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "허용되지 않은 요청 출처입니다.");
        }

        if (SAFE_METHODS.contains(request.getMethod())) {
            return true;
        }

        if (requireOrigin
                && (origin == null || origin.isBlank())) {

            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "요청 출처를 확인할 수 없습니다.");
        }

        return true;
    }
}