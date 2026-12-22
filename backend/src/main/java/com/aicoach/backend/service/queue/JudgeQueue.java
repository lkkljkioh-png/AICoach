package com.aicoach.backend.service.queue;

import com.aicoach.backend.controller.JudgeController.SubmissionResult;
import com.aicoach.backend.service.JudgeService;
import com.aicoach.backend.service.JudgeService.JudgeResult;
import com.aicoach.backend.service.JudgeService.Snapshot;
import com.aicoach.backend.service.ProblemService;
import com.aicoach.backend.service.SubmissionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
@ConditionalOnProperty(name = "aicoach.queue.enabled", havingValue = "true")
public class JudgeQueue {
    public record Ticket(String jobId, String jobStatus, JsonNode result) {
        public boolean pending() { return "QUEUED".equals(jobStatus) || "RUNNING".equals(jobStatus); }
    }
    record Lease(String id, String token, Long user, long problem, String mode, Snapshot snapshot) {}
    private static final String RELEASE = """
            snapshot=NULL, lease_token=NULL, lease_until=NULL, active_slot=NULL, owner_slot=NULL,
            finished_at=UTC_TIMESTAMP(6)
            """;
    private static final String VALID = """
            WHERE id=? AND state='RUNNING' AND lease_token=?
              AND lease_until>UTC_TIMESTAMP(6) AND deadline>UTC_TIMESTAMP(6)
            """;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final QueueSettings settings;
    private final JudgeService judge;
    private final SubmissionService submissions;
    private final ProblemService problems;
    private final ObjectMapper json;

