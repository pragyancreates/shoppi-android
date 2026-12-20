$ErrorActionPreference = 'Stop'
$scenario = Get-Content -Raw -LiteralPath $env:FAKE_ADB_SCENARIO | ConvertFrom-Json
$all = $args -join ' '
Add-Content -LiteralPath "$env:FAKE_ADB_SCENARIO.args" -Value $all
if ($all -match 'dumpsys activity processes') {
    if ($scenario.Status -eq 'busy' -or (Test-Path -LiteralPath $scenario.InstrumentationMarker)) { "ACTIVITY MANAGER RUNNING PROCESSES`nActive instrumentation: Instrumentation{fake}" }
    elseif ($scenario.Status -eq 'malformed') { 'unknown dump response' }
    else { 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)' }
    exit 0
}
if ($all -match 'pm path') {
    if ($all -match 'com\.shoppi\.benchmark') { 'package:/data/app/fake.test/base.apk' }
    else { 'package:/data/app/fake.target/base.apk' }
    exit 0
}
if ($all -match '\bpull\b') {
    $destination = [regex]::Match($all,'(?i)[A-Z]:\\.*?installed-[^\s]+\.apk').Value
    if (-not $destination) { $destination = $args[-1] }
    $source = if ($args[-2] -match 'fake\.test') { $env:FAKE_TEST_APK } else { $env:FAKE_TARGET_APK }
    if ($scenario.HashMismatch -and $args[-2] -match 'fake\.test') { [IO.File]::WriteAllText($destination,'wrong-apk') }
    else { Copy-Item -LiteralPath $source -Destination $destination -Force }
    exit 0
}
if ($all -match 'am instrument') {
    if ($scenario.TimeoutOnce -and -not (Test-Path -LiteralPath $scenario.TimeoutMarker)) {
        Set-Content -LiteralPath $scenario.TimeoutMarker -Value 'started'
        Set-Content -LiteralPath $scenario.InstrumentationMarker -Value 'active'
        Start-Sleep -Seconds 8
    }
    "INSTRUMENTATION_RESULT: stream="
    if ($scenario.FailOnce -and -not (Test-Path -LiteralPath $scenario.FailureMarker)) {
        Set-Content -LiteralPath $scenario.FailureMarker -Value 'failed-terminal-result'
        'INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: fake terminal assertion failure'
        'INSTRUMENTATION_STATUS_CODE: -2'
        'FAILURES!!!'
        'INSTRUMENTATION_CODE: -1'
        exit 0
    }
    'INSTRUMENTATION_STATUS_CODE: 0'
    'OK (1 test)'
    'INSTRUMENTATION_CODE: -1'
    if ($scenario.ConflictingOutput) { 'INSTRUMENTATION_CODE: 0'; 'FAILURES!!!' }
    exit 0
}
throw "Unexpected fake adb arguments: $all"
