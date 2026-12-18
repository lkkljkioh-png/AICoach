package com.aicoach.backend.service;

import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GeminiFailureTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private void configure(Object service) {
        ReflectionTestUtils.setField(service, "client", builder.build());
        ReflectionTestUtils.setField(service, "apiKey", "mock");
        ReflectionTestUtils.setField(service, "model", "mock");
    }

    @Test
    void malformedGeneratedProblemIsRejected() {
        var service = new AIProblemGenerationService();
        configure(service);
        server.expect(anything()).andRespond(withSuccess("""
                {"steps":[{"type":"model_output","content":[{"type":"text","text":"{invalid"}]}]}
                """, MediaType.APPLICATION_JSON));
        var error = assertThrows(ResponseStatusException.class, () ->
                service.generate(new AIProblemGenerationService.GenerateRequest("EASY", "math")));
        assertEquals(502, error.getStatusCode().value());
        server.verify();
    }

    @Test
    void feedbackTimeoutReturnsGenericUnavailable() {
        var problems = mock(ProblemService.class);
        when(problems.getProblem(1L, 2L)).thenReturn(mock(com.aicoach.backend.entity.ProblemEntity.class));
        var service = new AIFeedbackService(problems, new AIRateLimitService());
        configure(service);
        server.expect(anything()).andRespond(withException(new SocketTimeoutException("internal detail")));
        var error = assertThrows(ResponseStatusException.class, () ->
                service.analyze(1L, "Python", "print(1)", 2L));
        assertEquals(503, error.getStatusCode().value());
        assertFalse(error.getReason().contains("internal detail"));
        server.verify();
    }
}
