$ErrorActionPreference = 'Stop'
$scriptPath = Join-Path (Split-Path $PSScriptRoot -Parent) 'run-benchmark-diagnostic.ps1'
$source = Get-Content -Raw -LiteralPath $scriptPath
foreach ($required in @(
    'Local\ShoppiDeviceTests',
    'dumpsys','activity','processes',
    'Active instrumentation:',
    'Invoke-BoundedProcess', 'TimeoutSeconds', 'process-exit-code.ps1',
    'StartedTicks',
    'Get-FileHash',
    'com.shoppi.benchmark.WorkloadSelectorDiagnostics#$Method',
    'com.shoppi.benchmark.TabNavigationBenchmark#$Method',
    'warmDashboardToInvoiceFrames','warmInvoiceToDashboardFrames',
    'coldDashboardReadyFrames','dashboardInvoicePingPongFrames',
    "'benchmarkFixture',`$Fixture",
    "J4_HEAP_SETTLE_MS = 5_000L",
    "checkpoint=J4-heap cycle=",
    "'benchmarkFixture','BASELINE'","'benchmarkIterations','5'",
    'Instrumentation succeeded; frame metrics are not validated',
    'benchmarkAnchor',
    "Package='com.shoppi.benchmark'",
    "Package='com.shoppi.app.benchmark'"
)) {
    if ($source -notlike "*$required*") { throw "Missing guard invariant: $required" }
}
foreach ($badArgs in @(
    @('-Method','WorkloadBenchmark#catalogSearch','-Anchor','2026-12-19'),
    @('-Method','catalogPagingSelector','-Anchor','not-a-date')
)) {
    try {
        & $scriptPath @badArgs 2>$null
        throw 'Expected parameter validation to reject the invocation before device access.'
    } catch {
        if ($_.Exception.Message -like 'Expected parameter validation*') { throw }
    }
}
Write-Host 'Offline benchmark diagnostic guard tests passed.'
