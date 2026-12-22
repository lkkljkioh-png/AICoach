#requires -Version 7.4
# Invoke from a fresh pwsh process. No existing build or QA output is reused.
param([switch]$RepeatSoak30, [switch]$Operations,
    [string]$Results = (Join-Path ([IO.Path]::GetTempPath()) ("aicoach-results-"+[guid]::NewGuid().ToString('N'))))
if ($RepeatSoak30 -and $Operations) { throw 'Choose one run mode' }
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$resultsDir=(New-Item -ItemType Directory -Path $Results).FullName
Write-Output "STEP 3 results $resultsDir"
$workspace=[IO.Directory]::CreateTempSubdirectory('aicoach-load-')
$root=$workspace.FullName
$backend=Join-Path $root backend
$envBackup=@{}
$prepared=$false
Push-Location $PSScriptRoot
try {
    foreach ($program in 'java','javac','jar','jcmd','node','docker','python','git') {
        Get-Command $program -CommandType Application | Out-Null
    }
    python -c "import bcrypt,psutil,requests"
    foreach ($image in 'mysql:8.0','python:3.12-alpine','node:22-alpine','gcc:14','eclipse-temurin:21-jdk-alpine') {
        docker image inspect $image --format '{{.Id}}' | Add-Content "$resultsDir/images.txt"
    }
    if (Test-Path ../.git) {
        git status -sb | Set-Content "$resultsDir/git.txt"
        git rev-parse HEAD | Add-Content "$resultsDir/git.txt"
    }
    New-Item -ItemType Directory -Path $backend,"$root/database","$root/frontend/qa-tests" | Out-Null
    foreach ($part in 'gradle','gradlew.bat','build.gradle','settings.gradle','src','qa-load.py','qa_ops.py','qa_metrics.py','LoadMetrics.java') {
        Copy-Item -LiteralPath $part -Destination $backend -Recurse
    }
    foreach ($part in 'judge-protocol','judge-worker') {
        New-Item -ItemType Directory -Path "$backend/$part" | Out-Null
        Copy-Item -LiteralPath "$part/build.gradle","$part/src" -Destination "$backend/$part" -Recurse
    }
    Copy-Item -LiteralPath '../database/seed.sql','../database/xp-preview.sql','../database/xp-backfill.sql' -Destination "$root/database"
    Copy-Item -LiteralPath '../frontend/qa-tests/problemFixture.mjs' -Destination "$root/frontend/qa-tests"
    foreach ($entry in Get-ChildItem Env:) {
        if ($entry.Name -match '^(SPRING_|AICOACH_|GEMINI_|GOOGLE_|MYSQL_|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS)') {
            $envBackup[$entry.Name]=$entry.Value
            Remove-Item -LiteralPath "Env:$($entry.Name)"
        }
    }
    $prepared=$true
    Set-Location $backend
    $env:AICOACH_MYSQL_TESTS='1'
    $env:AICOACH_DOCKER_TESTS='1'
    try {
        ./gradlew.bat --offline --no-daemon --max-workers=2 bootJar :judge-worker:jar test *> "$resultsDir/gradle.log"
    } finally {
        Get-ChildItem -Path $backend -Recurse -Filter 'TEST-*.xml' | ForEach-Object {
            ([xml](Get-Content -LiteralPath $_.FullName -Raw)).testsuite |
                Select-Object name,tests,skipped,errors,failures,time
        } | Export-Csv -NoTypeInformation -Path "$resultsDir/junit.csv"
    }
    if ($Operations) {
        foreach ($scenario in 'faults','multi','expanded','fair','repeat30') {
            python -u qa-load.py (Join-Path $resultsDir $scenario) "--$scenario"
        }
        python qa_metrics.py "$resultsDir/repeat30" | Set-Content "$resultsDir/repeat30/metrics.json"
    }
    elseif ($RepeatSoak30) { python -u qa-load.py $resultsDir --repeat30 }
    else { python -u qa-load.py $resultsDir }
} finally {
    Pop-Location
    if ($prepared) { Remove-Item Env:AICOACH_MYSQL_TESTS,Env:AICOACH_DOCKER_TESTS -ErrorAction SilentlyContinue }
    foreach ($name in $envBackup.Keys) { Set-Item -LiteralPath "Env:$name" -Value $envBackup[$name] }
    $resolved=(Resolve-Path -LiteralPath $root).Path
    if ($resolved -eq $workspace.FullName -and (Split-Path $resolved) -eq [IO.Path]::GetTempPath().TrimEnd('\')) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
