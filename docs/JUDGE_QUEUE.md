# 독립 채점 Worker 2단계 · MySQL 대기열

이 문서는 2단계 시점의 기록이다. 3단계에서 추가된 접수 번호 조회, 취소 화면, 새로고침 복구와 경험치 처리 순서는 [화면 연동 문서](JUDGE_UI.md)를 참조한다.

## 적용 상태

1단계 기준점은 codex/judge-worker의 50ce10d다. 현재 변경은 일반 실행과 제출에만 해당한다. 대기열은 기본적으로 꺼져 있다. V4는 이번 승인 범위인 일회용 MySQL 8에서만 검증했다. 기존 개발·운영 DB에는 적용하지 않았다. V1~V3와 Hibernate ddl-auto는 그대로다.

외부 서비스나 신규 런타임 라이브러리를 추가하지 않았다. 같은 컴퓨터에서 실행하므로 이번 검증의 추가 클라우드 요금은 0원이다. 실제 호스트 분리 비용과 월 10,000원 예산 충족 여부는 배포 전에 별도 확인한다.

## 실행 경로

```text
브라우저 ── 기존 run/submit ──▶ API ──▶ MySQL judge_jobs
                                ▲
                    인증된 로컬 작업 요청 (19126)
                                │
                    Worker ──▶ Docker
                                │
                 같은 연결로 실행 상태와 출력 반환
                                ▼
                    API에서 정답 비교·저장·XP 확정
```

- [JudgeController](../backend/src/main/java/com/aicoach/backend/controller/JudgeController.java)와 [JudgeJobsController](../backend/src/main/java/com/aicoach/backend/controller/JudgeJobsController.java)는 세션에서 소유자를 결정한다. 로그인 사용자는 사용자 ID, 비회원은 세션별 난수로 구분한다. 비회원은 공개 문제 실행만 가능하다. 작업 ID를 알아도 다른 소유자의 조회·취소 요청은 404로 처리한다.
- [JudgeService](../backend/src/main/java/com/aicoach/backend/service/JudgeService.java)는 권한을 확인하고 접수 당시 코드, 언어, 입력과 기대 출력 목록을 복사한다. 실행과 제출의 원래 채점 규칙을 그대로 쓴다. 실행은 저장하지 않고 제출만 저장한다.
- [JudgeQueue](../backend/src/main/java/com/aicoach/backend/service/queue/JudgeQueue.java)는 대기열 접수·할당·기한·결과 확정을 담당한다. [V4](../backend/src/main/resources/db/judge-queue/V4__judge_jobs.sql)는 judge_jobs 한 테이블과 그 제약·색인만 생성한다. 기존 테이블을 수정하지 않는다.
- [JudgeWorker](../backend/judge-worker/src/main/java/com/aicoach/worker/JudgeWorker.java)가 [WorkerPullServer](../backend/src/main/java/com/aicoach/backend/service/queue/WorkerPullServer.java)에 작업을 요청한다. API는 임의의 새 질문값에 대한 공유 키 서명을 확인한 뒤에만 작업을 배정한다. 각 테스트마다 [LocalProtocol](../backend/judge-protocol/src/main/java/com/aicoach/judge/LocalProtocol.java)의 기존 양방향 인증과 크기 제한을 적용한다. Worker는 DB 접근 권한·기대 출력·사용자 정보·Gemini 키를 받지 않는다.
- AI 비교, 관리자·개인 문제 검증은 기존 19125 직접 호출을 유지한다. API와 Worker 각각에서 기존 실행 수 제한을 두 경로가 공유한다. 큐용 Worker가 중단되어도 API에서 직접 Docker를 실행하지 않는다.

## 요청 및 결과

기존 POST /api/problems/{id}/run 및 /submit의 요청 본문과 최종 응답 형식은 유지한다. 진행 중 연속 클릭은 화면의 즉시 잠금으로 막는다. 브라우저는 의도적인 새 실행마다 새로운 Idempotency-Key를 보낸다. 네트워크 재전송 시 같은 키와 같은 내용을 보내면 기존 작업으로 연결된다. 같은 소유자와 키로 다른 요청을 보내면 409다. 키 없는 기존 클라이언트의 요청은 각각 별개로 처리한다. 기존 분당 실행 30회, 제출 15회 제한은 유지하며 재전송에도 기존 요청 제한을 적용한다.

기존 화면은 결과를 기다린다. 선택적으로 Prefer 헤더에 respond-async를 보내면 202와 jobId, jobStatus를 받는다. GET /api/judge/jobs/{jobId}로 상태와 완료 결과를 확인하고 POST /api/judge/jobs/{jobId}/cancel로 취소한다. 취소는 결과 저장을 차단한다. 진행 중인 컨테이너를 즉시 강제 종료하지는 않는다. 현재 화면에는 대기 순번, 취소 버튼, 새로고침 복구 기능이 없다. API 재시작 시 기존 HTTP 연결은 끊길 수 있고 로그인 사용자는 다시 로그인 후 ID로 조회할 수 있다. 비회원 세션 소실 시에는 이전 작업 조회를 허용하지 않는다.

| 작업 상태 | 의미 |
|---|---|
| QUEUED | 접수 또는 재할당 대기 |
| RUNNING | 특정 실행 시도에 처리 권한 부여 |
| COMPLETED | 정상 채점 확정. WRONG_ANSWER, TIME_LIMIT, COMPILE_ERROR 등도 포함 |
| FAILED | Worker 통신·처리 오류 등으로 시도 횟수 소진 |
| TIMEOUT | 대기 또는 작업 전체 기한 만료 |
| CANCELLED | 소유자가 결과 확정 전에 취소 |

