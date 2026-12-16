package com.aicoach.backend.controller;

import com.aicoach.backend.service.AIProblemGenerationService;
import com.aicoach.backend.service.AIProblemStorageService;
import com.aicoach.backend.service.AIRateLimitService;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/problems")
public class AIProblemGenerationController {

    private final AIProblemGenerationService generationService;
    private final AIProblemStorageService storageService;
    private final AIRateLimitService rateLimitService;

    // 생성자

    public AIProblemGenerationController(
            AIProblemGenerationService generationService,
            AIProblemStorageService storageService,
            AIRateLimitService rateLimitService) {

        this.generationService = generationService;
        this.storageService = storageService;
        this.rateLimitService = rateLimitService;
    }

    // AI 문제 생성
    // POST /api/admin/problems/generate

    @PostMapping("/generate")
    public AIProblemGenerationService.GeneratedProblem generate(
            @RequestBody AIProblemGenerationService.GenerateRequest request,
            @SessionAttribute("USER_ID") Long userId) {

        rateLimitService.checkAndConsume(
                userId,
                AIRateLimitService.Feature.ADMIN_PROBLEM);

        return generationService.generate(request);
    }

    // 문제 검증 및 MySQL 저장
    // POST /api/admin/problems/save

    @PostMapping("/save")
    public AIProblemStorageService.SaveResponse save(
            @RequestBody AIProblemGenerationService.GeneratedProblem problem) {

        // Docker 검증 후 MySQL 저장
        return storageService.saveVerifiedProblem(problem);
    }

    // 문제 공개
    // PATCH /api/admin/problems/{id}/publish

    @PatchMapping("/{id}/publish")
    public AIProblemStorageService.SaveResponse publish(
            @PathVariable Long id) {

        return storageService.publishProblem(id);
    }

    @GetMapping("/access")
    public AdminAccessResponse checkAdminAccess() {
        return new AdminAccessResponse(true);
    }

    public record AdminAccessResponse(boolean admin) {
    }

}
