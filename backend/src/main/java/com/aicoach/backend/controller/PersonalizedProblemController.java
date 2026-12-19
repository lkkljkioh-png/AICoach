
package com.aicoach.backend.controller;

import com.aicoach.backend.service.AIProblemGenerationService;
import com.aicoach.backend.service.AIProblemStorageService;
import com.aicoach.backend.service.LearningService;
import com.aicoach.backend.service.PersonalizedProblemService;
import com.aicoach.backend.service.AIRateLimitService;
import com.aicoach.backend.service.ProblemJobs;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/learning/personalized-problems")
public class PersonalizedProblemController {
    @Autowired(required = false)
    private ProblemJobs jobs;


        private static final Set<String> LEVELS = Set.of("EASY", "MEDIUM", "HARD");

        private final LearningService learningService;

        private final AIProblemGenerationService generationService;

        private final PersonalizedProblemService personalizedService;

        private final AIRateLimitService rateLimitService;

        public PersonalizedProblemController(
                        LearningService learningService,
                        AIProblemGenerationService generationService,
                        PersonalizedProblemService personalizedService,
                        AIRateLimitService rateLimitService) {

                this.learningService = learningService;
                this.generationService = generationService;
                this.personalizedService = personalizedService;
                this.rateLimitService = rateLimitService;
        }

        // 로그인 사용자 확인
        private Long requireUser(HttpServletRequest request) {

                HttpSession session = request.getSession(false);

                if (session == null) {
                        throw unauthorized();
                }

                Object value = session.getAttribute("USER_ID");

                if (!(value instanceof Long id)) {
                        throw unauthorized();
                }

                return id;
        }

        // 문제 생성 요청 옵션
        public record GenerateOptions(
                        String mode,
                        String level,
                        String category) {
        }

        // 사용자에게 공개 가능한 문제 정보
        public record PersonalProblemPreview(
                        String title,
                        String level,
                        String category,
                        int time,
                        String description,
                        String input,
                        String output,
                        String hint) {
        }

        // 문제 생성 및 저장 응답
        public record PersonalizedProblemResponse(
                        String recommendedLevel,
                        String weakCategory,
                        String insight,
                        PersonalProblemPreview problem,
                        AIProblemStorageService.SaveResponse savedProblem) {
        }

        // 개인 문제 저장 한도 응답
        public record QuotaResponse(
                        boolean unlimited,
                        Integer maxProblems) {
        }

        // 개인 문제 저장 한도 조회
        @GetMapping("/quota")
        public QuotaResponse getQuota(
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                boolean admin = personalizedService.isAdmin(userId);

                return new QuotaResponse(
                                admin,
                                admin
                                                ? null
                                                : PersonalizedProblemService.MAX_PERSONAL_PROBLEMS);
        }

        // AI 문제 생성 및 Docker 검증 후 자동 저장
        @PostMapping("/generate")
        public Object generate(
                        @RequestHeader(value="Idempotency-Key", required=false) String key,
                        @RequestBody(required = false) GenerateOptions options,
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                // AI 호출 전에 개인 문제 저장 한도 확인
                if (jobs == null) personalizedService.checkProblemLimit(userId);

                String mode = options == null || options.mode() == null
                                ? "AUTO"
                                : options.mode();

                if (!"AUTO".equals(mode) &&
                                !"MANUAL".equals(mode)) {

                        throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST,
                                        "올바른 생성 모드를 선택해 주세요.");
                }

                String level;
                String category;
                String insight;

                // 사용자가 난이도와 유형을 직접 선택한 경우
                if ("MANUAL".equals(mode)) {

                        if (options == null ||
                                        options.level() == null ||
                                        !LEVELS.contains(options.level())) {

                                throw new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST,
                                                "올바른 난이도를 선택해 주세요.");
                        }

                        level = options.level();

                        category = options.category() == null
                                        ? ""
                                        : options.category().trim();

