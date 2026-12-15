package com.aicoach.backend.controller;

import com.aicoach.backend.entity.ProblemEntity;
import com.aicoach.backend.service.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AICodingFeedbackIntegrationTest {

    private static final Long USER_ID = 1L;
    private static final Long PROBLEM_ID = 1L;

    private static final String CODE_URL = "/api/problems/1/ai-code";

    private static final String FEEDBACK_URL = "/api/problems/1/feedback";

    private static final String PROBLEM_DESCRIPTION = "Read two integers and print their sum.";

    private static final String DETAILED_INSTRUCTION = """
            You are a Python developer responsible for
            implementing a reliable console program.

            Context: The input contains two integers.

            Task: First, convert each input value to an integer.
            Initialize a variable for the result.
            Calculate the sum of the two values.
            Then print the calculated result.

            Format: Return executable Python code
            with an explanation.

            Constraints: Do not hardcode the output.
            Maintain O(1) time complexity.
            Handle negative integers correctly.
            """;

    private static final String FEEDBACK_REQUEST = """
            {
                "language": "Python",
                "code": "print(1+2)"
            }
            """;

    private final ObjectMapper mapper = new ObjectMapper();

    private AIRateLimitService limiter;

    private ProblemService problemService;

    private AIPromptSemanticEvaluationService semanticService;

    private AICodingService codingService;

    private AIFeedbackService feedbackService;

    private RestClient codingClient;

    private RestClient feedbackClient;

    private MockMvc mvc;

    private MockHttpSession session;

    @BeforeEach
    void setUp() {

        limiter = new AIRateLimitService();

        problemService = mock(ProblemService.class);

        semanticService = mock(AIPromptSemanticEvaluationService.class);

        ProblemEntity problem = mock(ProblemEntity.class);

        when(problem.getTitle())
                .thenReturn("QA Sum");

        when(problem.getDescription())
                .thenReturn(PROBLEM_DESCRIPTION);

        when(problem.getInput())
                .thenReturn("3 5");

        when(problem.getOutput())
                .thenReturn("8");

        when(problemService.getProblem(
                PROBLEM_ID,
                USER_ID))
                .thenReturn(problem);

        when(semanticService.evaluate(
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString())).thenReturn(approvedEvaluation());

        codingService = new AICodingService(
                problemService,
                limiter,
                new AIPromptEvaluationService(),
                semanticService,
                new AILearningPolicyService());

        feedbackService = new AIFeedbackService(
                problemService,
                limiter);

        ReflectionTestUtils.setField(
                codingService,
                "apiKey",
                "qa-fake-key");

        ReflectionTestUtils.setField(
                feedbackService,
                "apiKey",
                "qa-fake-key");

        ReflectionTestUtils.setField(
                codingService,
                "model",
                "qa-model");

        ReflectionTestUtils.setField(
                feedbackService,
                "model",
                "qa-model");

        // All external API calls are mocked.
        codingClient = mock(RestClient.class);

        feedbackClient = mock(RestClient.class);

        ReflectionTestUtils.setField(
                codingService,
                "client",
                codingClient);

        ReflectionTestUtils.setField(
                feedbackService,
                "client",
                feedbackClient);

        mvc = MockMvcBuilders.standaloneSetup(
                new AICodingController(codingService),
                new AIFeedbackController(feedbackService)).build();

        session = new MockHttpSession();

        session.setAttribute(
                "USER_ID",
                USER_ID);
    }

    // ==========================================
    // Test helpers
    // ==========================================

    private AIPromptSemanticEvaluationService.SemanticEvaluation approvedEvaluation() {

        return new AIPromptSemanticEvaluationService.SemanticEvaluation(
                15,
                20,
                35,
                20,
                10,
                true,
                true,
                true,
                false,
                false,
                false,
                false,
                List.of());
    }

    private AIPromptSemanticEvaluationService.SemanticEvaluation rejectedEvaluation() {

        return new AIPromptSemanticEvaluationService.SemanticEvaluation(
                15,
                20,
                5,
                20,
                10,
                false,
                false,
                true,
                false,
                false,
                false,
                false,
                List.of("UNTRUSTED_MODEL_ADVICE"));
    }

    private String codeRequest() {

        return request(
                DETAILED_INSTRUCTION,
                "",
                "",
                "generate");
    }

    private String debugRequest() {

        return request(
                DETAILED_INSTRUCTION,
                "print(1)",
                "WRONG_ANSWER",
                "debug");
    }

    private String request(
            String instruction,
            String currentCode,
            String judgeOutput,
            String action) {

        return mapper.writeValueAsString(
                Map.of(
                        "language", "Python",
                        "instruction", instruction,
                        "currentCode", currentCode,
                        "judgeOutput", judgeOutput,
                        "action", action));
    }

    private void exhaust(
            AIRateLimitService.Feature feature) {

        for (int i = 0; i < feature.getMinuteLimit(); i++) {

            limiter.checkAndConsume(
                    USER_ID,
                    feature);
        }
    }

    private void consume(
            AIRateLimitService.Feature feature,
            int count) {

        for (int i = 0; i < count; i++) {

            limiter.checkAndConsume(
                    USER_ID,
                    feature);
        }
    }

    private void verifySemanticCalledOnce() {

        verify(semanticService, times(1))
                .evaluate(
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString());
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private RestClient.ResponseSpec mockGeminiResponse(
            RestClient client,
            String responseBody) {

        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);

        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);

        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(client.post())
                .thenReturn(uriSpec);

        when(uriSpec.uri(anyString()))
                .thenReturn(bodySpec);

        when(bodySpec.header(
                anyString(),
                anyString()))
                .thenReturn(bodySpec);

        when(bodySpec.body(any(Object.class)))
                .thenReturn(bodySpec);

        when(bodySpec.retrieve())
                .thenReturn(responseSpec);

        when(responseSpec.body(String.class))
                .thenReturn(responseBody);

        clearInvocations(client);

        return responseSpec;
    }

    private String geminiCodeResponse(
            String code,
            String explanation) {

        String modelOutput = mapper.writeValueAsString(
                Map.of(
                        "code", code,
                        "explanation", explanation));

        return mapper.writeValueAsString(
                Map.of(
                        "steps",
                        List.of(
                                Map.of(
                                        "type", "model_output",
                                        "content",
                                        List.of(
                                                Map.of(
                                                        "type", "text",
                                                        "text", modelOutput))))));
    }

    // ==========================================
    // 1. Rate limiting
    // ==========================================

    @Test
    void codeLimitReturns429() throws Exception {

        exhaust(AIRateLimitService.Feature.CODE);

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isTooManyRequests());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);
    }

    @Test
    void feedbackLimitReturns429() throws Exception {

        exhaust(AIRateLimitService.Feature.FEEDBACK);

        mvc.perform(
                post(FEEDBACK_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FEEDBACK_REQUEST))
                .andExpect(status().isTooManyRequests());

        verifyNoInteractions(feedbackClient);
    }

    @Test
    void debugSharesCodeGenerationLimit()
            throws Exception {

        exhaust(AIRateLimitService.Feature.CODE);

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(debugRequest()))
                .andExpect(status().isTooManyRequests());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);
    }

    // ==========================================
    // 2. Authentication
    // ==========================================

    @Test
    void codeRequiresLogin() throws Exception {

        mvc.perform(
                post(CODE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);
    }

    @Test
    void feedbackRequiresLogin() throws Exception {

        mvc.perform(
                post(FEEDBACK_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FEEDBACK_REQUEST))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(feedbackClient);
    }

    // ==========================================
    // 3. Invalid requests
    // ==========================================

    @Test
    void invalidCodeDoesNotConsumeQuota()
            throws Exception {

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "language": null,
                                    "instruction": "Generate code",
                                    "action": "generate"
                                }
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);

        exhaust(AIRateLimitService.Feature.CODE);
    }

    @Test
    void invalidFeedbackDoesNotConsumeQuota()
            throws Exception {

        mvc.perform(
                post(FEEDBACK_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "language": "Python",
                                    "code": ""
                                }
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(feedbackClient);

        exhaust(AIRateLimitService.Feature.FEEDBACK);
    }

    // ==========================================
    // 4. Problem access control
    // ==========================================

    @Test
    void inaccessibleCodeProblemReturns404()
            throws Exception {

        when(problemService.getProblem(
                PROBLEM_ID,
                USER_ID))
                .thenThrow(
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Problem not found"));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isNotFound());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);

        exhaust(AIRateLimitService.Feature.CODE);
    }

    @Test
    void inaccessibleFeedbackProblemReturns404()
            throws Exception {

        when(problemService.getProblem(
                PROBLEM_ID,
                USER_ID))
                .thenThrow(
                        new ResponseStatusException(
                                HttpStatus.NOT_FOUND,
                                "Problem not found"));

        mvc.perform(
                post(FEEDBACK_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FEEDBACK_REQUEST))
                .andExpect(status().isNotFound());

        verifyNoInteractions(feedbackClient);

        exhaust(AIRateLimitService.Feature.FEEDBACK);
    }

    // ==========================================
    // 5. Missing Gemini configuration
    // ==========================================

    @Test
    void missingCodeApiKeyReturns503()
            throws Exception {

        ReflectionTestUtils.setField(
                codingService,
                "apiKey",
                "");

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isServiceUnavailable());

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);
    }

    @Test
    void missingFeedbackApiKeyReturns503()
            throws Exception {

        ReflectionTestUtils.setField(
                feedbackService,
                "apiKey",
                "");

        mvc.perform(
                post(FEEDBACK_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FEEDBACK_REQUEST))
                .andExpect(status().isServiceUnavailable());

        verifyNoInteractions(feedbackClient);
    }

    // ==========================================
    // 6. Invalid Gemini responses
    // ==========================================

    @Test
    void emptyCodeResponseReturns502()
            throws Exception {

        var responseSpec = mockGeminiResponse(
                codingClient,
                "");

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isBadGateway());

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();

        verify(responseSpec, times(1))
                .body(String.class);
    }

    @Test
    void emptyFeedbackResponseReturns502()
            throws Exception {

        var responseSpec = mockGeminiResponse(
                feedbackClient,
                "");

        mvc.perform(
                post(FEEDBACK_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(FEEDBACK_REQUEST))
                .andExpect(status().isBadGateway());

        verify(feedbackClient, times(1)).post();

        verify(responseSpec, times(1))
                .body(String.class);
    }

    // ==========================================
    // 7. Successful generation
    // ==========================================

    @Test
    void approvedPromptGeneratesCodeSuccessfully()
            throws Exception {

        String generatedCode = "a, b = map(int, input().split())\n"
                + "print(a + b)";

        mockGeminiResponse(
                codingClient,
                geminiCodeResponse(
                        generatedCode,
                        "Adds the two input integers."));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code")
                        .value(generatedCode))
                .andExpect(jsonPath("$.evaluation.totalScore")
                        .value(100))
                .andExpect(jsonPath("$.evaluation.grade")
                        .value("S"))
                .andExpect(jsonPath(
                        "$.evaluation.completeCodeAllowed")
                        .value(true));

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();
    }

    @Test
    void successfulGenerationConsumesTwoQuotaUnits()
            throws Exception {

        mockGeminiResponse(
                codingClient,
                geminiCodeResponse(
                        "a, b = map(int, input().split())\nprint(a+b)",
                        "Valid code"));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isOk());

        int remaining = AIRateLimitService.Feature.CODE
                .getMinuteLimit() - 2;

        assertTrue(remaining >= 0);

        consume(
                AIRateLimitService.Feature.CODE,
                remaining);

        var error = assertThrows(
                ResponseStatusException.class,
                () -> limiter.checkAndConsume(
                        USER_ID,
                        AIRateLimitService.Feature.CODE));

        assertEquals(
                429,
                error.getStatusCode().value());

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();
    }

    // ==========================================
    // 8. Learning policy enforcement
    // ==========================================

    @Test
    void vagueRequestDoesNotConsumeQuota()
            throws Exception {

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request(
                                "Solve this problem",
                                "",
                                "",
                                "generate")))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$.evaluation.completeCodeAllowed")
                        .value(false));

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);

        exhaust(AIRateLimitService.Feature.CODE);
    }

    @Test
    void vagueDebugPreservesCodeWithoutConsumingQuota()
            throws Exception {

        String originalCode = "print(1)";

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request(
                                "Fix it",
                                originalCode,
                                "WRONG_ANSWER",
                                "debug")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code")
                        .value(originalCode))
                .andExpect(jsonPath(
                        "$.evaluation.completeCodeAllowed")
                        .value(false));

        verifyNoInteractions(codingClient);
        verifyNoInteractions(semanticService);

        exhaust(AIRateLimitService.Feature.CODE);
    }

    @Test
    void rejectedEvaluationConsumesOnlyOneQuotaUnit()
            throws Exception {

        when(semanticService.evaluate(
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                anyString())).thenReturn(rejectedEvaluation());

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isOk())
                .andExpect(jsonPath(
                        "$.evaluation.completeCodeAllowed")
                        .value(false));

        verifySemanticCalledOnce();

        verifyNoInteractions(codingClient);

        int remaining = AIRateLimitService.Feature.CODE
                .getMinuteLimit() - 1;

        consume(
                AIRateLimitService.Feature.CODE,
                remaining);

        var error = assertThrows(
                ResponseStatusException.class,
                () -> limiter.checkAndConsume(
                        USER_ID,
                        AIRateLimitService.Feature.CODE));

        assertEquals(
                429,
                error.getStatusCode().value());
    }

    @Test
    void insufficientRemainingQuotaBlocksGeneration()
            throws Exception {

        int limit = AIRateLimitService.Feature.CODE
                .getMinuteLimit();

        consume(
                AIRateLimitService.Feature.CODE,
                limit - 1);

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isTooManyRequests());

        verifySemanticCalledOnce();

        verifyNoInteractions(codingClient);
    }

    // ==========================================
    // 9. Invalid generated content
    // ==========================================

    @Test
    void emptyGeneratedCodeReturns502()
            throws Exception {

        mockGeminiResponse(
                codingClient,
                geminiCodeResponse(
                        "",
                        "Explanation without code"));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isBadGateway());

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();
    }

    @Test
    void emptyGeneratedExplanationReturns502()
            throws Exception {

        mockGeminiResponse(
                codingClient,
                geminiCodeResponse(
                        "print(1)",
                        ""));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isBadGateway());

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();
    }

    @Test
    void oversizedGeneratedCodeReturns502()
            throws Exception {

        mockGeminiResponse(
                codingClient,
                geminiCodeResponse(
                        "x".repeat(12001),
                        "Oversized code"));

        mvc.perform(
                post(CODE_URL)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(codeRequest()))
                .andExpect(status().isBadGateway());

        verifySemanticCalledOnce();

        verify(codingClient, times(1)).post();
    }
}