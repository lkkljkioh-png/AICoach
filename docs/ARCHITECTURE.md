# 제출, XP 및 랭킹

[MySQL 작업 대기열](JUDGE_QUEUE.md)을 활성화하면 일반 run과 submit은 접수 당시의 입력을 저장하고 Worker가 로컬 API로 작업을 요청한다. 이 모드에서 Worker 중단 시 작업은 대기 또는 제한된 재시도로 복구한다. 제출과 XP 저장은 유효한 작업의 결과 확정 트랜잭션 안에서만 진행한다. AI 비교와 생성 문제 검증은 직접 호출을 유지한다.

기본 직접 호출 모드에서는 JudgeController가 제출자의 세션 USER_ID를 확인한다. JudgeService는 문제 접근 권한과 테스트 케이스를 확인하고 [독립 채점 Worker](JUDGE_WORKER.md)에 각 입력의 실행을 맡긴다. 출력 비교는 API에서 하고 채점이 끝난 뒤 SubmissionService의 트랜잭션을 시작한다. Worker 연결 실패 시 503을 반환하고 제출을 저장하지 않는다. run은 저장 경로를 거치지 않는다. submit의 기존 status, output, passed, total에 reward가 추가된다. 지급 시 xp, levelUp, level을 반환하고 그 외에는 null이다.

ACCEPTED일 때 users 행을 FOR UPDATE로 잠그고 제출을 flush한다. 같은 트랜잭션의 JdbcTemplate이 공개 여부와 개인 소유 관계를 확인하고 submitted_at, id 순 첫 정답만 experience에 삽입한다. 사용자와 문제의 복합 PK 및 제출 ID UNIQUE로 중복을 차단한다. 재시도 시 제출 기록 자체는 추가된다. 사유는 FIRST_PUBLIC_ACCEPTED다. EASY, MEDIUM, HARD는 각각 10, 20, 40 XP다. 누적 XP 합에서 25 × (레벨 − 1) × (레벨 + 2)를 경계로 레벨을 계산한다.

GET /api/rankings는 overall, weekly, monday, progress를 반환한다. 각 목록의 leaders는 rank, nickname, level, xp만 담고 mine은 세션 본인만 조회한다. 비로그인 시 mine과 progress는 null이다. progress는 level, total, start, next, remaining, percent를 제공한다. IP당 분당 60회 제한과 no-store를 적용한다.

기간 점수가 양수인 USER만 RANK로 공동 순위를 매긴다. 동점은 내부 ID 순으로 정렬하고 ROW_NUMBER로 100명과 본인만 읽는다. 주간 레벨도 누적 기준이다. 서울 월요일 자정 이상 다음 월요일 자정 미만을 기존 LocalDateTime 저장 방식에 맞게 JVM 시간대로 변환한다. 서버 시간대 변경 전 과거 데이터의 기준을 확인한다. 전체 집계는 experience의 복합 기본키 순으로 사용자별 합계를 구한 뒤 users와 조인한다. 주간 집계는 earned_at 범위로 먼저 제한한다. 순위 결정 후 표시 대상의 누적 경험치를 같은 SQL의 하위 쿼리로 읽는다. 별도 캐시나 집계 테이블은 사용하지 않는다. 전체 목록은 여전히 누적 이력에 비례하는 비용이 든다. [단계별 측정 결과](QA_REPORT.md)를 참고한다.

## 스키마 및 과거 정답 적용

