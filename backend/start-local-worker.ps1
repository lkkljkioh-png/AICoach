# Run from PowerShell 7 before starting the API in the same shell.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$jar = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'judge-worker/build/libs/judge-worker.jar')).Path
if (-not $env:AICOACH_WORKER_KEY) {
    $env:AICOACH_WORKER_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
}
$info = [Diagnostics.ProcessStartInfo]::new()
$info.FileName = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$info.UseShellExecute = $false
$info.CreateNoWindow = $true
$info.WorkingDirectory = Split-Path $jar
$info.ArgumentList.Add('-jar')
$info.ArgumentList.Add($jar)
# Do not inherit the API's environment, including DB, admin, cloud and Gemini credentials.
$info.Environment.Clear()
foreach ($name in @('PATH','SystemRoot','USERPROFILE','APPDATA','LOCALAPPDATA','HOME','TEMP','TMP',
        'AICOACH_WORKER_KEY','AICOACH_WORKER_PORT','AICOACH_WORKER_CAPACITY',
        'AICOACH_ENV','AICOACH_CLEANUP_KEY','AICOACH_REAP_SECONDS','AICOACH_REAP_GRACE_SECONDS',
        'AICOACH_DOCKER_CLI_SECONDS','AICOACH_QUEUE_ENABLED','AICOACH_QUEUE_PORT')) {
    $value = [Environment]::GetEnvironmentVariable($name)
    if ($value) { $info.Environment[$name] = $value }
}
$process = [Diagnostics.Process]::Start($info)
if ($process.WaitForExit(1000)) { throw 'Judge worker failed to start. Check port, key and Java version.' }
$process.Id
