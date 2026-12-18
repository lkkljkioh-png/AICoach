package com.aicoach.backend.service;

import com.aicoach.judge.LocalProtocol;
import java.io.IOException;
import java.net.Socket;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public final class JudgeWorkerClient {
    private final int port;
    private final LocalProtocol protocol;

    @Autowired
    public JudgeWorkerClient(@Value("${aicoach.worker.port:19125}") int port) {
        this(port, System.getenv("AICOACH_WORKER_KEY"));
    }

    JudgeWorkerClient(int port, String key) {
        this.port = port;
        LocalProtocol configured;
        try {
            configured = new LocalProtocol(key);
        } catch (IllegalArgumentException ex) {
            configured = null; // Keep unrelated endpoints available without a worker.
        }
        protocol = configured;
    }

    public LocalProtocol.Result execute(LocalProtocol.Request request) {
        if (protocol == null) throw unavailable();
        try (var socket = new Socket(); var deadline = LocalProtocol.deadline(socket)) {
            socket.connect(LocalProtocol.address(port), 1000);
            socket.setSoTimeout(2000);
            var result = protocol.call(socket, request);
            return switch (result.status()) {
                case "BUSY" -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "채점 서버가 혼잡합니다. 잠시 후 다시 시도해 주세요.");
                case "UNAVAILABLE" -> throw unavailable();
                default -> result;
            };
        } catch (IOException | IllegalArgumentException ex) {
            throw unavailable();
        }
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "채점 서버를 이용할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }
}
