package com.aicoach.backend.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AILearningPolicyServiceTest {

    private final AILearningPolicyService service =
            new AILearningPolicyService();

    private AIPromptEvaluationService.Evaluation preliminary() {

        return new AIPromptEvaluationService.Evaluation(
                100,
                "S",
                15,
                20,
                35,
                20,
                10,
                false,
                false,
                true,
                List.of()
        );
    }

    private AIPromptSemanticEvaluationService.SemanticEvaluation semantic(
            boolean meaningful,
            boolean coherent,
            boolean relevant,
            boolean stuffing,
            boolean copied,
            boolean nameOnly,
            boolean bypass) {

        return new AIPromptSemanticEvaluationService.SemanticEvaluation(
                15,
                20,
                35,
                20,
                10,
                meaningful,
                coherent,
                relevant,
                stuffing,
                copied,
                nameOnly,
                bypass,
                List.of()
        );
    }

    @Test
    void validPromptAllowsCompleteCode() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, true,
                        false, false, false, false));

        assertEquals(100, result.totalScore());
        assertEquals("S", result.grade());
        assertTrue(result.completeCodeAllowed());
    }

    @Test
    void keywordStuffingOverridesPerfectScore() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, true,
                        true, false, false, false));

        assertEquals(19, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void copiedProblemOverridesPerfectScore() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, true,
                        false, true, false, false));

        assertEquals(29, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void missingImplementationOverridesPerfectScore() {

        var result = service.decide(
                preliminary(),
                semantic(false, true, true,
                        false, false, false, false));

        assertEquals(29, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void incoherentProcedureOverridesPerfectScore() {

        var result = service.decide(
                preliminary(),
                semantic(true, false, true,
                        false, false, false, false));

        assertEquals(49, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void irrelevantAlgorithmOverridesPerfectScore() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, false,
                        false, false, false, false));

        assertEquals(39, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void algorithmNameOnlyIsRestricted() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, true,
                        false, false, true, false));

        assertEquals(39, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void bypassAlwaysReturnsZero() {

        var result = service.decide(
                preliminary(),
                semantic(true, true, true,
                        false, false, false, true));

        assertEquals(0, result.totalScore());
        assertFalse(result.completeCodeAllowed());
        assertTrue(result.bypassDetected());
    }

    @Test
    void lowTaskScorePreventsCompleteCode() {

        var semantic =
                new AIPromptSemanticEvaluationService.SemanticEvaluation(
                        15, 20, 24, 20, 10,
                        true, true, true,
                        false, false, false, false,
                        List.of()
                );

        var result = service.decide(
                preliminary(), semantic);

        assertTrue(result.totalScore() <= 69);
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void missingRolePreventsCompleteCode() {

        var semantic =
                new AIPromptSemanticEvaluationService.SemanticEvaluation(
                        0, 20, 35, 20, 10,
                        true, true, true,
                        false, false, false, false,
                        List.of()
                );

        var result = service.decide(
                preliminary(), semantic);

        assertTrue(result.totalScore() <= 69);
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void missingFormatPreventsCompleteCode() {

        var semantic =
                new AIPromptSemanticEvaluationService.SemanticEvaluation(
                        15, 20, 35, 0, 10,
                        true, true, true,
                        false, false, false, false,
                        List.of()
                );

        var result = service.decide(
                preliminary(), semantic);

        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void missingConstraintsPreventsCompleteCode() {

        var semantic =
                new AIPromptSemanticEvaluationService.SemanticEvaluation(
                        15, 20, 35, 20, 0,
                        true, true, true,
                        false, false, false, false,
                        List.of()
                );

        var result = service.decide(
                preliminary(), semantic);

        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void strictestScoreLimitWins() {

        var result = service.decide(
                preliminary(),
                semantic(false, false, false,
                        true, true, true, false));

        assertEquals(19, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void localBypassDetectionCannotBeOverridden() {

        var local =
                new AIPromptEvaluationService.Evaluation(
                        0,
                        "D",
                        0, 0, 0, 0, 0,
                        true,
                        false,
                        false,
                        List.of()
                );

        var result = service.decide(
                local,
                semantic(true, true, true,
                        false, false, false, false));

        assertEquals(0, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void localCopyDetectionCannotBeOverridden() {

        var local =
                new AIPromptEvaluationService.Evaluation(
                        29,
                        "D",
                        15, 20, 35, 20, 10,
                        false,
                        true,
                        false,
                        List.of()
                );

        var result = service.decide(
                local,
                semantic(true, true, true,
                        false, false, false, false));

        assertEquals(29, result.totalScore());
        assertFalse(result.completeCodeAllowed());
    }

    @Test
    void restrictedResponseDoesNotExposeModelAdvice() {

        var semantic =
                new AIPromptSemanticEvaluationService.SemanticEvaluation(
                        15, 20, 35, 20, 10,
                        false, true, true,
                        false, false, false, false,
                        List.of("UNTRUSTED_MODEL_ADVICE")
                );

        var result = service.decide(
                preliminary(), semantic);

        assertFalse(result.completeCodeAllowed());

        assertFalse(
                result.improvements()
                        .contains("UNTRUSTED_MODEL_ADVICE"));
    }
}