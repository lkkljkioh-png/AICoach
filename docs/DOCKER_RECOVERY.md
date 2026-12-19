# 실행용 Docker 컨테이너 회수 운영 절차

기준 커밋은 codex/judge-worker의 da8b5c2다. [Worker 실행](JUDGE_WORKER.md), [일반 채점](JUDGE_QUEUE.md), [문제 검증](PROBLEM_JOBS.md)의 후속 변경이다. 이번 단계에는 DB 마이그레이션이 없다. 큐 사용 시 기존 V4와 V5가 필요하다.

## 실행과 회수 책임

DockerRunner는 기존 docker run --rm과 실행당 UUID 이름을 유지한다. 정상 종료와 컴파일 오류는 Docker가 자동으로 정리한다. Python·JavaScript의 5초, Java·C·C++의 20초 제한에는 생성과 시작 대기도 포함된다. 출력 상한은 16,384바이트다. CPU 0.5개, 메모리·스왑 각각 512m, PID 64개, 네트워크 없음, 읽기 전용 루트, UID/GID 65534, 모든 capability 제거와 no-new-privileges를 유지한다. 컴파일 소스와 바이너리는 컨테이너 내부 64m tmpfs /tmp에서만 생성한다. 호스트에 작업 경로나 볼륨을 만들지 않는다.

Worker와 API의 LocalProtocol 요청 프레임에 작업 유형, 서버가 발급한 작업 UUID, 난수 Lease의 SHA-256 지문을 포함하고 기존 인증 범위 안에 둔다. Lease 원문은 API 밖으로 보내지 않는다. 직접 호출은 DIRECT와 별도 UUID를 쓴다. 일반 큐에서는 같은 Lease로 여러 테스트를 수행할 수 있어 컨테이너마다 다른 시도 UUID를 발급한다.

Worker는 API의 기존 루프백 pull 포트에서 별도 인증된 조회 메시지를 사용한다. 매 요청의 난수 및 질의 내용에 응답 서명을 연결한다. 조회는 작업을 할당하거나 Lease를 연장하지 않는다. ExecutionLookup은 일반 작업의 RUNNING 또는 문제 작업의 VALIDATING, 작업 유형, Lease 지문, DB 시각 기준 Lease 만료와 전체 기한을 검사한다. 읽기 실패·인증 실패·작업 부재는 UNKNOWN으로 취급한다. Worker는 DB 연결 정보를 받지 않는다.

실행 중 500ms마다 해당 작업의 소유권을 확인한다. STALE 응답이 오면 Docker CLI와 하위 프로세스를 중단하고 해당 시도만 회수한다. 시간·출력 초과, 시작 실패 및 인터럽트에도 로컬 정리를 시도한다. 로컬 정리는 최대 5초 후 주기 회수에 넘긴다. 실행 프로세스의 응답 제한 30초를 고려한 값이다. 작업 취소 직전 전송된 Gemini HTTP 호출은 즉시 중단할 수 없으며 늦은 응답은 기존 작업 상태와 Lease 조건으로 차단된다.

## 식별·삭제 규칙

1. Worker 시작 직후와 이후 지정한 주기마다 docker ps -a로 앱 및 환경 레이블이 일치하는 후보의 전체 ID를 가져온다. 단일 스케줄러와 실행 중 플래그로 동일 Worker의 중첩 순회를 막는다.
2. 선택된 필드만 inspect한다. aicoach_app, aicoach_env, aicoach_worker, aicoach_attempt, aicoach_kind, aicoach_job, aicoach_lease, aicoach_limit, aicoach_seal을 확인한다. 앱 값은 aicoach-judge-v1이다. 마지막 필드는 컨테이너 설명 전용 무결성 서명이다. 세션, API 키, 인증 토큰, 코드, 입력, 사용자 ID를 레이블에 넣지 않는다. 이름은 aicoach-와 시도 UUID 조합이어야 한다.
3. 로컬에서 진행 중이면 주기 회수 대상에서 제외한다. 다른 Worker의 ACTIVE 응답도 보호한다. STALE인 경우 최초 관측부터 유예시간이 경과해야 한다. UNKNOWN 또는 DIRECT는 같은 전체 ID를 최초 관측한 이후 서명된 전체 실행시간과 유예시간이 모두 지나야 한다. 단조 시계를 사용하며 Worker 재시작 시 관측 시간은 처음부터 잰다.
4. 각 삭제 시도 직전에 회수 사유와 ID·이름·레이블·서명을 다시 확인한다. 로컬 강제 중단은 현재 Worker가 직접 발급해 실행 중인 시도와 대조한다. 삭제에는 64자리 전체 ID만 쓴다. 다른 Worker가 이미 삭제했거나 삭제 중이면 중지한다. 삭제 실패 시 한 순회에 최대 두 번 시도한다. 영구 장애 시 다음 순회에서 다시 확인하며 즉시 반복하지 않는다.
5. 삭제 및 실패는 Worker 표준 오류에 docker-cleanup, job, reason, removed, failures로 기록한다. 수치는 프로세스별 누적 명시적 삭제 성공과 작업 오류 건수다. Docker의 정상 자동 삭제는 제외한다. 대상을 확인할 수 없는 경우 작업 ID는 - 이다. 전체 inspect 결과, 실행 인수, CLI 오류 본문을 운영 로그에 복사하지 않는다.

