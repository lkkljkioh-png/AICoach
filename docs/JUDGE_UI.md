# 독립 채점 Worker 3단계 · 문제 풀이 화면

## 적용 범위

기준은 codex/judge-worker의 13ae1d6이다. [대기열 설정과 복구 절차](JUDGE_QUEUE.md)는 유지한다. 이번 단계에서는 DB 구조를 바꾸지 않는다. 기본 설정에서는 동기 응답을 계속 쓸 수 있다. 개발 DB에 V4를 적용하거나 대기열을 켜지 않았다. AI 원본 비교, 개인 문제 생성·검증, 관리자 검증은 기존 경로를 쓴다.

## 접수와 조회

1. [문제 풀이 화면](../frontend/src/pages/ProblemSolve.jsx)이 코드와 언어를 확인한다. [작업 관리 코드](../frontend/src/hooks/useJudgeJob.js)는 같은 클릭에서 두 번 접수하지 않도록 즉시 잠근다. 끝난 뒤 다시 누르면 새 요청 번호를 만든다.
2. [요청 코드](../frontend/src/api/problemsApi.js)는 기존 실행·제출 주소와 본문을 사용한다. Prefer 헤더 값은 respond-async, Idempotency-Key는 난수 16바이트의 32자리 16진수다. 기존 서버가 판정을 바로 돌려주면 조회를 시작하지 않는다.
3. 202 응답의 jobId로 GET /api/judge/jobs/{jobId}를 호출한다. 접수 응답이 유실되면 GET /api/judge/jobs/request/{key}로 찾는다. 코드를 자동으로 다시 보내지 않는다. [서버](../backend/src/main/java/com/aicoach/backend/controller/JudgeJobsController.java)가 로그인 계정 또는 비회원 세션으로 조회와 취소 권한을 확인한다. 요청 번호 자체에는 권한이 없다.
4. 응답이 끝난 뒤 다음 조회를 예약한다. 첫 조회는 즉시, 이후 0.9초, 6회부터 2초, 16회부터 5초, 숨겨진 탭은 최소 8초 간격이다. 조회 제한 시간은 8초, 연결 실패 시 재시도 간격은 1초부터 최대 15초다. 탭 복귀·온라인 전환 시 조회를 앞당긴다. 실행·제출 요청 제한은 그대로다.
5. 취소 중에는 조회를 멈추고 POST /api/judge/jobs/{jobId}/cancel 응답으로 최종 상태를 판단한다. 취소 응답을 받지 못하면 다시 조회한다. 완료·취소가 경합하면 먼저 확정한 DB 상태가 우선한다. 취소는 저장을 차단하며 실행 중인 컨테이너의 즉시 정지를 보장하지 않는다.

## 사용자에게 보이는 내용

[상태 표시](../frontend/src/components/JudgeJobStatus.jsx)는 접수 중, 접수 후 대기, 실행, 완료, 실패, 기한 초과, 취소를 구분한다. 대기 순번과 완료 시간은 표시하지 않는다. 포화 응답에는 재시도를 안내한다. COMPLETED는 채점이 끝났다는 뜻이다. 오답·컴파일 오류·실행 시간 초과도 정상 판정으로 기존 결과 영역에서 보여 준다. 작업 자체의 TIMEOUT은 별도로 안내한다.

같은 탭에서 사용자와 문제별로 마지막 접수 정보 하나를 24시간까지 복원한다. 서버 응답, 세션 쿠키, 코드 원문은 접수 정보에 넣지 않는다. 코드의 SHA-256 요약값과 언어·학습 모드가 일치해야 현재 결과를 표시한다. 다르면 이전 코드 표시와 간단한 판정만 남긴다. 코드 요약은 보안 연결 또는 localhost에서 사용하며 지원되지 않으면 복원된 결과를 이전 코드로 취급한다.

저장 직전에 페이지를 떠날 때만 미저장 초안을 해당 탭의 임시 저장소에 따로 보관한다. 다음 방문에서 같은 요청 번호인지 확인한 뒤 꺼내고 기존 자동 저장을 이어 간다. AI 학습 기록은 본인 세션의 코드를 조회한다. 브라우저 저장소 차단, 탭 종료, 브라우저 강제 종료나 비회원 세션 소실 때 복구를 보장할 수 없다. 다른 기기와의 초안 동기화나 제출 이력 전체 복구는 범위 밖이다.

