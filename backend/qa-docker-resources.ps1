# Dot-sourced only inside qa-judge-queue.ps1 -ResourceTests, after private DB startup.
if (!$ResourceTests -or $env:AICOACH_ENV -notmatch '^qa-[a-f0-9]{32}$' -or
    $container -notmatch '^[0-9a-f]{64}$' -or $addr -notmatch '^127\.0\.0\.1:[0-9]+$') {
    throw 'Use qa-judge-queue.ps1 -ResourceTests'
}
$label = "aicoach_env=$env:AICOACH_ENV"
$clock = [Diagnostics.Stopwatch]::StartNew()
$otherWorker = $null
$controls = @()
function Get-TestContainers([string]$job, [switch]$Running) {
    $flags = if ($Running) { '-q' } else { '-aq' }
    $ids = docker ps $flags --no-trunc --filter "label=$label" --filter "label=aicoach_job=$job"
    if ($LASTEXITCODE) { throw 'Docker list failed' }
    foreach ($id in $ids) {
        if ($id -notmatch '^[0-9a-f]{64}$') { throw 'Invalid ID' }
        $id
    }
}
function Wait-TestContainer([string]$job, [string]$exclude='') {
    $until = $clock.ElapsedMilliseconds + 15000
    do {
        foreach ($id in (Get-TestContainers $job -Running)) {
            if ($id -ne $exclude) { return $id }
        }
        Start-Sleep -Milliseconds 100
    } while ($clock.ElapsedMilliseconds -lt $until)
    throw "No new running container for $job"
}
function Wait-TestRemoval($job, $id, $since, $reason, $budget=12000) {
    do {
        if (@(Get-TestContainers $job) -notcontains $id) {
            $elapsed = $clock.ElapsedMilliseconds - $since
            if ($elapsed -ge $budget) { throw "$reason exceeded budget" }
            Write-Output "PASS $reason removal_ms=$elapsed job=$job"
            return
        }
        Start-Sleep -Milliseconds 100
    } while ($clock.ElapsedMilliseconds - $since -lt $budget)
    throw "$reason failed to remove $id"
}
function Submit-TestRun($key,$code) {
    (Invoke-QueueApi $a '/problems/1/run' $code $key 202).jobId
}
function Assert-TestAlive($id) {
    if ($id -notmatch '^[a-f0-9]{64}$') { throw 'Missing control ID' }
    $alive = docker container inspect --format '{{.State.Running}}' $id
    if ($LASTEXITCODE -or $alive -ne 'true') { throw "Protected container lost $id" }
}
function Assert-TestCancel($job,$id,$reason) {
    $since = $clock.ElapsedMilliseconds
    $cancel = Invoke-QueueApi $a "/judge/jobs/$job/cancel" @{}
    if ($cancel.jobStatus -ne 'CANCELLED') { throw 'Cancellation failed' }
    Wait-TestRemoval $job $id $since $reason 8000
    if ((Invoke-QueueApi $a "/judge/jobs/$job").jobStatus -ne 'CANCELLED') { throw 'Late result committed' }
}
function Start-TestWorker([int]$port) {
    $env:AICOACH_WORKER_PORT = "$port"
    Get-Process -Id (& "$PSScriptRoot/start-local-worker.ps1")
}
$long = @{language='C';code="#include <unistd.h>`nint main(void){sleep(120);return 0;}"}
try {
    foreach ($labels in @(@('--label',"control=$env:AICOACH_ENV"),
        @('--label','aicoach_app=aicoach-judge-v1','--label',"aicoach_env=other-$env:AICOACH_ENV"))) {
        $id = docker run -d --rm --pull=never --network none --read-only --cap-drop ALL --memory 32m --user 65534:65534 @labels python:3.12-alpine sleep 240
        if ($LASTEXITCODE -or $id -notmatch '^[a-f0-9]{64}$') { throw 'Cannot start harmless control' }
        $controls += $id
    }
    $worker = Start-TestWorker $workerPort
    foreach ($case in @(
        @{status='SUCCESS';language='C';code="#include <unistd.h>`nint main(void){sleep(1);return 0;}"},
        @{status='COMPILE_ERROR';language='C';code='int main( {'},
        @{status='RUNTIME_ERROR';language='Python';code='raise SystemExit(125)'},
        @{status='TIME_LIMIT';language='Python';code='import time;time.sleep(120)'}
    )) {
        $start = $clock.ElapsedMilliseconds
        $job = Submit-TestRun $case.status @{language=$case.language;code=$case.code}
        $ticket = Wait-QueueState $job COMPLETED
        if ($ticket.result.status -ne $case.status) { throw "Unexpected result $($ticket.result.status)" }
        if (@(Get-TestContainers $job).Count) { throw "Container survived $($case.status)" }
        Write-Output "PASS $($case.status) end_to_end_ms=$($clock.ElapsedMilliseconds - $start)"
    }

    # Kill the owner after Docker has started. Leave its Docker CLI and daemon untouched.
    $job = Submit-TestRun 'crash' $long
    $old = Wait-TestContainer $job
    $oldLease = docker container inspect --format '{{.Config.Labels.aicoach_lease}}' $old
    if ($oldLease -notmatch '^[0-9a-f]{64}$') { throw 'Missing lease fingerprint' }
    $start = $clock.ElapsedMilliseconds
    Stop-QueueProcess $worker
    Assert-TestAlive $old
    $worker = Start-TestWorker $workerPort
    $fresh = Wait-TestContainer $job $old
    $newLease = docker container inspect --format '{{.Config.Labels.aicoach_lease}}' $fresh
    if ($newLease -notmatch '^[0-9a-f]{64}$' -or $newLease -eq $oldLease) { throw 'Lease not replaced' }
    Write-Output "PASS reassignment_ms=$($clock.ElapsedMilliseconds - $start)"
    Wait-TestRemoval $job $old $start 'restart-orphan'
    $otherWorker = Start-TestWorker ($workerPort+2)
    Start-Sleep 2
    Assert-TestAlive $fresh
    Assert-TestCancel $job $fresh 'running-cancel'

    # Expire one real lease in the private container only. Verify its successor survives.
    $job = Submit-TestRun 'expire' $long
    if ($job -notmatch '^[0-9a-f-]{36}$') { throw 'Invalid test job' }
    $old = Wait-TestContainer $job
    $start = $clock.ElapsedMilliseconds
    $changed = "UPDATE judge_jobs SET lease_until=UTC_TIMESTAMP(6) WHERE id='$job' AND state='RUNNING'; SELECT ROW_COUNT();" |
        docker exec -i $container sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -N -uroot aicoach'
    if ($LASTEXITCODE -or $changed -ne '1') { throw 'Could not expire isolated lease' }
    Wait-TestRemoval $job $old $start 'expired'
    $fresh = Wait-TestContainer $job $old
    Write-Output "PASS expiry_reassignment_ms=$($clock.ElapsedMilliseconds - $start)"
    Assert-TestCancel $job $fresh 'successor-cancel'

    $fixture = (Resolve-Path "$PSScriptRoot/../frontend/qa-tests/problemFixture.mjs").Path
    $problem = node --input-type=module -e 'import {pathToFileURL} from "node:url"; const m=await import(pathToFileURL(process.argv[1])); console.log(JSON.stringify(m.createProblem()))' $fixture | ConvertFrom-Json
    $problem.referenceSolution = 'import time;time.sleep(120)'
    $problem.referenceSolutions.Python = $problem.referenceSolution
    $job = (Invoke-QueueApi $a '/learning/personalized-problems/save' $problem 'cancelcheck' 202).jobId
    $id = Wait-TestContainer $job
    $start = $clock.ElapsedMilliseconds
    $path = '/learning/personalized-problems/jobs/cancelcheck'
    if ((Invoke-QueueApi $a "$path/cancel" @{}).jobStatus -ne 'CANCELLED') { throw 'Validation cancellation' }
    Wait-TestRemoval $job $id $start 'validation-cancel' 4500
    if ((Invoke-QueueApi $a '/learning/personalized-problems/me').Count -ne 0) { throw 'Cancelled problem saved' }

    # Two simultaneously running jobs. Kill the API, then only the Python owner.
    Stop-QueueProcess $otherWorker
    $healthyJob = Submit-TestRun 'healthy' $long
    $healthy = Wait-TestContainer $healthyJob
    $otherWorker = Start-TestWorker ($workerPort+2)
    $job = Submit-TestRun 'offline' @{language='Python';code='import time;time.sleep(120)'}
    $orphan = Wait-TestContainer $job
    $owner = docker container inspect --format '{{.Config.Labels.aicoach_worker}}' $orphan
    if ($owner -eq (docker container inspect --format '{{.Config.Labels.aicoach_worker}}' $healthy)) {
        throw 'Expected different owners'
    }
    Stop-QueueProcess $app
    $start = $clock.ElapsedMilliseconds
    Stop-QueueProcess $otherWorker
    Assert-TestAlive $orphan
    Start-Sleep 2
    Assert-TestAlive $healthy
    Assert-TestAlive $orphan
    Wait-TestRemoval $job $orphan $start 'offline-orphan' 13000
    Assert-TestAlive $healthy
    foreach ($id in $controls) { Assert-TestAlive $id }
    Write-Output 'PASS simultaneous active/orphan, other worker, API outage, unrelated and foreign environment'
    Wait-TestRemoval $healthyJob $healthy $start 'offline-local-timeout' 26000
    foreach ($id in $controls) { Assert-TestAlive $id }
} finally {
    Stop-QueueProcess $otherWorker
    Stop-QueueProcess $worker
    foreach ($id in $controls) {
        if ($id -match '^[0-9a-f]{64}$') { docker stop --time 1 $id | Out-Null }
    }
    $left = docker ps -aq --no-trunc --filter "label=$label"
    if ($LASTEXITCODE) { throw 'Final inventory failed' }
    if ($left) {
        foreach ($remaining in $left) {
            if ($remaining -notmatch '^[0-9a-f]{64}$') { continue }
            $owner = docker container inspect --format '{{.Config.Labels.aicoach_env}}' $remaining
            if ($owner -eq $env:AICOACH_ENV) { docker stop --time 1 $remaining | Out-Null }
        }
        Write-Warning "Unexpected leftovers in QA environment $env:AICOACH_ENV"
        throw 'Test executions not reaped'
    }
    Write-Output 'PASS test execution containers remaining=0'
}
