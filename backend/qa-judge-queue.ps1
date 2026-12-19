# PowerShell 7.4+, run in a fresh pwsh process. Only a new loopback MySQL container is used.
param([switch]$ResourceTests)
$ErrorActionPreference = 'Stop'
$env:AICOACH_ENV = 'qa-' + [guid]::NewGuid().ToString('N')
$env:AICOACH_REAP_SECONDS = '1'
$env:AICOACH_REAP_GRACE_SECONDS = '1'
Remove-Item Env:AICOACH_CLEANUP_KEY -ErrorAction SilentlyContinue
$httpPort = if ($ResourceTests) { 18092 } else { 18091 }
$workerPort = if ($ResourceTests) { 19155 } else { 19135 }
$api = "http://127.0.0.1:$httpPort/api"
if (Get-NetTCPConnection -State Listen -LocalPort @($httpPort,$workerPort,($workerPort+1),($workerPort+2)) -ErrorAction SilentlyContinue) {
    throw 'Queue QA ports occupied'
}
$jar = (Resolve-Path "$PSScriptRoot/build/libs/backend-0.0.1-SNAPSHOT.jar").Path
$env:AICOACH_WORKER_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:AICOACH_WORKER_PORT = "$workerPort"
$env:AICOACH_WORKER_CAPACITY = '1'
$env:AICOACH_QUEUE_ENABLED = 'true'
$env:AICOACH_QUEUE_PORT = [string]($workerPort+1)
$env:MYSQL_ROOT_PASSWORD = [guid]::NewGuid().ToString('N')
$container = docker run --rm --pull=never -d -p 127.0.0.1::3306 -e MYSQL_ROOT_PASSWORD -e MYSQL_DATABASE=aicoach mysql:8.0
if ($container -notmatch '^[a-f0-9]{64}$') { throw 'Cannot start private MySQL' }
$app = $worker = $null

