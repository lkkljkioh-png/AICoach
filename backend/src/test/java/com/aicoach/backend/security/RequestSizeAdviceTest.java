package com.aicoach.backend.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class RequestSizeAdviceTest {
    @Test
    void preservesExactLimitAndHeaders() throws Exception {
        var data = new byte[]{1, 2, 3};
        var input = new MockHttpInputMessage(data);
        var result = RequestSizeAdvice.bounded(input, 3);
        assertSame(input.getHeaders(), result.getHeaders());
        assertArrayEquals(data, result.getBody().readAllBytes());
    }

    @Test
    void rejectsOversizeEvenWithoutDeclaredLength() throws Exception {
        var input = new MockHttpInputMessage(new byte[20]);
        assertEquals(413, assertThrows(ResponseStatusException.class,
                () -> RequestSizeAdvice.bounded(input, 3)).getStatusCode().value());
        assertEquals(16, input.getBody().available());
    }

    @Test
    void checksDeclaredLengthBeforeReading() throws Exception {
        var input = new MockHttpInputMessage(new byte[2]);
        input.getHeaders().setContentLength(99);
        assertEquals(413, assertThrows(ResponseStatusException.class,
                () -> RequestSizeAdvice.bounded(input, 3)).getStatusCode().value());
        assertEquals(2, input.getBody().available());
    }
}
