package com.aicoach.backend.service;

import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:quota;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
class PersonalQuotaConcurrencyTest {
    @Autowired JdbcTemplate db;
    @Autowired PersonalizedProblemService service;

    @Test
    void twoRestoresCompeteForOneSlot() throws Exception {
        db.update("""
                INSERT INTO users(id,created_at,email,nickname,password_hash,role)
                VALUES (1,NOW(),'quota@example.invalid','quota','x','USER')
                """);
        for (int id = 1; id <= 31; id++) {
            db.update("INSERT INTO personal_problem_owners(problem_id,user_id,archived) VALUES (?,1,?)",
                    id, id > 29);
        }
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(30L, 31L).stream().map(id -> pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    service.restoreProblem(1L, id);
                    return 200;
                } catch (ResponseStatusException e) {
                    return e.getStatusCode().value();
                }
            })).toList();
            var statuses = new java.util.ArrayList<Integer>();
            for (var result : results) statuses.add(result.get(10, TimeUnit.SECONDS));
            assertEquals(List.of(200, 409), statuses.stream().sorted().toList());
        }
        assertEquals(30, db.queryForObject(
                "SELECT COUNT(*) FROM personal_problem_owners WHERE user_id=1 AND archived=false", Integer.class));
    }
}
