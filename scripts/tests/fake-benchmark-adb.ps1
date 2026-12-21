$ErrorActionPreference = 'Stop'
$state=$env:FAKE_BENCHMARK_STATE
$scenario=(Get-Content -Raw -LiteralPath $env:FAKE_BENCHMARK_SCENARIO).Trim()
$argsText=$args -join ' '
Add-Content -LiteralPath $env:FAKE_BENCHMARK_CALLS -Value $argsText
if ($argsText -match 'dumpsys activity processes') {
    if ($scenario -eq 'busy') { "ACTIVITY MANAGER RUNNING PROCESSES`nActive instrumentation: fake" }
    else { 'ACTIVITY MANAGER RUNNING PROCESSES' }
    exit 0
}
if ($argsText -match 'pm list packages.*com\.shoppi\.app\.benchmark') {
    if ($scenario -eq 'path-error-list-fail') { [Console]::Error.WriteLine('fake package listing failure'); exit 2 }
    if (Test-Path (Join-Path $state 'target.apk')) { 'package:com.shoppi.app.benchmark' }
    exit 0
}
if ($argsText -match 'pm list packages.*com\.shoppi\.benchmark') {
    if ($scenario -eq 'path-error-list-fail') { [Console]::Error.WriteLine('fake package listing failure'); exit 2 }
    if (Test-Path (Join-Path $state 'runner.apk')) { 'package:com.shoppi.benchmark' }
    exit 0
}
if ($argsText -match 'pm path.*com\.shoppi\.app\.benchmark') {
    if ($scenario -in @('path-error-installed','path-error-list-fail')) { [Console]::Error.WriteLine('fake pm path failure'); exit 2 }
    if ($scenario -eq 'split') { "package:/data/app/target/base.apk`npackage:/data/app/target/split_config.arm64_v8a.apk" }
    elseif (Test-Path (Join-Path $state 'target.apk')) { 'package:/data/app/target/base.apk' }
    else { [Console]::Error.WriteLine('fake package absent'); exit 1 }
    exit 0
}
if ($argsText -match 'pm path.*com\.shoppi\.benchmark') {
    if ($scenario -eq 'path-error-installed') { [Console]::Error.WriteLine('fake pm path failure'); exit 2 }
    if (Test-Path (Join-Path $state 'runner.apk')) { 'package:/data/app/runner/base.apk' }
    else { [Console]::Error.WriteLine('fake package absent'); exit 1 }
    exit 0
}
if ($argsText -match '\binstall\b') {
    $apk=$args[-1]
    $dest=if ([IO.Path]::GetFileName($apk) -like 'target*') { Join-Path $state 'target.apk' } else { Join-Path $state 'runner.apk' }
    $marker="$dest.signature-attempted"
    if ($scenario -like 'signature-mismatch*' -and (Test-Path $dest) -and -not (Test-Path $marker)) {
        Set-Content -LiteralPath $marker -Value 'once'
        [Console]::Error.WriteLine('INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match previously installed version')
        exit 1
    }
    Copy-Item -LiteralPath $apk -Destination $dest -Force
    'Success'; exit 0
}
if ($argsText -match '\bpull\b') {
    $dest=$args[-1]
    if ($scenario -eq 'wrong-hash') { [IO.File]::WriteAllText($dest,'wrong-installed-apk') }
    elseif ($args[-2] -match '/target/') { Copy-Item (Join-Path $state 'target.apk') $dest -Force }
    else { Copy-Item (Join-Path $state 'runner.apk') $dest -Force }
    exit 0
}
throw "Unexpected fake adb arguments: $argsText"
