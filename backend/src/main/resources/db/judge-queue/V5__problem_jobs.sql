CREATE TABLE problem_jobs (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    user_id BIGINT NOT NULL,
    admin_job BOOLEAN NOT NULL,
    request_key VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    kind ENUM('PREVIEW','GENERATE','SAVE') NOT NULL,
    state ENUM('QUEUED','GENERATING','WAITING','VALIDATING','VERIFIED',
               'COMPLETED','FAILED','CANCELLED','TIMEOUT') NOT NULL,
    payload JSON,
    passed TINYINT UNSIGNED NOT NULL DEFAULT 0,
    attempts TINYINT UNSIGNED NOT NULL DEFAULT 0,
    lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    lease_until DATETIME(6),
    ready_at DATETIME(6) NOT NULL,
    deadline DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    result_json JSON,
    error_message VARCHAR(200),
    active_user BIGINT GENERATED ALWAYS AS (IF(finished_at IS NULL,user_id,NULL)) STORED,
    UNIQUE KEY uq_problem_active (active_user),
    UNIQUE KEY uq_problem_request (user_id,admin_job,request_key),
    KEY idx_problem_ready (state,ready_at,id),
    KEY idx_problem_finished (finished_at),
    CHECK (passed <= 25 AND (state <> 'VERIFIED' OR passed=25)),
    CHECK ((state IN ('GENERATING','VALIDATING') AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (state NOT IN ('GENERATING','VALIDATING') AND lease_token IS NULL AND lease_until IS NULL)),
    CHECK ((state IN ('COMPLETED','FAILED','CANCELLED','TIMEOUT') AND finished_at IS NOT NULL AND payload IS NULL)
        OR (state IN ('QUEUED','GENERATING','WAITING','VALIDATING','VERIFIED') AND finished_at IS NULL AND payload IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Serialize only short admission / dispatch decisions, across API replicas.
CREATE TABLE problem_job_limits (lane CHAR(12) PRIMARY KEY) ENGINE=InnoDB;
INSERT INTO problem_job_limits VALUES ('admit'),('generate'),('validate');
