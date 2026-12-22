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
        if ("prod".equals(env.get("AICOACH_ENV")) &&
                (env.get("AICOACH_CLEANUP_KEY") == null ||
                 env.get("AICOACH_CLEANUP_KEY").equals(env.get("AICOACH_WORKER_KEY"))))
            throw new IllegalArgumentException("Separate cleanup key required");
        var protocol = new LocalProtocol(env.get("AICOACH_WORKER_KEY"));
        int port = Integer.parseInt(env.getOrDefault("AICOACH_WORKER_PORT", "19125"));
        int capacity = Integer.parseInt(env.getOrDefault("AICOACH_WORKER_CAPACITY", "3"));
        var settings = ContainerReaper.Settings.from(env);
        var seal = new LocalProtocol(env.getOrDefault("AICOACH_CLEANUP_KEY", env.get("AICOACH_WORKER_KEY")));
        int apiPort = Integer.parseInt(env.getOrDefault("AICOACH_QUEUE_PORT", "19126"));
        boolean queued = "true".equalsIgnoreCase(env.get("AICOACH_QUEUE_ENABLED"));
        try (var listener = new ServerSocket();
             var reaper = new ContainerReaper(settings, seal,
                     job -> queued ? protocol.probe(apiPort, job) : LocalProtocol.State.UNKNOWN,
                     argsList -> DockerCli.run(argsList,settings.cliTimeout()), System::nanoTime)) {
            var worker = new JudgeWorker(protocol, new DockerRunner(reaper), capacity);
            listener.bind(LocalProtocol.address(port), 16);
            reaper.start();
            if (queued) {
                for (int i = 0; i < capacity; i++) {
                    Thread.startVirtualThread(() -> worker.poll(apiPort));
                }
            }
            System.out.println("Judge worker ready on loopback port " + listener.getLocalPort());
            while (true) worker.accept(listener.accept());
        }
    }

    private void poll(int apiPort) {
        while (!Thread.currentThread().isInterrupted()) {
            int delay = 350;
            try (var socket = new Socket()) {
                socket.connect(LocalProtocol.address(apiPort), 1000);
                socket.setSoTimeout(LocalProtocol.PULL_TIMEOUT_MS);
                if (protocol.pull(socket, this::execute)) delay = 10;
            } catch (IOException | IllegalArgumentException unavailable) {
                delay = 1000;
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private LocalProtocol.Result execute(LocalProtocol.Request request) {
        if (!slots.tryAcquire()) return new Result("BUSY", "");
        try {
            return runner.execute(request);
        } finally {
            slots.release();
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
                protocol.serve(socket, this::execute);
            } catch (IOException | IllegalArgumentException rejected) {
                // No error details or request contents on unauthenticated connections.
            } finally {
                connections.release();
            }
        });
    }
}
