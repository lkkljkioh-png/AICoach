# 독립 채점 Worker 1단계 · 같은 PC에서 실행

이 문서는 1단계 기본 직접 호출 모드를 설명한다. 현재 프로토콜과 컨테이너 정리는 [회수 운영 절차](DOCKER_RECOVERY.md)를 참조한다. 일반 실행·제출 대기열은 [2단계 안내](JUDGE_QUEUE.md)를 따른다.

## 적용 범위

Worker는 사용자 코드를 실행하는 별도 Java 프로그램이다. API가 테스트 케이스 하나씩 실행을 요청하고 결과를 기다린다. 이 구조는 동기식이다. MySQL 작업 대기열, 비동기 API, 클라우드 배포는 포함하지 않는다. 추가 클라우드 요금은 없다. 월 10,000원 예산에 맞는 별도 호스트는 아직 선정하지 않았다.

```text
React → 기존 API → JudgeService → JudgeWorkerClient
                     ↑                  ↓ 127.0.0.1 TCP
                결과 비교           JudgeWorker → DockerRunner
                     ↓                                 ↓
        제출 기록 · XP · 랭킹                   일회용 컨테이너
```

- 공개 문제 실행은 예제 입력을 사용하며 비회원도 가능하다. 제출은 로그인 후 전체 테스트를 순차 실행한다. 오류 또는 첫 오답에서 중단한다. 줄바꿈 통일과 끝 공백 처리, 응답 형식, 기존 20개 상한은 API가 관리한다.
- AI 원본 및 수정본 비교는 AICodingSessionController에서 같은 제출 판정 경로를 두 번 호출한다. 일반 제출 기록을 만들지 않는다.
- AIProblemStorageService는 관리자 및 개인 문제의 5개 언어 × 5개 테스트를 같은 실행 경로로 검증한다. 성공 후 기존 트랜잭션 안에서 저장한다. 개인 문제 자동 생성의 422 재생성 정책에 Worker 장애 503을 넣지 않는다.
- API만 정답과 사용자 정보를 보유한다. Worker에는 언어·소스·표준 입력만 전달한다. Worker는 실행 상태와 출력만 돌려준다. 기대 출력, 세션, 문제 ID, DB 접근 정보, Gemini 키, XP는 전달하지 않는다.
- 기존 JudgeCapacityService가 API에서 진행 중인 실행 수를 제한하고 Worker도 별도로 기본 3개를 제한한다. 두 제한 중 작은 값이 적용된다. 대기열이 없어 포화 시 503이다.

## 빌드와 로컬 시작

Java 25, PowerShell 7.4 이상, Linux 컨테이너를 실행하는 Docker 환경이 필요하다. 기존과 같이 python:3.12-alpine, node:22-alpine, eclipse-temurin:21-jdk-alpine, gcc:14 이미지를 사전에 준비한다. Worker는 누락된 이미지를 자동으로 받지 않는다. 저장소 루트에서 다음을 실행한다.

```powershell
Set-Location backend
./gradlew.bat bootJar :judge-worker:jar
$workerId = ./start-local-worker.ps1
```

스크립트는 현재 PowerShell에 AICOACH_WORKER_KEY가 없으면 32바이트 난수로 생성한다. 출력하거나 파일에 기록하지 않는다. 같은 PowerShell에서 기존에 사용하던 **격리된 QA DB 설정을 확인한 후** API를 시작한다. 이미 실행 중이던 API는 새 키를 자동으로 읽지 않는다. 예를 들어 격리 DB 설정이 준비된 경우 아래처럼 실행한다.

```powershell
java -jar ./build/libs/backend-0.0.1-SNAPSHOT.jar
```

Worker는 API와 독립적으로 시작·종료할 수 있다. 종료할 때는 실행 중인 채점이 끝난 뒤 같은 PowerShell에서 아래 명령을 사용한다. 재시작 시 같은 세션의 키를 쓴다. 셸을 닫기 전에 두 프로세스를 모두 종료한다. Worker만 새 키로 실행하면 기존 API와 통신할 수 없다.

```powershell
Get-Process -Id $workerId
# 위 PID가 이번에 실행한 Worker인지 확인한 다음 종료
Stop-Process -Id $workerId
```

기본 주소는 127.0.0.1, 기본 포트는 19125다. 필요하면 시작 전에 AICOACH_WORKER_PORT를 두 프로세스에 동일하게 설정한다. AICOACH_WORKER_CAPACITY로 Worker 실행 수를 1~64에서 지정할 수 있지만 로컬 기본값 3부터 측정한다. API의 기존 aicoach.judge.max-concurrent 설정은 유지한다.

스크립트는 Windows와 Java, Docker CLI에 필요한 환경변수와 Worker 설정만 새 프로세스에 허용한다. API 실행 셸에서 직접 Worker JAR를 시작하면 셸의 환경을 상속하므로 제공된 스크립트를 사용한다. 별도 서비스로 옮길 때는 전용 OS 계정과 별도 실행 환경에서 필요한 변수만 주입한다. 비밀키를 명령줄, 로그, 테스트 보고서, Git에 넣지 않는다.

