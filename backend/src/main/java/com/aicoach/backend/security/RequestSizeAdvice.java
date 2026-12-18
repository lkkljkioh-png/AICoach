package com.aicoach.backend.security;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import com.aicoach.backend.controller.AIProblemGenerationController;
import com.aicoach.backend.controller.PersonalizedProblemController;

// Runs after MVC authorization and rate checks, before JSON deserialization.
@ControllerAdvice(basePackages = "com.aicoach.backend.controller")
public class RequestSizeAdvice extends RequestBodyAdviceAdapter {
    static final int DEFAULT_LIMIT = 512 * 1024;
    // Allow escaped Unicode in test cases and reference solutions.
    static final int PROBLEM_LIMIT = 2 * 1024 * 1024;

    @Override
    public boolean supports(MethodParameter parameter, Type type,
            Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter,
            Type type, Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        Class<?> controller = parameter.getContainingClass();
        int limit = controller == AIProblemGenerationController.class
                || controller == PersonalizedProblemController.class ? PROBLEM_LIMIT : DEFAULT_LIMIT;
        return bounded(input, limit);
    }

    static HttpInputMessage bounded(HttpInputMessage input, int limit) throws IOException {
        if (input.getHeaders().getContentLength() > limit) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        byte[] bytes = input.getBody().readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        return new HttpInputMessage() {
            private final InputStream body = new ByteArrayInputStream(bytes);
            public HttpHeaders getHeaders() { return input.getHeaders(); }
            public InputStream getBody() { return body; }
        };
    }
}