## 경험치 정합성

[작업 확정](../backend/src/main/java/com/aicoach/backend/service/queue/JudgeQueue.java)에서 MySQL의 기본 반복 읽기 방식은 처음 일반 조회한 시점의 데이터를 계속 보여 줄 수 있다. 동시에 정답인 두 작업에서 두 번째가 문제 조회를 먼저 하면 앞선 지급 내역을 보지 못해 미지급 이유나 누적 레벨을 잘못 계산할 수 있다. 정답 제출은 작업 행 확인 후 사용자 행을 먼저 잠그고 문제 접근 권한을 다시 읽는다. 제출과 최초 보상, 작업 결과는 여전히 한 번에 확정한다. UI는 완료 결과에 포함된 보상만 표시하며 별도로 경험치를 요청하지 않는다.

## 재검증

새 MySQL 8 컨테이너와 전용 QA 계정만 사용한다. 개발 DB를 가리키는 상태로 실행하지 않는다. JUnit은 AICOACH_MYSQL_TESTS=1에서 전체 실행한다. 실제 강제 종료는 backend/qa-judge-queue.ps1을 별도 프로세스에서 실행한다.

[브라우저 검사](../frontend/qa-tests/judge-ui.spec.mjs)는 API 8080, Vite 5173, QA 쿠키 AICOACH_QA_SESSION을 사용한다. 새 DB에 V1~V4와 예제 문제를 준비하고 대기열을 켠 뒤 Worker의 AICOACH_WORKER_CAPACITY를 1로 설정한다. 이 설정은 두 사용자의 대기 상황을 만들기 위한 테스트 전용이다. 격리를 확인한 후에만 AICOACH_QA_ISOLATED와 AICOACH_QA_JUDGE_UI를 1로 지정한다. frontend에서 실행한다.

```powershell
node node_modules/@playwright/test/cli.js test -c playwright.qa.config.mjs --trace=off --reporter=list --timeout=120000 judge-ui
```

실제 실행과 모의 응답의 구분 및 결과는 [QA 기록](QA_REPORT.md)을 참조한다. 별도 호스트의 보안 격리, 장기 부하와 강제 종료 후 남는 컨테이너의 자동 회수는 운영 전 과제다.

## 2026-12-18 최종 핵심 기능 재검증

- Backend JUnit: 208/208 PASS
- Worker 및 Protocol JUnit: 6/6 PASS
- 전체 JUnit: 214/214 PASS
- Frontend Build: PASS
- Frontend ESLint: PASS
- Backend 및 Worker Build: PASS
- Worker 및 API 강제 종료 후 작업 복구: PASS
- 경험치 동시성 반복 테스트: 3/3 PASS
- 신규 채점 UI 테스트: 11/11 PASS
  - 작업 복구 및 사용자 분리: 4/4
  - 네트워크 및 장애 처리: 2/2
  - 5개 언어 실행 및 제출: 5/5

### 테스트 환경 개선
- 임시 MySQL의 실제 인증 및 SQL 실행을 통한 준비 상태 확인
- 회원가입 Rate Limit에 따른 테스트 간 간섭 확인
- 테스트 그룹별 API 서버 및 임시 DB 분리
- 서비스 보안 정책 변경 없이 테스트 통과
- 최종 자동화 스크립트: backend/qa-judge-ui.ps1

### 데이터 보호
- 별도 MySQL 컨테이너에서 Flyway V4 적용 및 검증
- 기존 개발 DB 대상 마이그레이션 미실행
- 테스트 종료 후 임시 DB 및 서버 정리 확인

### 남은 과제
- 최신 코드 기준 Playwright 전체 회귀 검증
- AI 비교 채점 및 관리자/개인 문제 검증 대기열 전환
- 고아 Docker 컨테이너 자동 회수
- 장시간 부하 테스트
- 실제 호스트 단위 보안 격리
- 클라우드 배포 및 운영 보안 검증
