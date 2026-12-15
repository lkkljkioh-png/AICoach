-- =====================================================
-- AICoach Database Migration V1
-- Initial Database Schema
-- MySQL 8.0
-- =====================================================


-- =====================================================
-- 1. Users
-- =====================================================

CREATE TABLE users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    created_at DATETIME(6) NOT NULL,
    email VARCHAR(255) NOT NULL,
    nickname VARCHAR(30) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'USER',

    PRIMARY KEY (id),

    UNIQUE KEY UK6dotkott2kjsp8vw4d0m25fb7 (email)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 2. Problems
-- =====================================================

CREATE TABLE problems (
    id BIGINT NOT NULL AUTO_INCREMENT,
    category VARCHAR(100) NOT NULL,
    description TEXT NOT NULL,
    hint TEXT,
    example_input TEXT,
    level VARCHAR(20) NOT NULL,
    example_output TEXT,
    published BIT(1) NOT NULL,
    estimated_time INT NOT NULL,
    title VARCHAR(200) NOT NULL,

    PRIMARY KEY (id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 3. Problem Test Cases
-- =====================================================

CREATE TABLE problem_test_cases (
    id BIGINT NOT NULL AUTO_INCREMENT,
    expected_output TEXT NOT NULL,
    problem_id BIGINT NOT NULL,
    test_input TEXT,

    PRIMARY KEY (id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 4. Submissions
-- =====================================================

CREATE TABLE submissions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    code TEXT NOT NULL,
    language VARCHAR(30) NOT NULL,
    learning_mode VARCHAR(20) NOT NULL,
    passed INT NOT NULL,
    problem_id BIGINT NOT NULL,
    status VARCHAR(30) NOT NULL,
    submitted_at DATETIME(6) NOT NULL,
    total INT NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (id),

    KEY idx_submissions_user_id (user_id),
    KEY idx_submissions_problem_id (problem_id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 5. Personal Problem Owners
-- =====================================================

CREATE TABLE personal_problem_owners (
    problem_id BIGINT NOT NULL,
    archived BIT(1) NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (problem_id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 6. AI Coding Sessions
-- =====================================================

CREATE TABLE ai_coding_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    action_type VARCHAR(20) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    instruction VARCHAR(2000) NOT NULL,
    language VARCHAR(30) NOT NULL,
    original_code TEXT NOT NULL,
    problem_id BIGINT NOT NULL,
    revised_code TEXT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 7. AI Learning Plans
-- =====================================================

CREATE TABLE ai_learning_plans (
    id BIGINT NOT NULL AUTO_INCREMENT,
    content LONGTEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (id),

    KEY idx_ai_plan_user (user_id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 8. Code Drafts
-- =====================================================

CREATE TABLE code_drafts (
    id BIGINT NOT NULL AUTO_INCREMENT,
    code TEXT NOT NULL,
    language VARCHAR(30) NOT NULL,
    problem_id BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_code_drafts_user_problem_language (
        user_id,
        problem_id,
        language
    )

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 9. Learning Plans
-- =====================================================

CREATE TABLE learning_plans (
    id BIGINT NOT NULL AUTO_INCREMENT,
    created_at DATETIME(6) NOT NULL,
    plan_date DATE NOT NULL,
    target_count INT NOT NULL,
    title VARCHAR(150) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    user_id BIGINT NOT NULL,

    PRIMARY KEY (id),

    UNIQUE KEY uk_learning_plan_user_date (
        user_id,
        plan_date
    )

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_unicode_ci;


-- =====================================================
-- 10. Q&A Questions
-- =====================================================

CREATE TABLE qa_questions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    title VARCHAR(150) NOT NULL,
    content TEXT NOT NULL,
    language VARCHAR(30) NOT NULL DEFAULT 'GENERAL',
    code MEDIUMTEXT,
    solved TINYINT(1) NOT NULL DEFAULT 0,
    view_count INT NOT NULL DEFAULT 0,

    created_at DATETIME NOT NULL
        DEFAULT CURRENT_TIMESTAMP,

    updated_at DATETIME NOT NULL
        DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,

    PRIMARY KEY (id),

    KEY idx_qa_language (language),
    KEY idx_qa_created_at (created_at),
    KEY qa_questions_ibfk_1 (user_id),

    CONSTRAINT qa_questions_ibfk_1
        FOREIGN KEY (user_id)
        REFERENCES users (id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_0900_ai_ci;


-- =====================================================
-- 11. Q&A Answers
-- =====================================================

CREATE TABLE qa_answers (
    id BIGINT NOT NULL AUTO_INCREMENT,
    question_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    content TEXT NOT NULL,

    accepted TINYINT(1) NOT NULL DEFAULT 0,

    created_at DATETIME NOT NULL
        DEFAULT CURRENT_TIMESTAMP,

    updated_at DATETIME NOT NULL
        DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP,

    PRIMARY KEY (id),

    KEY qa_answers_ibfk_1 (question_id),
    KEY qa_answers_ibfk_2 (user_id),

    CONSTRAINT qa_answers_ibfk_1
        FOREIGN KEY (question_id)
        REFERENCES qa_questions (id)
        ON DELETE CASCADE,

    CONSTRAINT qa_answers_ibfk_2
        FOREIGN KEY (user_id)
        REFERENCES users (id)

) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_0900_ai_ci;