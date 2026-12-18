package com.aicoach.backend.config;

import com.aicoach.backend.security.AdminAccessInterceptor;
import com.aicoach.backend.security.ApiRateLimitInterceptor;
import com.aicoach.backend.security.WebSecurityInterceptor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

@Configuration
public class ApiSecurityConfig implements WebMvcConfigurer {

    private final ApiRateLimitInterceptor rateLimitInterceptor;
    private final WebSecurityInterceptor webSecurityInterceptor;
    private final AdminAccessInterceptor adminAccess;
    private final String[] allowedOrigins;

    public ApiSecurityConfig(
            AdminAccessInterceptor adminAccess,
            ApiRateLimitInterceptor rateLimitInterceptor,
            WebSecurityInterceptor webSecurityInterceptor,

            @Value("${aicoach.security.allowed-origins:http://localhost:5173}") String origins) {

        this.adminAccess = adminAccess;
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.webSecurityInterceptor = webSecurityInterceptor;

        this.allowedOrigins = Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .toArray(String[]::new);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {

        registry.addInterceptor(webSecurityInterceptor)
                .addPathPatterns("/api/**")
                .order(0);

        registry.addInterceptor(adminAccess)
                .addPathPatterns("/api/admin/**")
                .order(1);

        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/api/**")
                .order(2);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {

        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods(
                        "GET",
                        "POST",
                        "PUT",
                        "PATCH",
                        "DELETE",
                        "OPTIONS",
                        "HEAD")
                .allowedHeaders(
                        "Content-Type",
                        "Idempotency-Key",
                        "Prefer",
                        "Accept",
                        "X-Requested-With")
                .exposedHeaders("Retry-After")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
