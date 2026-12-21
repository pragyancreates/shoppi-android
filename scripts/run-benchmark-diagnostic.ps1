<#
.SYNOPSIS
    Safely invokes an allowlisted benchmark method on an already provisioned device.
.DESCRIPTION
    This host-only guard never builds, installs, clears data, changes device settings, or kills
    processes. Timeout leaves adb/instrumentation alone and durable pending state blocks retries.
#>
param(
[ValidateSet('diagnostic','navigationFrames')][string]$Mode = 'diagnostic',
[ValidateSet('catalogPagingSelector','invoiceDescriptionSelectorAndSuggestion','invoiceDescriptionSelectorAfterCatalogReady','dashboardSettledContentSelectors','warmDashboardToInvoiceFrames','warmInvoiceToDashboardFrames','coldDashboardReadyFrames','dashboardInvoicePingPongFrames','invoiceSearchFrames','invoiceKeyboardFrames','invoiceFlingFrames','supplierReferenceFrames')][string]$Method,
    [Parameter(Mandatory)][ValidatePattern('^\d{4}-\d{2}-\d{2}$')][string]$Anchor,
    [ValidateSet('SMOKE','BASELINE','ITEMS_ISOLATION','MOVEMENTS_ISOLATION','POPULATED','ANALYTICS_OFF')][string]$Fixture = 'BASELINE',
    [ValidatePattern('^[A-Za-z0-9_.:-]+$')][string]$Serial = '',
    [ValidateRange(1,86400)][int]$TimeoutSeconds = 180,
    [string]$TestApk = (Join-Path (Split-Path $PSScriptRoot -Parent) 'benchmark\build\outputs\apk\benchmark\benchmark-benchmark.apk'),
    [string]$TargetApk = (Join-Path (Split-Path $PSScriptRoot -Parent) 'app\build\outputs\apk\benchmark\app-benchmark.apk')
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'process-exit-code.ps1')
if ($Mode -ceq 'diagnostic' -and $Method -notin @('catalogPagingSelector','invoiceDescriptionSelectorAndSuggestion','invoiceDescriptionSelectorAfterCatalogReady','dashboardSettledContentSelectors')) {
    throw 'Diagnostic mode accepts only the four selector diagnostics.'
}
$invoiceMethods = @('invoiceSearchFrames','invoiceKeyboardFrames','invoiceFlingFrames')
if ($Mode -ceq 'navigationFrames' -and $Method -notin ($invoiceMethods + @('warmDashboardToInvoiceFrames','warmInvoiceToDashboardFrames','coldDashboardReadyFrames','dashboardInvoicePingPongFrames','supplierReferenceFrames'))) {
    throw 'Navigation frame mode accepts only approved frame methods.'
}
if ($Method -in $invoiceMethods -and $Fixture -ne 'POPULATED') {
    throw 'Invoice journey requires POPULATED.'
}
if ($Method -eq 'supplierReferenceFrames' -and $Fixture -ne 'BASELINE') {
    throw 'Supplier reference requires BASELINE.'
}
if ($Fixture -eq 'ANALYTICS_OFF' -and $Method -notin @('warmInvoiceToDashboardFrames','dashboardInvoicePingPongFrames')) {
    throw 'Analytics control requires J2 or J4.'
}
$repo = Split-Path $PSScriptRoot -Parent
$logDir = Join-Path $repo 'benchmark\build\device-test-logs'
$null = New-Item -ItemType Directory -Force $logDir
$run = '{0}-{1}-{2}' -f (Get-Date -Format 'yyyyMMdd-HHmmss-fff'), $PID, [guid]::NewGuid().ToString('N').Substring(0,8)
$out = Join-Path $logDir "$run.log"; $err = Join-Path $logDir "$run.stderr.log"
$stateDir = Join-Path $env:LOCALAPPDATA 'ShoppiDeviceTests'
$null = New-Item -ItemType Directory -Force $stateDir
    $mutex = [Threading.Mutex]::new($false, 'Local\ShoppiDeviceTests')
