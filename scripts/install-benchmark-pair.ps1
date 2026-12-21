<#
.SYNOPSIS
    Installs a pinned benchmark APK pair after bounded idle and hash checks.
.DESCRIPTION
    Never clears app data or changes device settings. Hashes local APKs and the
    installed base APKs before and after installation; refuses split installs.
#>
param(
    [Parameter(Mandatory)][string]$TargetApk,
    [Parameter(Mandatory)][string]$RunnerApk,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$TargetSha256,
    [Parameter(Mandatory)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$RunnerSha256,
    [ValidatePattern('^[a-fA-F0-9]{64}$')][string]$PriorTargetSha256,
    [ValidatePattern('^[a-fA-F0-9]{64}$')][string]$PriorRunnerSha256,
    [ValidatePattern('^[A-Za-z0-9_.:-]+$')][string]$Serial = '',
    [ValidateRange(1,120)][int]$CommandTimeoutSeconds = 20
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'process-exit-code.ps1')
$script:out = Join-Path $env:TEMP ("shoppi-pair-" + [guid]::NewGuid().ToString('N') + '.out')
$script:err = "$script:out.err"
function Invoke-AdbResult([string[]]$Arguments) {
    $exitCode=Invoke-BoundedProcess $script:adb $Arguments $CommandTimeoutSeconds $script:out $script:err 'adb'
    return @{ ExitCode=$exitCode; Output=(Get-Content -Raw -LiteralPath $script:out); Error=(Get-Content -Raw -LiteralPath $script:err) }
}
function Invoke-Adb([string[]]$Arguments) {
    $result = Invoke-AdbResult $Arguments
    if ($result.ExitCode -ne 0) { throw "adb failed ($($result.ExitCode)); inspect $script:out and $script:err." }
    return $result.Output
}
function Assert-Idle {
    $dump = Invoke-Adb ($script:device + @('shell','dumpsys','activity','processes'))
    if ($dump -notmatch '(?im)^ACTIVITY MANAGER RUNNING PROCESSES' -or $dump -match '(?im)^\s*Active instrumentation:') {
        throw 'Active instrumentation or unavailable idle status; refusing install.'
    }
}
function Get-InstalledHash([string]$Package,[string]$Role) {
    $pathResult = Invoke-AdbResult ($script:device + @('shell','pm','path','--user','0',$Package))
    if ($pathResult.ExitCode -ne 0) {
        $listed = Invoke-AdbResult ($script:device + @('shell','pm','list','packages','--user','0',$Package))
        if ($listed.ExitCode -ne 0) { throw "adb pm list packages failed while confirming whether $Package is absent." }
        $exact = @($listed.Output -split '\r?\n' | Where-Object { $_ -ceq "package:$Package" })
        if ($exact.Count -gt 0) { throw "adb pm path failed for installed package $Package; refusing to treat it as absent." }
        return $null
    }
    $pathLines = @($pathResult.Output -split '\r?\n' | Where-Object { $_ -match '^package:' })
    if ($pathLines.Count -eq 0) {
        $listed = Invoke-AdbResult ($script:device + @('shell','pm','list','packages','--user','0',$Package))
        if ($listed.ExitCode -ne 0) { throw "adb pm list packages failed while confirming whether $Package is absent." }
        $exact = @($listed.Output -split '\r?\n' | Where-Object { $_ -ceq "package:$Package" })
        if ($exact.Count -gt 0) { throw "adb pm path returned no APK for installed package $Package." }
        return $null
    }
    if ($pathLines.Count -ne 1 -or $pathLines[0] -notmatch '^package:(/.+/base\.apk)\s*$') { throw "Expected exactly one installed base APK for $Package; splits or missing package refused." }
    $remotePath = $Matches[1]
    $pulled = Join-Path $env:TEMP ("shoppi-installed-" + [guid]::NewGuid().ToString('N') + '.apk')
    try {
        Invoke-Adb ($script:device + @('pull',$remotePath,$pulled)) | Out-Null
        return (Get-FileHash -LiteralPath $pulled -Algorithm SHA256).Hash.ToLowerInvariant()
    } finally { Remove-Item -LiteralPath $pulled -Force -ErrorAction SilentlyContinue }
}
function Save-Evidence {
    [IO.File]::WriteAllText($script:evidencePath,($script:evidence | ConvertTo-Json -Depth 6))
}
try {
    $script:adb = (Get-Command adb -CommandType Application | Select-Object -First 1).Source
    if (-not (Test-Path -LiteralPath $TargetApk -PathType Leaf) -or -not (Test-Path -LiteralPath $RunnerApk -PathType Leaf)) { throw 'Both APK files must exist.' }
    $targetHash = (Get-FileHash -LiteralPath $TargetApk -Algorithm SHA256).Hash.ToLowerInvariant()
    $runnerHash = (Get-FileHash -LiteralPath $RunnerApk -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($targetHash -cne $TargetSha256.ToLowerInvariant() -or $runnerHash -cne $RunnerSha256.ToLowerInvariant()) { throw 'Local APK does not match its pinned CI SHA-256.' }
    if ([bool]$PriorTargetSha256 -xor [bool]$PriorRunnerSha256) { throw 'Prior installed pins must be supplied as a target/runner pair.' }
    $priorTarget = if ($PriorTargetSha256) { $PriorTargetSha256.ToLowerInvariant() } else { $null }
    $priorRunner = if ($PriorRunnerSha256) { $PriorRunnerSha256.ToLowerInvariant() } else { $null }
    if (-not $Serial) { $Serial = (Invoke-Adb @('get-serialno')).Trim() }
    if ($Serial -notmatch '^[A-Za-z0-9_.:-]+$' -or $Serial -ceq 'unknown') { throw 'Could not resolve exactly one device serial.' }
    $script:device = @('-s',$Serial)
    $script:evidencePath = Join-Path $env:TEMP ("shoppi-pair-evidence-" + [guid]::NewGuid().ToString('N') + '.json')
    $script:evidence = [ordered]@{
        Serial=$Serial; StartedUtc=[DateTime]::UtcNow.ToString('o')
        CiTargetSha256=$targetHash; CiRunnerSha256=$runnerHash
        PriorTargetSha256=$priorTarget; PriorRunnerSha256=$priorRunner
        PreInstall=$null; PostInstall=$null
    }
    Assert-Idle
    $preTarget = Get-InstalledHash 'com.shoppi.app.benchmark' 'target'
    $preRunner = Get-InstalledHash 'com.shoppi.benchmark' 'runner'
    $script:evidence.PreInstall = [ordered]@{ TargetSha256=$preTarget; RunnerSha256=$preRunner }
    Save-Evidence
    $oldPairSupplied = $null -ne $priorTarget -and $null -ne $priorRunner
    foreach ($actual in @(
        @{Role='target';Actual=$preTarget;New=$targetHash;Prior=$priorTarget;Package='com.shoppi.app.benchmark'},
        @{Role='runner';Actual=$preRunner;New=$runnerHash;Prior=$priorRunner;Package='com.shoppi.benchmark'}
    )) {
        if ($null -ne $actual.Actual -and $actual.Actual -cne $actual.New) {
            if (-not $oldPairSupplied) { throw "Installed $($actual.Role) differs from the new CI pin; both prior installed pins are required for upgrade." }
            if ($actual.Actual -cne $actual.Prior) { throw "Installed $($actual.Role) APK does not match its supplied prior pin." }
        }
    }
    Invoke-Adb ($script:device + @('install','-r',$TargetApk)) | Out-Null
    Invoke-Adb ($script:device + @('install','-r',$RunnerApk)) | Out-Null
    Assert-Idle
    $postTarget = Get-InstalledHash 'com.shoppi.app.benchmark' 'target'
    $postRunner = Get-InstalledHash 'com.shoppi.benchmark' 'runner'
    if ($postTarget -cne $targetHash) { throw 'Installed target APK hash mismatch.' }
    if ($postRunner -cne $runnerHash) { throw 'Installed runner APK hash mismatch.' }
    $script:evidence.PostInstall = [ordered]@{ TargetSha256=$postTarget; RunnerSha256=$postRunner }
    $script:evidence.CompletedUtc = [DateTime]::UtcNow.ToString('o')
    Save-Evidence
    Write-Host "Pinned benchmark pair installed and verified on $Serial. No app data was cleared. Evidence: $script:evidencePath"
    $script:verified = $true
} catch { [Console]::Error.WriteLine($_.ToString()); exit 1 }
finally {
    if ($script:verified) {
        Remove-Item -LiteralPath $script:out,$script:err -Force -ErrorAction SilentlyContinue
    } else {
        if ($script:evidencePath) {
            try { Save-Evidence } catch {}
            Write-Host "Failure evidence retained: $script:out ; $script:err ; $script:evidencePath"
        } else { Write-Host "Failure evidence retained: $script:out ; $script:err" }
    }
}