1. 백업을 확보하고 격리된 MySQL 8 복제본에서 V1 스키마와 Flyway 이력을 대조한다. 일반 개발과 prod는 Flyway 검증 및 마이그레이션과 Hibernate validate를 사용한다. 자동 baseline, clean 및 SQL 초기화는 비활성화한다. 개발 서버는 기존 DB_PASSWORD를 설정한 환경에서 backend의 gradlew.bat bootRun으로 실행한다. H2 테스트와 기존 qa는 Flyway를 끄고 migration-qa와 baseline-qa는 별도 설정을 사용한다. 대상 DB를 확인하고 아래 절차로 V3까지 적용한다. Hibernate update는 V2와 V3를 대체하지 못한다. Flyway 관리 DB에서는 마이그레이션을 통해 한 번만 적용한다.
2. V2는 experience와 earned_at, user_id 인덱스 및 submissions의 user_id, problem_id, status, submitted_at, id 인덱스를 추가한다. 기존 대형 테이블 인덱스 생성 시간과 잠금을 점검한다.
3. 대상 DB에서 database/xp-preview.sql을 읽기 전용으로 실행해 pending을 확인한다. 과거 공개 상태와 난이도 스냅샷은 없어 현재 문제 설정을 사용한다. 삭제된 문제와 사용자, 개인 소유 문제는 제외한다.
4. 실제 DB는 별도 승인 후 제출 쓰기를 멈춘 점검 시간에 database/xp-backfill.sql을 실행한다. 최초 시각을 유지하는 단일 INSERT SELECT이며 실패 시 원인을 해결하고 재실행한다. preview를 다시 실행해 0인지 확인한다. 동시 실행은 피한다.

## 단일 관리자 운영 및 복구

### DB 준비

MySQL 8.0.16 이상과 InnoDB가 필요하다. 쓰기와 신규 접속을 중지하고 전체 백업과 격리 복원, 장기 트랜잭션 및 메타데이터 잠금을 확인한다. Flyway에 패키지의 Java 마이그레이션이 포함되어야 한다. SQL 파일만 복사하면 V3가 빠진다.

- 빈 DB에서는 V1 → V2 → V3를 실행한다. 이미 이력이 있으면 validate 후 미적용 버전만 실행한다.
- 이력이 없는 기존 DB에서는 V1 대비 테이블, 열, 키, 인덱스, 데이터 차이를 검토한다. role 누락은 V3가 보완한다. 그 외 차이가 해소되고 V2가 미적용임을 확인한 경우에만 승인 후 버전 1로 명시적으로 baseline하고 V2 → V3를 실행한다. 운영 설정의 자동 baseline은 꺼 둔다.
- db.migration.V3__single_admin은 role이 있으면 NULL과 대소문자·공백까지 정확히 일치하지 않는 값, 복수 ADMIN을 먼저 검사해 중단한다. role이 없으면 VARCHAR(20) NOT NULL DEFAULT 'USER'를 추가한다. 이메일로 과거 권한을 추정하지 않는다.
- 하나의 ALTER TABLE에 필요한 열 추가, chk_users_role CHECK, uq_users_single_admin 함수 기반 UNIQUE 인덱스를 묶는다. ADMIN만 1, USER는 NULL이므로 동시 INSERT와 UPDATE에도 관리자는 최대 한 명이다. 테이블 재구성, 잠금 대기, 임시 디스크 사용을 고려한다.
- 적용 후 Flyway 이력, SHOW CREATE TABLE users, 인덱스 식과 CHECK의 ENFORCED, 역할별 수와 주요 테이블 건수를 대조한다. Hibernate validate만으로는 함수 인덱스까지 보장하지 않는다.

MySQL DDL은 암묵적으로 커밋된다. 한 ALTER가 성공해도 이력 기록이 실패할 수 있고 V2 변경은 남을 수 있다. 실패하면 서비스와 후속 변경을 멈추고 백업 및 실패 이력을 보존한다. 실제 열·제약·인덱스와 이력을 대조한다. 잘못된 역할과 복수 관리자는 소유권을 별도 확인하고 승인받기 전에는 변경하지 않는다. DDL이 미적용이면 원인 해소 후 복제본에서 실패 이력 repair 필요성을 검토하고 검증된 절차만 승인 후 재실행한다. 일부 또는 전체 DDL이 남았다면 무조건 재실행하지 않는다. 변경 전 백업을 별도 DB에 복원하고 이후 쓰기 유실 가능성을 대조한 뒤 승인된 복구본으로 전환하거나 검증된 보정 계획을 적용한다. 자동 clean, 재baseline, 이력 직접 편집, 무단 복원은 금지한다.

