package com.aicoach.backend.service.queue;

import com.aicoach.backend.service.JudgeService;
import com.aicoach.backend.service.ProblemJobs;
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
    private final ExecutionLookup lookup;
    private final JudgeQueue queue;
    private final ProblemJobs problems;
    private final AtomicLong turns = new AtomicLong();
    private final JudgeService judge;
    private final JudgeCapacityService capacity;
    private final QueueSettings settings;
    private final LocalProtocol protocol;
    private final Semaphore connections;
    private final Set<Socket> active = ConcurrentHashMap.newKeySet();
    private final AtomicLong ticks = new AtomicLong();
    private volatile ServerSocket listener;
    private ScheduledExecutorService maintenance;

    public WorkerPullServer(ExecutionLookup lookup, ProblemJobs problems, JudgeQueue queue, JudgeService judge, QueueSettings settings, JudgeCapacityService capacity) {
        this.lookup = lookup;
        this.problems = problems;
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
                boolean purge = ticks.incrementAndGet() % 60 == 0;
                if (purge) queue.purge();
                if (purge) problems.purge();
                problems.recover();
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
                            if (!protocol.authenticatePull(socket, lookup::state)) return;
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
        // A connection-pool wait can outlive the authenticated pull. Leave time
        // for the claim commit and first frame before the worker stops reading.
        long started = System.nanoTime();
        java.util.function.BooleanSupplier live = () ->
                System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(LocalProtocol.PULL_TIMEOUT_MS - 500);
        // Under contention give validation one turn after three ordinary jobs.
        // A single test per pull lets even a single-slot worker yield between cases.
        try (var permit = capacity.acquire()) {
            boolean priority = turns.get() >= 3;
            var check = priority ? problems.claim(false, live) : null;
            var job = check == null && live.getAsBoolean() ? queue.claim(live) : null;
            if (job == null && !priority && live.getAsBoolean()) check = problems.claim(false, live);
            if (check != null) {
                turns.set(0);
                try {
                    problems.finish(check, judge.grade(check.snapshot(), execution(socket,
                            new LocalProtocol.Job("VALIDATE", check.id(), JudgeQueue.hash(check.token())))));
                } catch (RuntimeException ex) {
                    problems.retry(check);
                }
            } else if (job != null) {
                turns.updateAndGet(value -> Math.min(3, value + 1));
                try {
                    var run = execution(socket, new LocalProtocol.Job(job.snapshot().submit() ? "SUBMIT" : "RUN",
                            job.id(), JudgeQueue.hash(job.token())));
                    var result = judge.grade(job.snapshot(), (language, code, input) -> {
                        if (!queue.renew(job)) throw new LostLease();
                        return run.run(language, code, input);
                    });
                    queue.finish(job, result);
                } catch (LostLease ignored) {
                    // Cancelled, expired or reassigned.
                } catch (RuntimeException ex) {
                    boolean busy = ex instanceof Busy || ex instanceof org.springframework.web.server.ResponseStatusException e
                            && e.getStatusCode().value() == 503;
                    queue.retry(job, busy);
                    if (!busy) log.warn("Judge attempt failed ({})", ex.getClass().getSimpleName());
                }
            }
        }
        socket.getOutputStream().write(0);
    }

    private JudgeService.Execution execution(Socket socket, LocalProtocol.Job job) {
        return (language, code, input) -> {
            try {
                var response = protocol.nextCase(socket,
                        new LocalProtocol.Request(language, code, input == null ? "" : input, job));
                if ("BUSY".equals(response.status())) throw new Busy();
                if ("UNAVAILABLE".equals(response.status())) throw new IOException();
                return response;
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        };
    }

    @Override public void stop() {
        if (maintenance != null) maintenance.shutdownNow();
        try { listener.close(); } catch (IOException ignored) {}
        for (Socket socket : active) {
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
