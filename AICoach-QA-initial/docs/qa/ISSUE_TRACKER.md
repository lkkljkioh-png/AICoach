# 초기 이슈 (정적 확인, 실제 재현 미실시)
| ID | 잠정 우선순위 | 근거 | 조치/검증 |
|---|---|---|---|
| S-01 | P1 조사 | JudgeController /run 익명 접근 허용, 요청별 컨테이너 실행 | 의도 확인 및 전역/사용자별 동시성/요청 제한 검증. DoS 재현 미실시 |
| S-02 | P1 조사 | AIFeedbackController 비로그인 userId null 전달 | 서비스 내부 권한/쿼터 확인 필요. 비용 위험 미검증 |
| S-03 | P1 조사 | cookies.txt 추적, JSESSIONID 문자열 존재 | 유효성 미검증. 실제 세션이면 무효화 및 Git 이력 정리 검토. 값 기록 금지 |
| D-01 | P1 | frontend API localhost:8080 하드코딩, 백엔드 CORS localhost:5173 | 운영 환경 변수 및 허용 origin 분리 후 배포 테스트 |
| D-02 | P2 | application.properties: root DB 계정, ddl-auto=update, SQL logging, error include-message=always | 최소권한 DB 계정, 운영 프로필, 마이그레이션, 오류 응답 정책 |
| T-01 | P2 | 확인한 기존 테스트는 contextLoads | 기능/회귀 테스트 확장 |
