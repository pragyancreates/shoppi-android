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
    $method = if ($all -match 'WorkloadSelectorDiagnostics#([A-Za-z0-9]+)') { $Matches[1] } else { 'catalogPagingSelector' }
    if ($all -match 'TabNavigationBenchmark#([A-Za-z0-9]+)') { $method = $Matches[1] }
    $class = if ($all -match 'TabNavigationBenchmark#') { 'com.shoppi.benchmark.TabNavigationBenchmark' } else { 'com.shoppi.benchmark.WorkloadSelectorDiagnostics' }
    $test = if ($scenario.Variant -eq 'wrong-test') { 'wrongTest' } else { $method }
    if ($scenario.Variant -ne 'no-start') {
        $startTest = if ($scenario.Variant -eq 'mismatched-test') { 'wrongStartTest' } else { $test }
        "INSTRUMENTATION_STATUS: class=$class"
        'INSTRUMENTATION_STATUS: current=1'
        'INSTRUMENTATION_STATUS: id=AndroidJUnitRunner'
        'INSTRUMENTATION_STATUS: numtests=1'
        'INSTRUMENTATION_STATUS: stream='
        "${class}:"
        "INSTRUMENTATION_STATUS: test=$startTest"
        'INSTRUMENTATION_STATUS_CODE: 1'
    }
    if ($class -like '*TabNavigationBenchmark') {
        'INSTRUMENTATION_STATUS: additionalTestOutputFile_sample.perfetto-trace=/sdcard/sample.perfetto-trace'
        'INSTRUMENTATION_STATUS_CODE: 2'
        'INSTRUMENTATION_STATUS: android.studio.v2display.benchmark=NOTE: ART'
        'multiline metric summary'
        'INSTRUMENTATION_STATUS: frame_duration_cpu_millis_p95=23.4'
        if ($scenario.Variant -eq 'metric-skip') { 'INSTRUMENTATION_STATUS_CODE: -3' }
        'INSTRUMENTATION_STATUS_CODE: 2'
    }
    "INSTRUMENTATION_STATUS: class=$class"
    'INSTRUMENTATION_STATUS: current=1'
    'INSTRUMENTATION_STATUS: id=AndroidJUnitRunner'
    'INSTRUMENTATION_STATUS: numtests=1'
    'INSTRUMENTATION_STATUS: stream=.'
    "INSTRUMENTATION_STATUS: test=$test"
    'INSTRUMENTATION_STATUS_CODE: 0'
    if ($scenario.Variant -eq 'duplicate-pass') { 'INSTRUMENTATION_STATUS_CODE: 0' }
    'INSTRUMENTATION_RESULT: stream='
    ''
    'Time: 1.0'
    ''
    if ($scenario.Variant -eq 'wrong-summary') { 'OK (2 tests)' } else { 'OK (1 test)' }
    if ($scenario.Variant -eq 'skip') { 'INSTRUMENTATION_STATUS_CODE: -3' }
    # Samsung API 29 emits two empty lines after the one-test summary.
    ''
    ''
    'INSTRUMENTATION_CODE: -1'
    if ($scenario.ConflictingOutput) { 'INSTRUMENTATION_CODE: 0'; 'FAILURES!!!' }
    exit 0
}
throw "Unexpected fake adb arguments: $all"