## 구현 위치

| 경로 | 역할 |
|---|---|
| [JudgeService](../backend/src/main/java/com/aicoach/backend/service/JudgeService.java) | 문제 권한 확인, 정답 비교와 실행 위임 |
| [JudgeWorkerClient](../backend/src/main/java/com/aicoach/backend/service/JudgeWorkerClient.java) | 로컬 연결과 오류 응답 변환 |
| [LocalProtocol](../backend/judge-protocol/src/main/java/com/aicoach/judge/LocalProtocol.java) | 양쪽의 데이터 형식, 인증과 크기 제한 |
| [JudgeWorker](../backend/judge-worker/src/main/java/com/aicoach/worker/JudgeWorker.java) | 독립 실행 진입점, 연결 및 실행 수 제한 |
| [DockerRunner](../backend/judge-worker/src/main/java/com/aicoach/worker/DockerRunner.java) | 기존 다섯 언어 실행과 정리 |
| [시작 스크립트](../backend/start-local-worker.ps1) | Worker 환경 분리 및 실행 |
| [클라이언트 테스트](../backend/src/test/java/com/aicoach/backend/service/JudgeWorkerClientTest.java) | 키 누락과 연결 불가 |
| [Worker 테스트](../backend/judge-worker/src/test/java/com/aicoach/worker/JudgeWorkerTest.java) | 인증, 형식, 실행 수, Docker 설정 |
| [중단 검사](../frontend/qa-tests/worker-offline.spec.mjs) | Worker가 없을 때 일반 기능과 저장 데이터 확인 |

## 통신과 제한

1. 연결마다 API와 Worker가 각각 32바이트 난수를 만든다. Worker가 두 난수에 대한 HMAC-SHA256 서명을 먼저 보낸다. API는 서명 확인 전에는 소스코드를 전송하지 않는다.
2. 요청과 응답도 각각 용도를 구분해 두 난수와 본문을 서명한다. Worker는 인증과 입력 검사가 끝난 뒤에만 실행한다. 한 연결에 한 요청만 허용한다. 이 방식은 상대방 확인과 변조 방지를 제공한다. 본문은 암호화되지 않는다. 외부 서버에 포트를 열지 않는다.
3. 요청은 256 KiB, 응답은 64 KiB 이내의 길이 지정 UTF-8 필드로 전송한다. 코드 12,000자, 입력 65,535자, 컨테이너 출력 16,384바이트를 제한한다. 허용한 5개 언어와 실행 상태만 처리한다. 인증 단계 읽기 제한 2초, 결과 읽기 제한 30초, 연결 전체 상한 35초는 각각 한 케이스에 적용한다.
4. 실행 제한은 Python·JavaScript 5초, Java·C·C++ 컴파일 포함 20초다. Java 제출은 기존 JDK 21이다. 네트워크 차단, 읽기 전용 루트, 비root, 권한 제거, 권한 상승 차단, CPU 0.5, 메모리 및 메모리+스왑 512 MiB, PID 64, 임시 공간 64 MiB, 자동 삭제, Docker 로그 및 자동 이미지 다운로드 비활성화를 유지한다.
5. 키 누락, 잘못된 상대, 연결 실패, 실행 슬롯 포화, Worker 비정상 응답은 503으로 처리한다. API 자체에서 사용자 코드를 대신 실행하지 않는다. 정상 채점의 TIME_LIMIT, WRONG_ANSWER 등은 기존 정책대로 저장한다.

## 한계와 다음 단계

- 한 PC 안의 분리는 운영 격리가 아니다. 같은 사용자나 호스트의 권한, Docker 접근 권한, 사용자 프로세스 목록 노출은 별도 통제해야 한다. 기존 실행기는 Base64 형태의 코드를 명령 인자로 사용한다. Base64는 암호화가 아니다.
- 강제 종료 시 실행 중인 컨테이너의 회수와 작업 복구를 보장하지 않는다. 컨테이너 정리 실패 및 Docker 자체 실패와 사용자 종료 코드 구분을 추가 검증한다. 실행 중 강제 종료와 유휴 시 Worker 중단을 구분한다.
- 다음 단계는 승인 후 API가 관리하는 MySQL 작업 대기열, 재시도, 중복 제출·XP 방지, 고아 컨테이너 회수다. Worker에는 DB 자격 증명을 주지 않는다. 원격 통신 전에는 상호 인증 TLS와 별도 호스트 권한 분리를 적용하고 API의 Docker 접근 권한을 운영체제에서도 제거한다.
- 현재 클라우드 사업자는 미정이다. AWS SDK, SQS, Redis, Kubernetes와 신규 Flyway 파일은 사용하지 않는다.