### 최초 생성과 재배포

1. 외부 트래픽을 열기 전 모든 인스턴스에 동일한 AICOACH_ADMIN_EMAIL을 설정한다. prod에서는 필수다. 앞뒤 공백과 대소문자를 정규화하며 회원가입에서 이 주소를 예약한다.
2. V3 적용 후 최초 생성 시에만 AICOACH_ADMIN_BOOTSTRAP_ENABLED=true를 설정하고 비밀 관리 도구로 AICOACH_ADMIN_INITIAL_PASSWORD를 주입한다. 무작위로 생성한 12자 이상, UTF-8 72바이트 이하의 값을 사용한다. 명령행, 저장소, 환경 덤프, 요청 로그나 SQL 바인딩 로그에 남기지 않는다.
3. ApplicationRunner가 활성화된 경우에만 초기화한다. 동일 관리자면 비밀을 읽지 않고 종료한다. 다른 관리자나 같은 이메일의 USER가 있으면 기동을 중단한다. 신규 계정만 BCrypt 비용 12로 해싱해 INSERT한다. 중복 키 경합 시 같은 관리자가 생성된 경우에만 성공 처리한다. 초기화 HTTP 경로는 없다.
4. 기동 완료, ADMIN 1명, 로그인 및 문제 관리 접근을 확인한다. 운영자 보관용 자격증명은 안전하게 유지하고 배포 환경에서 초기 비밀 주입과 임시 사본을 제거한다. 플래그를 false로 되돌려 전 인스턴스를 교체한다. 이메일은 유지하고 기존 비밀번호로 로그인과 권한을 재확인한 뒤 트래픽을 연다. 비활성화 시 기존 계정을 동기화하거나 교체하지 않는다.

### 권한과 계정 분실

세션에는 USER_ID를 유지한다. /api/admin/**에서 공통 웹 보안 검사 후 AdminAccessInterceptor가 본문 변환 전에 세션과 DB 역할을 검사한다. 미로그인은 401, USER는 403이다. CORS 사전 요청은 제외한다. /api/auth/me의 id, email, nickname에 isAdmin을 추가한다. 사이드바 표시와 별개로 직접 접근 시 /api/admin/problems/access를 확인한다. UserRepository에서 삭제 메서드를 노출하지 않고 JPA PreRemove에서 ADMIN 삭제를 차단한다. 직접 SQL과 일괄 삭제는 이 콜백을 거치지 않으므로 일반 탈퇴에 사용하지 않는다.

분실 시 초기화 재실행으로 비밀번호가 바뀌지 않는다. 운영자 신원을 별도 채널로 검증하고 승인과 백업을 확보한다. 접근을 차단하고 전 인스턴스의 세션을 폐기한다. 관리자가 한 명임을 확인하고 승인된 오프라인 도구로 새 무작위 비밀번호를 BCrypt로 해싱한다. 트랜잭션에서 해당 행을 잠그고 확인된 ID와 ADMIN 조건으로 password_hash만 바인딩 갱신한다. 영향 행이 한 건이 아니면 롤백한다. 이메일 분실은 소유권과 충돌 여부를 별도로 확인한 뒤 승인된 주소와 예약 설정을 함께 변경한다. 계정 행이 사라진 경우 원인과 백업부터 확인하고 복구 승인 전에는 새로 만들지 않는다. 기존 세션 무효화, 정상 로그인, 일반 계정 접근 차단을 재검증하고 비밀을 제외한 작업 기록을 남긴다.

추후 다중 관리자는 별도 마이그레이션으로 단일 인덱스를 변경하고 예약·초기화 정책을 개편한다. MFA는 세션 인증 완료와 관리자 접근 검사에 추가할 수 있다. 현재 범위에는 포함하지 않는다.
