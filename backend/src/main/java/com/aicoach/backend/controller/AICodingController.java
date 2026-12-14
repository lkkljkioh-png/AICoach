package com.aicoach.backend.controller;

import com.aicoach.backend.service.AICodingService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/problems")
@CrossOrigin(origins = "http://localhost:5173", allowCredentials = "true")
public class AICodingController {

    private final AICodingService aiCodingService;

    public AICodingController(
            AICodingService aiCodingService) {

        this.aiCodingService = aiCodingService;
    }

    public record AICodeRequest(
            String language,
            String instruction,
            String currentCode,
            String judgeOutput,
            String action) {
    }

    private Long requireUser(
            HttpServletRequest request) {

        HttpSession session = request.getSession(false);

        if (session == null ||
                !(session.getAttribute("USER_ID") instanceof Long userId)) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "로그인이 필요합니다.");
        }

        return userId;
    }

    @PostMapping("/{id}/ai-code")
    public AICodingService.AICodeResult generateCode(
            @PathVariable Long id,
            @RequestBody AICodeRequest request,
            HttpServletRequest servletRequest) {

        Long userId = requireUser(servletRequest);

        return aiCodingService.generate(
                id,
                request.language(),
                request.instruction(),
                request.currentCode(),
                request.judgeOutput(),
                request.action(),
                userId);
    }
}