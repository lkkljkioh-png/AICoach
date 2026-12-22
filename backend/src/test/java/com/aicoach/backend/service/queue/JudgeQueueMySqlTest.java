package com.aicoach.backend.service.queue;

import com.aicoach.backend.BackendApplication;
import com.aicoach.backend.service.*;
import com.aicoach.judge.LocalProtocol;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "AICOACH_MYSQL_TESTS", matches = "1")
class JudgeQueueMySqlTest extends IsolatedMySql {
    @Test void upgradeClaimRecoveryAndExactlyOneSubmission() throws Exception {
        new JdbcTemplate(dataSource("mysql")).execute("CREATE DATABASE queue_test");
        var source = dataSource("queue_test");
        var db = new JdbcTemplate(source);
        assertEquals(3, Flyway.configure().dataSource(source).target("3").load().migrate().migrationsExecuted);
        db.update("""
                INSERT INTO users(id,created_at,email,nickname,password_hash)
                VALUES(1,NOW(),'student@example.invalid','student','x')
                """);
        db.update("""
                INSERT INTO problems(id,category,description,level,published,estimated_time,title,example_input)
                VALUES (1,'math','test','EASY',true,1,'a','1')
                """);
        db.update("INSERT INTO problem_test_cases(problem_id,test_input,expected_output) VALUES (1,'1','1')");
        db.update("""
                INSERT INTO submissions(code,language,passed,problem_id,status,submitted_at,total,user_id,learning_mode)
                VALUES('old','Python',1,2,'ACCEPTED',NOW(),1,1,'DIRECT')
                """);
        db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES(1,2,1,10,NOW())");
        var tables = List.of("users","problems","problem_test_cases","submissions","experience");
        var before = tables.stream().map(t -> db.queryForList("SELECT * FROM " + t)).toList();
        var migration = Flyway.configure().dataSource(source)
                .locations("classpath:db/migration","classpath:db/judge-queue").load();
        assertEquals(2, migration.migrate().migrationsExecuted);
        assertEquals(0, migration.migrate().migrationsExecuted);
        assertEquals(before, tables.stream().map(t -> db.queryForList("SELECT * FROM " + t)).toList());

        try (var app = new SpringApplicationBuilder(BackendApplication.class).web(WebApplicationType.NONE)
                .initializers(ctx -> TestPropertyValues.of(
                        "spring.datasource.url=" + source.getUrl(), "spring.datasource.username=root",
                        "spring.datasource.password=" + DB_SECRET, "spring.flyway.enabled=false",
                        "aicoach.queue.enabled=false", "AICOACH_ADMIN_BOOTSTRAP_ENABLED=false").applyTo(ctx))
                .run()) {
            var judge = app.getBean(JudgeService.class);
            var queue = new JudgeQueue(app.getBean(JdbcTemplate.class), app.getBean(TransactionTemplate.class),
                    new QueueSettings(19126, 3, 2, 120, 600, 45, 3), judge,
                    app.getBean(SubmissionService.class), app.getBean(ProblemService.class), new ObjectMapper());
            String owner = "u:1";
            Callable<JudgeQueue.Ticket> submit = () -> queue.enqueue(owner, 1L, "same", 1, "Python", "print(1)", "DIRECT", true);
            var ids = race(submit).stream().map(JudgeQueue.Ticket::jobId).distinct().toList();
            assertEquals(1, ids.size());
            String id = ids.getFirst();
            assertEquals(id, queue.findByRequest(owner, "same").jobId());
            assertEquals(404, assertThrows(ResponseStatusException.class, () ->
                    queue.findByRequest("u:2", "same")).getStatusCode().value());
            assertEquals(404, assertThrows(ResponseStatusException.class, () -> queue.get("u:2", id)).getStatusCode().value());
            assertEquals(404, assertThrows(ResponseStatusException.class, () -> queue.cancel("u:2", id)).getStatusCode().value());
            assertEquals(409, assertThrows(ResponseStatusException.class, () ->
                    queue.enqueue(owner, 1L, "same", 1, "Python", "print(2)", "DIRECT", true)).getStatusCode().value());
            db.update("UPDATE problem_test_cases SET test_input='2',expected_output='2' WHERE problem_id=1");
            assertNull(queue.claim(() -> false));
            assertEquals(0, db.queryForObject("SELECT attempts FROM judge_jobs WHERE id=?", Integer.class, id));
            var claims = race(queue::claim).stream().filter(Objects::nonNull).toList();
            assertEquals(1, claims.size());
            var first = claims.getFirst();
            var lookup = new ExecutionLookup(db);
            var older = new LocalProtocol.Job("SUBMIT",id,JudgeQueue.hash(first.token()));
            assertEquals(LocalProtocol.State.ACTIVE,lookup.state(older));
            assertEquals(LocalProtocol.State.UNKNOWN,lookup.state(new LocalProtocol.Job("RUN",id,older.lease())));
            assertEquals("1", first.snapshot().tests().getFirst().input());
            assertEquals("print(1)", first.snapshot().code());
            db.update("UPDATE judge_jobs SET lease_until=UTC_TIMESTAMP(6) WHERE id=?", id);
            queue.recover();
            db.update("UPDATE judge_jobs SET ready_at=UTC_TIMESTAMP(6) WHERE id=?", id);
            var second = queue.claim();
            assertNotEquals(first.token(), second.token());
            assertFalse(queue.renew(first));
            assertEquals(LocalProtocol.State.STALE,lookup.state(older));
            var current = new LocalProtocol.Job("SUBMIT",id,JudgeQueue.hash(second.token()));
            assertEquals(LocalProtocol.State.ACTIVE,lookup.state(current));
            var accepted = judge.grade(second.snapshot(), (l,c,i) -> new LocalProtocol.Result("SUCCESS", i));
            assertEquals("ACCEPTED", accepted.status());
            queue.finish(first, accepted);
            assertEquals("RUNNING", queue.get(owner,id).jobStatus());
            race(() -> { queue.finish(second, accepted); return true; });
            assertEquals("COMPLETED", submit.call().jobStatus());
            assertEquals(LocalProtocol.State.STALE,lookup.state(current));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM submissions WHERE problem_id=1", Integer.class));
            assertEquals(10, db.queryForObject("SELECT SUM(xp) FROM experience WHERE problem_id=1", Integer.class));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM judge_jobs WHERE snapshot IS NULL AND submission_id IS NOT NULL", Integer.class));

            var a = queue.enqueue(owner,1L,"a",1,"Python","print(1)","DIRECT",false);
            var b = queue.enqueue(owner,1L,"b",1,"Python","print(1)","DIRECT",false);
            assertEquals(429, assertThrows(JudgeQueue.Full.class, () ->
                    queue.enqueue(owner,1L,"c",1,"Python","print(1)","DIRECT",false)).getStatusCode().value());
            var guest = queue.enqueue("g:1",null,"g",1,"Python","print(1)","UNKNOWN",false);
            var full = assertThrows(JudgeQueue.Full.class, () ->
                    queue.enqueue("g:2",null,"g",1,"Python","print(1)","UNKNOWN",false));
            assertEquals(503, full.getStatusCode().value());
            assertNotNull(full.getHeaders().getFirst("Retry-After"));
            assertEquals("CANCELLED", queue.cancel(owner,a.jobId()).jobStatus());
            db.update("UPDATE judge_jobs SET deadline=UTC_TIMESTAMP(6) WHERE id=?", b.jobId());
            queue.recover();
            assertEquals("TIMEOUT", queue.get(owner,b.jobId()).jobStatus());
            for (int i=0; i<3; i++) {
                db.update("UPDATE judge_jobs SET ready_at=UTC_TIMESTAMP(6) WHERE id=?",guest.jobId());
                queue.retry(queue.claim(),false);
            }
            assertEquals("FAILED", queue.get("g:1",guest.jobId()).jobStatus());
            assertNull(queue.claim());

            // Different jobs from one student can finish at the same time.
            db.update("INSERT INTO users(id,created_at,email,nickname,password_hash) VALUES(2,NOW(),'other@example.invalid','other','x')");
            var left = queue.enqueue("u:2",2L,"left",1,"Python","print(2)","DIRECT",true);
            var right = queue.enqueue("u:2",2L,"right",1,"Python","print(2)","DIRECT",true);
            var pending = new java.util.concurrent.ConcurrentLinkedQueue<>(List.of(queue.claim(), queue.claim()));
            race(() -> {
                var job = pending.poll();
                if (job != null) queue.finish(job, accepted);
                return true;
            });
            var reasons = new ArrayList<String>();
            for (var ticket : List.of(left, right)) {
                var result = queue.get("u:2", ticket.jobId()).result();
                reasons.add(result.path("reward").path("xp").asInt(0) == 10
                        ? "PAID" : result.path("rewardReason").asString());
            }
            assertEquals(Set.of("PAID", "ALREADY_EARNED"), new HashSet<>(reasons));
            assertEquals(10, db.queryForObject("SELECT SUM(xp) FROM experience WHERE user_id=2", Integer.class));

            // Simulate one MySQL deadlock after the submission insert. The first
            // transaction must roll back, and the same lease must commit exactly once.
            db.update("INSERT INTO users(id,created_at,email,nickname,password_hash) VALUES(3,NOW(),'retry@example.invalid','retry','x')");
            db.execute("CREATE TABLE retry_counter (n INT) ENGINE=MEMORY");
            db.update("INSERT INTO retry_counter VALUES (0)");
            db.execute("""
                    CREATE TRIGGER one_deadlock BEFORE INSERT ON experience FOR EACH ROW
                    BEGIN
                        UPDATE retry_counter SET n=n+1;
                        IF (SELECT n FROM retry_counter)=1 THEN
                            SIGNAL SQLSTATE '40001' SET MYSQL_ERRNO=1213, MESSAGE_TEXT='QA deadlock';
                        END IF;
                    END
                    """);
            var retryTicket = queue.enqueue("u:3",3L,"retry",1,"Python","print(2)","DIRECT",true);
            queue.finish(queue.claim(),accepted);
            db.execute("DROP TRIGGER one_deadlock");
            assertEquals("COMPLETED",queue.get("u:3",retryTicket.jobId()).jobStatus());
            assertEquals(2,db.queryForObject("SELECT n FROM retry_counter",Integer.class));
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM submissions WHERE user_id=3",Integer.class));
            assertEquals(10,db.queryForObject("SELECT SUM(xp) FROM experience WHERE user_id=3",Integer.class));

            // A cancelled lease must never produce a late submission.
            for (boolean expired : List.of(false, true)) {
                int baseline = db.queryForObject("SELECT COUNT(*) FROM submissions WHERE user_id=1 AND problem_id=1", Integer.class);
                String key = expired ? "cancel-reclaim" : "cancel-finish";
                String jobId = queue.enqueue(owner,1L,key,1,"Python","print(2)","DIRECT",true).jobId();
                var lease = queue.claim();
                assertEquals(jobId, lease.id());
                if (expired) {
                    db.update("UPDATE judge_jobs SET lease_until=UTC_TIMESTAMP(6) WHERE id=?", jobId);
                    queue.recover();
                    db.update("UPDATE judge_jobs SET ready_at=UTC_TIMESTAMP(6) WHERE id=?", jobId);
                }
                var turn = new java.util.concurrent.atomic.AtomicInteger();
                var acquired = race(() -> {
                    if (turn.getAndIncrement()==0) {
                        queue.cancel(owner,jobId);
                    } else if (expired) {
                        return queue.claim();
                    } else {
                        queue.finish(lease,accepted);
                    }
                    return (JudgeQueue.Lease) null;
                });
                assertTrue(acquired.stream().filter(Objects::nonNull).count() <= 1);
                acquired.stream().filter(Objects::nonNull).forEach(job -> queue.finish(job,accepted));
                queue.finish(lease,accepted);
                String state = queue.get(owner,jobId).jobStatus();
                assertTrue(state.equals("CANCELLED") || (!expired && state.equals("COMPLETED")));
                assertEquals(baseline + (state.equals("COMPLETED") ? 1 : 0), db.queryForObject(
                        "SELECT COUNT(*) FROM submissions WHERE user_id=1 AND problem_id=1", Integer.class));
                assertEquals(10,db.queryForObject(
                        "SELECT SUM(xp) FROM experience WHERE user_id=1 AND problem_id=1",Integer.class));
            }
        }
    }

    private static <T> List<T> race(Callable<T> action) throws Exception {
        var start = new CyclicBarrier(4);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<T>>();
            for (int i=0; i<4; i++) futures.add(pool.submit(() -> {
                start.await(5,TimeUnit.SECONDS);
                return action.call();
            }));
            var results = new ArrayList<T>();
            for (var f : futures) results.add(f.get(20, TimeUnit.SECONDS));
            return results;
        }
    }
}
