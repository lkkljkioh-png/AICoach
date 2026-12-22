package com.aicoach.backend.service;

import com.aicoach.backend.BackendApplication;
import com.aicoach.backend.service.queue.ExecutionLookup;
import com.aicoach.backend.service.queue.JudgeQueue;
import com.aicoach.judge.LocalProtocol;
import com.aicoach.backend.service.AIProblemGenerationService.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@EnabledIfEnvironmentVariable(named="AICOACH_MYSQL_TESTS", matches="1")
class ProblemJobsMySqlTest extends IsolatedMySql {
    private final ObjectMapper json = new ObjectMapper();
    private final GenerateRequest request = new GenerateRequest("EASY","math");
    private final ProblemJobs.Payload input = new ProblemJobs.Payload(request, "test", List.of(), null);
    private final GeneratedProblem problem = new GeneratedProblem("sample","EASY","math",5,"test","1","1","hint","ok",
            Map.of("Python","ok","Java","ok","JavaScript","ok","C","ok","C++","ok"),
            IntStream.rangeClosed(1,5).mapToObj(i -> new TestCase(""+i,""+i)).toList());
    private final ProblemJobs.Payload save = new ProblemJobs.Payload(null,null,List.of(),problem);
    private final JudgeService.JudgeResult pass = new JudgeService.JudgeResult("ACCEPTED","",1,1);
    private ConfigurableApplicationContext app;
    private JdbcTemplate db;
    private ProblemJobs jobs;
    private MockRestServiceServer server;
    private String schema;

    private void connect() {
        var source = dataSource(schema);
        app = new SpringApplicationBuilder(BackendApplication.class).web(WebApplicationType.NONE)
                .initializers(ctx -> TestPropertyValues.of(
                        "spring.datasource.url=" + source.getUrl(), "spring.datasource.username=root",
                        "spring.datasource.password=" + DB_SECRET, "spring.flyway.enabled=false",
                        "aicoach.queue.enabled=false", "AICOACH_ADMIN_BOOTSTRAP_ENABLED=false").applyTo(ctx)).run();
        db = app.getBean(JdbcTemplate.class);
        var ai = new AIProblemGenerationService();
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(ai, "client", builder.build());
        ReflectionTestUtils.setField(ai, "apiKey", "mock");
        ReflectionTestUtils.setField(ai, "model", "mock");
        jobs = new ProblemJobs(db, app.getBean(TransactionTemplate.class), json, ai,
                app.getBean(AIProblemStorageService.class), app.getBean(PersonalizedProblemService.class),
                app.getBean(AIRateLimitService.class));
    }

    @BeforeEach void init() {
        schema = "jobs" + UUID.randomUUID().toString().replace("-","");
        new JdbcTemplate(dataSource("mysql")).execute("CREATE DATABASE " + schema);
        Flyway.configure().dataSource(dataSource(schema)).locations("classpath:db/migration","classpath:db/judge-queue")
                .load().migrate();
        connect();
        for (int id=1;id<=12;id++) db.update("""
                INSERT INTO users(id,created_at,email,nickname,password_hash,role) VALUES(?,NOW(),?,?,'x',?)
                """,id,id+"@example.invalid","test"+id,id==1?"ADMIN":"USER");
    }

    @AfterEach void close() { if (app!=null) app.close(); }

    private void mockSuccess() {
        String body = json.writeValueAsString(Map.of("steps",List.of(Map.of("type","model_output","content",
                List.of(Map.of("type","text","text",json.writeValueAsString(problem)))))));
        server.expect(anything()).andExpect(r -> assertFalse(TransactionSynchronizationManager.isActualTransactionActive()))
                .andRespond(withSuccess(body,MediaType.APPLICATION_JSON));
    }

    private void validateAll() {
        for (int i=0;i<25;i++) {
            var lease = jobs.claim(false);
            assertEquals(AIProblemGenerationService.SUPPORTED_LANGUAGES.get(i/5), lease.snapshot().language());
            assertEquals(""+(i%5+1),lease.snapshot().tests().getFirst().input());
            jobs.finish(lease,pass);
            jobs.finish(lease,pass);
        }
    }

