package com.aicoach.backend.service.queue;

import com.aicoach.backend.service.JudgeService;
import com.aicoach.backend.service.JudgeCapacityService;
import com.aicoach.judge.LocalProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

@Component
@ConditionalOnProperty(name = "aicoach.queue.enabled", havingValue = "true")
public class WorkerPullServer implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(WorkerPullServer.class);
    private final JudgeQueue queue;
    private final JudgeService judge;
    private final JudgeCapacityService capacity;
    private final QueueSettings settings;
    private final LocalProtocol protocol;
    private final Semaphore connections;
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final AtomicLong ticks = new AtomicLong();
    private volatile ServerSocket listener;
    private ScheduledExecutorService maintenance;

    public WorkerPullServer(JudgeQueue queue, JudgeService judge, QueueSettings settings, JudgeCapacityService capacity) {
        this.queue = queue;
        this.judge = judge;
        this.capacity = capacity;
        this.settings = settings;
        this.protocol = new LocalProtocol(System.getenv("AICOACH_WORKER_KEY"));
        this.connections = new Semaphore(settings.capacity() + 4);
    }

    @Override public boolean isRunning() {
        return listener != null && !listener.isClosed();
    }

    @Override public void start() {
        try {
            queue.recover();
            listener = new ServerSocket();
            listener.bind(LocalProtocol.address(settings.port()), 16);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        maintenance = Executors.newSingleThreadScheduledExecutor();
        maintenance.scheduleWithFixedDelay(() -> {
            try {
                queue.recover();
                if (ticks.incrementAndGet() % 60 == 0) queue.purge();
            } catch (RuntimeException e) {
                log.warn("Judge recovery delayed ({})", e.getClass().getSimpleName());
            }
        }, 1, 1, TimeUnit.SECONDS);
        Thread.startVirtualThread(this::listen);
    }

    private void listen() {
        while (isRunning()) {
            try {
                Socket socket = listener.accept();
                if (!connections.tryAcquire()) {
                    socket.close();
                    continue;
                }
                active.add(socket);
                Thread.startVirtualThread(() -> {
                    try (socket) {
                        socket.setSoTimeout(2000);
                        try (var timeout = LocalProtocol.deadline(socket)) {
                            protocol.authenticatePull(socket);
                        }
                        serve(socket);
                    } catch (IOException ignored) {
                        // Unauthenticated or disconnected peer. No request data in logs.
                    } catch (RuntimeException ex) {
                        log.warn("Judge pull interrupted ({})", ex.getClass().getSimpleName());
                    } finally {
                        active.remove(socket);
                        connections.release();
                    }
                });
            } catch (IOException e) {
                if (isRunning()) log.warn("Judge pull listener unavailable");
            }
        }
    }

    private static final class Busy extends RuntimeException {}
    private static final class LostLease extends RuntimeException {}

    private void serve(Socket socket) throws IOException {
        var job = queue.claim();
        if (job != null) {
            try (var permit = capacity.acquire()) {
                var result = judge.grade(job.snapshot(), (language, code, input) -> {
                    if (!queue.renew(job)) throw new LostLease();
                    try {
                        var response = protocol.nextCase(socket,
                                new LocalProtocol.Request(language, code, input == null ? "" : input));
                        if ("BUSY".equals(response.status())) throw new Busy();
                        if ("UNAVAILABLE".equals(response.status())) throw new IOException();
                        return response;
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                });
                queue.finish(job, result);
            } catch (LostLease ignored) {
                // Cancelled, expired or reassigned. Never save a stale result.
            } catch (RuntimeException ex) {
                boolean busy = ex instanceof Busy || ex instanceof org.springframework.web.server.ResponseStatusException e
                        && e.getStatusCode().value() == 503;
                queue.retry(job, busy);
                if (!busy) log.warn("Judge attempt failed ({})", ex.getClass().getSimpleName());
            }
        }
        socket.getOutputStream().write(0);
    }

    @Override public void stop() {
        if (maintenance != null) maintenance.shutdownNow();
        try { listener.close(); } catch (IOException ignored) {}
        for (Socket socket : active) {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
