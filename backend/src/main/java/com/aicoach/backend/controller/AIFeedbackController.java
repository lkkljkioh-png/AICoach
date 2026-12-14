package com.aicoach.backend.controller;

import com.aicoach.backend.service.AIFeedbackService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/problems")
@CrossOrigin(origins = "http://localhost:5173", allowCredentials = "true")
public class AIFeedbackController {

    private final AIFeedbackService feedbackService;

    public AIFeedbackController(
            AIFeedbackService feedbackService) {

        this.feedbackService = feedbackService;
    }

    public record FeedbackRequest(
            String language,
            String code) {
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

    @PostMapping("/{id}/feedback")
    public AIFeedbackService.FeedbackResult feedback(
            @PathVariable Long id,
            @RequestBody FeedbackRequest request,
            HttpServletRequest servletRequest) {

        Long userId = requireUser(servletRequest);

        return feedbackService.analyze(
                id,
                request.language(),
                request.code(),
                userId);
    }
}