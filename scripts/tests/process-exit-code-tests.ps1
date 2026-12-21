$ErrorActionPreference='Stop'
. (Join-Path (Split-Path $PSScriptRoot -Parent) 'process-exit-code.ps1')
$root=Join-Path $env:TEMP ('shoppi process test ' + [guid]::NewGuid().ToString('N'))
$null=New-Item -ItemType Directory -Force $root
$passed=0
function Assert-Equal($Expected,$Actual,[string]$Message) {
    if ($Expected -ne $Actual) { throw "$Message (expected $Expected, got $Actual)" }
}
try {
    $out=Join-Path $root 'stdout capture with spaces.log'
    $err=Join-Path $root 'stderr capture with spaces.log'
    $code=Invoke-BoundedProcess $env:ComSpec @('/d','/s','/c','echo success & exit /b 0') 5 $out $err 'exit-code zero regression'
    if ($code -isnot [int]) { throw 'Process output must be exactly one integer exit code.' }
    Assert-Equal 0 $code 'zero process exit code was not captured'
    Assert-Equal $true ((Get-Content -Raw $out) -match 'success') 'redirected stdout was not captured'
    $passed++

    $code=Invoke-BoundedProcess $env:ComSpec @('/d','/s','/c','exit /b 17') 5 $out $err 'exit-code nonzero regression'
    Assert-Equal 17 $code 'nonzero process exit code was not captured'
    $passed++
} finally {
    Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host "ProcessStartInfo exit-code regression passed: $passed (PowerShell $($PSVersionTable.PSVersion))."
