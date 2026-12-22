# STEP 5 보안 판정

**공개 배포 차단**. 신뢰되지 않은 코드 실행을 API와 DB가 있는 Docker 호스트에 허용하지 않는다. 로컬 기능 검증 결과만으로 이 판정을 해제할 수 없다. [검증 기록](QA_REPORT.md)과 [배포 조건](DEPLOYMENT.md)을 함께 확인한다.

## STEP 5-2 이미지 판정 · 2026-12-22

Trivy 0.77.0, 취약점 DB v2 갱신 시각 2026-12-22 07:12:42 UTC를 사용했다. 전체 심각도를 검사했고 예외 목록을 사용하지 않았다. 아래는 패키지별 중복을 포함한 건수다. [CVE별 패키지·설치 버전·수정 버전·영향 및 조치](qa/STEP5_2_CVE.csv)에 DB 후보와 최종 채점기의 HIGH 이상, 채택 DB와 Python의 하위 등급도 수록했다.

| 이미지 | CRITICAL | HIGH | 결정 |
|---|---:|---:|---|
| Docker 공식 mysql:8.0 및 8.0.46 | 2 | 199 | 두 태그의 digest 동일. 기존 데이터 유지용 |
| Docker 공식 mysql:8.4 및 8.4-oraclelinux9 | 2 | 37 | 두 태그 모두 8.4.13. 파생 기반 |
| Oracle container-registry.oracle.com/mysql/community-server:8.4 | 0 | 96 | 8.4.13. 스캔만 수행 |
| aicoach-mysql:8.4.13-1 | 0 | 0 | 새 운영 볼륨의 후보. LOW 2건 잔존 |

기준 sha256 digest는 8.0이 `7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b`, 공식 8.4가 `40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea`, Oracle 대안이 `c01dbe11c31f1a0c417eac202afbfba98b2a6fdbfd023eabe4f50c326f1ff55c`다. ops/mysql.Dockerfile은 공식 8.4의 digest를 고정한다. 파생 이미지의 로컬 ID는 `sha256:315b5bd136cb0874d121df2abe271f8dec92b0ca3919c9c404a3b0efee80178e`다. 레지스트리에 올리지 않았으므로 배포 digest는 별도 확인한다.

