package com.aicoach.backend.service;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Starts a private container, never takes a datasource URL from the application. */
@EnabledIfEnvironmentVariable(named = "AICOACH_MYSQL_TESTS", matches = "1")
class AdminMySqlTest {
    private static final String DB_SECRET = UUID.randomUUID().toString();
    private static final String EMAIL = "test-admin@example.invalid";
    private static final String SECRET = "${literal}" + UUID.randomUUID();
    private static String container;
    private static String url;
    private DriverManagerDataSource source;
    private JdbcTemplate db;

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

    @BeforeAll static void start() throws Exception {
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

    @AfterAll static void stop() throws Exception {
        if (container != null && container.matches("[0-9a-f]{64}")) docker("stop", container);
    }

    private static DriverManagerDataSource dataSource(String schema) {
        return new DriverManagerDataSource(url + schema + "?allowPublicKeyRetrieval=true&connectTimeout=2000",
                "root", DB_SECRET);
    }

    @BeforeEach void newSchema() {
        String name = "qa_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(dataSource("mysql")).execute("CREATE DATABASE " + name);
        source = dataSource(name);
        db = new JdbcTemplate(source);
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(source).target(target).cleanDisabled(true).load();
    }

    private AdminBootstrapService app(String email, String password) {
        var env = new MockEnvironment().withProperty("AICOACH_ADMIN_BOOTSTRAP_ENABLED","true")
                .withProperty("AICOACH_ADMIN_EMAIL",email);
        return new AdminBootstrapService(new JdbcTemplate(source), env, () -> password);
    }

    private void insert(String email, String role) {
        db.update("INSERT INTO users(created_at,email,nickname,password_hash,role) VALUES(NOW(),?,'qa','disabled',?)",
                email,role);
    }

    private int admins() {
        return db.queryForObject("SELECT COUNT(*) FROM users WHERE role='ADMIN'", Integer.class);
    }

    @Test void freshInstallAndRedeploy() {
        assertEquals(3,flyway("3").migrate().migrationsExecuted);
        new AdminBootstrapService(db,new MockEnvironment().withProperty("AICOACH_ADMIN_EMAIL",EMAIL),
                () -> { throw new AssertionError("Disabled initialization read the secret"); }).run(null);
        assertEquals(0, admins());
        assertThrows(IllegalStateException.class, () -> app(EMAIL,null).run(null));
        assertThrows(IllegalStateException.class, () -> app("",SECRET).run(null));
        app(EMAIL, SECRET).run(null);
        assertEquals(1, admins());
        new AdminBootstrapService(db, new MockEnvironment().withProperty("AICOACH_ADMIN_EMAIL", EMAIL)
                .withProperty("AICOACH_ADMIN_BOOTSTRAP_ENABLED", "true"),
                () -> { throw new AssertionError("Redeployment read the secret"); }).run(null);
        app(EMAIL, UUID.randomUUID().toString()).run(null);
        assertThrows(IllegalStateException.class, () -> app("other@example.invalid",SECRET).run(null));
        assertTrue(new BCryptPasswordEncoder().matches(SECRET,
                db.queryForObject("SELECT password_hash FROM users WHERE role='ADMIN'",String.class)));
        assertThrows(DuplicateKeyException.class, () -> insert("another@example.invalid","ADMIN"));
        var check = assertThrows(UncategorizedSQLException.class, () -> insert("bad@example.invalid","admin"));
        assertEquals(3819, check.getSQLException().getErrorCode());
        insert("member@example.invalid","USER");
        assertThrows(DuplicateKeyException.class, () -> db.update("UPDATE users SET role='ADMIN' WHERE role='USER'"));
        assertEquals(1,admins());
    }

    @Test void startsConcurrentlyFromZero() throws Exception {
        flyway("3").migrate();
        var start = new CyclicBarrier(2);
        Callable<Void> task = () -> {
            var instance = app(EMAIL, SECRET);
            start.await(10,TimeUnit.SECONDS);
            instance.run(null);
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(task);
            var second = pool.submit(task);
            first.get(30,TimeUnit.SECONDS);
            second.get(30,TimeUnit.SECONDS);
        }
        assertEquals(1,admins());
    }

    @Test void existingUserIsNeverPromoted() {
        flyway("3").migrate();
        insert(EMAIL,"USER");
        assertThrows(IllegalStateException.class, () -> app(EMAIL.toUpperCase(java.util.Locale.ROOT),SECRET).run(null));
        assertEquals(0,admins());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM users WHERE role='USER' AND password_hash='disabled'",Integer.class));
    }

    @Test void baselineWithoutRole() throws Exception {
        String legacy = Files.readString(Path.of("src/main/resources/db/migration/V1__initial_schema.sql"))
                .replace("role VARCHAR(20) NOT NULL DEFAULT 'USER',", "");
        new ResourceDatabasePopulator(new ByteArrayResource(legacy.getBytes(StandardCharsets.UTF_8))).execute(source);
        db.update("INSERT INTO users(created_at,email,nickname,password_hash) VALUES(NOW(),?,'qa','disabled')", EMAIL);
        var flyway = flyway("3");
        flyway.baseline();
        assertEquals(2,flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertEquals("USER",db.queryForObject("SELECT role FROM users",String.class));
        assertEquals(0,flyway.migrate().migrationsExecuted);
    }

    @Test void existingAdminPreserved() {
        flyway("2").migrate();
        insert(EMAIL,"ADMIN");
        insert("member@example.invalid","USER");
        flyway("3").migrate();
        app(EMAIL,SECRET).run(null);
        assertEquals(1,admins());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM users WHERE password_hash='disabled'",Integer.class));
    }

    @Test void invalidExistingRoleStopsMigration() {
        flyway("2").migrate();
        insert(EMAIL,"user");
        assertThrows(FlywayException.class, () -> flyway("3").migrate());
        assertEquals("user",db.queryForObject("SELECT role FROM users",String.class));
    }

    @Test void multipleAdminsStopMigration() {
        flyway("2").migrate();
        insert(EMAIL,"ADMIN");
        insert("another@example.invalid","ADMIN");
        assertThrows(FlywayException.class, () -> flyway("3").migrate());
        assertEquals(2,admins());
    }
}
