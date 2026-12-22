package com.aicoach.backend.service;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

public abstract class IsolatedMySql {
    protected static final String DB_SECRET = UUID.randomUUID().toString();
    private static String container, url;
    private static String docker(String... args) throws Exception {
        var command = new java.util.ArrayList<>(java.util.List.of("docker"));
        command.addAll(java.util.List.of(args));
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("MYSQL_ROOT_PASSWORD", DB_SECRET);
        var process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0)
            throw new IllegalStateException("Isolated Docker test command failed");
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
    }

    @BeforeAll protected static void start() throws Exception {
        container = docker("run","--rm","--pull=never","-d","-e","MYSQL_ROOT_PASSWORD",
                "--tmpfs","/var/lib/mysql:rw,size=1g","--memory=1536m","-p","127.0.0.1::3306","1".equals(System.getenv("AICOACH_MYSQL_84")) ? "mysql:8.4" : "mysql:8.0");
        assertTrue(container.matches("[0-9a-f]{64}"));
        String host = docker("port", container, "3306/tcp");
        assertTrue(host.matches("127[.]0[.]0[.]1:[0-9]+"));
        url = "jdbc:mysql://" + host + "/";
        for (int i = 0; i < 60; i++) {
            try (var ignored = dataSource("mysql").getConnection()) { return; }
            catch (java.sql.SQLException ex) { Thread.sleep(500); }
        }
        fail("Temporary MySQL was not ready");
    }

    @AfterAll protected static void stop() throws Exception {
        if (container != null && container.matches("[0-9a-f]{64}")) docker("stop", container);
    }

    protected static DriverManagerDataSource dataSource(String schema) {
        return new DriverManagerDataSource(url + schema + "?allowPublicKeyRetrieval=true&connectTimeout=2000",
                "root", DB_SECRET);
    }
}
