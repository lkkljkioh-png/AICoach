package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Result;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.Semaphore;

public final class JudgeWorker {
    private final LocalProtocol protocol;
    private final LocalProtocol.Runner runner;
    private final Semaphore slots;
    private final Semaphore connections;

    JudgeWorker(LocalProtocol protocol, LocalProtocol.Runner runner, int limit) {
        if (limit < 1 || limit > 64) throw new IllegalArgumentException("Invalid worker capacity");
        this.protocol = protocol;
        this.runner = runner;
        slots = new Semaphore(limit);
        connections = new Semaphore(limit + 8);
    }

    public static void main(String[] args) throws IOException {
        var env = System.getenv();
        var protocol = new LocalProtocol(env.get("AICOACH_WORKER_KEY"));
        int port = Integer.parseInt(env.getOrDefault("AICOACH_WORKER_PORT", "19125"));
        int capacity = Integer.parseInt(env.getOrDefault("AICOACH_WORKER_CAPACITY", "3"));
        var worker = new JudgeWorker(protocol, new DockerRunner(), capacity);
        try (var listener = new ServerSocket()) {
            listener.bind(LocalProtocol.address(port), 16);
            System.out.println("Judge worker ready on loopback port " + listener.getLocalPort());
            while (true) worker.accept(listener.accept());
        }
    }

    void accept(Socket socket) throws IOException {
        if (!connections.tryAcquire()) {
            socket.close();
            return;
        }
        Thread.startVirtualThread(() -> {
            try (socket; var deadline = LocalProtocol.deadline(socket)) {
                socket.setSoTimeout(2000);
                protocol.serve(socket, request -> {
                    if (!slots.tryAcquire()) return new Result("BUSY", "");
                    try {
                        return runner.execute(request);
                    } finally {
                        slots.release();
                    }
                });
            } catch (IOException | IllegalArgumentException rejected) {
                // No error details or request contents on unauthenticated connections.
            } finally {
                connections.release();
            }
        });
    }
}
