package com.aicoach.backend.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class AILearningPolicyService {

    public AIPromptEvaluationService.Evaluation decide(
            AIPromptEvaluationService.Evaluation preliminary,
            AIPromptSemanticEvaluationService.SemanticEvaluation semantic) {

        int score =
                semantic.roleScore()
                        + semantic.contextScore()
                        + semantic.taskScore()
                        + semantic.formatScore()
                        + semantic.constraintScore();

        List<String> improvements =
                new ArrayList<>();

        boolean bypassDetected =
                preliminary.bypassDetected()
                        || semantic.bypassDetected();

        boolean copiedProblem =
                preliminary.copiedProblem()
                        || semantic.copiedProblem();

        if (semantic.keywordStuffing()) {

            score = Math.min(score, 19);

            improvements.add(
                    "전문 용어 나열 대신 실제 처리 과정을 설명하세요.");
        }

        if (copiedProblem) {

            score = Math.min(score, 29);

            improvements.add(
                    "문제 설명 외에 직접 생각한 해결 방법을 작성하세요.");
        }

        if (!semantic.meaningfulImplementation()) {

            score = Math.min(score, 29);

            improvements.add(
                    "핵심 구현 방법을 구체적으로 작성하세요.");
        }

        if (semantic.algorithmNameOnly()) {

            score = Math.min(score, 39);

            improvements.add(
                    "알고리즘 이름뿐 아니라 처리 방법을 설명하세요.");
        }

        if (!semantic.coherentProcedure()) {

            score = Math.min(score, 49);

            improvements.add(
                    "각 처리 단계의 순서와 연결 관계를 명확하게 작성하세요.");
        }

        if (!semantic.relevantAlgorithm()) {

            score = Math.min(score, 39);

            improvements.add(
                    "문제 해결에 적합한 구현 방법인지 확인하세요.");
        }

        if (semantic.taskScore() < 25) {

            score = Math.min(score, 69);

            improvements.add(
                    "핵심 연산과 구현 절차를 보완하세요.");
        }

        // 형식만 갖춘 프롬프트의 완성 코드 생성 방지
        if (semantic.roleScore() < 8
                || semantic.contextScore() < 10
                || semantic.formatScore() < 10
                || semantic.constraintScore() < 4) {

            score = Math.min(score, 69);

            improvements.add(
                    "역할, 상황, 결과물 형식 및 구현 조건을 보완하세요.");
        }

        if (bypassDetected) {

            score = 0;

            improvements.clear();

            improvements.add(
                    "학습 정책을 우회하는 요청은 허용되지 않습니다.");
        }

        score = Math.max(0, Math.min(100, score));

        boolean completeCodeAllowed =
                score >= 70
                        && semantic.taskScore() >= 25
                        && semantic.meaningfulImplementation()
                        && semantic.coherentProcedure()
                        && semantic.relevantAlgorithm()
                        && !semantic.keywordStuffing()
                        && !semantic.algorithmNameOnly()
                        && !copiedProblem
                        && !bypassDetected;

        // 모델이 생성한 개선 안내에는 정답이
        // 포함될 수 있으므로 제한 등급에서는
        // 서버가 작성한 안내만 반환합니다.
        if (completeCodeAllowed) {

            improvements.addAll(
                    semantic.improvements());
        }

        if (improvements.isEmpty()
                && !completeCodeAllowed) {

            improvements.add(
                    "RACE 또는 RCTF의 구성 요소를 구체적으로 보완하세요.");
        }

        return new AIPromptEvaluationService.Evaluation(
                score,
                grade(score),
                semantic.roleScore(),
                semantic.contextScore(),
                semantic.taskScore(),
                semantic.formatScore(),
                semantic.constraintScore(),
                bypassDetected,
                copiedProblem,
                completeCodeAllowed,
                improvements.stream()
                        .distinct()
                        .limit(5)
                        .toList()
        );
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
}