8.0 HIGH는 Oracle Linux 패키지 162건, MySQL Shell Python 8건, gosu Go 표준 라이브러리 29건이다. mysqld 본체로 직접 분류된 HIGH 이상은 없었다. OpenSSL·glibc 등 공유 라이브러리는 실제 사용 기능에 따라 DB 프로세스에도 영향을 줄 수 있다. Trivy가 서버의 모든 결함을 탐지한다는 보장은 없다. [Oracle 2026년 10월 CPU](https://www.oracle.com/security-alerts/cpuoct2026.html)의 MySQL Server 영향 버전 중 8.4.12까지 해당하는 항목과 구분했다. 공개 직전 CPU와 배포 OS 권고를 다시 대조한다.

- [CVE-2026-144304](https://github.com/advisories/GHSA-6q48-6c7w-9gw2)는 certifi 2026.2.25의 신뢰 목록에 영향을 준다. 수정 버전은 2026.10.18이다. Shell에서 외부 TLS를 사용할 때 신뢰 범위가 문제다. 서비스가 사용하지 않는 mysql-shell 패키지를 제거했다.
- [CVE-2025-68121](https://pkg.go.dev/vuln/GO-2026-4337)은 Go 1.24.6의 특정 TLS 세션 재개 조건에 해당한다. 1.24.13 또는 1.25.7에서 수정됐다. 권한 전환만 하는 gosu에서 해당 경로가 실행된 증거는 없다. mysql UID로 직접 시작하고 gosu를 제거했다.
- 채택 DB의 GnuTLS LOW 두 건은 3.8.10-10.el9_9 수정판을 다음 이미지 재빌드에서 검증한다. DB의 외부 포트와 불필요한 송신은 차단한다. 관리용 Shell과 루트 권한 전환은 이 이미지에서 사용할 수 없다.

### 채점 이미지

기존 Python·Node·Java·GCC 순서로 CRITICAL/HIGH가 0/35, 1/49, 0/20, 18/950이었다. 운영 전용 이미지로 패키지 업데이트, Node 실행 파일만 복사, Debian slim에 GCC 14 도구체인만 설치한 뒤 0/0, 0/0, 0/0, **1/86**으로 바뀌었다. Python은 MEDIUM 5와 LOW 1이 남았다. GCC는 MEDIUM 450, LOW 761, UNKNOWN 19도 검출됐다. API·웹·Worker와 릴레이는 HIGH 이상 0건이다.

GCC의 HIGH 이상 87건 모두 검사 DB에 수정 버전이 없었다. linux-libc-dev의 33건 중 CRITICAL CVE-2026-143060은 커널 ksmbd 관련이다. 헤더 포함 사실만으로 실행 중인 호스트의 취약 여부를 단정할 수 없다. 호스트 커널 패치와 모듈 상태를 별도 검증한다. libc·SQLite·util-linux 등은 비신뢰 입력을 처리하는 도구의 실제 호출 경로와 패치 상태를 검토한다. 해당 이미지는 공개 차단한다. 수정판 재빌드·재검사와 격리 실증 전 임의 사용자 코드를 받지 않는다. 스캔 수치만 줄이기 위한 glibc 교체나 탐지 제외는 적용하지 않았다.

## 위협 모델

공격자는 일반 계정, 익명 요청, 제출 코드, 컴파일러 입력과 모델이 생성한 코드를 제어할 수 있다. 보호 대상은 사용자 데이터, 비밀정보, 채점 결과·XP, 호스트 제어권과 비용이다. 웹 → API → 작업 DB → Worker → 일회성 채점 컨테이너 순서로 신뢰 경계가 바뀐다.

| 위험 | 현재 방어 | 공개 전 필요한 조치 |
|---|---|---|
| 런타임 탈출, 호스트 장악 | DockerRunner는 privileged와 호스트 마운트를 쓰지 않는다. UID/GID 65534, read-only, cap-drop ALL, no-new-privileges를 적용한다. | 별도 일회성 실행 호스트와 VM 수준 격리, 호스트 패치, seccomp·AppArmor 강제와 실제 차단 증거가 필요하다. |
| Worker 탈취와 횡적 이동 | 채점 자식에 소켓이나 Worker 키를 전달하지 않는다. 내부 포트 19125·19126은 loopback으로 한정한다. | 단일 호스트 리허설에서 Worker는 Docker 소켓을 가지고 API와 네트워크 네임스페이스를 공유한다. 분리 설정에서는 Worker와 릴레이만 같은 실행 호스트를 사용한다. 데몬 제어로 호스트 전체에 접근할 수 있다. 전용 호스트에서 mTLS와 API·DB 직접 접근 차단을 실증한다. [Docker 보안 지침](https://docs.docker.com/engine/security/) |
| 외부 유출과 메타데이터 접근 | 자식은 network none이며 다른 컨테이너로 라우팅하지 않는다. | Worker 인스턴스 역할을 제거하고 [IMDS 엔드포인트](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/configuring-IMDS-existing-instances.html)를 비활성화한다. 호스트에서도 IPv4·IPv6 메타데이터 경로와 불필요한 송신을 차단하고 검증한다. |
| 자원 고갈, 장애 후 중복 처리 | 채점당 CPU 0.5, RAM·swap 합계 512 MiB, PID 64, tmpfs 64 MiB, 출력 16384바이트, 실행 5초 또는 컴파일 포함 20초, pull 금지, 로그 비활성. lease와 서명된 정리 표식을 유지한다. | cgroup과 커널 한도, 디스크·inode, 장시간 장애와 컨테이너 잔존량을 실제 Linux에서 재측정한다. 제출 원문이 인코딩된 프로세스 인자에 접근할 수 있는 운영자도 제한한다. |

## 인증과 웹

- JWT 발급과 비밀번호 재설정 API는 없다. 로그인은 세션 ID를 교체하고 USER_ID를 보관한다. AuthController의 로그인 후 만료는 비활동 2시간으로 프로필 기본 30분보다 우선한다. 로그아웃은 무효화한다. 관리자는 매번 DB 역할을 조회하고 본문 처리 전에 차단한다. 일반 가입은 USER로 고정하며 예약 이메일을 제외한다. 비밀번호는 BCrypt로 저장하며 72바이트를 넘기지 않는다.
- 쿠키 인증이므로 CSRF 방어가 필요하다. Secure, HttpOnly, SameSite=Lax와 변경 요청의 정확한 Origin 일치 검사를 병행한다. CORS 자격증명은 단일 HTTPS 출처만 허용한다. 토큰 방식은 적용하지 않았다. 같은 출처의 XSS에는 Origin 검사가 무력하다. React 기본 이스케이프와 Markdown 처리, 제한적 CSP를 사용한다. 외부 Monaco 로딩을 포함한 script-src 강화와 저장형 XSS 브라우저 검증이 남았다.
- 로그인은 IP당 분당 10회, 가입은 10분당 5회다. 순위와 실행·제출에는 별도 제한이 있다. 프록시는 전달 IP를 덮어쓰고 IP당 초당 10건, 순간 초과 30건, 동시 연결 24개로 폴링을 제한한다. API를 직접 공개하지 않는다. 분산 공격이나 여러 계정의 남용은 외부 방어가 필요하다.
- 요청은 기본 512 KiB, 문제 생성 계열은 최대 2 MiB다. 로그인에는 JPA 조회를 사용한다. 비정상 이메일 회귀는 로그인 경로만 검증한다. 모든 SQL 경로의 안전이나 모든 사용자 간 격리를 보증하지 않는다. 가입 중복 응답으로 이메일 존재 여부를 추정할 수 있다.
- AI는 사용자당 일 50회와 기능별 분당 2~5회 제한을 유지한다. 운영 전송 한도 기본값은 프로세스당 한국 시간 하루 100건이다. 다섯 RestClient에서 재시도도 차감하며 직렬화된 본문은 512 KiB 이하로 제한한다. 연결 10초, 읽기 30~120초다. 초과 시 429와 안내 사유를 사용하며 일부 화면에는 상태 코드만 보일 수 있다. 재시작·복제 시 합산되지 않으므로 공급자 쿼터와 비용 한도를 별도로 설정한다.

## 비밀 관리와 차단 조건

실제 키는 Git과 빌드 인자에 넣지 않는다. 번들에는 같은 출처 경로만 사용한다. 운영 로그에서 원문과 스택을 제외하고 AI 진단 출력을 제거했다. 로컬 Docker 관리자는 환경변수를 열람할 수 있다. 운영 전 전용 비밀 저장소, 서비스별 접근 통제와 교체 절차를 검증한다. 노출 의심 시 원본 값을 티켓이나 로그에 기록하지 않고 키를 폐기하고 재발급한다.

DB runtime은 스키마 DML, migration은 해당 스키마 관리, root는 초기화와 백업에 사용한다. runtime의 이력 테이블 쓰기 제한, 백업 전용 읽기 계정, 별도 마이그레이션 프로세스와 DB 서버 인증서 신원 검증이 추가로 필요하다. 현재 API 프로세스가 마이그레이션 암호도 보유한다. sslMode=REQUIRED는 암호화만 요구한다.

호스트 격리, 이미지 취약점 해소, 외부 백업 복구, 신뢰 인증서, 키 관리, 비용 통제와 실제 Linux 장애 훈련이 모두 확인될 때까지 비공개로 유지한다.

### 분리 호스트와 샌드박스 선택

사설 IP의 29443만 상호 허용한다. 두 방향 모두 전용 CA, TLS 1.3, 상대 SAN 이름 검증과 기존 LocalProtocol 인증을 사용한다. API에서 Worker로 직접 실행 요청, Worker에서 API로 pull과 상태 확인을 전송한다. Java 리스너는 계속 loopback이다. TLS 레코드 순서 검증을 사용하며 early data를 활성화하지 않는다. 연결 재시도 시 기존 요청 키·요청 해시·lease 토큰과 XP 고유 제약이 중복 반영을 방지한다. 인증된 Worker 자체가 탈취되거나 새 연결에서 유효한 메시지를 재사용하는 위험까지 사라지지는 않는다. 인증서와 Worker 키를 폐기하고 실행 호스트를 재생성할 수 있어야 한다.

| 대안 | 호환성과 자원 | 한계 및 채택 기준 |
|---|---|---|
| [Rootless Docker](https://docs.docker.com/engine/security/rootless/) | CLI 유지 가능. 사용자 소켓 경로와 subordinate UID, cgroup v2 위임 필요 | 데몬 권한을 줄여도 커널 공유와 해당 사용자 권한 위험은 남는다. CPU·PID·메모리 강제 여부를 먼저 시험한다. |
| [gVisor](https://gvisor.dev/docs/architecture_guide/security/) | runsc를 별도 호스트 기본 런타임으로 시범 적용한다. 시스템 호출, 파일 I/O, JVM 기동 비용을 측정한다. | 호스트 커널 노출을 줄인다. 5개 언어의 컴파일, 신호, tmpfs, 시간 제한과 회수 동등성을 확인한다. |
| [Firecracker microVM](https://firecracker-microvm.github.io/) | KVM, 게스트 커널·루트 이미지, 별도 실행기 및 메모리 예산이 필요하다. | 독립 게스트 커널을 제공한다. 다중 사용자 공개 시 우선 평가하되 현 Docker CLI와 직접 호환되지 않는다. |

세 대안 모두 실제 Linux 검증은 NOT RUN이다. 비용이 부족하면 공개 실행을 연기한다.
