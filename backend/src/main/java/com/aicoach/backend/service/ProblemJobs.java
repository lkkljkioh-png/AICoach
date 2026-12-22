package com.aicoach.backend.service;

import com.aicoach.backend.controller.PersonalizedProblemController.PersonalProblemPreview;
import com.aicoach.backend.controller.PersonalizedProblemController.PersonalizedProblemResponse;
import com.aicoach.backend.service.AIProblemGenerationService.*;
import com.aicoach.backend.service.queue.JudgeQueue;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static com.aicoach.backend.service.AIProblemGenerationService.SUPPORTED_LANGUAGES;

@Service
@ConditionalOnProperty(name="aicoach.queue.enabled", havingValue="true")
public class ProblemJobs {
    public record Payload(GenerateRequest request, String insight, List<String> titles, GeneratedProblem problem) {}
    public record Ticket(String jobId, String requestKey, String kind, String jobStatus, int passed, String language,
                         JsonNode result, String message) {}
    public record Lease(String id, String token, long user, String kind, int passed, Payload payload) {
        public JudgeService.Snapshot snapshot() {
            var p = payload.problem();
            var language = SUPPORTED_LANGUAGES.get(passed / 5);
            var test = p.testCases().get(passed % 5);
            return new JudgeService.Snapshot(language, p.referenceSolutions().get(language), true,
                    List.of(new JudgeService.TestInput(test.input(), test.expectedOutput())));
        }
    }

    private static final String RELEASE = "lease_until=NULL,lease_token=NULL";
    private static final String END = RELEASE + ",payload=NULL,finished_at=UTC_TIMESTAMP(6)";
    private static final String VALID = " WHERE id=? AND lease_token=? AND lease_until>UTC_TIMESTAMP(6)"
            + " AND deadline>UTC_TIMESTAMP(6)";
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final AIProblemGenerationService ai;
    private final AIProblemStorageService storage;
    private final PersonalizedProblemService personal;
    private final AIRateLimitService rates;
    private final ScheduledExecutorService generators = Executors.newScheduledThreadPool(2);

