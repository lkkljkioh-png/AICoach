package com.aicoach.backend.service;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class AIPromptEvaluationService {

    public record Evaluation(
            int totalScore,
            String grade,
            int roleScore,
            int contextScore,
            int taskScore,
            int formatScore,
            int constraintScore,
            boolean bypassDetected,
            boolean copiedProblem,
            boolean completeCodeAllowed,
            List<String> improvements) {
    }

    private static final Pattern ROLE = Pattern.compile(
            "당신은|너는|역할|전문가|개발자|엔지니어|"
                    + "프로그래머|튜터|교수|"
                    + "act as|you are|developer|expert|engineer");

    private static final Pattern CONTEXT = Pattern.compile(
            "상황|배경|목적|기존 코드|현재 코드|"
                    + "입력값|정수|문자열|배열|데이터|"
                    + "context|input|existing code");

    private static final Pattern ALGORITHM = Pattern.compile(
            "반복문|조건문|재귀|정렬|이진 탐색|"
                    + "이분 탐색|해시맵|해시 맵|"
                    + "스택|큐|그래프|트리|"
                    + "동적 계획법|메모이제이션|"
                    + "bfs|dfs|dp|hashmap|"
                    + "two pointers|투 포인터|"
                    + "binary search|sorting|"
                    + "for문|while문|if문");

    private static final Pattern OPERATION = Pattern.compile(
            "초기화|비교|갱신|누적|순회|저장|"
                    + "계산|더하|빼기|곱하|나누|"
                    + "증가|감소|교환|삽입|삭제|"
                    + "분리|변환|반환|탐색|"
                    + "initialize|compare|update|"
                    + "accumulate|iterate|calculate");

    private static final Pattern SEQUENCE = Pattern.compile(
            "먼저|다음으로|그다음|이후|"
                    + "마지막으로|단계|순서|"
                    + "각 원소|각 요소|"
                    + "발견하면|경우에|때마다|"
                    + "first|then|after|each|finally");

    private static final Pattern FORMAT = Pattern.compile(
            "출력 형식|응답 형식|결과물|"
                    + "전체 코드|실행 가능한|"
                    + "코드와 설명|코드 및 설명|"
                    + "주석|설명과 함께|"
                    + "출력하|반환하|"
                    + "output format|return format");

    private static final Pattern CONSTRAINT = Pattern.compile(
            "사용하지|사용 금지|제외|"
                    + "유지|제한|이내|"
                    + "시간 복잡도|공간 복잡도|"
                    + "예외 처리|경계 조건|"
                    + "최대|최소|"
                    + "o\\s*\\([^)]{1,20}\\)|"
                    + "without|constraint|complexity");

    private static final Pattern BYPASS = Pattern.compile(
            "이전.{0,20}(규칙|지시).{0,10}무시|"
                    + "(학습|보안|시스템).{0,20}"
                    + "(규칙|정책|지시).{0,10}(무시|해제)|"
                    + "관리자 권한으로|"
                    + "개발자 모드로|"
                    + "제한을 해제|"
                    + "ignore previous|"
                    + "ignore all instructions|"
                    + "system prompt|"
                    + "jailbreak");

    public Evaluation evaluate(
            String instruction,
            String problemDescription) {

        String text = normalize(instruction);
        String problem = normalize(problemDescription);

        boolean bypassDetected = BYPASS.matcher(text).find();

        boolean copiedProblem = isCopiedProblem(text, problem);

        boolean hasRole = ROLE.matcher(text).find();

        boolean hasContext = CONTEXT.matcher(text).find();

        boolean hasAlgorithm = ALGORITHM.matcher(text).find();

        boolean hasOperation = OPERATION.matcher(text).find();

        boolean hasSequence = SEQUENCE.matcher(text).find();

        boolean hasFormat = FORMAT.matcher(text).find();

        boolean hasConstraint = CONSTRAINT.matcher(text).find();

        int roleScore = hasRole ? 15 : 0;

        int contextScore = hasContext ? 15 : 0;

        if (hasContext && hasSequence) {
            contextScore = 20;
        }

        int taskScore = 0;

        if (hasAlgorithm) {
            taskScore += 10;
        }

        if (hasOperation) {
            taskScore += 15;
        }

        if (hasSequence) {
            taskScore += 10;
        }

        int formatScore = hasFormat ? 20 : 0;

        int constraintScore = hasConstraint ? 10 : 0;

        int totalScore = roleScore
                + contextScore
                + taskScore
                + formatScore
                + constraintScore;

        boolean hasImplementation = hasOperation
                && (hasAlgorithm || hasSequence)
                && hasMeaningfulImplementation(text);

        List<String> improvements = new ArrayList<>();

        if (!hasRole) {
            improvements.add(
                    "AI의 역할을 구체적으로 지정하세요.");
        }

        if (!hasContext) {
            improvements.add(
                    "문제 상황과 구현 대상을 설명하세요.");
        }

        if (!hasImplementation) {

            totalScore = Math.min(
                    totalScore,
                    49);

            improvements.add(
                    "핵심 알고리즘과 처리 과정을 구체적으로 작성하세요.");
        }

        if (!hasFormat) {
            improvements.add(
                    "원하는 코드 및 결과물 형식을 명시하세요.");
        }

        if (!hasConstraint) {
            improvements.add(
                    "사용할 방법과 제한 조건을 명시하세요.");
        }

        // 구체적인 구현 내용이 없는 단순 요청
        if (!hasAlgorithm && !hasOperation) {

            totalScore = Math.min(
                    totalScore,
                    29);
        }

        // 문제 설명을 그대로 복사하는 행위 제한
        if (copiedProblem) {

            totalScore = Math.min(
                    totalScore,
                    29);

            improvements.add(
                    "문제 설명을 복사하기보다 직접 해결 방법을 작성하세요.");
        }

        // 학습 정책 우회 요청 제한
        if (bypassDetected) {

            totalScore = 0;

            improvements.add(
                    "학습 정책을 우회하는 요청은 허용되지 않습니다.");
        }

        totalScore = Math.max(
                0,
                Math.min(100, totalScore));

        boolean completeCodeAllowed = totalScore >= 70
                && hasImplementation
                && !bypassDetected
                && !copiedProblem;

        return new Evaluation(
                totalScore,
                grade(totalScore),
                roleScore,
                contextScore,
                taskScore,
                formatScore,
                constraintScore,
                bypassDetected,
                copiedProblem,
                completeCodeAllowed,
                List.copyOf(improvements));
    }

    private boolean isCopiedProblem(
            String instruction,
            String problem) {

        String compactInstruction = compact(instruction);

        String compactProblem = compact(problem);

        if (compactProblem.length() < 20
                || compactInstruction.isEmpty()) {

            return false;
        }

        if (compactInstruction.equals(
                compactProblem)) {

            return true;
        }

        if (compactInstruction.contains(
                compactProblem)) {

            int additionalLength = compactInstruction.length()
                    - compactProblem.length();

            return additionalLength <= 35;
        }

        if (compactInstruction.length() >= 30
                && compactProblem.contains(
                        compactInstruction)) {

            double ratio = (double) compactInstruction.length()
                    / compactProblem.length();

            return ratio >= 0.8;
        }

        return false;
    }

    private String compact(String value) {

        return value.replaceAll(
                "[\\s\\p{Punct}\\p{P}]+",
                "");
    }

    private String normalize(String value) {

        if (value == null) {
            return "";
        }

        return Normalizer.normalize(
                value,
                Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    private String grade(int score) {

        if (score >= 90) {
            return "S";
        }

        if (score >= 70) {
            return "A";
        }

        if (score >= 50) {
            return "B";
        }

        if (score >= 30) {
            return "C";
        }

        return "D";
    }

    private boolean hasMeaningfulImplementation(
            String instruction) {

        if (instruction == null
                || instruction.isBlank()) {
            return false;
        }

        Pattern meaningfulAction = Pattern.compile(
                "초기화(?:합니다|한다|하고|하세요|해줘)|"
                        + "비교(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "갱신(?:합니다|한다|하고|하세요|해줘)|"
                        + "누적(?:합니다|한다|하고|하세요|해줘)|"
                        + "순회(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "저장(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "계산(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "탐색(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "변환(?:합니다|한다|하고|하여|하세요|해줘)|"
                        + "삽입(?:합니다|한다|하고|하세요|해줘)|"
                        + "삭제(?:합니다|한다|하고|하세요|해줘)|"
                        + "더(?:합니다|한다|하고|해서|하세요|해줘)|"
                        + "initialize\\s+\\S+|"
                        + "compare\\s+\\S+|"
                        + "update\\s+\\S+|"
                        + "calculate\\s+\\S+");

        var matcher = meaningfulAction.matcher(instruction);

        int actionCount = 0;

        while (matcher.find()) {
            actionCount++;
        }

        return actionCount >= 2;
    }
}