# Requires PowerShell 7.4+. Save in backend/ and run with pwsh -NoProfile -File.
# Only disposable loopback MySQL containers are used. No development DB or cloud keys.
param([switch]$IncludeXp, [switch]$ProblemJobs,
      [ValidateSet('core','learning','personal-problem','user-data')] [string]$Regression)
$ErrorActionPreference = 'Stop'
$backend = $PSScriptRoot
$frontend = (Resolve-Path "$backend/../frontend").Path
$jar = (Resolve-Path "$backend/build/libs/backend-0.0.1-SNAPSHOT.jar").Path
$workerJar = (Resolve-Path "$backend/judge-worker/build/libs/judge-worker.jar").Path
$java = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$node = (Get-Command node -CommandType Application | Select-Object -First 1).Source
$workerPort = if ($ProblemJobs) { 19145 } else { 19135 }
$queuePort = $workerPort + 1
$ports = @(8080,5173,$workerPort,$queuePort)
if (Get-NetTCPConnection -State Listen -LocalPort $ports -ErrorAction SilentlyContinue) {
    throw 'QA ports occupied. Do not stop unidentified processes.'
}
$report = Join-Path $frontend ("qa-results/stage3-" + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $report | Out-Null
$common = @('PATH','SystemRoot','WINDIR','USERPROFILE','APPDATA','LOCALAPPDATA','HOME','TEMP','TMP','COMSPEC','PATHEXT','ProgramFiles','ProgramFiles(x86)','ProgramData','PSModulePath','DOCKER_HOST','DOCKER_CONTEXT','DOCKER_CONFIG')
function Start-CleanProcess($exe, [string[]]$arguments, $directory, $variables) {
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $exe
    $info.WorkingDirectory = $directory
    $info.UseShellExecute = $false
    $info.Environment.Clear()
    foreach ($name in $common) {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { $info.Environment[$name] = $value }
    }
    foreach ($name in $variables.Keys) { $info.Environment[$name] = [string]$variables[$name] }
    foreach ($arg in $arguments) { $info.ArgumentList.Add($arg) }
    return [Diagnostics.Process]::Start($info)
}
function Stop-Owned($process) {
    if ($null -ne $process -and !$process.HasExited) {
        $process.Kill($true)
        $process.WaitForExit()
    }
}
function Wait-Http($process, $url) {
    for ($i=0; $i -lt 90; $i++) {
        if ($process.HasExited) { throw "Process stopped before readiness: $url" }
        try {
            if ((Invoke-WebRequest $url -TimeoutSec 2).StatusCode -eq 200) { return }
        } catch {}
        Start-Sleep -Seconds 1
    }
    throw "Readiness timeout: $url"
}
function Run-Phase([string]$name, [bool]$queue, [int]$slots, [string[]]$spec, [int]$repeat, [int]$expected) {
    $db = $api = $worker = $vite = $browser = $null
    $password = [guid]::NewGuid().ToString('N')
    $key = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $flag = $queue.ToString().ToLowerInvariant()
    $workerEnv = @{
        AICOACH_ENV=('qa-' + [guid]::NewGuid().ToString('N'))
        AICOACH_WORKER_KEY=$key; AICOACH_WORKER_PORT="$workerPort";
        AICOACH_WORKER_CAPACITY="$slots"; AICOACH_QUEUE_ENABLED=$flag;
        AICOACH_QUEUE_PORT="$queuePort"
    }
    try {
        $env:MYSQL_ROOT_PASSWORD = $password
        try {
            $db = docker run --rm --pull=never -d -p 127.0.0.1::3306 -e MYSQL_ROOT_PASSWORD -e MYSQL_DATABASE=aicoach mysql:8.0
            if ($LASTEXITCODE -ne 0 -or $db -notmatch '^[a-f0-9]{64}$') { throw 'Cannot create disposable DB' }
        } finally { Remove-Item Env:MYSQL_ROOT_PASSWORD -ErrorAction SilentlyContinue }
        $address = docker port $db 3306/tcp
        if ($LASTEXITCODE -ne 0 -or $address -notmatch '^127\.0\.0\.1:(\d+)$' -or $Matches[1] -eq '3306') {
            throw 'Unsafe DB address'
        }
        Write-Host "Starting disposable MySQL for $name (address: $address)"
        $ready = $false
        $lastProbe = ''
        for ($i=0; $i -lt 120; $i++) {
            # Verify actual authenticated SQL, not only mysqladmin ping.
            $lastProbe = docker exec $db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -uroot -N -e "SELECT 1" aicoach' 2>&1
            $probeExit = $LASTEXITCODE
            if ($probeExit -eq 0 -and ($lastProbe -join "`n").Trim() -eq '1') { $ready = $true; break }
            $running = docker inspect --format '{{.State.Running}}' $db 2>$null
            if ($LASTEXITCODE -ne 0 -or $running -ne 'true') { break }
            Start-Sleep -Seconds 1
        }
        if (!$ready) {
            Write-Warning "MySQL probe failed (exit $probeExit): $($lastProbe -join ' ')"
            docker logs --tail 80 $db 2>&1 | ForEach-Object { Write-Host $_ }
            throw 'Disposable MySQL readiness timeout; see diagnostics above'
        }
        Write-Host 'Disposable MySQL authenticated SQL check passed'
        $apiEnv = $workerEnv.Clone()
        $apiEnv['SPRING_DATASOURCE_URL'] = "jdbc:mysql://$address/aicoach?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8"
        $apiEnv['SPRING_DATASOURCE_USERNAME'] = 'root'
        $apiEnv['SPRING_DATASOURCE_PASSWORD'] = $password
        $api = Start-CleanProcess $java @(
            '-jar',$jar,'--spring.config.location=classpath:/application.properties',
            '--spring.profiles.active=migration-qa','--server.port=8080','--server.address=127.0.0.1',
            '--server.servlet.session.cookie.name=AICOACH_QA_SESSION',
            '--spring.flyway.locations=classpath:db/migration,classpath:db/judge-queue',
            '--spring.flyway.enabled=true','--spring.jpa.hibernate.ddl-auto=validate',
            '--aicoach.security.allowed-origins=http://localhost:5173',
            '--aicoach.security.require-origin=true',
            "--aicoach.judge.max-concurrent=$slots",
            '--aicoach.queue.capacity=30','--aicoach.queue.per-owner=6'
        ) $backend $apiEnv
        Wait-Http $api 'http://127.0.0.1:8080/api/problems'
        Get-Content "$backend/../database/seed.sql" -Raw -Encoding utf8 |
            docker exec -i $db sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4'
        if ($LASTEXITCODE -ne 0) { throw 'Seed failed' }
        $worker = Start-CleanProcess $java @('-jar',$workerJar) (Split-Path $workerJar) $workerEnv
        for ($i=0; $i -lt 30; $i++) {
            if ($worker.HasExited) { throw 'Worker stopped' }
            if (Get-NetTCPConnection -State Listen -LocalPort $workerPort -ErrorAction SilentlyContinue |
                Where-Object OwningProcess -eq $worker.Id) { break }
            Start-Sleep -Seconds 1
        }
        if (!(Get-NetTCPConnection -State Listen -LocalPort $workerPort -ErrorAction SilentlyContinue |
                Where-Object OwningProcess -eq $worker.Id)) { throw 'Worker readiness timeout' }
        $vite = Start-CleanProcess $node @('node_modules/vite/bin/vite.js','--host','localhost','--port','5173','--strictPort') $frontend @{}
        Wait-Http $vite 'http://localhost:5173/'
        $phaseReport = Join-Path $report $name
        New-Item -ItemType Directory -Path $phaseReport | Out-Null
        $testEnv = @{
            AICOACH_QA_ISOLATED='1'; AICOACH_QA_JUDGE_UI=$(if ($queue) {'1'} else {'0'});
            PLAYWRIGHT_JSON_OUTPUT_FILE=(Join-Path $phaseReport 'results.json')
        }
        $browser = Start-CleanProcess $node (@(
            'node_modules/@playwright/test/cli.js','test','-c','playwright.strict.config.mjs',
            '--trace=off','--reporter=list,json','--timeout=120000','--workers=1',
            "--repeat-each=$repeat","--output=$phaseReport/artifacts"
        ) + $spec) $frontend $testEnv
        $browser.WaitForExit()
        if ($browser.ExitCode -ne 0) { throw "Playwright failed: $name (exit $($browser.ExitCode))" }
        $stats = (Get-Content (Join-Path $phaseReport 'results.json') -Raw | ConvertFrom-Json).stats
        if ($stats.expected -ne $expected -or $stats.unexpected -ne 0 -or $stats.skipped -ne 0 -or $stats.flaky -ne 0) {
            throw "Unexpected test counts: $name"
        }
        Write-Host "PASS $name : $($stats.expected) tests, no failures/skips/flaky"
    } finally {
        foreach ($process in @($browser,$vite,$worker,$api)) { Stop-Owned $process }
        if ($db -match '^[a-f0-9]{64}$') { docker stop $db | Out-Null }
    }
}
# Fresh API and database per group preserve production signup rate limits.
# Line selectors match the supplied judge-ui.spec.mjs listing; verify counts below.
if ($Regression) {
    $counts = @{core=44; learning=33; 'personal-problem'=42; 'user-data'=52}
    Run-Phase $Regression $false 3 @("$Regression.spec.mjs") 1 $counts[$Regression]
    return
}
if ($ProblemJobs) {
    Run-Phase 'problem-jobs' $true 1 @('problem-jobs.spec.mjs') 1 2
    return
}
if ($IncludeXp) { Run-Phase 'xp-sync' $false 3 @('experience.spec.mjs') 3 3 }
Run-Phase 'judge-ui-recovery' $true 1 @('judge-ui.spec.mjs:26','judge-ui.spec.mjs:51','judge-ui.spec.mjs:73','judge-ui.spec.mjs:98') 1 4
Run-Phase 'judge-ui-errors' $true 1 @('judge-ui.spec.mjs:118','judge-ui.spec.mjs:138') 1 2
Run-Phase 'judge-ui-languages' $true 1 @('judge-ui.spec.mjs:160') 1 5
Write-Host "PASS stage3 queue UI checks (11 tests). Reports: $report"
