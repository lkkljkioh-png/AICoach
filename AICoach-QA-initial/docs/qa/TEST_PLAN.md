# 테스트 계획 (초기 실행 묶음)
core.spec.mjs: UI 9, 익명 접근 제한 8, 공개 조회/인증 오류/검색 6, 화면 너비 16, Docker 언어 5 = 44개. isolated.spec.mjs: 회원 생명주기 1개 (격리 DB 명시 시만). 총 45개 초기 케이스. 전체 서비스 테스트 수가 아님.

| 기능 ID | 대상 | 초기 검증 | 후속 미검증 |
|---|---|---|---|
| AUTH | AuthPage/AuthController/User | 입력 오류, 익명, 격리 회원 생명주기 | CSRF, 만료, 연속 실패, 복구 기능 존재 여부 |
| PROBLEM | Problems/ProblemController/Problem | 목록, 상세, 검색 | 필터, 정렬, 상세 UI |
| JUDGE | ProblemSolve/JudgeController/ProblemTestCase | 5개 언어 실제 출력 | 정답/오답, 제출 기록, 자원 제한, 컴파일 오류 |
| AI | AI workspace/feedback/session/Gemini | 없음 | 품질, 장애 Mock, 제한, 개인정보 |
| PERSONAL | Learning/PersonalProblemOwner | 익명 접근 차단 | 생성, 저장, 한도, 소유권 |
| LEARN | MyPage/learning plans/dashboard | 화면, 익명 접근 일부 | CRUD, 통계, 날짜 |
| DRAFT/SUB | Draft/Submission | 익명 접근 차단 | 사용자 간 권한, 저장 및 기록 |
| QNA | QnaPage/QaController | 목록/화면/익명 활동 | CRUD, 답변 채택, XSS, 소유권 |
| ADMIN | AdminProblems | 화면/익명 차단 | 관리자 작업, 권한, 검증 |
| UI | 4개 화면 x 4 크기 | 스크린샷 및 가로 넘침 | 시각 판정, 나머지 화면, Firefox/WebKit |
| OPS | 배포/성능/보안 | 정적 일부 | 부하, 빌드, 백업, 모니터링, 배포 |