function Start-QueueApi {
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = (Get-Command java -CommandType Application | Select-Object -First 1).Source
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.Environment.Clear()
    foreach ($name in @('PATH','SystemRoot','USERPROFILE','HOME','TEMP','TMP','AICOACH_WORKER_KEY',
            'AICOACH_WORKER_PORT','AICOACH_QUEUE_ENABLED','AICOACH_QUEUE_PORT')) {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { $info.Environment[$name] = $value }
    }
    $info.Environment['SPRING_DATASOURCE_URL'] = "jdbc:mysql://$addr/aicoach?allowPublicKeyRetrieval=true&useSSL=false"
    $info.Environment['SPRING_DATASOURCE_USERNAME'] = 'root'
    $info.Environment['SPRING_DATASOURCE_PASSWORD'] = $env:MYSQL_ROOT_PASSWORD
    foreach ($arg in @('-jar',$jar,'--spring.config.location=classpath:/application.properties',
            '--spring.profiles.active=migration-qa',"--server.port=$httpPort",'--server.address=127.0.0.1',
            '--spring.flyway.locations=classpath:db/migration,classpath:db/judge-queue',
            '--aicoach.queue.capacity=4','--aicoach.queue.per-owner=3','--aicoach.queue.lease-seconds=36')) {
        $info.ArgumentList.Add($arg)
    }
    $script:app = [Diagnostics.Process]::Start($info)
    for ($i=0; $i -lt 75; $i++) {
        if ($app.HasExited) { throw 'Isolated API stopped' }
        try {
            if ((Invoke-WebRequest "$api/problems" -TimeoutSec 2).StatusCode -eq 200) { return }
        } catch {}
        Start-Sleep 1
    }
    throw 'API readiness timed out'
}
function Invoke-QueueApi($session, $path, $body=$null, $key=$null, $status=200) {
    $options = @{ Uri="$api$path"; WebSession=$session; SkipHttpErrorCheck=$true; TimeoutSec=10
        Headers=@{Origin='http://localhost:5173'} }
    if ($null -ne $body) {
        $options.Method='POST'
        $options.ContentType='application/json'
        $options.Body=ConvertTo-Json $body -Depth 8 -Compress
    }
    if ($key) {
        $options.Headers['Idempotency-Key']=$key
        $options.Headers['Prefer']='respond-async'
    }
    $r = Invoke-WebRequest @options
    if ($r.StatusCode -ne $status) { throw "$path expected $status got $($r.StatusCode)" }
    if ($status -in @(429,503) -and !$r.Headers['Retry-After']) { throw 'Missing Retry-After' }
    if ($status -lt 300) { return ConvertFrom-Json -InputObject $r.Content -NoEnumerate }
}
function Wait-QueueState($job,$target) {
    for ($i=0; $i -lt 320; $i++) {
        $value = Invoke-QueueApi $a "/judge/jobs/$job"
        if ($value.jobStatus -eq $target) { return $value }
        if ($value.jobStatus -notin @('RUNNING','QUEUED')) { throw "Unexpected state $($value.jobStatus)" }
        Start-Sleep -Milliseconds 250
    }
    throw "State timeout $target"
}
function Stop-QueueProcess($p) {
    if ($p -and !$p.HasExited) { $p.Kill(); $p.WaitForExit() }
}
function Wait-ProblemState($state, $minimum) {
    for ($i=0; $i -lt 600; $i++) {
        $value = Invoke-QueueApi $a '/learning/personalized-problems/jobs/restart'
        if ($value.jobStatus -eq $state -and $value.passed -ge $minimum) { return $value }
        if ($value.jobStatus -in @('CANCELLED','FAILED','TIMEOUT','COMPLETED')) {
            throw "Unexpected problem state $($value.jobStatus)"
        }
        Start-Sleep -Milliseconds 200
    }
    throw "Problem state timeout $state"
}
try {
    $addr = docker port $container 3306/tcp
    if ($addr -notmatch '^127\.0\.0\.1:\d+$') { throw 'Unexpected DB address' }
    for ($i=0; $i -lt 65; $i++) {
        docker exec $container mysqladmin ping -h127.0.0.1 --silent 2>$null | Out-Null
        if (!$LASTEXITCODE) { break }
        Start-Sleep 1
    }
    Start-QueueApi
    Get-Content "$PSScriptRoot/../database/seed.sql" -Raw | docker exec -i $container sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4'
    if ($LASTEXITCODE) { throw 'Seed failed' }
    $a = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $b = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    foreach ($session in @($a,$b)) {
        $user = @{email="$([guid]::NewGuid())@example.invalid";password=[guid]::NewGuid().ToString();nickname='Queue QA'}
        if ($session -eq $a) { $student=$user }
        Invoke-QueueApi $session '/auth/signup' $user $null 201 | Out-Null
        Invoke-QueueApi $session '/auth/login' $user | Out-Null
    }
    if ($ResourceTests) {
        . "$PSScriptRoot/qa-docker-resources.ps1"
        return
    }
    $submit = '/problems/1/submit'
    $run = '/problems/1/run'
    $code = @{language='Python'; code='import time; time.sleep(1); print(sum(map(int,input().split())))'}
    $first = (Invoke-QueueApi $a $submit $code 'first' 202).jobId
    if (!$first -or (Invoke-QueueApi $a $submit $code 'first' 202).jobId -ne $first) { throw 'Duplicate job' }
    Invoke-QueueApi $b "/judge/jobs/$first" $null $null 404
    Invoke-QueueApi $b "/judge/jobs/$first/cancel" @{} $null 404
    $second = (Invoke-QueueApi $a $submit $code 'second' 202).jobId
    $third = (Invoke-QueueApi $a $run $code 'third' 202).jobId
    Invoke-QueueApi $a $run $code 'fourth' 429
    $other = (Invoke-QueueApi $b $run $code 'other' 202).jobId
    Invoke-QueueApi $b $run $code 'overflow' 503
    if ((Invoke-QueueApi $a "/judge/jobs/$third/cancel" @{}).jobStatus -ne 'CANCELLED') { throw 'Cancellation' }
    Write-Output 'PASS ownership, idempotency, waiting, capacity and cancellation'
    $worker = Get-Process -Id (& "$PSScriptRoot/start-local-worker.ps1")
    Wait-QueueState $first RUNNING | Out-Null
    if ((Invoke-QueueApi $a "/judge/jobs/$second").jobStatus -ne 'QUEUED') { throw 'Expected waiting' }
    Stop-QueueProcess $worker
    Start-Sleep 2
    $worker = Get-Process -Id (& "$PSScriptRoot/start-local-worker.ps1")
    Wait-QueueState $second RUNNING | Out-Null
    Stop-QueueProcess $app
    Start-QueueApi
    $a = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    Invoke-QueueApi $a '/auth/login' $student | Out-Null
    foreach ($job in @($first,$second)) {
        if ((Wait-QueueState $job COMPLETED).result.status -ne 'ACCEPTED') { throw 'Recovery failed' }
    }
    if ((Invoke-QueueApi $a '/submissions/me').Count -ne 2) { throw 'Submission count' }
    if ((Invoke-QueueApi $a '/rankings').progress.total -ne 10) { throw 'XP total' }
    $attempts = "SELECT COUNT(*) FROM judge_jobs WHERE kind='SUBMIT' AND attempts>=2 AND state='COMPLETED';" |
        docker exec -i $container sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot aicoach'
    if ($attempts -ne '2') { throw 'Both interrupted jobs must have been reassigned' }
    Write-Output 'PASS worker and API forced restart, both reassigned, two submissions, XP once'
    $fixture = (Resolve-Path "$PSScriptRoot/../frontend/qa-tests/problemFixture.mjs").Path
    $problem = node --input-type=module -e 'import {pathToFileURL} from "node:url"; const m=await import(pathToFileURL(process.argv[1])); console.log(JSON.stringify(m.createProblem()))' $fixture | ConvertFrom-Json
    $problem.referenceSolution = "import time;time.sleep(1);" + $problem.referenceSolution
    $problem.referenceSolutions.Python = $problem.referenceSolution
    $ticket = Invoke-QueueApi $a '/learning/personalized-problems/save' $problem 'restart' 202
    $before = Wait-ProblemState VALIDATING 0
    Stop-QueueProcess $worker
    Start-Sleep 2
    $worker = Get-Process -Id (& "$PSScriptRoot/start-local-worker.ps1")
    $progress = Wait-ProblemState VALIDATING ($before.passed + 1)
    Stop-QueueProcess $app
    Start-QueueApi
    $a = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    Invoke-QueueApi $a '/auth/login' $student | Out-Null
    $after = Wait-ProblemState COMPLETED 25
    if ($after.jobId -ne $ticket.jobId -or $after.result.passed -ne 25) { throw 'Lost validation progress' }
    if ((Invoke-QueueApi $a '/learning/personalized-problems/me').Count -ne 1) { throw 'Problem save count' }
    if ((Invoke-QueueApi $a '/rankings').progress.total -ne 10) { throw 'Validation changed XP' }
    Write-Output 'PASS problem worker/API forced restart, 25 checks, one personal save, XP unchanged'
} finally {
    Stop-QueueProcess $worker
    Stop-QueueProcess $app
    docker stop $container | Out-Null
}
