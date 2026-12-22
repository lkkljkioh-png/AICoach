package com.aicoach.backend;

import com.aicoach.judge.LocalProtocol;
import com.aicoach.backend.service.GeminiBudget;
import org.springframework.core.env.Environment;

final class Production {
    static void validate(Environment env) {
        for (String key : new String[]{"SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
                "DB_PASSWORD", "MIGRATION_USER", "MIGRATION_PASSWORD", "GEMINI_API_KEY",
                "AICOACH_ADMIN_EMAIL", "AICOACH_WORKER_KEY", "AICOACH_FRONTEND_ORIGIN"}) {
            if (env.getProperty(key, "").isBlank()) throw new IllegalStateException("Missing " + key);
        }
        String user = env.getProperty("SPRING_DATASOURCE_USERNAME");
        String origin = env.getProperty("AICOACH_FRONTEND_ORIGIN");
        if (env.getActiveProfiles().length != 1 || user.equalsIgnoreCase("root")
                || user.equalsIgnoreCase(env.getProperty("MIGRATION_USER"))
                || env.getProperty("DB_PASSWORD").equals(env.getProperty("MIGRATION_PASSWORD"))
                || !origin.matches("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?")
                || !origin.equals(env.getProperty("aicoach.security.allowed-origins"))
                || !env.getProperty("aicoach.security.require-origin", Boolean.class, false)
                || !env.getProperty("aicoach.queue.enabled", Boolean.class, false))
            throw new IllegalStateException("Unsafe production configuration");
        new LocalProtocol(env.getProperty("AICOACH_WORKER_KEY"));
        GeminiBudget.INSTANCE.configure(env.getProperty("AI_DAILY_LIMIT", Integer.class, 100));
    }
}
