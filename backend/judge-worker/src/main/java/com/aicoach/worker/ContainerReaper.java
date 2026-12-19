package com.aicoach.worker;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.judge.LocalProtocol.Job;
import com.aicoach.judge.LocalProtocol.State;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

final class ContainerReaper implements AutoCloseable {
    private static final String APP = "aicoach-judge-v1";
    private static final List<String> KEYS = List.of("app","env","worker","attempt","kind","job","lease","limit","seal");
    private static final String FORMAT = "{{.Id}}|{{.Name}}" + KEYS.stream()
            .map(k -> "|{{.Config.Labels.aicoach_" + k + "}}").reduce("",String::concat);

    record Settings(String environment, int interval, int grace, int cliTimeout) {
        Settings {
            if (!environment.matches("[a-z0-9][a-z0-9_-]{0,47}") || interval<1 || interval>300
                    || grace<1 || grace>300 || cliTimeout<1 || cliTimeout>5)
                throw new IllegalArgumentException("Invalid Docker cleanup configuration");
        }
        static Settings from(Map<String,String> env) {
            return new Settings(env.getOrDefault("AICOACH_ENV","local"),
                    Integer.parseInt(env.getOrDefault("AICOACH_REAP_SECONDS","5")),
                    Integer.parseInt(env.getOrDefault("AICOACH_REAP_GRACE_SECONDS","3")),
                    Integer.parseInt(env.getOrDefault("AICOACH_DOCKER_CLI_SECONDS","3")));
        }
    }

    record Execution(String env, UUID worker, UUID attempt, Job job, int limit) {
        Execution {
            if (limit != 5 && limit != 20) throw new IllegalArgumentException();
        }
        String name() { return "aicoach-" + attempt; }
        String description() {
            return String.join("|", APP, env, worker.toString(), attempt.toString(),
                    job.kind(), job.id(), job.lease(), Integer.toString(limit));
        }
    }

