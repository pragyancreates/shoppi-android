$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$productionGuard = Join-Path $repo 'scripts\run-benchmark-diagnostic.ps1'
$source = Get-Content -Raw -LiteralPath $productionGuard
$originalMutexName = 'Local\ShoppiDeviceTests'
if (-not $source.Contains("'$originalMutexName'")) {
    throw "Runner mutex invariant changed; expected exact name '$originalMutexName'."
}
$script:mutexName = 'Local\ShoppiFakeIntegration-' + [guid]::NewGuid().ToString('N')
$guard = Join-Path (Split-Path $productionGuard -Parent) ("run-benchmark-diagnostic-fake-" + [guid]::NewGuid().ToString('N') + '.ps1')
$isolatedSource = $source.Replace("'$originalMutexName'", "'$script:mutexName'")
Set-Content -LiteralPath $guard -Value $isolatedSource -NoNewline
$fake = Join-Path $PSScriptRoot 'fake-adb.ps1'
$passed = 0; $failed = 0

function Assert-True([bool]$Condition, [string]$Message) { if (-not $Condition) { throw $Message } }
function New-Fixture([string]$Name, [hashtable]$Scenario) {
    $root = Join-Path $env:TEMP ("shoppi-bench-fake-" + [guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory (Join-Path $root 'bin') -Force
    $null = New-Item -ItemType Directory (Join-Path $root 'local') -Force
    $testApk = Join-Path $root 'test.apk'; $targetApk = Join-Path $root 'target.apk'
    [IO.File]::WriteAllText($testApk,'fake-test-apk'); [IO.File]::WriteAllText($targetApk,'fake-target-apk')
    $scenario.TimeoutMarker = Join-Path $root 'timed-out-once'
    $scenario.FailureMarker = Join-Path $root 'failed-once'
    $scenario.InstrumentationMarker = Join-Path $root 'instrumentation-active'
    $scenarioPath = Join-Path $root 'scenario.json'
    $Scenario | ConvertTo-Json | Set-Content -LiteralPath $scenarioPath
    $shim = Join-Path $root 'bin\adb.cmd'
    "@echo off`r`npowershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$fake`" %*`r`nexit /b %errorlevel%" | Set-Content -LiteralPath $shim -Encoding ASCII
    return @{ Root=$root; Bin=(Split-Path $shim); Local=(Join-Path $root 'local'); Test=$testApk; Target=$targetApk; Scenario=$scenarioPath; Marker=$scenario.TimeoutMarker; FailureMarker=$scenario.FailureMarker }
}
function Invoke-Guard($Fixture, [int]$Timeout = 5, [string]$Mode = 'diagnostic', [string]$Method = 'catalogPagingSelector', [string]$BenchmarkFixture = 'BASELINE') {
    $oldPath=$env:PATH; $oldLocal=$env:LOCALAPPDATA; $oldScenario=$env:FAKE_ADB_SCENARIO
    $oldTest=$env:FAKE_TEST_APK; $oldTarget=$env:FAKE_TARGET_APK
    try {
        $env:PATH = "$($Fixture.Bin);$oldPath"; $env:LOCALAPPDATA=$Fixture.Local
        $env:FAKE_ADB_SCENARIO=$Fixture.Scenario
        $env:FAKE_TEST_APK=$Fixture.Test; $env:FAKE_TARGET_APK=$Fixture.Target
        $previousPreference = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $result = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $guard -Mode $Mode -Method $Method -Anchor 2026-12-19 -Fixture $BenchmarkFixture -Serial fake-device -TimeoutSeconds $Timeout -TestApk $Fixture.Test -TargetApk $Fixture.Target 2>&1
        $ErrorActionPreference = $previousPreference
        return @{ Code=$LASTEXITCODE; Output=($result -join "`n") }
    } finally { $env:PATH=$oldPath; $env:LOCALAPPDATA=$oldLocal; $env:FAKE_ADB_SCENARIO=$oldScenario; $env:FAKE_TEST_APK=$oldTest; $env:FAKE_TARGET_APK=$oldTarget }
}
function Case([string]$Name, [scriptblock]$Body) {
    try { & $Body; $script:passed++; Write-Host "PASS $Name" }
    catch { $script:failed++; Write-Host "FAIL $Name`: $($_.Exception.Message)" }
}

$fixture = New-Fixture 'normal' @{ Status='idle' }
Case 'normal path' { $r=Invoke-Guard $fixture; Assert-True ($r.Code -eq 0) "normal invocation failed: $($r.Output)" }

$fixture = New-Fixture 'navigation' @{ Status='idle' }
Case 'navigation frame mode' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'warmDashboardToInvoiceFrames'
    Assert-True ($r.Code -eq 0 -and $r.Output -match 'metrics are not validated') "navigation invocation failed or overclaimed metrics: $($r.Output)"
    $argsLog = Get-Content -Raw ($fixture.Scenario + '.args')
    Assert-True ($argsLog -match 'TabNavigationBenchmark#warmDashboardToInvoiceFrames' -and
        $argsLog -match 'benchmarkFixture BASELINE' -and $argsLog -match 'benchmarkIterations 5' -and
        $argsLog -match 'benchmarkAnchor 2026-12-19') 'required navigation arguments missing'
    $logs = Get-ChildItem (Join-Path $repo 'benchmark\build\device-test-logs') -Filter '*.log' |
        Where-Object { (Get-Content -Raw $_.FullName) -match 'INSTRUMENTATION_CODE: -1' }
    Assert-True ($logs.Count -gt 0) 'raw navigation instrumentation output was not preserved'
}

$fixture = New-Fixture 'j4-items-isolation' @{ Status='idle' }
Case 'J4 accepts explicit isolation fixture and ten-cycle method' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'dashboardInvoicePingPongFrames' 'ITEMS_ISOLATION'
    Assert-True ($r.Code -eq 0) "J4 invocation failed: $($r.Output)"
    $argsLog = Get-Content -Raw ($fixture.Scenario + '.args')
    Assert-True ($argsLog -match 'dashboardInvoicePingPongFrames' -and
        $argsLog -match 'benchmarkFixture ITEMS_ISOLATION' -and $argsLog -match 'benchmarkIterations 5') 'J4 fixture/sample arguments missing'
}

