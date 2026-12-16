package com.aicoach.backend.controller;

import com.aicoach.backend.service.*;
import com.aicoach.backend.service.ExperienceService.Progress;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={
    "spring.datasource.url=jdbc:h2:mem:xp;MODE=MySQL",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"
})
class ExperienceTest {
    @Autowired JdbcTemplate db;
    @Autowired SubmissionService service;
    @Autowired RankingController ranking;

    @BeforeEach void setup() throws Exception {
        db.execute("DROP TABLE IF EXISTS experience");
        db.execute("DROP INDEX IF EXISTS idx_first_solution");
        db.execute(Files.readString(Path.of("src/main/resources/db/migration/V2__experience.sql")));
        db.update("DELETE FROM submissions");
        db.update("DELETE FROM users");
        db.update("DELETE FROM problems");
        user(1);
        int id = 0;
        for (String level : new String[]{"EASY","MEDIUM","HARD","UNKNOWN","EASY"}) {
            id++;
            db.update("INSERT INTO problems(id,category,description,level,published,estimated_time,title) VALUES (?,'a','b',?,?,1,'x')",
                    id,level,id!=5);
        }
    }

    void user(int id) {
        db.update("INSERT INTO users(id,created_at,email,nickname,password_hash,role) VALUES (?,NOW(),?,?,'x','USER')",
                id,id+"@example.invalid","test"+id);
    }

    ExperienceService.Reward submit(long problem, String language, String status) {
        return service.saveSubmission(1L,problem,language,"test",new JudgeService.JudgeResult(status,"",1,1),"DIRECT").reward();
    }

    @Test void rewards() {
        assertNull(submit(1,"java","WRONG_ANSWER"));
        assertEquals(10,submit(1,"java","ACCEPTED").xp());
        assertNull(submit(1,"java","ACCEPTED"));
        assertNull(submit(1,"python","ACCEPTED"));
        assertEquals(20,submit(2,"java","ACCEPTED").xp());
        assertEquals(40,submit(3,"java","ACCEPTED").xp());
        assertNull(submit(4,"java","ACCEPTED"));
        assertNull(submit(5,"java","ACCEPTED"));
        assertEquals(70,ranking.rankings(1L).getBody().progress().total());
    }

    @Test void sameNicknameAndPointsDoNotIdentifyMine() {
        user(2);
        db.update("UPDATE users SET nickname='same'");
        db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES (1,1,1,10,NOW()),(2,1,2,10,NOW())");
        var board = ranking.board(2L,null);
        assertFalse(board.leaders().getFirst().isMe());
        assertTrue(board.leaders().getLast().isMe());
        assertEquals(1,board.mine().rank());
        assertTrue(ranking.board(null,null).leaders().stream().noneMatch(RankingController.Entry::isMe));
    }

    @Test void explicitExclusionOnlyForAcceptedSubmissions() {
        var ok = new JudgeService.JudgeResult("ACCEPTED","",1,1);
        assertNotNull(service.saveSubmission(1L,1L,"java","test",ok,"DIRECT").reward());
        assertEquals("ALREADY_EARNED", service.saveSubmission(1L,1L,"java","test",ok,"DIRECT").rewardReason().name());
        assertEquals("INELIGIBLE", service.saveSubmission(1L,4L,"java","test",ok,"DIRECT").rewardReason().name());
        assertNull(service.saveSubmission(1L,1L,"java","test",
                new JudgeService.JudgeResult("WRONG_ANSWER","",0,1),"DIRECT").rewardReason());
    }

    @Test void concurrent() throws Exception {
        try (var pool=Executors.newFixedThreadPool(4)) {
            Callable<ExperienceService.Reward> task=()->submit(1,"java","ACCEPTED");
            int paid=0;
            for (var result:pool.invokeAll(java.util.Collections.nCopies(4,task)))
                if (result.get()!=null) paid++;
            assertEquals(1,paid);
            assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM submissions",Integer.class));
        }
    }

