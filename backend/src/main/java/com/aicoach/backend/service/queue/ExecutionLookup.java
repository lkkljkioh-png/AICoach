package com.aicoach.backend.service.queue;

import com.aicoach.judge.LocalProtocol.Job;
import com.aicoach.judge.LocalProtocol.State;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="aicoach.queue.enabled", havingValue="true")
public class ExecutionLookup {
    private final JdbcTemplate db;

    public ExecutionLookup(JdbcTemplate db) { this.db = db; }

    public State state(Job job) {
        if ("DIRECT".equals(job.kind())) return State.UNKNOWN;
        boolean validation = "VALIDATE".equals(job.kind());
        String sql = validation ? """
                SELECT state='VALIDATING' AND lease_until>UTC_TIMESTAMP(6)
                    AND deadline>UTC_TIMESTAMP(6),lease_token FROM problem_jobs WHERE id=?
                """ : """
                SELECT state='RUNNING' AND lease_until>UTC_TIMESTAMP(6)
                    AND deadline>UTC_TIMESTAMP(6),lease_token FROM judge_jobs WHERE id=? AND kind=?
                """;
        // A missing row (including a misrouted probe) does not authorize cancellation.
        return db.query(sql, (rs, n) -> rs.getBoolean(1) && rs.getString(2) != null
                && JudgeQueue.hash(rs.getString(2)).equals(job.lease()) ? State.ACTIVE : State.STALE,
                validation ? new Object[]{job.id()} : new Object[]{job.id(),job.kind()})
                .stream().findFirst().orElse(State.UNKNOWN);
    }
}
