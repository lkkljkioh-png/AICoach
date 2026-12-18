package com.aicoach.backend.service;

import com.aicoach.backend.entity.ProblemEntity;
import com.aicoach.backend.entity.ProblemTestCaseEntity;
import com.aicoach.backend.repository.ProblemTestCaseRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Result;
import java.util.List;

@Service
public class JudgeService {

        private static final int MAX_TEST_CASES = 20;
        private final JudgeWorkerClient worker;
        private final ProblemService problemService;
        private final ProblemTestCaseRepository testCaseRepository;
        private final JudgeCapacityService capacityService;

        public JudgeService(
                        ProblemService problemService,
                        ProblemTestCaseRepository testCaseRepository,
                        JudgeCapacityService capacityService,
                        JudgeWorkerClient worker) {

                this.problemService = problemService;
                this.testCaseRepository = testCaseRepository;
                this.capacityService = capacityService;
                this.worker = worker;
        }

        public record JudgeResult(
                        String status,
                        String output,
                        int passed,
                        int total) {
        }


        // ==========================================
        // 코드 및 언어 검증
        // ==========================================

        private void validate(String language, String code) {

                if (language == null || !LocalProtocol.LANGUAGES.contains(language)) {

                        throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST,
                                        "지원하지 않는 프로그래밍 언어입니다.");
                }

                if (code == null
                                || code.isBlank()
                                || code.length() > LocalProtocol.MAX_CODE) {

                        throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST,
                                        "코드를 입력하세요. 최대 12000자입니다.");
                }
        }

        // ==========================================
        // 코드 실행
        // ==========================================

        public JudgeResult run(
                        Long problemId,
                        String language,
                        String code) {

                return run(problemId, language, code, null);
        }

        public JudgeResult run(
                        Long problemId,
                        String language,
                        String code,
                        Long userId) {

                return grade(snapshot(problemId, language, code, userId, false), this::executeCode);
        }

        public record TestInput(String input, String expected) {}
        public record Snapshot(String language, String code, boolean submit, List<TestInput> tests) {}

        @FunctionalInterface
        public interface Execution {
                Result run(String language, String code, String input);
        }

        public JudgeResult submit(
                        Long problemId,
                        String language,
                        String code) {

                return submit(problemId, language, code, null);
        }

        public JudgeResult submit(
                        Long problemId,
                        String language,
                        String code,
                        Long userId) {

                return grade(snapshot(problemId, language, code, userId, true), this::executeCode);
        }

        @org.springframework.transaction.annotation.Transactional(readOnly = true)
        public Snapshot snapshot(Long problemId, String language, String code, Long userId, boolean submit) {
                validate(language, code);
                ProblemEntity problem = problemService.getProblem(problemId, userId);
                if (!submit) {
                        return new Snapshot(language, code, false, List.of(new TestInput(problem.getInput(), null)));
                }

                List<ProblemTestCaseEntity> cases = testCaseRepository
                                .findByProblemIdOrderByIdAsc(problemId);

                if (cases.isEmpty()) {

                        throw new ResponseStatusException(
                                        HttpStatus.UNPROCESSABLE_CONTENT,
                                        "테스트 케이스가 등록되지 않았습니다.");
                }

                if (cases.size() > MAX_TEST_CASES) {

                        throw new ResponseStatusException(
                                        HttpStatus.UNPROCESSABLE_CONTENT,
                                        "테스트 케이스가 너무 많습니다.");
                }

                return new Snapshot(language, code, true, cases.stream()
                                .map(test -> new TestInput(test.getTestInput(), test.getExpectedOutput())).toList());
        }

        public JudgeResult grade(Snapshot snapshot, Execution execution) {
                if (!snapshot.submit()) {
                        Result result = execution.run(snapshot.language(), snapshot.code(), snapshot.tests().getFirst().input());
                        return new JudgeResult(result.status(), result.output(), 0, 0);
                }
                var cases = snapshot.tests();
                int passed = 0;
                int total = cases.size();

                for (TestInput test : cases) {

                        Result result = execution.run(snapshot.language(), snapshot.code(), test.input());

                        if (!"SUCCESS".equals(result.status())) {

                                return new JudgeResult(
                                                result.status(),
                                                "테스트 " + (passed + 1)
                                                                + "번 실행 실패\n"
                                                                + result.output(),
                                                passed,
                                                total);
                        }

                        String actual = normalize(result.output());

                        String expected = normalize(
                                        test.expected());

                        if (!actual.equals(expected)) {

                                return new JudgeResult(
                                                "WRONG_ANSWER",
                                                "테스트 " + (passed + 1)
                                                                + "번에서 오답입니다.",
                                                passed,
                                                total);
                        }

                        passed++;
                }

                return new JudgeResult(
                                "ACCEPTED",
                                "모든 테스트 케이스를 통과했습니다!",
                                passed,
                                total);
        }

        // ==========================================
        // AI 생성 Python 정답 코드 검증
        // ==========================================

        public JudgeResult validateGeneratedPython(
                        String code,
                        List<AIProblemGenerationService.TestCase> cases) {

                return validateGeneratedSolution(
                                "Python",
                                code,
                                cases);
        }

        // ==========================================
        // AI 생성 다국어 정답 코드 검증
        // ==========================================

        public JudgeResult validateGeneratedSolution(
                        String language,
                        String code,
                        List<AIProblemGenerationService.TestCase> cases) {

                validate(language, code);

                if (cases == null || cases.size() != 5) {

                        throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST,
                                        "테스트케이스는 정확히 5개여야 합니다.");
                }

                int passed = 0;
                int total = cases.size();

                for (int i = 0; i < cases.size(); i++) {

                        AIProblemGenerationService.TestCase test = cases.get(i);

                        if (test == null
                                        || test.input() == null
                                        || test.expectedOutput() == null
                                        || test.input().length() > 16000
                                        || test.expectedOutput().length() > 16000) {

                                throw new ResponseStatusException(
                                                HttpStatus.BAD_REQUEST,
                                                "테스트케이스 형식이 올바르지 않습니다.");
                        }

                        Result result = executeCode(
                                        language,
                                        code,
                                        test.input());

                        if (!"SUCCESS".equals(result.status())) {

                                return new JudgeResult(
                                                result.status(),
                                                language
                                                                + " / 테스트 " + (i + 1)
                                                                + "번 실행 실패: "
                                                                + result.output(),
                                                passed,
                                                total);
                        }

                        String actual = normalize(result.output());

                        String expected = normalize(
                                        test.expectedOutput());

                        if (!actual.equals(expected)) {

                                return new JudgeResult(
                                                "WRONG_ANSWER",
                                                language
                                                                + " / 테스트 " + (i + 1)
                                                                + "번에서 오답입니다.",
                                                passed,
                                                total);
                        }

                        passed++;
                }

                return new JudgeResult(
                                "ACCEPTED",
                                language + " 정답 코드 검증 완료",
                                passed,
                                total);
        }

        // ==========================================
        // 출력 결과 정규화
        // ==========================================

        private String normalize(String value) {

                if (value == null) {
                        return "";
                }

                return value
                                .replace("\r\n", "\n")
                                .replace("\r", "\n")
                                .stripTrailing();
        }

        private Result executeCode(String language, String code, String input) {
                try (var lease = capacityService.acquire()) {
                        return worker.execute(new LocalProtocol.Request(language, code, input == null ? "" : input));
                }
        }
}