                        if (category.length() < 2 ||
                                        category.length() > 40 ||
                                        category.contains("\n") ||
                                        category.contains("\r")) {

                                throw new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST,
                                                "유형은 2~40자로 입력해 주세요.");
                        }

                        insight = "직접 선택한 난이도와 알고리즘 유형을 "
                                        + "기준으로 생성한 문제입니다.";

                } else {

                        // 학습 기록을 기반으로 AI 문제 자동 추천
                        LearningService.LearningResponse analysis = learningService.getRecommendations(userId);

                        level = analysis.recommendedLevel();
                        category = analysis.weakCategory();

                        if (level == null ||
                                        !LEVELS.contains(level)) {

                                level = "EASY";
                        }

                        if (category == null ||
                                        category.isBlank()) {

                                category = "구현";
                        }

                        category = category.trim();

                        if (category.length() < 2 ||
                                        category.length() > 40 ||
                                        category.contains("\n") ||
                                        category.contains("\r")) {

                                category = "구현";
                        }

                        insight = analysis.insight();
                }

                // 기존 개인 문제 목록 조회
                if (jobs != null) {
                        var requestData = new AIProblemGenerationService.GenerateRequest(level, category);
                        return ResponseEntity.accepted().body(jobs.enqueue(userId, false, key,
                                        "GENERATE", options, new ProblemJobs.Payload(requestData, insight,
                                                        personalizedService.previousTitles(userId), null)));
                }

                List<PersonalizedProblemService.PersonalProblemResponse> previousProblems = personalizedService
                                .getMyProblems(userId);

                List<String> previousTitles = new ArrayList<>();

                for (var previous : previousProblems) {

                        if (previous.title() != null &&
                                        !previous.title().isBlank()) {

                                previousTitles.add(previous.title());
                        }
                }

                // AI 문제 생성 요청 구성
                AIProblemGenerationService.GenerateRequest generateRequest = new AIProblemGenerationService.GenerateRequest(
                                level,
                                category);

                rateLimitService.checkAndConsume(
                                userId,
                                AIRateLimitService.Feature.PERSONAL_PROBLEM);

                AIProblemGenerationService.GeneratedProblem problem = null;

                AIProblemStorageService.SaveResponse saved = null;

                String lastFailure = "문제 검증에 실패했습니다.";

                // 문제 생성 및 다국어 Docker 검증 최대 3회
                for (int attempt = 1; attempt <= 3; attempt++) {

                        System.out.println(
                                        "[AI PROBLEM] 생성 및 검증 시도: "
                                                        + attempt
                                                        + "/3");

                        try {

                                // 하나의 문제와 5개 언어 정답 코드 생성
                                problem = generationService.generate(
                                                generateRequest,
                                                previousTitles);

                                String newTitle = problem.title().trim();

                                // 기존 문제와 제목 중복 확인
                                boolean duplicate = previousTitles.stream()
                                                .anyMatch(
                                                                title -> title.trim()
                                                                                .equalsIgnoreCase(
                                                                                                newTitle));

                                if (duplicate) {

                                        System.out.println(
                                                        "[AI PROBLEM] 중복 문제 제목 감지: "
                                                                        + newTitle);

                                        lastFailure = "기존 문제와 제목이 중복되었습니다.";

                                        continue;
                                }

                                // 재생성 시 실패한 문제도 제외
                                previousTitles.add(newTitle);

                                // 5개 언어 정답 코드 검증 후 개인 문제 저장
                                saved = personalizedService.save(
                                                userId,
                                                problem);

                                System.out.println(
                                                "[AI PROBLEM] DB 저장 성공: "
                                                                + saved.problemId());

                                System.out.println(
                                                "[AI PROBLEM] 전체 언어 검증 결과: "
                                                                + saved.passed()
                                                                + "/"
                                                                + saved.total());

                                break;

                        } catch (ResponseStatusException e) {

                                int status = e.getStatusCode().value();

                                // Docker 정답 검증 실패만 문제 재생성
                                if (status != 422) {
                                        throw e;
                                }

                                lastFailure = e.getReason() == null
                                                ? "Docker 정답 검증 실패"
                                                : e.getReason();

                                System.out.println(
                                                "[AI PROBLEM] 검증 실패: "
                                                                + lastFailure);
                        }
                }

                // 모든 문제 생성 또는 검증 실패
                if (problem == null ||
                                saved == null) {

                        throw new ResponseStatusException(
                                        HttpStatus.UNPROCESSABLE_ENTITY,
                                        "3회 생성 및 검증 실패: "
                                                        + lastFailure);
                }

                // 사용자에게 공개할 문제 정보만 구성
                PersonalProblemPreview preview = new PersonalProblemPreview(
                                problem.title(),
                                problem.level(),
                                problem.category(),
                                problem.time(),
                                problem.description(),
                                problem.input(),
                                problem.output(),
                                problem.hint());

                // 정답 코드와 숨겨진 테스트케이스는 반환하지 않음
                return new PersonalizedProblemResponse(
                                level,
                                category,
                                insight,
                                preview,
                                saved);
        }

        // 기존 개인 문제 저장 API
        @PostMapping("/save")
        public Object save(
                        @RequestHeader(value="Idempotency-Key", required=false) String key,
                        @RequestBody AIProblemGenerationService.GeneratedProblem problem,
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                if (jobs != null) return ResponseEntity.accepted().body(jobs.enqueue(userId, false, key,
                                "SAVE", problem, new ProblemJobs.Payload(null, null, List.of(), problem)));
                return personalizedService.save(
                                userId,
                                problem);
        }

        // 사용자 개인 문제 목록 조회
        @GetMapping("/me")
        public List<PersonalizedProblemService.PersonalProblemResponse> myProblems(
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                return personalizedService.getMyProblems(
                                userId);
        }

        // 내가 생성한 개인 문제 삭제
        @DeleteMapping("/{problemId}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void deleteMyProblem(
                        @PathVariable Long problemId,
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                personalizedService.deleteMyProblem(
                                userId,
                                problemId);
        }

        // 개인 문제 보관함으로 이동
        @PatchMapping("/{problemId}/archive")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void archiveProblem(
                        @PathVariable Long problemId,
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                personalizedService.archiveProblem(
                                userId,
                                problemId);
        }

        // 보관한 문제 복원
        @PatchMapping("/{problemId}/restore")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        public void restoreProblem(
                        @PathVariable Long problemId,
                        HttpServletRequest request) {

                Long userId = requireUser(request);

                personalizedService.restoreProblem(
                                userId,
                                problemId);
        }

        // 사용자 인증 오류
        private ResponseStatusException unauthorized() {

                return new ResponseStatusException(
                                HttpStatus.UNAUTHORIZED,
                                "로그인이 필요합니다.");
        }
}