    @Test void twoMockRequestsInFlightLeaveOtherGeneratorsQueued() throws Exception {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(4);
        String body = json.writeValueAsString(Map.of("steps",List.of(Map.of("type","model_output","content",
                List.of(Map.of("type","text","text",json.writeValueAsString(problem)))))));
        server.expect(org.springframework.test.web.client.ExpectedCount.times(6), anything()).andRespond(r -> {
            entered.countDown();
            try {
                assertTrue(release.await(15,TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            return withSuccess(body,MediaType.APPLICATION_JSON).createResponse(r);
        });
        for (int i=2;i<=7;i++) jobs.enqueue(i,false,"parallel","GENERATE",request,input);
        try (var pool=Executors.newFixedThreadPool(6)) {
            var futures=new ArrayList<Future<?>>();
            for (int i=0;i<6;i++) futures.add(pool.submit(() -> {
                jobs.generateNext();
                finished.countDown();
            }));
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                assertTrue(finished.await(10,TimeUnit.SECONDS));
                assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE state='GENERATING'",Integer.class));
                assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE state='QUEUED'",Integer.class));
            } finally {
                release.countDown();
            }
            for (var future:futures) future.get(15,TimeUnit.SECONDS);
        }
        for (int i=0;i<4;i++) jobs.generateNext();
        server.verify();
        assertEquals(6,db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE state='WAITING' AND lease_token IS NULL",Integer.class));
        assertNull(jobs.claim(false, () -> false));
        assertEquals(6,db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE state='WAITING' AND attempts=0",Integer.class));
    }

    @Test void generatedPersonalAndAdminWithRestartAndReplay() throws Exception {
        mockSuccess();
        mockSuccess();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> jobs.enqueue(1,true,"preview","PREVIEW",request,input));
            var b = pool.submit(() -> jobs.enqueue(2,false,"personal","GENERATE",request,input));
            assertEquals("QUEUED",a.get().jobStatus());
            assertEquals("QUEUED",b.get().jobStatus());
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(jobs::generateNext);
            var second = pool.submit(jobs::generateNext);
            first.get();
            second.get();
        }
        server.verify();
        assertTrue(jobs.get(1,true,"preview").result().has("referenceSolutions"));
        validateAll();
        assertEquals("VERIFIED",jobs.get(2,false,"personal").jobStatus());
        app.close();
        connect();
        jobs.recover();
        var ticket = jobs.get(2,false,"personal");
        assertEquals("COMPLETED",ticket.jobStatus());
        assertFalse(ticket.result().toString().contains("referenceSolutions"));
        assertFalse(ticket.result().toString().contains("testCases"));
        long id = ticket.result().path("savedProblem").path("problemId").asLong();
        var storage = app.getBean(AIProblemStorageService.class);
        assertThrows(ResponseStatusException.class, () -> storage.publishProblem(id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM personal_problem_owners",Integer.class));
        jobs.enqueue(1,true,"save","SAVE",problem,save);
        validateAll();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(jobs::saveNext);
            var second = pool.submit(jobs::saveNext);
            first.get();
            second.get();
        }
        var saved = jobs.enqueue(1,true,"save","SAVE",problem,save);
        assertEquals("COMPLETED",saved.jobStatus());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM problems WHERE published=false",Integer.class));
        assertEquals(10,db.queryForObject("SELECT COUNT(*) FROM problem_test_cases",Integer.class));
        assertTrue(storage.publishProblem(saved.result().path("problemId").asLong()).published());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM experience",Integer.class));
    }

    @Test void expiredLeasePartialFailureAndCancelRace() throws Exception {
        jobs.enqueue(2,false,"bad","SAVE",problem,save);
        var stale = jobs.claim(false);
        db.update("UPDATE problem_jobs SET lease_until=UTC_TIMESTAMP(6) WHERE id=?",stale.id());
        jobs.recover();
        db.update("UPDATE problem_jobs SET ready_at=UTC_TIMESTAMP(6) WHERE id=?",stale.id());
        var next = jobs.claim(false);
        jobs.finish(stale,pass);
        assertEquals(0,jobs.get(2,false,"bad").passed());
        jobs.finish(next,pass);
        for (int i=1;i<5;i++) jobs.finish(jobs.claim(false),pass);
        jobs.finish(jobs.claim(false), new JudgeService.JudgeResult("WRONG_ANSWER","internal",0,1));
        assertEquals("FAILED",jobs.get(2,false,"bad").jobStatus());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM problems",Integer.class));
        jobs.enqueue(2,false,"race","SAVE",problem,save);
        validateAll();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var cancel = pool.submit(() -> jobs.cancel(2,false,"race"));
            var finish = pool.submit(jobs::saveNext);
            finish.get();
            var result = cancel.get().jobStatus();
            assertTrue(Set.of("COMPLETED","CANCELLED").contains(result));
            assertEquals(result.equals("COMPLETED")?1:0,db.queryForObject("SELECT COUNT(*) FROM problems",Integer.class));
        }
    }

    @Test void geminiQuotaAndTimeout() {
        server.expect(anything()).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(anything()).andRespond(withException(new SocketTimeoutException("sensitive")));
        for (String key : List.of("quota","timeout")) {
            jobs.enqueue(2,false,key,"GENERATE",request,input);
            jobs.generateNext();
            var job = jobs.get(2,false,key);
            assertEquals("FAILED",job.jobStatus());
            assertFalse(job.message().contains("sensitive"));
        }
        server.verify();
        assertEquals(429,assertThrows(ResponseStatusException.class,
                () -> jobs.enqueue(2,false,"limit","GENERATE",request,input)).getStatusCode().value());
    }

    @Test void capacityAndQuotaAtCommit() {
        for (int i=2;i<=11;i++) jobs.enqueue(i,false,"x","SAVE",problem,save);
        assertEquals(429,assertThrows(ResponseStatusException.class,
                () -> jobs.enqueue(2,false,"y","SAVE",problem,save)).getStatusCode().value());
        assertEquals(503,assertThrows(ResponseStatusException.class,
                () -> jobs.enqueue(12,false,"x","SAVE",problem,save)).getStatusCode().value());
        for (int i=3;i<=11;i++) jobs.cancel(i,false,"x");
        validateAll();
        for (int i=1;i<=30;i++) db.update("INSERT INTO personal_problem_owners VALUES (?,false,2)",i);
        jobs.recover();
        assertEquals("FAILED",jobs.get(2,false,"x").jobStatus());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM problems",Integer.class));
    }

    @Test void rollbackDuringOwnerInsertThenResumeWithoutRegrading() {
        jobs.enqueue(2,false,"rollback","SAVE",problem,save);
        validateAll();
        db.execute("""
                CREATE TRIGGER reject_insert BEFORE INSERT ON personal_problem_owners
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated write failure'
                """);
        assertThrows(RuntimeException.class, jobs::saveNext);
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM problems", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM problem_test_cases", Integer.class));
        assertEquals("VERIFIED", jobs.get(2,false,"rollback").jobStatus());
        assertEquals(1, db.queryForObject("SELECT attempts FROM problem_jobs", Integer.class));
        db.execute("DROP TRIGGER reject_insert");
        db.update("UPDATE problem_jobs SET ready_at=UTC_TIMESTAMP(6)");
        jobs.recover();
        assertEquals("COMPLETED", jobs.get(2,false,"rollback").jobStatus());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM personal_problem_owners", Integer.class));
    }

