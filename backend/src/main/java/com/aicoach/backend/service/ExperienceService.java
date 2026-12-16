package com.aicoach.backend.service;

import com.aicoach.backend.entity.SubmissionEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ExperienceService {
    private final JdbcTemplate db;

    public ExperienceService(JdbcTemplate db) {
        this.db = db;
    }

    public record Reward(int xp, boolean levelUp, long level) {}

    public record Progress(long level, long total, long start, long next, long remaining, double percent) {
        static long threshold(long level) {
            return 25 * (level - 1) * (level + 2);
        }

        public static Progress of(long total) {
            // Leave room for the next threshold in signed BIGINT.
            if (total < 0 || total > 9_000_000_000_000_000_000L) throw new IllegalArgumentException();
            long level = (long) ((Math.sqrt(9 + total / 6.25) - 1) / 2);
            while (threshold(level) > total) level--;
            while (threshold(level + 1) <= total) level++;
            long start = threshold(level), next = threshold(level + 1);
            return new Progress(level, total, start, next, next - total, 100.0 * (total - start) / (next - start));
        }
    }

    void lockUser(long userId) {
        db.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, userId);
    }

    Reward award(SubmissionEntity submission) {
        int count = db.update("""
            INSERT INTO experience(user_id,problem_id,submission_id,xp,earned_at)
            SELECT s.user_id, s.problem_id, s.id,
                   CASE p.level WHEN 'EASY' THEN 10 WHEN 'MEDIUM' THEN 20 WHEN 'HARD' THEN 40 END,
                   s.submitted_at
            FROM submissions s
            JOIN problems p ON p.id=s.problem_id
            JOIN users u ON u.id=s.user_id
            LEFT JOIN experience e ON e.user_id=s.user_id AND e.problem_id=s.problem_id
            WHERE s.status='ACCEPTED' AND p.published=true AND p.level IN ('EASY','MEDIUM','HARD')
              AND NOT EXISTS (SELECT 1 FROM personal_problem_owners o WHERE o.problem_id=s.problem_id)
              AND e.user_id IS NULL
              AND NOT EXISTS (SELECT 1 FROM submissions a WHERE a.user_id=s.user_id AND a.problem_id=s.problem_id
                  AND a.status='ACCEPTED' AND (a.submitted_at<s.submitted_at OR (a.submitted_at=s.submitted_at AND a.id<s.id)))
              AND s.id=?
            """, submission.getId());
        if (count == 0) return null;
        int xp = db.queryForObject("SELECT xp FROM experience WHERE submission_id=?", Integer.class, submission.getId());
        long total = total(submission.getUserId());
        long level = Progress.of(total).level();
        return new Reward(xp, level > Progress.of(total - xp).level(), level);
    }

    public enum Exclusion { PERSONAL, ALREADY_EARNED, INELIGIBLE }

    Exclusion exclusion(long userId, long problemId) {
        // A prior accepted submission alone does not prove that XP was paid.
        return Exclusion.valueOf(db.queryForObject("""
            SELECT CASE
              WHEN EXISTS (SELECT 1 FROM personal_problem_owners WHERE problem_id=?) THEN 'PERSONAL'
              WHEN EXISTS (SELECT 1 FROM experience WHERE user_id=? AND problem_id=?) THEN 'ALREADY_EARNED'
              ELSE 'INELIGIBLE' END
            """, String.class, problemId, userId, problemId));
    }

    public long total(long id) {
        return db.queryForObject("SELECT COALESCE(SUM(xp),0) FROM experience WHERE user_id=?", Long.class, id);
    }
}
