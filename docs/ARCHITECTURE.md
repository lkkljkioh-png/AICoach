# 제출, XP 및 랭킹

JudgeController가 세션 USER_ID를 확인하고 Docker 채점을 끝낸 뒤 SubmissionService의 트랜잭션을 시작한다. run은 저장 경로를 거치지 않는다. submit의 기존 status, output, passed, total에 reward가 추가된다. 지급 시 xp, levelUp, level을 반환하고 그 외에는 null이다.

ACCEPTED일 때 users 행을 FOR UPDATE로 잠그고 제출을 flush한다. 같은 트랜잭션의 JdbcTemplate이 공개 여부와 개인 소유 관계를 확인하고 submitted_at, id 순 첫 정답만 experience에 삽입한다. 사용자와 문제의 복합 PK 및 제출 ID UNIQUE로 중복을 차단한다. 재시도 시 제출 기록 자체는 추가된다. 사유는 FIRST_PUBLIC_ACCEPTED다. EASY, MEDIUM, HARD는 각각 10, 20, 40 XP다. 누적 XP 합에서 25 × (레벨 − 1) × (레벨 + 2)를 경계로 레벨을 계산한다.

GET /api/rankings는 overall, weekly, monday, progress를 반환한다. 각 목록의 leaders는 rank, nickname, level, xp만 담고 mine은 세션 본인만 조회한다. 비로그인 시 mine과 progress는 null이다. progress는 level, total, start, next, remaining, percent를 제공한다. IP당 분당 60회 제한과 no-store를 적용한다.

기간 점수가 양수인 USER만 RANK로 공동 순위를 매긴다. 동점은 내부 ID 순으로 정렬하고 ROW_NUMBER로 100명과 본인만 읽는다. 주간 레벨도 누적 기준이다. 서울 월요일 자정 이상 다음 월요일 자정 미만을 기존 LocalDateTime 저장 방식에 맞게 JVM 시간대로 변환한다. 서버 시간대 변경 전 과거 데이터의 기준을 확인한다. 전체 집계는 experience의 복합 기본키 순으로 사용자별 합계를 구한 뒤 users와 조인한다. 주간 집계는 earned_at 범위로 먼저 제한한다. 순위 결정 후 표시 대상의 누적 경험치를 같은 SQL의 하위 쿼리로 읽는다. 별도 캐시나 집계 테이블은 사용하지 않는다. 전체 목록은 여전히 누적 이력에 비례하는 비용이 든다. [단계별 측정 결과](QA_REPORT.md)를 참고한다.

## 스키마 및 과거 정답 적용

1. 백업을 확보하고 격리된 MySQL 8 복제본에서 V1 스키마와 Flyway 이력을 대조한다. prod는 Flyway가 활성화되어 있다. 기본 개발 설정은 비활성화되어 있어 앱 실행 전 V2__experience.sql을 별도로 적용해야 한다. Hibernate update만으로는 테이블이 생성되지 않는다. Flyway 관리 DB에서는 마이그레이션을 통해 한 번만 적용한다.
2. V2는 experience와 earned_at, user_id 인덱스 및 submissions의 user_id, problem_id, status, submitted_at, id 인덱스를 추가한다. 기존 대형 테이블 인덱스 생성 시간과 잠금을 점검한다.
3. 대상 DB에서 database/xp-preview.sql을 읽기 전용으로 실행해 pending을 확인한다. 과거 공개 상태와 난이도 스냅샷은 없어 현재 문제 설정을 사용한다. 삭제된 문제와 사용자, 개인 소유 문제는 제외한다.
4. 실제 DB는 별도 승인 후 제출 쓰기를 멈춘 점검 시간에 database/xp-backfill.sql을 실행한다. 최초 시각을 유지하는 단일 INSERT SELECT이며 실패 시 원인을 해결하고 재실행한다. preview를 다시 실행해 0인지 확인한다. 동시 실행은 피한다.
