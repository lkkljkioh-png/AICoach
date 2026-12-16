package com.aicoach.backend.controller;

import com.aicoach.backend.service.ExperienceService;
import com.aicoach.backend.service.ExperienceService.Progress;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

@RestController
public class RankingController {
    private final JdbcTemplate db;
    private final ExperienceService experience;

    public RankingController(JdbcTemplate db, ExperienceService experience) {
        this.db = db;
        this.experience = experience;
    }

    public record Entry(long rank, String nickname, long level, long xp, @com.fasterxml.jackson.annotation.JsonProperty("isMe") boolean isMe) {}
    public record Board(List<Entry> leaders, Entry mine) {}
    public record Rankings(Board overall, Board weekly, LocalDate monday, Progress progress) {}

    static LocalDate monday(Instant now) {
        return now.atZone(ZoneId.of("Asia/Seoul")).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    @GetMapping("/api/rankings")
    @Transactional(readOnly = true)
    public ResponseEntity<Rankings> rankings(@SessionAttribute(name="USER_ID", required=false) Long user) {
        LocalDate start = monday(Instant.now());
        var data = new Rankings(board(user, null), board(user, start),
                start, user == null ? null : Progress.of(experience.total(user)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }

    Board board(Long user, LocalDate start) {
        // Existing submission DATETIME values are JVM-local wall times.
        String dateFilter = "";
        String lifetime = "ranked.points";
        List<Object> parameters = new ArrayList<>();
        if (start != null) {
            // Restrict aggregation to this week. Only displayed rows need lifetime XP.
            dateFilter = "WHERE earned_at >= ? AND earned_at < ?";
            lifetime = "(SELECT SUM(history.xp) FROM experience history WHERE history.user_id=ranked.id)";
            for (LocalDate day : List.of(start, start.plusWeeks(1))) {
                parameters.add(day.atStartOfDay(ZoneId.of("Asia/Seoul"))
                        .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
            }
        }
        parameters.add(user);
        String sql = """
            SELECT ranked.*, %s AS lifetime FROM (
                SELECT u.id, u.nickname, scores.points,
                       RANK() OVER (ORDER BY scores.points DESC) AS place,
                       ROW_NUMBER() OVER (ORDER BY scores.points DESC, u.id) AS pos
                FROM (
                    SELECT user_id, SUM(xp) AS points
                    FROM experience %s
                    GROUP BY user_id
                ) scores JOIN users u ON u.id=scores.user_id
                WHERE u.role='USER' AND scores.points>0
            ) ranked WHERE pos<=100 OR id=? ORDER BY pos
            """.formatted(lifetime, dateFilter);
        return db.query(sql, rs -> {
            List<Entry> leaders = new ArrayList<>();
            Entry mine = null;
            while (rs.next()) {
                boolean isMe = user != null && rs.getLong("id") == user;
                Entry row = new Entry(rs.getLong("place"), rs.getString("nickname"),
                        Progress.of(rs.getLong("lifetime")).level(), rs.getLong("points"), isMe);
                if (rs.getLong("pos") <= 100) leaders.add(row);
                if (isMe) mine = row;
            }
            return new Board(leaders, mine);
        }, parameters.toArray());
    }
}