    private final UUID worker = UUID.randomUUID();
    private final Settings settings;
    private final LocalProtocol seal;
    private final Function<Job, State> lookup;
    private final Function<List<String>,String> cli;
    private final LongSupplier clock;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();
    private final Set<UUID> removing = ConcurrentHashMap.newKeySet();
    private final Map<String,Long> observed = new HashMap<>();
    private final AtomicBoolean scanning = new AtomicBoolean();
    private final AtomicLong removed = new AtomicLong(), failures = new AtomicLong();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("docker-reaper").factory());

    ContainerReaper(Settings settings, LocalProtocol seal, Function<Job, State> lookup,
                    Function<List<String>,String> cli, LongSupplier clock) {
        this.settings = settings;
        this.seal = seal;
        this.lookup = lookup;
        this.cli = cli;
        this.clock = clock;
    }

    void start() {
        timer.scheduleWithFixedDelay(() -> {
            try { scan(); }
            catch (RuntimeException e) { log(null, "scan-error", false); }
        }, 0, settings.interval(), TimeUnit.SECONDS);
    }

    @Override public void close() { timer.shutdownNow(); }

    Execution begin(Job job, int limit) {
        var execution = new Execution(settings.environment(),worker,UUID.randomUUID(),job,limit);
        running.add(execution.attempt());
        return execution;
    }

    void end(Execution execution) { running.remove(execution.attempt()); }

    List<String> labels(Execution execution) {
        String[] values = signed(execution).split("[|]");
        var args = new ArrayList<String>();
        for (int i=0;i<KEYS.size();i++) {
            args.add("--label");
            args.add("aicoach_" + KEYS.get(i) + "=" + values[i]);
        }
        return args;
    }

    String signed(Execution execution) {
        return execution.description() + "|" + seal.containerSeal(execution.description());
    }

    private record Target(String id, Execution execution) {}

    private Target inspect(String reference) {
        String raw = cli.apply(List.of("docker","container","inspect","--format",FORMAT,reference));
        if (raw == null) return null;
        String[] fields = raw.split("[|]", -1);
        if (fields.length != 11 || !fields[0].matches("[0-9a-f]{64}") || !settings.environment().equals(fields[3]))
            return null;
        try {
            var execution = new Execution(fields[3],UUID.fromString(fields[4]),UUID.fromString(fields[5]),
                    new Job(fields[6],fields[7],fields[8]),Integer.parseInt(fields[9]));
            if (!reference.equals(fields[0]) && !reference.equals(execution.name())) return null;
            if (!raw.equals(fields[0] + "|/" + execution.name() + "|" + signed(execution))) return null;
            return new Target(fields[0],execution);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    // A confirmed stale lease cannot become valid again. UNKNOWN never shortens the runtime budget.
    State state(Job job) {
        return "DIRECT".equals(job.kind()) ? State.UNKNOWN : lookup.apply(job);
    }

    private String reason(Execution execution, long elapsed) {
        if (running.contains(execution.attempt()) || elapsed < settings.grace()) return null;
        State current = state(execution.job());
        if (current == State.ACTIVE) return null;
        if (current == State.STALE) return "lease-ended";
        // Even if clocks disagree, the full CLI budget has elapsed since we first saw this exact ID.
        return elapsed >= execution.limit() + settings.grace() ? "execution-budget-expired" : null;
    }

    void scan() {
        if (!scanning.compareAndSet(false,true)) return;
        try {
            String ids = cli.apply(List.of("docker","ps","-aq","--no-trunc","--filter","label=aicoach_app="+APP,
                    "--filter","label=aicoach_env="+settings.environment()));
            if (ids == null) {
                log(null,"list-failed",false);
                return;
            }
            Set<String> present = new HashSet<>(ids.lines().filter(id -> id.matches("[0-9a-f]{64}")).toList());
            observed.keySet().retainAll(present);
            for (String id : present) {
                if (Thread.currentThread().isInterrupted()) return;
                long now = clock.getAsLong();
                long elapsed = TimeUnit.NANOSECONDS.toSeconds(now - observed.computeIfAbsent(id, ignored -> now));
                if (elapsed < settings.grace()) continue;
                Target target = inspect(id);
                if (target == null) {
                    log(null,"unverified",false);
                    continue;
                }
                String reason = reason(target.execution(),elapsed);
                if (reason != null) remove(target,reason,elapsed);
            }
        } finally {
            scanning.set(false);
        }
    }

    // Only the owner can use this path, after killing its own docker run process.
    void abort(Execution execution, String reason) {
        // Keep cleanup inside the API's 30s response budget even after a 20s compilation timeout.
        Thread cleanup = Thread.startVirtualThread(() -> cleanupOwned(execution, reason));
        try {
            cleanup.join(5000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (cleanup.isAlive()) {
                cleanup.interrupt();
                log(execution,"cleanup-deferred",false);
            }
        }
    }

    private void cleanupOwned(Execution execution, String reason) {
        if (!worker.equals(execution.worker()) || !running.contains(execution.attempt())) return;
        Target target = inspect(execution.name());
        if (target != null && target.execution().equals(execution)) remove(target,reason,-1);
        else log(execution,"cleanup-unconfirmed",false);
    }

    private void remove(Target target, String reason, long elapsed) {
        Execution execution = target.execution();
        if (!removing.add(execution.attempt())) return;
        try {
            for (int i=0;i<2;i++) {
                if (Thread.currentThread().isInterrupted()) return;
                if (elapsed >= 0 && !reason.equals(reason(execution,elapsed))) return;
                if (!target.equals(inspect(target.id())) || Thread.currentThread().isInterrupted()) return;
                String result = cli.apply(List.of("docker","rm","-f",target.id()));
                if (target.id().equals(result)) {
                    log(execution,reason,true);
                    return;
                }
                if (Thread.currentThread().isInterrupted()) return;
                // A peer may have won after the final inspect. Do not count that as a cleanup failure.
                String state = cli.apply(List.of("docker","ps","-a","--no-trunc","--filter",
                        "id=" + target.id(),"--format","{{.State}}"));
                if ("".equals(state) || "removing".equals(state)) return;
                log(execution,"remove-failed-"+reason,false);
            }
        } finally {
            removing.remove(execution.attempt());
        }
    }

    private void log(Execution execution, String reason, boolean success) {
        if (success) removed.incrementAndGet(); else failures.incrementAndGet();
        System.err.printf("docker-cleanup job=%s reason=%s removed=%d failures=%d%n",
                execution == null ? "-" : execution.job().id(),reason,removed.get(),failures.get());
    }
}
