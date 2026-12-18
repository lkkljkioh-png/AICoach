-- Opt-in location. No writes to existing application tables.
CREATE TABLE judge_jobs (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NULL,
    request_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    problem_id BIGINT NOT NULL,
    kind ENUM('RUN','SUBMIT') NOT NULL,
    learning_mode VARCHAR(16) NOT NULL,
    snapshot JSON NULL,
    state ENUM('QUEUED','RUNNING','COMPLETED','FAILED','TIMEOUT','CANCELLED') NOT NULL,
    active_slot SMALLINT UNSIGNED NULL,
    owner_slot SMALLINT UNSIGNED NULL,
    attempts SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    ready_at DATETIME(6) NOT NULL,
    started_at DATETIME(6) NULL,
    deadline DATETIME(6) NOT NULL,
    finished_at DATETIME(6) NULL,
    result_json JSON NULL,
    submission_id BIGINT NULL,
    UNIQUE KEY uq_judge_request (owner_key, request_key),
    UNIQUE KEY uq_judge_slot (active_slot),
    UNIQUE KEY uq_judge_owner_slot (owner_key, owner_slot),
    UNIQUE KEY uq_judge_submission (submission_id),
    KEY idx_judge_ready (state, ready_at, id),
    KEY idx_judge_recover (state, lease_until),
    KEY idx_judge_expire (state, deadline),
    KEY idx_judge_retention (finished_at),
    CONSTRAINT chk_judge_submit CHECK (kind <> 'SUBMIT' OR user_id IS NOT NULL),
    CONSTRAINT chk_judge_lease CHECK (
        (state='RUNNING' AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (state<>'RUNNING' AND lease_token IS NULL AND lease_until IS NULL)
    ),
    CONSTRAINT chk_judge_active CHECK (
        (state IN ('QUEUED','RUNNING') AND snapshot IS NOT NULL AND active_slot IS NOT NULL
            AND owner_slot IS NOT NULL AND finished_at IS NULL)
        OR (state NOT IN ('QUEUED','RUNNING') AND snapshot IS NULL AND active_slot IS NULL
            AND owner_slot IS NULL AND finished_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
