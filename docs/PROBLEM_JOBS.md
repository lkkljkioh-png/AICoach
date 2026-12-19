# 문제 생성과 정답 검증 대기열

기준은 codex/judge-worker의 94fc610이다. [기존 채점 대기열](JUDGE_QUEUE.md)과 [화면 복구](JUDGE_UI.md)의 후속 변경이다.

## 활성화와 데이터

기본 설정은 동기 호환 모드다. 승인된 환경에서 API와 Worker 양쪽에 `AICOACH_QUEUE_ENABLED=true`를 적용하고 API의 `SPRING_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/judge-queue`를 설정해야 한다. V4가 이미 있다면 같은 경로에서 V5가 추가된다. 두 프로세스는 [Worker 운영 절차](JUDGE_WORKER.md)에 따라 인증 키와 루프백 포트를 공유한다. Worker에 Gemini, 관리자, DB 자격 증명을 전달하지 않는다.

V5는 problem_jobs와 짧은 배정 결정을 직렬화하는 problem_job_limits만 만든다. V1~V4는 그대로다. validate, clean-disabled=true, baseline-on-migrate=false를 유지한다. 실제 DB 전환 전 백업과 복구 연습, 작업을 비운 뒤 전환할 시간대를 확보한다. 큐를 끌 때도 적용한 Flyway 경로를 유지한다. 진행 중 작업을 남기고 끄면 재활성화까지 처리되지 않으며 기한이 지나면 TIMEOUT이 된다.

## 기존 호출과 변경 이유

- 일반 실행·제출은 JudgeController → JudgeJobsController → JudgeQueue → WorkerPullServer → 인증된 Java Worker 경로다. JudgeService.grade에서 비교하고 JudgeQueue.finish가 제출과 XP를 확정한다. 이 작업에만 기존 judge_jobs 슬롯을 쓴다.
- 관리자 /generate는 Gemini 미리보기, /save는 검증과 미공개 저장, /publish는 별도 공개다. 개인 /generate는 추천 또는 수동 옵션으로 생성하고 검증과 소유권 저장까지 처리한다. 개인 /save는 입력받은 문제부터 검증한다. 이전에는 HTTP 요청 하나가 5개 언어 각 5개 테스트를 기다렸고 자동 생성은 최대 세 번 반복했다.
- 기존 저장 트랜잭션은 이미 외부 호출 뒤에 시작했다. 새 경로에서도 추천과 제목 조회, 작업 배정, Gemini, Worker 실행, 저장을 분리한다. 중복 제목 또는 오답은 자동 재생성 없이 실패한다. 사용자가 다시 요청할 수 있다.
- Docker 프로세스를 직접 만드는 곳은 Worker의 DockerRunner다. AI 코딩 세션의 원본·수정본 비교와 큐 비활성화 시 기존 채점은 JudgeService와 JudgeWorkerClient의 인증된 직접 호출을 유지한다. Docker 제한과 Worker 프로토콜은 변경하지 않았다.

## 요청과 상태

기본 경로는 관리자 `/api/admin/problems`, 개인 `/api/learning/personalized-problems`다. 큐 사용 시 POST /generate 및 /save는 202와 jobId, requestKey, kind, jobStatus, passed, language, result, message를 반환한다. GET /jobs/{requestKey}로 조회하고 POST /jobs/{requestKey}/cancel로 취소한다. 소유자와 관리자 경로 구분을 함께 확인한다. 관리자 요청은 기존 인터셉터에서 본문 처리 전 users.role을 검사한다.

- 각 작업마다 Idempotency-Key를 생성하고 재전송 시 같은 키와 내용을 사용한다. 같은 키로 다른 내용을 보내면 409다. 키 생략 시 서버에서 새 키를 부여하므로 재전송 보장을 받으려면 클라이언트 키가 필요하다. 기존 API 빈도 제한은 재전송에도 적용된다.
- 브라우저는 POST 전 같은 탭의 sessionStorage에 키만 기록한다. 응답을 잃어도 GET으로 복구한다. 세션이 사라지면 재로그인 후 같은 화면을 연다. 개인 결과에는 정답 코드와 숨은 사례를 포함하지 않는다. 관리자 미리보기는 정답을 포함하므로 접근 권한과 DB 백업 보호가 필요하다. 종료 시 작업 입력을 지우고 결과와 키는 약 하루 후 삭제한다.
- QUEUED → GENERATING → WAITING → VALIDATING을 거친다. 관리자 미리보기는 GENERATING에서 COMPLETED로 끝나며 직접 저장 요청은 WAITING부터 시작한다. 검증은 Python, JavaScript, Java, C, C++ 순서로 한 건씩 수행한다. 각 통과 후 다시 WAITING으로 돌아가며 25개 통과 시 VERIFIED가 된다.
- VERIFIED 행 잠금 → 사용자 행 잠금 → 역할과 활성 개인 문제 30개 한도 재확인 → 문제·테스트·소유권·COMPLETED 결과를 한 트랜잭션에 저장한다. 관리자 개인 한도 예외는 유지한다. 개인 문제는 관리자 공개 API에서도 거절한다. 문제 검증은 제출이나 경험치를 만들지 않는다.
- 접수는 사용자당 한 건, 전체 열 건이다. 생성은 최대 두 건, 검증은 전체 한 테스트씩 배정한다. 일반 채점 세 건 후 검증을 우선하고 어느 한쪽이 비면 다른 쪽이 진행한다. 검증 작업끼리는 준비 시각 순으로 순환한다. 이미 실행 중인 테스트를 선점하지 않는다.
- 생성 Lease는 420초, 검증 Lease는 45초, 전체 기한은 30분이다. 기존 Gemini 연결 10초·읽기 120초 제한과 503에 한한 최대 세 번 호출을 유지한다. Lease 만료는 해당 단계에서 세 번까지 시도하며 지연 후 재배정한다. 이전 토큰 또는 만료된 결과는 거부한다. 저장 오류는 롤백 후 5초 간격으로 최대 세 번 시도한다. DB 장애 중에는 복구 후 상태와 기한을 다시 판정한다.
- CANCELLED, TIMEOUT, FAILED는 저장할 수 없다. 취소 시 이미 전송한 Gemini 요청이나 실행 중인 컨테이너가 즉시 멈추지는 않는다. 유실된 외부 응답은 재호출 비용이 발생할 수 있다. 기존 AI 빈도 제한기는 프로세스 메모리 기반이라 여러 API 인스턴스의 총 호출량을 보장하지 않는다.

[실행 결과와 남은 검증](QA_REPORT.md)
