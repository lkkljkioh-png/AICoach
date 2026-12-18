package com.aicoach.backend.service;

import com.aicoach.judge.LocalProtocol;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class JudgeWorkerClientTest {
    private final LocalProtocol.Request request = new LocalProtocol.Request("Python", "print(1)", "");

    private void assertUnavailable(JudgeWorkerClient client) {
        var failure = assertThrows(ResponseStatusException.class, () -> client.execute(request));
        assertEquals(503, failure.getStatusCode().value());
        assertNull(failure.getCause());
        assertFalse(failure.getReason().contains("127.0.0.1"));
    }

    @Test void missingKeyDoesNotRunLocally() {
        assertUnavailable(new JudgeWorkerClient(19125, null));
    }

    @Test void unavailableWorkerDoesNotRunLocally() throws Exception {
        int port;
        try (var server = new ServerSocket()) {
            server.bind(LocalProtocol.address(0));
            port = server.getLocalPort();
        }
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        assertUnavailable(new JudgeWorkerClient(port, Base64.getEncoder().encodeToString(bytes)));
    }
}
