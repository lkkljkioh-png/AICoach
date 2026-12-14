AICoach 초기 QA 묶음
ZIP 내용을 AICoach 프로젝트 루트에 복사합니다. 앱 소스는 덮어쓰지 않습니다. 기존 docs/qa 또는 같은 이름의 QA 파일이 있다면 먼저 비교합니다.
기존 프론트엔드 localhost:5173, 백엔드 localhost:8080 및 Docker가 실행 중이어야 합니다.
CMD: run-qa.cmd
출력: frontend/qa-test.log, frontend/qa-build.log, frontend/qa-results/results.json, frontend/qa-report/index.html
5개 언어 run API는 실제 컨테이너 실행 및 이미지 다운로드가 발생할 수 있습니다. AI API 호출은 하지 않습니다.
회원 생성 테스트는 기본 skip. 별도 테스트 DB를 실제 연결한 후에만 set AICOACH_QA_ISOLATED=1 설정하고 다시 실행합니다. 테스트 계정 한 개가 남습니다.
테스트 산출물에는 스크린샷/trace가 포함될 수 있으므로 공유 전 민감정보 확인. 원격 저장소에 올리지 않습니다.