FAILED, TIMEOUT, CANCELLED는 오답으로 저장하지 않는다. 기존 방식으로 결과를 기다린 요청에는 각각 503, 504, 409를 반환한다. 사용자별 빈자리가 없으면 429, 전체가 찼으면 503과 Retry-After 3초를 반환한다. 기존 속도 제한과 구별하기 위해 대기열 포화 응답에 재시도 시점을 붙인다.

## 중복 방지와 장애 처리

[QueueSettings](../backend/src/main/java/com/aicoach/backend/service/queue/QueueSettings.java)의 설정 접두사는 aicoach.queue다. 아래 수치는 부하 측정 전에 정한 초기값이다.

| 설정 | 기본값 | 역할 |
|---|---:|---|
| capacity | 30 | 대기와 실행을 합한 전체 작업 한도 |
| per-owner | 6 | 한 소유자의 최대 미완료 작업 수 |
| wait-seconds | 120 | 처음 할당받기까지 최대 대기 시간 |
| job-seconds | 600 | 첫 할당 이후에도 최초 접수 시각부터 계산하는 전체 기한 |
| lease-seconds | 45 | 한 번에 보유할 수 있는 실행 권한. 테스트마다 갱신 |
| attempts | 3 | 장애 시 최초 실행을 포함한 최대 시도 수 |
| port | 19126 | API 내부 수신 포트. 127.0.0.1 전용 |

1. 전체 및 소유자별 자리에 유일성 제약을 걸어 동시에 들어온 요청도 한도를 초과하지 않게 한다. 종료 시 자리를 반납한다. 사용자별 상한은 독점을 줄이지만 엄밀한 순환 배정은 아니다.
2. 할당 시 준비 시각과 ID 순으로 한 행만 잠그며 이미 잠긴 행은 건너뛴다. 시도별 난수와 만료 시각을 기록한 뒤 즉시 DB 잠금을 놓는다. Docker 실행 중 DB 트랜잭션을 잡아 두지 않는다.
3. 재시작 시와 이후 매초 만료 작업을 확인한다. 연결 종료는 즉시 권한 만료로 바꾸고, 재시도 여력이 있으면 1초 후 배정한다. 실행 슬롯 부족은 실패 횟수에 합산하지 않으나 전체 기한은 늘어나지 않는다.
4. 결과 확정 시 작업 행을 잠그고 상태, 실행 권한, 시각과 문제 접근 권한을 확인한다. 기존 제출 저장·최초 정답 XP 지급과 작업 완료 기록을 한 트랜잭션에서 처리한다. 권한이 만료되면 전체를 되돌린다. 중복·지연 응답은 확정할 수 없다. 장애 시 실제 코드 실행은 반복될 수 있다.
5. 최종 상태에서 입력 원본과 실행 권한을 비운다. 응답과 중복 방지 키는 24시간 후 분당 최대 500행씩 정리한다. 기존 submissions와 experience에는 이 정리를 적용하지 않는다. 제출 코드 자체는 기존 제출 이력에 남는다. DB 백업·로그의 보관 정책은 별도로 관리한다.

## 안전한 QA

개발 DB를 대상으로 설정을 바꾸지 않는다. 승인된 재현 경로는 다음과 같다. 저장소 루트에서 실행한다. 이전 테스트와 마찬가지로 Docker에 MySQL 8과 5개 언어 실행 이미지가 있어야 한다.

```powershell
Push-Location backend
./gradlew.bat bootJar :judge-worker:jar --offline
Pop-Location
pwsh -NoProfile -File ./backend/qa-judge-queue.ps1
```

[재시작 검사](../backend/qa-judge-queue.ps1)는 새 MySQL 컨테이너의 임의 로컬 포트만 사용한다. 18091, 19135, 19136 포트가 비어 있어야 한다. 전용 프로세스에서 AICOACH_QUEUE_ENABLED를 true로 지정하고 Flyway 위치에 classpath:db/migration과 classpath:db/judge-queue를 함께 준다. V4를 적용한 DB를 다시 열 때는 큐를 꺼도 두 위치를 유지해야 Flyway가 이력을 검증할 수 있다. 기본 DB 위치에는 V4가 포함되지 않는다.

격리 MySQL 통합 테스트는 [JudgeQueueMySqlTest](../backend/src/test/java/com/aicoach/backend/service/queue/JudgeQueueMySqlTest.java)를 참조한다. AICOACH_MYSQL_TESTS가 1일 때만 새 컨테이너에서 실행된다. 해당 테스트만 선택할 때는 Gradle 루트의 :test 작업을 지정한다.

## 운영 전 남은 일

- 강제 종료 뒤 남은 컨테이너는 DB 권한 회수만으로 멈추지 않는다. 정상 종료 시 --rm, 시간·출력 초과 시 기존 개별 정리를 사용한다. 운영 전에는 Worker 전용 호스트에서 생성 주체·실행 시도·시작 시각을 검증할 라벨을 붙이고 독립 감시기가 만료된 해당 컨테이너만 정리하도록 한다. 이름 접두사만으로 다른 컨테이너를 일괄 삭제하지 않는다. 현재 자동 회수 감시기는 없다.
- 로컬 통신은 서명으로 무결성을 보호하며 암호화는 제공하지 않는다. 다른 서버로 이전할 때 상호 인증 TLS와 호스트 권한 분리, Docker 자체 실패와 사용자 종료 코드의 추가 구분이 필요하다.
- 오래 기다리는 기존 HTTP 연결과 상태 조회 부하를 줄이기 위해 화면을 작업 ID 조회 방식으로 전환한다. 부하 측정 후 대기 한도, 복구 시간과 보관 주기를 조정한다. AI·관리자 검증의 대기열 이전은 후속 범위다.
