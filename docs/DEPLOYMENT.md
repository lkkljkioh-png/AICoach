# STEP 5 배포 절차

2026-12-22 기준 브랜치는 codex/judge-worker, 기준 커밋은 6f45d9f다. 2027년 1월 초 공개 여부는 [보안 판정](SECURITY.md)에 따른다. 현재 패키지는 로컬 또는 폐쇄된 신뢰 사용자 리허설용이다. AWS 리소스와 도메인은 만들지 않았다.

## 환경 경계

| 환경 | 설정과 데이터 |
|---|---|
| 개발 | 기존 기본 프로필과 DB_PASSWORD, Vite 개발 서버 및 localhost API를 유지한다. |
| 테스트 | qa는 기존 설정상 Hibernate update가 가능하다. ops/verify.py는 별도 MySQL과 validate로 덮어쓴다. 운영 DB에 qa를 사용하지 않는다. |
| 운영 | 이미지의 prod 단일 프로필, HTTPS 단일 Origin, 세션 쿠키, Flyway V1~V5, JPA validate를 사용한다. Web만 127.0.0.1:8443에 바인딩한다. |

## Linux에서 리허설

1. 전용 호스트에 JDK 25, Node 22 최신 패치와 npm, Python 3, Docker Engine과 Compose v2, Bash, flock, OpenSSL, age, Trivy를 준비한다. Git 전체 이력이 필요하다. 테스트에는 mysql:8.0, mysql:8.4, python:3.12-alpine, node:22-alpine, gcc:14, eclipse-temurin:21-jdk-alpine이 필요하다. 운영용 DB와 채점기는 별도 태그로 빌드한다. 운영 승인 전 모든 태그를 검증된 digest로 고정한다.
2. 저장소 루트에서 `bash ops/run.sh init`을 실행한다. ops/prod.env를 0600으로 유지한다. 자동 생성한 DB 암호 3개와 Base64 32바이트 키 2개는 각각 독립적으로 보관한다. AICOACH_ADMIN_EMAIL은 예약 주소다. 관리자 생성은 기본 비활성이다. 최초 관리자만 [기존 절차](ARCHITECTURE.md)에 따라 일회성 환경 주입 후 제거한다. JWT는 사용하지 않는다.
3. AICOACH_FRONTEND_ORIGIN에 경로 없는 HTTPS Origin(리허설 예시 https://localhost:8443), GEMINI_API_KEY에 전용 제한 키, AGE_RECIPIENT에 별도 보관한 age 개인키의 공개 수신자, RELEASE에 재사용하지 않을 태그를 설정한다. 환경변수 우선순위 충돌을 피하려면 깨끗한 셸을 사용한다. ops/tls에 fullchain.pem과 privkey.pem을 배치하고 Nginx 사용자에게만 키 읽기를 허용한다. 갱신 후 web을 재기동한다.
4. `bash ops/run.sh build` 후 `bash ops/run.sh scan`을 실행한다. 고위험 이상 및 검사 오류를 모두 해소한다. 아래 회귀 검증과 복원 검증을 완료한다. build는 기존 산출물을 정리하므로 격리 체크아웃을 사용한다.
5. 신뢰된 리허설에서만 `bash ops/run.sh deploy`를 실행한다. 중단 시간이 있다. 이미지 확인 후 앱을 정지하고 DB를 백업한 다음 기동한다. 첫 실행의 빈 DB 백업은 복구 기준으로 사용하지 않는다. `bash ops/run.sh status`와 실제 로그인·채점·로그아웃으로 확인한다. 초기 DB에는 문제 시드를 자동 적재하지 않는다.

## 재현 가능한 검증

격리 머신에서만 실행한다. 테스트에 사용하는 8080, 5173, 18991, 18992 포트는 비워 둔다. 운영 키와 개발 DB 변수를 상속하지 않는다. smoke는 local 태그를 사용하므로 별도 테스트 빌드에서 RELEASE=local로 지정한다.

```bash
(cd backend && AICOACH_MYSQL_84=1 AICOACH_MYSQL_TESTS=1 AICOACH_DOCKER_TESTS=1 bash gradlew test :judge-worker:test bootJar :judge-worker:jar)
(cd frontend && npm ci && npm run build && npx playwright install chromium)
python3 ops/scan.py
python3 ops/verify.py
DOCKER_GID=$(stat -c %g /var/run/docker.sock) python3 ops/smoke.py
```

smoke는 빌드된 이미지와 임시 인증서로 별도 프로젝트를 생성하고 해당 프로젝트의 볼륨까지 제거한다. verify는 Docker의 임시 MySQL 두 개와 더미 키로 동작한다. Python 최적화 옵션은 assertion을 비활성화하므로 사용하지 않는다. 실제 부하 회귀는 [기존 절차](LOAD_TEST.md)를 사용한다.

## AWS 승인 전

- 월 1만원은 목표 한도이며 견적이 아니다. 서울 리전 기준 인스턴스 두 대, 스토리지·스냅샷·공인 IPv4·트래픽·로그·백업·Gemini·세금과 환율을 다시 산정한다. 예산이 부족하면 비공개 검증만 유지한다.
- 기본 메모리 상한은 앱 768, DB 768, Worker 256, 웹 128, 동시 채점 1개당 512 MiB다. 합계 2432 MiB 외에 OS와 Docker 여유가 필요하다. DB_RAM, API_RAM, WORKER_RAM, JUDGE_LIMIT, DB_POOL을 조정하며 실제 Linux에서 OOM, p95, GC, PID, 디스크와 lease 회복을 재측정한다.
- Worker 호스트·자격증명·네트워크를 분리하고 IMDS를 비활성화한다. DB와 Worker 포트는 인바운드를 열지 않는다. 관리자 접근은 별도 사설 경로로 제한한다. HTTPS 인증서 체인과 갱신, DNS, 방화벽, TLS 신뢰, 비용 알림, 복구 훈련을 검증한다. 이 패키지에서 바인딩만 변경해 공개하지 않는다.

## STEP 5-2 분리 배포 리허설

운영 DB 후보는 mysql:8.4.13 기반 비루트 이미지다. mysql84 볼륨을 새로 생성한다. 기존 mysql 볼륨은 연결하거나 변경하지 않는다. 이전 운영 볼륨 감지 시 run.sh가 배포를 중단한다. [복구 절차](OPERATIONS.md)를 따라 새 볼륨의 검증을 마치고 운영자가 ops/.migration-reviewed 파일로 전환 검토를 기록한 경우에만 해제한다. 개발 DB와 공유하지 않는다.

로컬 단일 호스트용 run.sh와 분리 배포용 Compose 프로젝트를 혼용하지 않는다. 릴레이와 Worker는 검증한 동일 릴리스 이미지로 준비한다. 4종 채점 이미지는 aicoach-judge-{python,node,java,gcc}:52이며 prod Worker만 사용한다. 이미지 태그를 재사용하지 말고 배포 시 ID를 기록한다. 다음은 실제 호스트에 적용하기 전의 구성 검사다.

```bash
cd ops
docker compose --env-file api.env -p coach-api -f compose.yml -f api-host.yml config --services
docker compose --env-file worker.env -p coach-worker -f worker-host.yml config --services
```

- API 호스트에는 db, api, web, relay만 표시돼야 한다. api.env는 prod.env.example 기반으로 BIND_IP와 PEER_IP를 추가한다. Compose가 비활성 서비스도 보간하므로 DOCKER_GID는 0, AICOACH_CLEANUP_KEY는 disabled로 채운다. 실제 정리 키를 넣지 않는다. cohost-disabled 프로필을 활성화하지 않는다.
- Worker 호스트에는 worker, relay만 표시돼야 한다. worker.env.example에 정의한 값만 사용한다. DB·Gemini·관리자·클라우드 자격증명은 금지한다. 공통 Worker 인증 키와 별도 정리 키는 각각 독립적인 32바이트 난수를 Base64로 인코딩한다.
- BIND_IP는 해당 호스트 사설 IPv4, PEER_IP는 반대 호스트 사설 IPv4다. 각 호스트 ops/identity에 전용 CA 공개 인증서 ca.pem, 자신의 chain.pem 및 key.pem만 설치한다. 개인키는 UID 10001만 읽을 수 있게 한다. SAN은 api.aicoach.internal 또는 worker.aicoach.internal을 각각 사용한다. 같은 인증서를 양쪽에서 재사용하지 않는다.
- 실제 리허설은 아래 게이트를 만족할 전용 네트워크에서만 같은 명령의 config --services를 up -d --no-build --wait로 바꿔 수행한다. 29443 포트에 평문이나 공인 IP를 사용하지 않는다. API/Worker 교체 시 네임스페이스를 공유하는 릴레이도 재생성한다. 19125·19126을 호스트에 게시하지 않는다.

### Linux 및 AWS 승인 체크리스트

아래 실환경 항목은 전부 **NOT RUN**이다. 결과·시각·이미지 ID와 담당자를 기록한다.

| 검증 | 실행 방법과 합격 기준 |
|---|---|
| seccomp·AppArmor | Docker info의 보안 옵션과 실행 중 자식의 docker inspect, /proc/1/status 및 /proc/1/attr/current를 확인한다. Seccomp 2, NoNewPrivs 1, CapEff 0, AppArmor enforce가 필수다. 프로필 비활성 또는 unconfined는 실패다. [seccomp](https://docs.docker.com/engine/security/seccomp/) · [AppArmor](https://docs.docker.com/engine/security/apparmor/) |
| 실행기 격리 | 별도 Worker에서 비밀 없는 합성 작업으로 5개 언어, 출력·시간·PID·메모리·디스크 제한, 네트워크 차단, 종료 후 잔여물을 확인한다. 자식은 65534, rootfs 읽기 전용, 외부 경로와 호스트 마운트가 없어야 한다. VM 또는 승인한 추가 격리 실증 전 공개하지 않는다. |
| Docker 소켓 | 컨테이너 마운트와 호스트 리스너를 확인한다. Worker만 로컬 Unix 소켓을 가지며 API·릴레이·제출 코드에는 소켓이 없어야 한다. TCP 2375·2376은 사용하지 않는다. |
| IMDS·IAM | 인스턴스 설정에서 IMDS 비활성 및 양쪽 IP 계열의 메타데이터 경로 차단을 확인한다. 자격증명을 읽지 않는 연결 확인만 한다. Worker 역할과 정적 키는 없어야 한다. API는 IAM Access Analyzer로 실제 필요 동작과 리소스만 허용한다. [IAM](https://docs.aws.amazon.com/IAM/latest/UserGuide/best-practices.html) |
| SG·호스트 방화벽 | AWS Reachability Analyzer와 허가된 합성 연결 검사로 양쪽 29443은 상대 SG만 허용하고 Worker에서 3306·8080·443과 임의 송신은 거부함을 확인한다. 외부에서는 승인한 HTTPS 진입점만 접근 가능해야 한다. [SG](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/security-group-rules-reference.html) |
| mTLS·복구 | 올바른 SAN으로 실제 제출과 pull을 시행한다. 잘못된 CA·SAN·만료 인증서는 거부해야 한다. 작업 중 통신을 끊고 45초 lease 만료 후 복구해 제출 중복 0, XP 1회, 고아 0을 확인한다. |
| 성능·안정성 | STEP 3과 같은 부하·데이터·동시성으로 p95와 오류율을 비교한다. 24시간 이상 관찰하며 OOM·미회수 작업·XP 중복 0건, 디스크 80% 미만, 대기열 소진 및 메모리 안정화를 확인한다. |
| 비용 | [AWS 계산기](https://docs.aws.amazon.com/pricing-calculator/latest/userguide/what-is-pricing-calculator.html)로 서울 리전 730시간, 두 호스트, IPv4, 스토리지, 전송, 로그, 백업과 추가 격리 비용을 입력한다. 환율·세금·AI 포함 월 1만원 이하인지 검토하고 실제 청구로 대조한다. 초과 시 공개를 보류한다. |
