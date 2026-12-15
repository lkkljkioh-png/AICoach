package com.aicoach.backend.controller;

import com.aicoach.backend.entity.CodeDraftEntity;
import com.aicoach.backend.repository.CodeDraftRepository;
import com.aicoach.backend.service.ProblemService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/drafts")
public class CodeDraftController {

    private static final Set<String> LANGUAGES = Set.of(
            "Python", "JavaScript", "Java", "C", "C++");

    private final CodeDraftRepository repository;
    private final ProblemService problemService;

    public CodeDraftController(
            CodeDraftRepository repository,
            ProblemService problemService) {

        this.repository = repository;
        this.problemService = problemService;
    }

    // 로그인 사용자 확인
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

    // 공개 문제 또는 본인 소유 개인 문제만 접근 허용
    private void requireProblem(
            Long problemId,
            Long userId) {

        problemService.getProblem(problemId, userId);
    }

    // 임시 저장 코드 조회
    @GetMapping("/{problemId}")
    @Transactional(readOnly = true)
    public Map<String, String> getDrafts(
            @PathVariable Long problemId,
            HttpServletRequest request) {

        Long userId = requireUser(request);

        requireProblem(problemId, userId);

        Map<String, String> drafts = new HashMap<>();

        for (CodeDraftEntity draft : repository.findByUserIdAndProblemId(
                userId,
                problemId)) {

            drafts.put(
                    draft.getLanguage(),
                    draft.getCode());
        }

        return drafts;
    }

    // 언어별 임시 코드 저장
    @PutMapping("/{problemId}")
    @Transactional
    public Map<String, String> saveDrafts(
            @PathVariable Long problemId,
            @RequestBody Map<String, String> codes,
            HttpServletRequest request) {

        Long userId = requireUser(request);

        requireProblem(problemId, userId);

        if (codes == null ||
                codes.size() > LANGUAGES.size()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "잘못된 코드 데이터입니다.");
        }

        // 전체 입력값 검증
        for (Map.Entry<String, String> entry : codes.entrySet()) {

            String language = entry.getKey();
            String code = entry.getValue();

            if (language == null ||
                    !LANGUAGES.contains(language) ||
                    code == null ||
                    code.length() > 12000) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "지원하지 않는 언어 또는 코드 길이입니다.");
            }
        }

        // 검증된 코드 저장
        for (Map.Entry<String, String> entry : codes.entrySet()) {

            String language = entry.getKey();
            String code = entry.getValue();

            CodeDraftEntity draft = repository
                    .findByUserIdAndProblemIdAndLanguage(
                            userId,
                            problemId,
                            language)
                    .orElseGet(() -> new CodeDraftEntity(
                            userId,
                            problemId,
                            language,
                            code));

            draft.setCode(code);

            repository.save(draft);
        }

        return Map.of("status", "SAVED");
    }
}