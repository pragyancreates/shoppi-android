$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$runner = Join-Path $repo 'scripts\install-benchmark-pair.ps1'
$fake = Join-Path $PSScriptRoot 'fake-benchmark-adb.ps1'
$passed = 0; $failed = 0

function Assert-True([bool]$Condition,[string]$Message) { if (-not $Condition) { throw $Message } }
function New-Fixture([string]$Name,[string]$Scenario) {
    $root = Join-Path $env:TEMP ("shoppi pair test " + [guid]::NewGuid().ToString('N'))
    $bin = Join-Path $root 'fake adb bin'; $null = New-Item -ItemType Directory -Force $bin
    $test = Join-Path $root 'runner apk with spaces.apk'; $target = Join-Path $root 'target apk with spaces.apk'
    [IO.File]::WriteAllText($test,'runner-apk-content'); [IO.File]::WriteAllText($target,'target-apk-content')
    $state = Join-Path $root 'device state'; $null = New-Item -ItemType Directory -Force $state
    $scenarioFile = Join-Path $root 'scenario.txt'; Set-Content -LiteralPath $scenarioFile -Value $Scenario
    $calls=Join-Path $root 'adb calls.log'
    $shim = Join-Path $bin 'adb.cmd'
    "@echo off`r`npowershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$fake`" %*`r`nexit /b %errorlevel%" |
        Set-Content -LiteralPath $shim -Encoding ASCII
    return @{ Root=$root; Bin=$bin; State=$state; Scenario=$scenarioFile; Calls=$calls; Target=$target; Runner=$test;
        TargetHash=(Get-FileHash $target -Algorithm SHA256).Hash.ToLowerInvariant();
        RunnerHash=(Get-FileHash $test -Algorithm SHA256).Hash.ToLowerInvariant() }
}
function Invoke-Installer($Fixture,[string]$PriorTarget='',[string]$PriorRunner='') {
    $oldPath=$env:PATH; $oldState=$env:FAKE_BENCHMARK_STATE; $oldScenario=$env:FAKE_BENCHMARK_SCENARIO; $oldCalls=$env:FAKE_BENCHMARK_CALLS
    try {
        $env:PATH="$($Fixture.Bin);$oldPath"; $env:FAKE_BENCHMARK_STATE=$Fixture.State; $env:FAKE_BENCHMARK_SCENARIO=$Fixture.Scenario; $env:FAKE_BENCHMARK_CALLS=$Fixture.Calls
        $priorArgs=@()
        if ($PriorTarget -or $PriorRunner) { $priorArgs=@('-PriorTargetSha256',$PriorTarget,'-PriorRunnerSha256',$PriorRunner) }
        $output = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $runner `
            -TargetApk $Fixture.Target -RunnerApk $Fixture.Runner `
            -TargetSha256 $Fixture.TargetHash -RunnerSha256 $Fixture.RunnerHash `
            @priorArgs -Serial fake-device -CommandTimeoutSeconds 3 2>&1
        return @{ Code=$LASTEXITCODE; Output=($output -join "`n") }
    } finally { $env:PATH=$oldPath; $env:FAKE_BENCHMARK_STATE=$oldState; $env:FAKE_BENCHMARK_SCENARIO=$oldScenario; $env:FAKE_BENCHMARK_CALLS=$oldCalls }
}
function Case([string]$Name,[scriptblock]$Body) {
    try { & $Body; $script:passed++; Write-Host "PASS $Name" }
    catch { $script:failed++; Write-Host "FAIL ${Name}: $($_.Exception.Message)" }
}