$fixture = New-Fixture 'j5' @{ Status='idle' }
Case 'J5 requires populated invoices and five samples' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'invoiceSearchFrames' 'POPULATED'
    Assert-True ($r.Code -eq 0) "J5 invocation failed: $($r.Output)"
    $argsLog = Get-Content -Raw ($fixture.Scenario + '.args')
    Assert-True ($argsLog -match 'TabNavigationBenchmark#invoiceSearchFrames' -and
        $argsLog -match 'benchmarkFixture POPULATED' -and $argsLog -match 'benchmarkIterations 5') 'J5 arguments missing'
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'invoiceSearchFrames' 'BASELINE'
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'requires POPULATED') 'empty search fixture accepted'
}

$fixture = New-Fixture 'control' @{ Status='idle' }
Case 'J7 repeats the warm return with the denied dashboard fixture' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'warmInvoiceToDashboardFrames' 'ANALYTICS_OFF'
    Assert-True ($r.Code -eq 0) "J7 invocation failed: $($r.Output)"
    $argsLog = Get-Content -Raw ($fixture.Scenario + '.args')
    Assert-True ($argsLog -match 'benchmarkFixture ANALYTICS_OFF' -and $argsLog -match 'benchmarkIterations 5') 'Wrong control condition'
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'supplierReferenceFrames' 'ANALYTICS_OFF'
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'requires BASELINE') 'Control leaked into supplier reference'
}

$fixture = New-Fixture 'metric-skip' @{ Status='idle'; Variant='metric-skip' }
Case 'a skip inside AndroidX progress remains a rejection' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'coldDashboardReadyFrames'
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'No unambiguous') 'skip was masked by metric progress'
}

$fixture = New-Fixture 'reject-selector-in-frame-mode' @{ Status='idle' }
Case 'navigation mode rejects non-navigation methods' {
    $r=Invoke-Guard $fixture 5 'navigationFrames' 'catalogPagingSelector'
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'only approved frame methods') "unsafe method accepted: $($r.Output)"
}

$fixture = New-Fixture 'busy' @{ Status='busy' }
Case 'busy device' { $r=Invoke-Guard $fixture; Assert-True ($r.Code -ne 0 -and $r.Output -match 'Active instrumentation') 'busy device refusal missing' }

