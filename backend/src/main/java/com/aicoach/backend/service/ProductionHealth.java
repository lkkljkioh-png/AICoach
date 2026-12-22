package com.aicoach.backend.service;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.management.ManagementFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@org.springframework.scheduling.annotation.EnableScheduling
@RestController
@Profile("prod")
class ProductionHealth {
    private final JdbcTemplate db;
    ProductionHealth(JdbcTemplate db) { this.db = db; }

    @GetMapping("/internal/ready")
    void ready() {
        db.queryForObject("SELECT 1", Integer.class);
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
    void sample() {
        var pool = ((HikariDataSource) db.getDataSource()).getHikariPoolMXBean();
        var gc = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
        var ai = GeminiBudget.INSTANCE;
        System.out.printf("metrics heap=%d gcMs=%d active=%d waiting=%d attempts=%d errors=%d%n",
                ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), gc,
                pool.getActiveConnections(), pool.getThreadsAwaitingConnection(),
                ai.calls.sum(), ai.failures.sum());
    }
}
