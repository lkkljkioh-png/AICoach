# AICoach 프로젝트 분석 (초기)
기준: GitHub 555c4bb7d4269a99ff2a3fbf6080b74f8ef9502d (2026-11-28 KST). 전체 트리 및 일부 핵심 파일 조회. 전체 파일 정밀 검토 미완료.

- React/Vite, Monaco, Spring Boot/Gradle, MySQL, Docker, Gemini.
- 라우팅: /, /login, /signup, /problems, /problems/:id, /learning, /mypage, /qna 및 하위 경로, /review, /admin/problems.
- 실제 인증: JWT가 아니라 HttpSession USER_ID, 로그인 시 기존 세션 ID 변경, 유휴 시간 2시간, BCrypt. 관리자 이메일 환경변수 기준 검사.
- 엔티티: User, Problem, ProblemTestCase, Submission, CodeDraft, LearningPlan, AILearningPlan, AICodingSession, PersonalProblemOwner. Q&A는 JdbcTemplate 직접 SQL 사용. 관계 및 실제 DB 스키마 미검증.
- 컨트롤러 매핑:
  - AUTH: /api/auth signup/login/me/logout
  - PROBLEM: /api/problems 목록, /{id}, /{id}/run, /{id}/submit, /{id}/feedback, /{id}/ai-code
  - PERSONAL: /api/learning/personalized-problems quota/generate/save/me, /{problemId} 삭제/archive/restore
  - ADMIN: /api/admin/problems generate/save/access, /{id}/publish
  - AI: /api/ai-learning/sessions 생성, /{sessionId} 조회/수정, /{sessionId}/compare; /api/ai-learning/activity; /api/learning/ai-coach 및 /latest
  - LEARN: /api/learning/recommendations, /api/learning/dashboard, /api/learning/plans 조회/생성 및 /{date} 삭제
  - DRAFT: /api/drafts/{problemId} 조회/수정
  - SUB: /api/submissions/me, /{id}
  - QNA: /api/qa/questions 목록/작성, /{id} 조회/수정/삭제, /{questionId}/answers 목록/작성, /{answerId} 수정/삭제, /accept; /api/qa/my/activity
- JudgeService 지원: Python, JavaScript, Java, C, C++. Docker 명령에 네트워크 차단, 읽기전용, capability 제거, 비root, CPU/메모리/PID 제한, tmpfs, 강제 정리 코드 확인. 실제 격리 미검증.
- 기존 테스트: BackendApplicationTests.contextLoads 확인. 전체 커버리지 미검증.