$fixture = New-Fixture 'malformed' @{ Status='malformed' }
Case 'malformed status' { $r=Invoke-Guard $fixture; Assert-True ($r.Code -ne 0 -and $r.Output -match 'Active instrumentation or unavailable idle status') 'malformed status refusal missing' }

$fixture = New-Fixture 'hash-mismatch' @{ Status='idle'; HashMismatch=$true }
Case 'APK hash mismatch' { $r=Invoke-Guard $fixture; Assert-True ($r.Code -ne 0 -and $r.Output -match 'hash mismatch') 'hash mismatch refusal missing' }

$fixture = New-Fixture 'conflicting-output' @{ Status='idle'; ConflictingOutput=$true }
Case 'conflicting instrumentation output' { $r=Invoke-Guard $fixture; Assert-True ($r.Code -ne 0 -and $r.Output -match 'unambiguous successful one-test result') 'conflicting output refusal missing' }

foreach ($variant in @('no-start','wrong-test','mismatched-test','duplicate-pass','wrong-summary','skip')) {
    $fixture = New-Fixture "invalid-result-$variant" @{ Status='idle'; Variant=$variant }
    Case "reject invalid result: $variant" {
        $r=Invoke-Guard $fixture
        Assert-True ($r.Code -ne 0 -and $r.Output -match 'unambiguous successful one-test result') "invalid result accepted: $($r.Output)"
    }
}

$fixture = New-Fixture 'lock-contention' @{ Status='idle' }
Case 'cross-runner mutex contention' {
    $lock = [Threading.Mutex]::new($false,$script:mutexName)
    try {
        Assert-True ($lock.WaitOne(0)) 'could not acquire test mutex'
        $r=Invoke-Guard $fixture; Assert-True ($r.Code -ne 0 -and $r.Output -match 'exclusive lock') "guard did not honor device-runner mutex: $($r.Output)"
    } finally { $lock.ReleaseMutex(); $lock.Dispose() }
}

$fixture = New-Fixture 'timeout-recovery' @{ Status='idle'; TimeoutOnce=$true }
Case 'timeout then refused overlap then recovery' {
    $r=Invoke-Guard $fixture 1; Assert-True ($r.Code -ne 0 -and $r.Output -match 'timed out') "timeout was not reported: $($r.Output)"
    Assert-True (Test-Path -LiteralPath $fixture.Marker) 'fake long-running command did not start'
    $activeMarker = Join-Path (Split-Path $fixture.Marker) 'instrumentation-active'
    Assert-True (Test-Path -LiteralPath $activeMarker) 'timed-out fake instrumentation did not remain active'
    $r=Invoke-Guard $fixture 1; Assert-True ($r.Code -ne 0 -and $r.Output -match 'Active instrumentation') "pending overlap refusal missing (exit $($r.Code)): $($r.Output)"
    Start-Sleep -Seconds 9
    Remove-Item -LiteralPath $activeMarker -Force
    $r=Invoke-Guard $fixture 5; Assert-True ($r.Code -eq 0) "recovery after fake adb exit failed: $($r.Output)"
}

$fixture = New-Fixture 'terminal-failure-recovery' @{ Status='idle'; FailOnce=$true }
Case 'terminal assertion failure then idle-confirmed recovery' {
    $r=Invoke-Guard $fixture 5
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'unambiguous successful one-test result') "terminal failure was not rejected: $($r.Output)"
    Assert-True (Test-Path -LiteralPath $fixture.FailureMarker) 'fake terminal assertion failure did not run'
    $pendingFile = Join-Path (Join-Path $fixture.Local 'ShoppiDeviceTests') '66616B652D646576696365.json'
    Assert-True (Test-Path -LiteralPath $pendingFile) 'failed invocation pending state was not retained'
    $r=Invoke-Guard $fixture 5
    Assert-True ($r.Code -eq 0) "recovery after idle confirmation failed: $($r.Output)"
    Assert-True (-not (Test-Path -LiteralPath $pendingFile)) 'successful recovery did not clear pending state'
}

Write-Host "Offline fake-adb integration: $passed passed, $failed failed."
Remove-Item -LiteralPath $guard -Force
if ($failed) { exit 1 }
