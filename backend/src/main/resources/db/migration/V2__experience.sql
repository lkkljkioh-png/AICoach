CREATE TABLE experience (
    user_id BIGINT NOT NULL,
    problem_id BIGINT NOT NULL,
    submission_id BIGINT NOT NULL UNIQUE,
    xp INT NOT NULL CHECK (xp IN (10,20,40)),
    earned_at DATETIME(6) NOT NULL,
    reason VARCHAR(40) NOT NULL DEFAULT 'FIRST_PUBLIC_ACCEPTED',
    PRIMARY KEY (user_id, problem_id),
    INDEX idx_earned_user (earned_at, user_id)
) ENGINE=InnoDB;
CREATE INDEX idx_first_solution ON submissions(user_id, problem_id, status, submitted_at, id);
