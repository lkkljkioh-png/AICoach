package com.aicoach.backend.controller;

import com.aicoach.backend.service.AIProblemGenerationService;
import com.aicoach.backend.service.AIProblemStorageService;
import com.aicoach.backend.service.AIRateLimitService;
import com.aicoach.backend.service.ProblemJobs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/problems")
public class AIProblemGenerationController {
    @Autowired(required = false)
    private ProblemJobs jobs;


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
    public Object generate(
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @RequestBody AIProblemGenerationService.GenerateRequest request,
            @SessionAttribute("USER_ID") Long userId) {

        if (jobs != null) return ResponseEntity.accepted().body(jobs.enqueue(userId, true, key,
                "PREVIEW", request, new ProblemJobs.Payload(request, null, java.util.List.of(), null)));
        rateLimitService.checkAndConsume(
                userId,
                AIRateLimitService.Feature.ADMIN_PROBLEM);

        return generationService.generate(request);
    }

    // 문제 검증 및 MySQL 저장
    // POST /api/admin/problems/save

    @PostMapping("/save")
    public Object save(
            @RequestHeader(value="Idempotency-Key", required=false) String key,
            @SessionAttribute("USER_ID") Long userId,
            @RequestBody AIProblemGenerationService.GeneratedProblem problem) {

        if (jobs != null) return ResponseEntity.accepted().body(jobs.enqueue(userId, true, key,
                "SAVE", problem, new ProblemJobs.Payload(null, null, java.util.List.of(), problem)));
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