$locked = $false; $pendingFile = $null; $pendingWritten = $false
function Invoke-Captured([string[]]$ArgsList, [int]$Seconds = 20) {
    $exitCode=Invoke-BoundedProcess $script:adb $ArgsList $Seconds $script:out $script:err 'adb'
    if ($exitCode -ne 0) { throw "adb failed ($exitCode); see $script:out and $script:err." }
    Get-Content -LiteralPath $script:out -Raw
}
try {
    $locked = $mutex.WaitOne([TimeSpan]::Zero)
    if (-not $locked) { throw 'Another benchmark diagnostic host invocation holds the exclusive lock.' }
    $script:adb = (Get-Command adb -CommandType Application | Select-Object -First 1).Source
    if (-not $Serial) {
        $Serial = (Invoke-Captured @('get-serialno')).Trim()
    }
    if ($Serial -cnotmatch '^[A-Za-z0-9_.:-]+$' -or $Serial -ceq 'unknown') { throw 'Could not resolve one device serial.' }
    $deviceArgs = @('-s',$Serial)
    $key = [BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($Serial)).Replace('-','')
    $pendingFile = Join-Path $stateDir "$key.json"
    if (Test-Path -LiteralPath $pendingFile) {
        $pending = Get-Content -Raw -LiteralPath $pendingFile | ConvertFrom-Json
        $priorState = if ($pending.Pending) { $pending.Pending } else { $pending }
        if (-not $priorState.Pid) { throw "Unconfirmed pending invocation; inspect $pendingFile and logs before manual recovery." }
        $prior = Get-Process -Id $priorState.Pid -ErrorAction SilentlyContinue
        if ($prior) {
            try { if (-not $prior.HasExited -and [string]$prior.StartTime.ToUniversalTime().Ticks -eq $priorState.StartedTicks) { throw "Prior host command PID $($priorState.Pid) may still be running; inspect $($priorState.Log) $($priorState.Output) $($priorState.Error)." } }
            finally { $prior.Dispose() }
        }
    }
    $deviceArgs = @('-s',$Serial)
    $probe = Invoke-Captured ($deviceArgs + @('shell','dumpsys','activity','processes'))
    if ($probe -match '(?im)^\s*Active instrumentation:' -or $probe -notmatch '(?im)^ACTIVITY MANAGER RUNNING PROCESSES') { throw 'Active instrumentation or unavailable idle status; refusing to invoke.' }
    foreach ($apk in @($TestApk,$TargetApk)) { if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw "Required benchmark APK missing: $apk" } }
    $expectedTest = (Get-FileHash -LiteralPath $TestApk -Algorithm SHA256).Hash.ToLowerInvariant()
    $expectedTarget = (Get-FileHash -LiteralPath $TargetApk -Algorithm SHA256).Hash.ToLowerInvariant()
    foreach ($item in @(@{Role='test'; Package='com.shoppi.benchmark'; Hash=$expectedTest},@{Role='target';Package='com.shoppi.app.benchmark';Hash=$expectedTarget})) {
        $paths = @((Invoke-Captured ($deviceArgs + @('shell','pm','path','--user','0',$item.Package))) -split '\r?\n' | Where-Object { $_.Trim() })
        if ($paths.Count -ne 1 -or $paths[0] -notmatch '^package:(/.+/base\.apk)$') { throw "Expected one installed base APK for $($item.Package); no splits accepted." }
        $pulled = Join-Path $logDir "installed-$run-$($item.Role).apk"
        Invoke-Captured ($deviceArgs + @('pull',$Matches[1],$pulled)) | Out-Null
        if ((Get-FileHash -LiteralPath $pulled -Algorithm SHA256).Hash.ToLowerInvariant() -cne $item.Hash) { throw "Installed $($item.Role) APK hash mismatch." }
        Remove-Item -LiteralPath $pulled -Force
    }
    $pending = [ordered]@{ Pending=[ordered]@{ Label="benchmark $Mode $Method"; Log=$out; Output=$out; Error=$err; Pid=0; StartedTicks='' }; StayOn=$null; WhitelistPackage=$null }
    [IO.File]::WriteAllText($pendingFile,($pending | ConvertTo-Json -Depth 4))
    $pendingWritten = $true
    $class = if ($Mode -ceq 'navigationFrames') { "com.shoppi.benchmark.TabNavigationBenchmark#$Method" } else { "com.shoppi.benchmark.WorkloadSelectorDiagnostics#$Method" }
    $argsList = $deviceArgs + @('shell','am','instrument','-w','-r','-e','class',$class,'-e','benchmarkAnchor',$Anchor)
    if ($Mode -ceq 'navigationFrames') { $argsList += @('-e','benchmarkFixture',$Fixture,'-e','benchmarkIterations','5') }
    $argsList += @('com.shoppi.benchmark/androidx.test.runner.AndroidJUnitRunner')
    $onStarted = {
        param($processId,$startedTicks)
        $pending.Pending.Pid=$processId
        $pending.Pending.StartedTicks=$startedTicks
        [IO.File]::WriteAllText($pendingFile,($pending | ConvertTo-Json -Depth 4))
    }
    $exitCode=Invoke-BoundedProcess $script:adb $argsList $TimeoutSeconds $out $err 'Instrumentation adb' $onStarted
    if ($exitCode -ne 0) { throw "Instrumentation failed ($exitCode); see $out and $err." }
    $text = (Get-Content -Raw -LiteralPath $out) + "`n" + (Get-Content -Raw -LiteralPath $err)
    if ($Mode -ceq 'navigationFrames') {
        # AndroidX sends trace paths and multiline metric reports with status 2.
        # Consume only complete metadata bundles, never JUnit or error records.
        $keyPattern = '(?:additionalTestOutputFile_[\w.-]+|android\.studio\.(?:v[23])?display\.benchmark(?:\.outputDirPath)?|frame_(?:count|duration_cpu_millis|overrun_millis)_[a-z0-9]+)'
        $metadata = '(?m)^(?:INSTRUMENTATION_STATUS: ' + $keyPattern + '=[^\r\n]*\r?\n(?:(?!INSTRUMENTATION_|FAILURES!!!|OK \()[^\r\n]*\r?\n)*)+INSTRUMENTATION_STATUS_CODE: 2\r?\n'
        if ($text -match '(?im)FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED') {
            throw "Instrumentation reported failure; see $out and $err."
        }
        $text = [regex]::Replace($text, $metadata, '')
    }
    $codes = @([regex]::Matches($text,'(?m)^INSTRUMENTATION_CODE:\s*(-?\d+)\s*$'))
    $class = if ($Mode -ceq 'navigationFrames') { "com.shoppi.benchmark.TabNavigationBenchmark" } else { "com.shoppi.benchmark.WorkloadSelectorDiagnostics" }
    $identity = [regex]::Escape($class) + '(?:\r?\n)INSTRUMENTATION_STATUS: current=1(?:\r?\n)INSTRUMENTATION_STATUS: id=AndroidJUnitRunner(?:\r?\n)INSTRUMENTATION_STATUS: numtests=1(?:\r?\n)INSTRUMENTATION_STATUS: stream=[^\r\n]*(?:\r?\n' + [regex]::Escape($class) + ':)?(?:\r?\n)INSTRUMENTATION_STATUS: test=' + [regex]::Escape($Method)
    $expected = '(?m)^INSTRUMENTATION_STATUS: class=' + $identity + '(?:\r?\n)INSTRUMENTATION_STATUS_CODE: 1(?:\r?\n)INSTRUMENTATION_STATUS: class=' + $identity + '(?:\r?\n)INSTRUMENTATION_STATUS_CODE: 0(?:\r?\n)INSTRUMENTATION_RESULT: stream=[^\r\n]*(?:\r?\n){1,2}Time:\s*[0-9.]+(?:\r?\n){1,2}OK \(1 test\)(?:\r?\n){1,3}INSTRUMENTATION_CODE: -1\s*\z'
    $summaries = @([regex]::Matches($text,'(?m)^OK \(1 test\)\s*$'))
    $statuses = @([regex]::Matches($text,'(?m)^INSTRUMENTATION_STATUS_CODE:'))
    if ($codes.Count -ne 1 -or $codes[0].Groups[1].Value -cne '-1' -or $summaries.Count -ne 1 -or $statuses.Count -ne 2 -or
        $text -notmatch $expected -or
        $text -match '(?im)FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_STATUS_CODE:\s*(?![01]\s*$)-?\d+') {
        throw "No unambiguous successful one-test result (one pass, no skips/failures); see $out and $err."
    }
    Remove-Item -LiteralPath $pendingFile -Force
    $pendingWritten = $false
    if ($Mode -ceq 'navigationFrames') {
        Write-Host "Instrumentation succeeded; frame metrics are not validated by this guard. Raw evidence: $out ; $err"
    } else {
        Write-Host "Diagnostic passed. Logs: $out ; $err"
    }
} catch {
    [Console]::Error.WriteLine($_.ToString())
    exit 1
} finally {
    if ($locked) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}