$fixture=New-Fixture 'success' 'success'
Case 'install pair with paths containing spaces and verify both installed hashes' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -eq 0) "success fixture failed: $($r.Output)"
    Assert-True ((Test-Path (Join-Path $fixture.State 'target.apk')) -and (Test-Path (Join-Path $fixture.State 'runner.apk'))) 'both APKs were not installed'
}
$fixture=New-Fixture 'busy' 'busy'
Case 'refuse busy device before installing' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'Active instrumentation') "busy device was accepted: $($r.Output)"
    Assert-True (-not (Test-Path (Join-Path $fixture.State 'target.apk'))) 'installer ran while busy'
}
$fixture=New-Fixture 'wrong-hash' 'wrong-hash'
Case 'reject installed APK hash mismatch' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'Installed target APK hash mismatch') "wrong installed hash accepted: $($r.Output)"
}
$fixture=New-Fixture 'split' 'split'
Case 'reject split install paths instead of filtering them out' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'splits or missing package refused') "split package accepted: $($r.Output)"
}
$fixture=New-Fixture 'upgrade' 'success'
$oldTarget=Join-Path $fixture.State 'target.apk'; $oldRunner=Join-Path $fixture.State 'runner.apk'
[IO.File]::WriteAllText($oldTarget,'old target apk'); [IO.File]::WriteAllText($oldRunner,'old runner apk')
$oldTargetHash=(Get-FileHash $oldTarget -Algorithm SHA256).Hash.ToLowerInvariant()
$oldRunnerHash=(Get-FileHash $oldRunner -Algorithm SHA256).Hash.ToLowerInvariant()
Case 'upgrade old pinned pair to new CI pair and retain pre/post evidence' {
    $r=Invoke-Installer $fixture $oldTargetHash $oldRunnerHash
    Assert-True ($r.Code -eq 0) "pinned upgrade failed: $($r.Output)"
    $evidencePath=[regex]::Match($r.Output,'Evidence:\s*(\S+\.json)').Groups[1].Value
    Assert-True ($evidencePath -and (Test-Path -LiteralPath $evidencePath)) 'pre/post identity evidence was not written'
    $evidence=Get-Content -Raw -LiteralPath $evidencePath | ConvertFrom-Json
    Assert-True ($evidence.PreInstall.TargetSha256 -ceq $oldTargetHash -and $evidence.PreInstall.RunnerSha256 -ceq $oldRunnerHash) 'old pair hashes missing from pre-install evidence'
    Assert-True ($evidence.PostInstall.TargetSha256 -ceq $fixture.TargetHash -and $evidence.PostInstall.RunnerSha256 -ceq $fixture.RunnerHash) 'CI pair hashes missing from post-install evidence'
}
$fixture=New-Fixture 'wrong-old-pins' 'success'
[IO.File]::WriteAllText((Join-Path $fixture.State 'target.apk'),'old target apk')
[IO.File]::WriteAllText((Join-Path $fixture.State 'runner.apk'),'old runner apk')
Case 'reject wrong supplied prior pins before installation' {
    $r=Invoke-Installer $fixture ('0' * 64) ('1' * 64)
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'does not match its supplied prior pin') "wrong prior pins accepted: $($r.Output)"
    Assert-True ((Get-Content -Raw (Join-Path $fixture.State 'target.apk')) -ceq 'old target apk') 'target was changed after prior-pin refusal'
}
$fixture=New-Fixture 'signature-mismatch-no-uninstall' 'signature-mismatch'
[IO.File]::WriteAllText((Join-Path $fixture.State 'target.apk'),'old target apk')
[IO.File]::WriteAllText((Join-Path $fixture.State 'runner.apk'),'old runner apk')
$oldTargetHash=(Get-FileHash (Join-Path $fixture.State 'target.apk') -Algorithm SHA256).Hash.ToLowerInvariant()
$oldRunnerHash=(Get-FileHash (Join-Path $fixture.State 'runner.apk') -Algorithm SHA256).Hash.ToLowerInvariant()
Case 'signing mismatch fails closed and never triggers uninstall' {
    $r=Invoke-Installer $fixture $oldTargetHash $oldRunnerHash
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'adb failed') "signing mismatch did not fail closed: $($r.Output)"
    Assert-True ((Get-Content -Raw (Join-Path $fixture.State 'target.apk')) -ceq 'old target apk') 'target changed after signing mismatch'
    Assert-True ((Get-Content -Raw -LiteralPath $fixture.Calls) -notmatch 'pm uninstall') 'installer invoked package uninstall without explicit consent'
}
$fixture=New-Fixture 'package-list-error' 'path-error-list-fail'
[IO.File]::WriteAllText((Join-Path $fixture.State 'target.apk'),'old target apk')
[IO.File]::WriteAllText((Join-Path $fixture.State 'runner.apk'),'old runner apk')
Case 'fail closed when pm list packages cannot verify a pm path error' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'pm list packages failed') "package-list error accepted: $($r.Output)"
    Assert-True ((Get-Content -Raw (Join-Path $fixture.State 'target.apk')) -ceq 'old target apk') 'target changed after package-list error'
}
$fixture=New-Fixture 'path-error-installed' 'path-error-installed'
[IO.File]::WriteAllText((Join-Path $fixture.State 'target.apk'),'old target apk')
[IO.File]::WriteAllText((Join-Path $fixture.State 'runner.apk'),'old runner apk')
Case 'do not interpret pm path failure as absence when package listing says installed' {
    $r=Invoke-Installer $fixture
    Assert-True ($r.Code -ne 0 -and $r.Output -match 'pm path failed for installed package') "pm path failure was treated as absence: $($r.Output)"
    Assert-True ((Get-Content -Raw (Join-Path $fixture.State 'target.apk')) -ceq 'old target apk') 'target changed after pm path error'
}

$diagnostic = Get-Content -Raw (Join-Path $repo 'scripts\run-benchmark-diagnostic.ps1')
Case 'diagnostic allowlist includes dashboard settled-content selectors' {
    Assert-True ($diagnostic -match "ValidateSet\([^\r\n]*'dashboardSettledContentSelectors'") 'dashboardSettledContentSelectors missing from ValidateSet'
    Assert-True ($diagnostic -match "'dashboardSettledContentSelectors'") 'dashboardSettledContentSelectors missing from diagnostic allowlist'
}

Write-Host "Hosted fake-adb pair tests: $passed passed, $failed failed."
if ($failed) { exit 1 }
