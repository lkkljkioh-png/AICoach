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
      AND a.status='ACCEPTED' AND (a.submitted_at<s.submitted_at OR (a.submitted_at=s.submitted_at AND a.id<s.id)));
