$ErrorActionPreference = 'Stop'
$state=$env:FAKE_BENCHMARK_STATE
$scenario=Get-Content -Raw -LiteralPath $env:FAKE_BENCHMARK_SCENARIO
$argsText=$args -join ' '
if ($argsText -match 'dumpsys activity processes') {
    if ($scenario -eq 'busy') { "ACTIVITY MANAGER RUNNING PROCESSES`nActive instrumentation: fake" }
    else { 'ACTIVITY MANAGER RUNNING PROCESSES' }
    exit 0
}
if ($argsText -match 'pm path.*com\.shoppi\.app\.benchmark') {
    if ($scenario -eq 'split') { "package:/data/app/target/base.apk`npackage:/data/app/target/split_config.arm64_v8a.apk" }
    elseif (Test-Path (Join-Path $state 'target.apk')) { 'package:/data/app/target/base.apk' }
    exit 0
}
if ($argsText -match 'pm path.*com\.shoppi\.benchmark') {
    if (Test-Path (Join-Path $state 'runner.apk')) { 'package:/data/app/runner/base.apk' }
    exit 0
}
if ($argsText -match '\binstall\b') {
    $apk=$args[-1]
    $dest=if ([IO.Path]::GetFileName($apk) -like 'target*') { Join-Path $state 'target.apk' } else { Join-Path $state 'runner.apk' }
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