    @Test void rollback() {
        db.execute("ALTER TABLE experience ADD CHECK (xp>10)");
        assertThrows(RuntimeException.class,()->submit(1,"java","ACCEPTED"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM submissions",Integer.class));
    }

    @Test void history() throws Exception {
        submit(1,"java","ACCEPTED");
        submit(1,"python","ACCEPTED");
        submit(5,"java","ACCEPTED");
        db.update("DELETE FROM experience");
        db.update("UPDATE submissions SET submitted_at='2020-01-01' WHERE language='java'");
        assertNull(submit(1,"java","ACCEPTED"));
        String preview=Files.readString(Path.of("../database/xp-preview.sql"));
        String apply=Files.readString(Path.of("../database/xp-backfill.sql"));
        assertEquals(1,db.queryForObject(preview,Integer.class));
        assertEquals(1,db.update(apply));
        assertEquals(0,db.update(apply));
        assertEquals(2020,db.queryForObject("SELECT YEAR(earned_at) FROM experience",Integer.class));
    }

    @Test void levels() {
        int i=1;
        for (int xp:new int[]{0,100,250,450,700}) {
            assertEquals(i++,Progress.of(xp).level());
            assertEquals(0,Progress.of(xp).percent());
            if (xp>0) assertEquals(1,Progress.of(xp-1).remaining());
        }
        assertEquals(50,Progress.of(175).percent());
        assertTrue(Progress.of(9000000000000000000L).remaining()>0);
        assertThrows(IllegalArgumentException.class,()->Progress.of(-1));
        assertThrows(IllegalArgumentException.class,()->Progress.of(Long.MAX_VALUE));
    }

    @Test void endpoints() throws Exception {
        var judge = mock(JudgeService.class);
        var result = new JudgeService.JudgeResult("ACCEPTED","ok",1,1);
        when(judge.run(1L,"java","code",1L)).thenReturn(result);
        when(judge.submit(1L,"java","code",1L)).thenReturn(result);
        var mvc = MockMvcBuilders.standaloneSetup(new JudgeController(judge,service),ranking).build();
        String body = """
                {"language":"java","code":"code","xp":9999}
                """;
        mvc.perform(post("/api/problems/1/run").sessionAttr("USER_ID",1L)
                .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reward").doesNotExist());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM submissions",Integer.class));
        mvc.perform(post("/api/problems/1/submit").sessionAttr("USER_ID",1L)
                .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.output").value("ok"))
                .andExpect(jsonPath("$.passed").value(1)).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.status").value("ACCEPTED")).andExpect(jsonPath("$.reward.xp").value(10));
        mvc.perform(get("/api/rankings?userId=1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.progress").doesNotExist())
                .andExpect(jsonPath("$.overall.mine").doesNotExist())
                .andExpect(jsonPath("$.overall.leaders[0].nickname").value("test1"))
                .andExpect(jsonPath("$..email").isEmpty()).andExpect(jsonPath("$..passwordHash").isEmpty())
                .andExpect(jsonPath("$..id").isEmpty());
    }

    @Test void weeklyBoundaries() {
        var monday = LocalDate.parse("2026-12-14");
        var start = monday.atStartOfDay(ZoneId.of("Asia/Seoul"))
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        int i=0;
        for(var time:java.util.List.of(start.minusSeconds(1),start,start.plusDays(7).minusSeconds(1),start.plusDays(7))) {
            i++;
            db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES (1,?,?,10,?)",i,i,time);
        }
        assertEquals(20,ranking.board(1L,monday).mine().xp());
        assertEquals(40,ranking.board(1L,null).mine().xp());
    }

    @Test void weeklyScoresUseLifetimeLevelsAndExcludeInactiveUsers() {
        user(2);
        user(3);
        var monday = LocalDate.parse("2026-12-14");
        var start = monday.atStartOfDay(ZoneId.of("Asia/Seoul"))
                .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        for (int i=1; i<=3; i++) {
            db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES (1,?,?,40,?)",
                    i, i, start.minusDays(1));
        }
        db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES "
                + "(1,4,4,10,?),(2,1,5,20,?),(3,1,6,40,?)", start, start, start.minusWeeks(1));
        var board = ranking.board(1L, monday);
        assertEquals(2, board.leaders().size());
        assertEquals(new RankingController.Entry(2,"test1",2,10,true), board.mine());
        assertEquals(1, ranking.board(1L,null).mine().rank());
        assertNull(ranking.board(3L,monday).mine());
    }

    @Test void boards() {
        assertEquals(LocalDate.parse("2026-12-14"),RankingController.monday(Instant.parse("2026-12-13T15:00:00Z")));
        assertEquals(LocalDate.parse("2026-12-07"),RankingController.monday(Instant.parse("2026-12-13T14:59:59Z")));
        for(int i=1;i<=102;i++) {
            if(i>1) user(i);
            db.update("INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at) VALUES (?,1,?,?,NOW())",i,i,i==1?10:20);
        }
        db.update("UPDATE users SET role='ADMIN' WHERE id=102");
        var data=ranking.rankings(1L).getBody();
        for(var board:java.util.List.of(data.overall(),data.weekly())) {
            assertEquals(100,board.leaders().size());
            assertEquals(1,board.leaders().getLast().rank());
            assertEquals(101,board.mine().rank());
        }
        assertNull(ranking.rankings(null).getBody().overall().mine());
        assertNull(ranking.rankings(null).getBody().progress());
    }
}
