package com.aicoach.backend.service;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.*;
import org.springframework.web.server.ResponseStatusException;

// Count actual outbound attempts across features, including retries.
public final class GeminiBudget implements ClientHttpRequestInterceptor {
    public static final GeminiBudget INSTANCE = new GeminiBudget();
    final LongAdder calls = new LongAdder();
    final LongAdder failures = new LongAdder();
    private LocalDate day;
    private int used;
    private int limit = Integer.MAX_VALUE;

    public synchronized void configure(int maximum) {
        if (maximum < 1) throw new IllegalArgumentException("Invalid AI limit");
        limit = maximum;
    }

    synchronized void reserve(LocalDate today) {
        if (!today.equals(day)) {
            day = today;
            used = 0;
        }
        if (used >= limit) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "오늘의 전체 AI 요청 한도를 초과했습니다. 내일 다시 시도해 주세요.");
        used++;
        calls.increment();
    }

    @Override public ClientHttpResponse intercept(HttpRequest request, byte[] body,
            ClientHttpRequestExecution execution) throws IOException {
        if (body.length > 512 * 1024) throw new ResponseStatusException(
                HttpStatus.PAYLOAD_TOO_LARGE, "AI 입력을 줄여 주세요.");
        reserve(LocalDate.now(ZoneId.of("Asia/Seoul")));
        try {
            var response = execution.execute(request, body);
            if (response.getStatusCode().isError()) failures.increment();
            return response;
        } catch (IOException failure) {
            failures.increment();
            throw failure;
        }
    }
}