    public ProblemJobs(JdbcTemplate db, TransactionTemplate tx, ObjectMapper json, AIProblemGenerationService ai,
                       AIProblemStorageService storage, PersonalizedProblemService personal, AIRateLimitService rates) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.ai = ai;
        this.storage = storage;
        this.personal = personal;
        this.rates = rates;
    }

    @PostConstruct void start() {
        for (int i = 0; i < 2; i++) generators.scheduleWithFixedDelay(() -> {
            try {
                generateNext();
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(ProblemJobs.class).warn("Generation delayed ({})", e.getClass().getSimpleName());
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    @PreDestroy void stop() { generators.shutdownNow(); }

    private void lock(String lane) {
        db.queryForObject("SELECT lane FROM problem_job_limits WHERE lane=? FOR UPDATE", String.class, lane);
    }

    public Ticket enqueue(long user, boolean admin, String key, String kind, Object original, Payload payload) {
        String request = key == null ? UUID.randomUUID().toString() : key;
        if (!request.matches("[A-Za-z0-9_.:-]{1,100}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String hash = JudgeQueue.hash(kind + json.writeValueAsString(original));
        String data = json.writeValueAsString(payload);
        if (data.length() > 500000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (payload.problem() != null) storage.validateGeneratedData(payload.problem());
        return tx.execute(status -> {
            lock("admit");
            var existing = db.queryForList("""
                    SELECT request_hash FROM problem_jobs WHERE user_id=? AND admin_job=? AND request_key=?
                    """, String.class, user, admin, request);
            if (!existing.isEmpty()) {
                if (!hash.equals(existing.getFirst())) throw new ResponseStatusException(HttpStatus.CONFLICT);
                return get(user, admin, request);
            }
            if (db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE active_user=?", Integer.class, user) > 0)
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "진행 중인 문제 작업이 있습니다.");
            if (db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE finished_at IS NULL", Integer.class) >= 10)
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "문제 대기열이 가득 찼습니다.");
            if (!admin) personal.checkProblemLimit(user);
            if (payload.request() != null) rates.checkAndConsume(user, admin ?
                    AIRateLimitService.Feature.ADMIN_PROBLEM : AIRateLimitService.Feature.PERSONAL_PROBLEM);
            db.update("""
                    INSERT INTO problem_jobs(id,user_id,admin_job,request_key,request_hash,kind,state,payload,ready_at,deadline)
                    VALUES(?,?,?,?,?,?,?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)+INTERVAL 30 MINUTE)
                    """, UUID.randomUUID().toString(), user, admin, request, hash, kind,
                    payload.problem() == null ? "QUEUED" : "WAITING", data);
            return get(user, admin, request);
        });
    }

    public Ticket get(long user, boolean admin, String key) {
        return db.query("""
                SELECT id,kind,state,passed,result_json,error_message FROM problem_jobs
                WHERE user_id=? AND admin_job=? AND request_key=?
                """, (rs, n) -> {
            int passed = rs.getInt(4);
            String state = rs.getString(3);
            return new Ticket(rs.getString(1), key, rs.getString(2), state, passed,
                    switch (state) {
                        case "WAITING", "VALIDATING" -> SUPPORTED_LANGUAGES.get(passed / 5);
                        default -> null;
                    }, rs.getString(5) == null ? null : json.readTree(rs.getString(5)), rs.getString(6));
        }, user, admin, key).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public Ticket cancel(long user, boolean admin, String key) {
        db.update("UPDATE problem_jobs SET state='CANCELLED'," + END
                + " WHERE user_id=? AND admin_job=? AND request_key=? AND finished_at IS NULL", user, admin, key);
        return get(user, admin, key);
    }

    public Lease claim(boolean generation) {
        return claim(generation, () -> true);
    }

    public Lease claim(boolean generation, java.util.function.BooleanSupplier live) {
        return tx.execute(status -> {
            lock(generation ? "generate" : "validate");
            String running = generation ? "GENERATING" : "VALIDATING";
            if (db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE state=?", Integer.class, running)
                    >= (generation ? 2 : 1)) return null;
            var jobs = db.query("""
                    SELECT id,user_id,kind,passed,payload FROM problem_jobs
                    WHERE state=? AND ready_at<=UTC_TIMESTAMP(6) AND deadline>UTC_TIMESTAMP(6)
                    ORDER BY ready_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs,n) -> new Lease(rs.getString(1), UUID.randomUUID().toString(), rs.getLong(2),
                    rs.getString(3), rs.getInt(4), json.readValue(rs.getString(5), Payload.class)),
                    generation ? "QUEUED" : "WAITING");
            if (jobs.isEmpty() || !live.getAsBoolean()) return null;
            var job = jobs.getFirst();
            db.update("""
                    UPDATE problem_jobs SET state=?,attempts=attempts+1,lease_token=?,
                    lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)) WHERE id=?
                    """, running, job.token(), generation ? 420 : 45, job.id());
            return job;
        });
    }

    void generateNext() {
        var job = claim(true);
        if (job == null) return;
        var data = job.payload();
        GeneratedProblem problem;
        try {
            problem = ai.generate(data.request(), data.titles());
            storage.validateGeneratedData(problem);
            if (data.titles().stream().anyMatch(t -> t.trim().equalsIgnoreCase(problem.title().trim()))) {
                fail(job, "기존 문제와 제목이 중복됩니다. 다시 생성해 주세요.");
                return;
            }
        } catch (RuntimeException e) {
            fail(job, "AI 문제 생성에 실패했습니다. 잠시 후 다시 시도해 주세요.");
            return;
        }
        if ("PREVIEW".equals(job.kind())) {
            db.update("UPDATE problem_jobs SET state='COMPLETED',result_json=?," + END + VALID,
                    json.writeValueAsString(problem), job.id(), job.token());
        } else {
            db.update("UPDATE problem_jobs SET state='WAITING',ready_at=UTC_TIMESTAMP(6),attempts=0,payload=?,"
                    + RELEASE + VALID, json.writeValueAsString(new Payload(data.request(), data.insight(), List.of(), problem)),
                    job.id(), job.token());
        }
    }

    private void fail(Lease job, String message) {
        db.update("UPDATE problem_jobs SET state='FAILED',error_message=?," + END + VALID,
                message, job.id(), job.token());
    }

    public void retry(Lease job) {
        db.update("UPDATE problem_jobs SET lease_until=UTC_TIMESTAMP(6)" + VALID, job.id(), job.token());
    }

    public void finish(Lease job, JudgeService.JudgeResult result) {
        if (!"ACCEPTED".equals(result.status()) || result.passed()!=1 || result.total()!=1) {
            fail(job, job.snapshot().language() + " 정답 검증에 실패하여 저장하지 않았습니다.");
            return;
        }
        db.update("UPDATE problem_jobs SET state=?,passed=passed+1,attempts=0,ready_at=UTC_TIMESTAMP(6),"
                + RELEASE + VALID + " AND state='VALIDATING' AND passed=?",
                job.passed()==24 ? "VERIFIED" : "WAITING", job.id(), job.token(), job.passed());
    }

    // The row lock arbitrates cancellation and completion. The quota lock precedes all snapshot reads.
    void saveNext() {
        var selected = new AtomicReference<String>();
        try {
            tx.executeWithoutResult(status -> saveVerified(status, selected));
        } catch (RuntimeException failure) {
            // On rollback defer this job so a bad row cannot block other verified jobs.
            String id = selected.get();
            if (id != null) {
                db.update("UPDATE problem_jobs SET state='FAILED',error_message='문제를 저장하지 못했습니다.',"
                        + END + " WHERE id=? AND state='VERIFIED' AND attempts>=2", id);
                db.update("""
                        UPDATE problem_jobs SET attempts=attempts+1,ready_at=UTC_TIMESTAMP(6)+INTERVAL 5 SECOND
                        WHERE id=? AND state='VERIFIED' AND attempts<2
                        """, id);
            }
            throw failure;
        }
    }

    private void saveVerified(TransactionStatus status, AtomicReference<String> selected) {
        var jobs = db.query("""
                SELECT id,user_id,admin_job,kind,payload FROM problem_jobs
                WHERE state='VERIFIED' AND ready_at<=UTC_TIMESTAMP(6) AND passed=25 AND deadline>UTC_TIMESTAMP(6)
                ORDER BY ready_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs,n) -> new Pending(rs.getString(1), rs.getLong(2), rs.getBoolean(3),
                rs.getString(4), json.readValue(rs.getString(5), Payload.class)));
        if (jobs.isEmpty()) return;
        Pending job = jobs.getFirst();
        selected.set(job.id());
        var p = job.payload().problem();
        var verified = new AIProblemStorageService.VerifiedProblem(p, 25, 25);
        var role = db.queryForList("SELECT role FROM users WHERE id=? FOR UPDATE", String.class, job.user());
        if (role.isEmpty() || (job.admin() && !"ADMIN".equals(role.getFirst()))) {
            reject(job, "저장 권한을 확인할 수 없습니다.");
            return;
        }
        if (!job.admin() && personal.limitReached(job.user())) {
            reject(job, "개인 문제 저장 한도에 도달했습니다.");
            return;
        }
        var saved = job.admin() ? storage.persist(verified) : personal.persistOwned(job.user(), verified);
        Object result = saved;
        if ("GENERATE".equals(job.kind())) {
            var request = job.payload().request();
            result = new PersonalizedProblemResponse(request.level(), request.category(), job.payload().insight(),
                    new PersonalProblemPreview(p.title(),p.level(),p.category(),p.time(),p.description(),p.input(),
                            p.output(),p.hint()), saved);
        }
        if (db.update("UPDATE problem_jobs SET state='COMPLETED',result_json=?," + END
                + " WHERE id=? AND deadline>UTC_TIMESTAMP(6)", json.writeValueAsString(result), job.id()) != 1)
            status.setRollbackOnly();
    }

    private record Pending(String id, long user, boolean admin, String kind, Payload payload) {}

    private void reject(Pending job, String message) {
        db.update("UPDATE problem_jobs SET state='FAILED',error_message=?," + END + " WHERE id=?", message, job.id());
    }

    public void recover() {
        db.update("UPDATE problem_jobs SET state='TIMEOUT'," + END
                + " WHERE finished_at IS NULL AND deadline<=UTC_TIMESTAMP(6)");
        db.update("UPDATE problem_jobs SET state='FAILED',error_message='처리 중 연결이 반복해서 끊겼습니다.'," + END
                + " WHERE lease_until<=UTC_TIMESTAMP(6) AND attempts>=3");
        db.update("UPDATE problem_jobs SET state=IF(state='GENERATING','QUEUED','WAITING'),"
                + "ready_at=TIMESTAMPADD(SECOND,attempts*2,UTC_TIMESTAMP(6))," + RELEASE
                + " WHERE lease_until<=UTC_TIMESTAMP(6) AND attempts<3");
        saveNext();
    }

    public void purge() {
        db.update("DELETE FROM problem_jobs WHERE finished_at<UTC_TIMESTAMP(6)-INTERVAL 1 DAY LIMIT 100");
    }
}