## 설정 및 전환

| Worker 환경변수 | 기본값 | 운영 기준 |
|---|---|---|
| AICOACH_ENV | local | 배포 환경마다 다른 고정값. 영문 소문자 또는 숫자로 시작하고 이후 밑줄과 하이픈을 포함해 최대 48자 |
| AICOACH_CLEANUP_KEY | AICOACH_WORKER_KEY 값 사용 | 같은 환경의 회수 담당 Worker끼리 동일한 영속 키 사용. Base64로 인코딩한 32바이트 난수. 인증 키 순환과 분리하는 것을 권장 |
| AICOACH_REAP_SECONDS | 5 | 1~300초. 순회 완료 후 다음 검사까지의 대기. 짧은 채점의 Docker 조회 부담 고려 |
| AICOACH_REAP_GRACE_SECONDS | 3 | 1~300초. 첫 관측 직후의 생성·자동 삭제 경합 완화 |
| AICOACH_DOCKER_CLI_SECONDS | 3 | 1~5초. 목록·inspect·삭제 각각의 시간 제한. 기존 3초 삭제 한도 유지 |

운영에서는 배포마다 환경명과 키를 구분하고 비밀 관리 시스템에서 주입한다. 키를 명령행, 코드, 보고서에 기록하지 않는다. 같은 Docker 데몬을 쓰는 같은 환경의 Worker는 동일한 DB를 바라보는 API를 사용해야 한다. 키나 환경명을 바꾸기 전에 신규 접수를 중지하고 활성 작업 및 남은 컨테이너를 확인한다. 이전 서명을 검증하지 못하면 자동 삭제하지 않는다. 새 셸에서 임시 Worker 키가 재발급되는 로컬 환경도 동일하다. 기존 버전의 무레이블 컨테이너도 자동 삭제하지 않는다.

API와 Worker의 프레임 형식이 함께 변경됐다. 큐를 비운 뒤 양쪽을 같은 빌드로 전환하고, 롤백 시에도 함께 되돌린다. 최초 기동 전 Docker 접근 권한, 이미지, 키, 큐 포트를 확인한다. 관리자 초기화나 기존 DB 스키마 변경은 필요하지 않다.

장애 시 아래 명령은 조회만 수행한다. 운영 로그에서 작업 ID와 사유, 반복되는 list-failed, unverified, cleanup-deferred, remove-failed 항목을 확인한다.

```powershell
docker ps -a --no-trunc --filter label=aicoach_app=aicoach-judge-v1 --filter "label=aicoach_env=$env:AICOACH_ENV" --format '{{.ID}} {{.Names}} {{.Status}}'
```

Worker가 모두 중단되거나 Docker 데몬에 접근할 수 없는 동안은 회수가 지연된다. 동일 환경과 키로 Worker를 복구한다. 신원 확인 실패 시 키 및 환경 구성을 먼저 대조한다. 이름 접두어 또는 경과 시간만으로 삭제하지 않는다. 이미지·볼륨·네트워크 일괄 삭제를 수행하지 않는다. 호스트의 Docker 관리 권한 자체는 신뢰 경계다. 기존 실행 인수에는 인코딩된 소스가 포함되므로 Docker 소켓과 프로세스 조회 권한을 제한한다.

[QA 결과와 재현 방법](QA_REPORT.md)
