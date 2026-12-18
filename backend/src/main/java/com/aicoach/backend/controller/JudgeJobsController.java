package com.aicoach.backend.controller;

import com.aicoach.backend.service.queue.JudgeQueue;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/api/judge/jobs")
@ConditionalOnProperty(name = "aicoach.queue.enabled", havingValue = "true")
public class JudgeJobsController {
    private final JudgeQueue queue;

    public JudgeJobsController(JudgeQueue queue) {
        this.queue = queue;
    }

    private static String owner(HttpServletRequest request, boolean create) {
        var session = request.getSession(create);
        if (session != null) {
            if (session.getAttribute("USER_ID") instanceof Long id) return "u:" + id;
            synchronized (session) {
                if (session.getAttribute("JUDGE_GUEST") instanceof String token) return token;
                if (create) {
                    String token = "g:" + UUID.randomUUID();
                    session.setAttribute("JUDGE_GUEST", token);
                    return token;
                }
            }
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping("/{id}")
    public JudgeQueue.Ticket get(@PathVariable UUID id, HttpServletRequest request) {
        return queue.get(owner(request, false), id.toString());
    }

    @GetMapping("/request/{key:[0-9a-f]{32}}")
    public JudgeQueue.Ticket byRequest(@PathVariable String key, HttpServletRequest request) {
        return queue.findByRequest(owner(request, false), key);
    }

    @PostMapping("/{id}/cancel")
    public JudgeQueue.Ticket cancel(@PathVariable UUID id, HttpServletRequest request) {
        return queue.cancel(owner(request, false), id.toString());
    }

    ResponseEntity<?> dispatch(HttpServletRequest request, Long user, long id,
                               JudgeController.CodeRequest code, String mode, boolean submit) {
        String owner = owner(request, true);
        if (user == null ? !owner.startsWith("g:") : !owner.equals("u:" + user))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var job = queue.enqueue(owner, user, request.getHeader("Idempotency-Key"), id,
                code.language(), code.code(), mode, submit);
        if ("respond-async".equalsIgnoreCase(request.getHeader("Prefer"))) {
            return ResponseEntity.accepted().body(job);
        }
        // Legacy callers still receive the original result DTO, never a partial verdict.
        int delay = 80;
        while (job.pending()) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
            delay = Math.min(750, delay * 2);
            job = queue.get(owner, job.jobId());
        }
        return switch (job.jobStatus()) {
            case "COMPLETED" -> ResponseEntity.ok(job.result());
            case "TIMEOUT" -> throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "채점 작업 기한이 지났습니다.");
            case "CANCELLED" -> throw new ResponseStatusException(HttpStatus.CONFLICT, "채점이 취소되었습니다.");
            default -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "채점 서버를 이용할 수 없습니다.");
        };
    }
}
