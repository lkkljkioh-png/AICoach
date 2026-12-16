package com.aicoach.backend.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.function.Supplier;

@Component
public final class AdminBootstrapService implements ApplicationRunner {
    private final JdbcTemplate db;
    private final Environment env;

    private final Supplier<String> initialPassword;

    @Autowired
    public AdminBootstrapService(JdbcTemplate db, Environment env) {
        // Treat the password as opaque, including any Spring placeholder syntax.
        this(db, env, () -> System.getenv("AICOACH_ADMIN_INITIAL_PASSWORD"));
    }

    AdminBootstrapService(JdbcTemplate db, Environment env, Supplier<String> initialPassword) {
        this.initialPassword = initialPassword;
        this.db = db;
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean enabled = "true".equalsIgnoreCase(env.getProperty("AICOACH_ADMIN_BOOTSTRAP_ENABLED", "false"));
        String email = AuthService.normalizeEmail(env.getProperty("AICOACH_ADMIN_EMAIL"));
        if ((enabled || env.acceptsProfiles(Profiles.of("prod")) || !email.isEmpty())
                && !AuthService.validEmail(email)) {
            throw new IllegalStateException("A valid reserved administrator email is required");
        }
        if (!enabled) return;
        if (db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name='users'
                AND index_name='uq_users_single_admin' AND non_unique=0 AND expression IS NOT NULL
                AND EXISTS (SELECT 1 FROM information_schema.table_constraints
                            WHERE table_schema=DATABASE() AND table_name='users'
                              AND constraint_type='CHECK' AND constraint_name='chk_users_role' AND enforced='YES')
                """, Integer.class) != 1) {
            throw new IllegalStateException("Administrator bootstrap requires Flyway V3");
        }
        if (alreadyCreated(email)) return;

        // Read the secret only for a new account. Do not bind it to a logged configuration object.
        String secret = initialPassword.get();
        if (secret == null || secret.isBlank() || secret.length() < 12
                || secret.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Initial administrator secret must be at least 12 characters and at most 72 bytes");
        }
        String hash = new BCryptPasswordEncoder(12).encode(secret);
        try {
            db.update("""
                    INSERT INTO users(email,password_hash,nickname,role,created_at)
                    VALUES (?,?,'관리자','ADMIN',?)
                    """, email, hash, LocalDateTime.now());
        } catch (DuplicateKeyException conflict) {
            // Autocommit: reload the winner in a new snapshot. Never update an existing account.
            if (!alreadyCreated(email)) throw new IllegalStateException("Administrator creation conflict");
        }
    }

    private boolean alreadyCreated(String email) {
        var admins = db.queryForList("SELECT email FROM users WHERE role='ADMIN' LIMIT 2", String.class);
        if (admins.size() == 1 && email.equalsIgnoreCase(admins.getFirst())) return true;
        if (!admins.isEmpty()) throw new IllegalStateException("Administrator configuration mismatch");
        if (Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE email=? AND role='USER')", Boolean.class, email))) {
            throw new IllegalStateException("Reserved email belongs to a regular account");
        }
        return false;
    }
}