    @Test void concurrentReplayBoundedRetriesAndDeadline() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            var start = new CyclicBarrier(4);
            var calls = IntStream.range(0,4).mapToObj(i -> pool.submit(() -> {
                start.await(5,TimeUnit.SECONDS);
                return jobs.enqueue(2,false,"same","SAVE",problem,save).jobId();
            })).toList();
            var ids = new HashSet<String>();
            for (var call : calls) ids.add(call.get(10,TimeUnit.SECONDS));
            assertEquals(1,ids.size());
        }
        assertEquals(409,assertThrows(ResponseStatusException.class,
                () -> jobs.enqueue(2,false,"same","GENERATE",request,input)).getStatusCode().value());
        for (int i=0;i<3;i++) {
            jobs.retry(jobs.claim(false));
            jobs.recover();
            db.update("UPDATE problem_jobs SET ready_at=UTC_TIMESTAMP(6)");
        }
        assertEquals("FAILED",jobs.get(2,false,"same").jobStatus());
        jobs.enqueue(2,false,"expire","SAVE",problem,save);
        var lease = jobs.claim(false);
        db.update("UPDATE problem_jobs SET deadline=UTC_TIMESTAMP(6) WHERE id=?",lease.id());
        jobs.finish(lease,pass);
        jobs.recover();
        assertEquals("TIMEOUT",jobs.get(2,false,"expire").jobStatus());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM problem_jobs WHERE payload IS NOT NULL",Integer.class));
    }

    @Test void cancellationRevokesValidationProbeAndFencesDelayedGeneration() {
        String body = json.writeValueAsString(Map.of("steps",List.of(Map.of("type","model_output","content",
                List.of(Map.of("type","text","text",json.writeValueAsString(problem)))))));
        server.expect(anything()).andRespond(request -> {
            assertEquals("GENERATING",jobs.get(2,false,"late").jobStatus());
            jobs.cancel(2,false,"late");
            return withSuccess(body,MediaType.APPLICATION_JSON).createResponse(request);
        });
        jobs.enqueue(2,false,"late","GENERATE",request,input);
        jobs.generateNext();
        server.verify();
        assertEquals("CANCELLED",jobs.get(2,false,"late").jobStatus());
        assertNull(jobs.claim(false));
        jobs.enqueue(2,false,"validation","SAVE",problem,save);
        var lease = jobs.claim(false);
        var lookup = new ExecutionLookup(db);
        var execution = new LocalProtocol.Job("VALIDATE",lease.id(),JudgeQueue.hash(lease.token()));
        assertEquals(LocalProtocol.State.ACTIVE,lookup.state(execution));
        jobs.cancel(2,false,"validation");
        assertEquals(LocalProtocol.State.STALE,lookup.state(execution));
        jobs.finish(lease,pass);
        assertEquals("CANCELLED",jobs.get(2,false,"validation").jobStatus());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM problems",Integer.class));
    }
}