    public JudgeQueue(JdbcTemplate db, TransactionTemplate tx, QueueSettings settings, JudgeService judge,
                      SubmissionService submissions, ProblemService problems, ObjectMapper json) {
        this.db = db;
        this.tx = tx;
        this.settings = settings;
        this.judge = judge;
        this.submissions = submissions;
        this.problems = problems;
        this.json = json;
    }

    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public Ticket enqueue(String owner, Long user, String key, long problem, String language,
                          String code, String mode, boolean submit) {
        if (key == null) key = UUID.randomUUID().toString();
        if (!key.matches("[A-Za-z0-9_.:-]{1,100}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "잘못된 요청 키입니다.");
        String fingerprint = hash(json.writeValueAsString(new Object[]{problem, language, code, mode, submit}));
        Ticket existing = replay(owner, key, fingerprint);
        if (existing != null) return existing;
        String snapshot = json.writeValueAsString(judge.snapshot(problem, language, code, user, submit));
        String id = UUID.randomUUID().toString();
        // Nullable unique slots bound active jobs even when several API processes admit concurrently.
        for (int retry = 0; retry < settings.capacity(); retry++) {
            BitSet global = new BitSet(), personal = new BitSet();
            db.query("SELECT active_slot, owner_key, owner_slot FROM judge_jobs WHERE active_slot IS NOT NULL",
                    rs -> {
                        global.set(rs.getInt(1));
                        if (owner.equals(rs.getString(2))) personal.set(rs.getInt(3));
                    });
            int slot = global.nextClearBit(0), local = personal.nextClearBit(0);
            if (slot >= settings.capacity() || local >= settings.perOwner()) {
                existing = replay(owner, key, fingerprint);
                if (existing != null) return existing;
                throw new Full(slot >= settings.capacity() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.TOO_MANY_REQUESTS);
            }
            try {
                db.update("""
                        INSERT INTO judge_jobs (id,owner_key,user_id,request_key,request_hash,problem_id,
                          kind,learning_mode,snapshot,state,active_slot,owner_slot,created_at,ready_at,deadline)
                        VALUES (?,?,?,?,?,?,?,?,?,'QUEUED',?,?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),
                          TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)))
                        """, id, owner, user, key, fingerprint, problem, submit ? "SUBMIT" : "RUN",
                        mode, snapshot, slot, local, settings.waitSeconds());
                return new Ticket(id, "QUEUED", null);
            } catch (DuplicateKeyException race) {
                existing = replay(owner, key, fingerprint);
                if (existing != null) return existing;
            }
        }
        throw new Full(HttpStatus.SERVICE_UNAVAILABLE);
    }

    static final class Full extends ResponseStatusException {
        Full(HttpStatus status) { super(status, "대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요."); }
        @Override public org.springframework.http.HttpHeaders getHeaders() {
            var headers = new org.springframework.http.HttpHeaders();
            headers.set("Retry-After", "3");
            return headers;
        }
    }

    private Ticket replay(String owner, String key, String fingerprint) {
        return db.query("SELECT id,request_hash FROM judge_jobs WHERE owner_key=? AND request_key=?",
                (rs, row) -> {
                    if (!fingerprint.equals(rs.getString(2)))
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 요청에 사용된 키입니다.");
                    return rs.getString(1);
                }, owner, key).stream().findFirst().map(id -> get(owner, id)).orElse(null);
    }

    public Ticket get(String owner, String id) {
        return db.query("SELECT state,result_json FROM judge_jobs WHERE owner_key=? AND id=?",
                (rs, row) -> new Ticket(id, rs.getString(1),
                        rs.getString(2) == null ? null : json.readTree(rs.getString(2))), owner, id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    // A lost POST response must never force the browser to submit the code again.
    public Ticket findByRequest(String owner, String key) {
        return db.query("SELECT id FROM judge_jobs WHERE owner_key=? AND request_key=?",
                (rs, row) -> rs.getString(1), owner, key).stream().findFirst()
                .map(id -> get(owner, id))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public Ticket cancel(String owner, String id) {
        db.update("UPDATE judge_jobs SET state='CANCELLED'," + RELEASE
                + " WHERE id=? AND owner_key=? AND state IN ('RUNNING','QUEUED')", id, owner);
        return get(owner, id);
    }

    Lease claim() {
        return claim(() -> true);
    }

    Lease claim(java.util.function.BooleanSupplier live) {
        return tx.execute(status -> {
            var jobs = db.query("""
                    SELECT id,user_id,problem_id,learning_mode,snapshot FROM judge_jobs
                    WHERE state='QUEUED' AND ready_at<=UTC_TIMESTAMP(6) AND deadline>UTC_TIMESTAMP(6)
                    ORDER BY ready_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs, row) -> new Lease(rs.getString(1), UUID.randomUUID().toString(),
                    rs.getObject(2, Long.class), rs.getLong(3), rs.getString(4),
                    json.readValue(rs.getString(5), Snapshot.class)));
            if (jobs.isEmpty() || !live.getAsBoolean()) return null;
            Lease job = jobs.getFirst();
            db.update("""
                    UPDATE judge_jobs SET state='RUNNING', lease_token=?,
                    lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),
                    deadline=IF(started_at IS NULL,TIMESTAMPADD(SECOND,?,created_at),deadline),
                    started_at=COALESCE(started_at,UTC_TIMESTAMP(6)), attempts=attempts+1 WHERE id=?
                    """, job.token(), settings.leaseSeconds(), settings.jobSeconds(), job.id());
            return job;
        });
    }

    boolean renew(Lease job) {
        return db.update("UPDATE judge_jobs SET lease_until=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)) "
                + VALID, settings.leaseSeconds(), job.id(), job.token()) == 1;
    }

    void finish(Lease job, JudgeResult result) {
        // Concurrent first awards may deadlock in INSERT ... SELECT on experience.
        // Retry only a MySQL deadlock victim, never run user code again for this retry.
        for (int attempt = 1; ; attempt++) {
            try {
                persistResult(job, result);
                return;
            } catch (CannotAcquireLockException ex) {
                if (attempt >= 3 || !(ex.getMostSpecificCause() instanceof java.sql.SQLException sql)
                        || sql.getErrorCode() != 1213) throw ex;
            }
        }
    }

    private void persistResult(Lease job, JudgeResult result) {
        tx.executeWithoutResult(status -> {
            if (db.queryForList("SELECT id FROM judge_jobs " + VALID + " FOR UPDATE",
                    String.class, job.id(), job.token()).isEmpty()) return;
            // MySQL REPEATABLE READ fixes the snapshot at the first non-locking read.
            // Wait for competing XP writes before getProblem creates that snapshot.
            if (job.snapshot().submit() && "ACCEPTED".equals(result.status())) {
                db.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, job.user());
            }
            problems.getProblem(job.problem(), job.user());
            Object response = result;
            Long submissionId = null;
            if (job.snapshot().submit()) {
                var outcome = submissions.saveSubmission(job.user(), job.problem(), job.snapshot().language(),
                        job.snapshot().code(), result, job.mode());
                submissionId = outcome.submissionId();
                response = new SubmissionResult(result.status(), result.output(), result.passed(), result.total(),
                        outcome.reward(), outcome.rewardReason());
            }
            int count = db.update("UPDATE judge_jobs SET state='COMPLETED',result_json=?,submission_id=?,"
                    + RELEASE + VALID, json.writeValueAsString(response), submissionId, job.id(), job.token());
            if (count != 1) status.setRollbackOnly();
        });
    }

    void retry(Lease job, boolean busy) {
        db.update("UPDATE judge_jobs SET lease_until=UTC_TIMESTAMP(6),attempts=attempts-? " + VALID,
                busy ? 1 : 0, job.id(), job.token());
        recover();
    }

    void recover() {
        // Avoid locking the recovery index before the primary row (opposite of finish).
        db.queryForList("""
                SELECT id FROM judge_jobs
                WHERE (state IN ('RUNNING','QUEUED') AND deadline<=UTC_TIMESTAMP(6))
                   OR (state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6))
                """, String.class).forEach(this::recoverOne);
    }

    private void recoverOne(String id) {
        // Recheck after concurrent completion, cancellation or lease renewal.
        if (db.update("UPDATE judge_jobs SET state='TIMEOUT'," + RELEASE
                + " WHERE id=? AND state IN ('RUNNING','QUEUED') AND deadline<=UTC_TIMESTAMP(6)", id)>0) return;
        if (db.update("UPDATE judge_jobs SET state='FAILED'," + RELEASE
                + " WHERE id=? AND state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6) AND attempts>=?",
                id, settings.attempts())>0) return;
        db.update("""
                UPDATE judge_jobs SET state='QUEUED',lease_until=NULL,lease_token=NULL,
                    ready_at=TIMESTAMPADD(SECOND,1,UTC_TIMESTAMP(6))
                WHERE id=? AND state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6) AND attempts<?
                """, id, settings.attempts());
    }

    void purge() {
        db.update("DELETE FROM judge_jobs WHERE finished_at < UTC_TIMESTAMP(6) - INTERVAL 1 DAY LIMIT 500");
    }
}
