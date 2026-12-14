@echo off
setlocal
cd /d "%~dp0frontend"
if not exist node_modules\@playwright\test\package.json (
 echo Playwright not installed in this frontend.
 exit /b 1
)
call npm run build > qa-build.log 2>&1
set BUILD_EXIT=%ERRORLEVEL%
echo Frontend build exit: %BUILD_EXIT%
call npx playwright test --config=playwright.qa.config.mjs > qa-test.log 2>&1
set TEST_EXIT=%ERRORLEVEL%
type qa-test.log
echo Build exit: %BUILD_EXIT% ^| Test exit: %TEST_EXIT%
if not "%BUILD_EXIT%"=="0" exit /b %BUILD_EXIT%
exit /b %TEST_EXIT%
