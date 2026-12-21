function New-BackslashRun([int]$Count) {
    if ($Count -le 0) { return '' }
    return [string]::new([char]'\',$Count)
}

function ConvertTo-WindowsProcessArgument([string]$Value) {
    $builder=[Text.StringBuilder]::new()
    $slashes=0
    foreach ($character in $Value.ToCharArray()) {
        if ($character -eq '\') { $slashes++; continue }
        if ($character -eq '"') {
            $null=$builder.Append((New-BackslashRun (2*$slashes+1))).Append('"')
        } else {
            $null=$builder.Append((New-BackslashRun $slashes)).Append($character)
        }
        $slashes=0
    }
    $null=$builder.Append((New-BackslashRun (2*$slashes)))
    return '"' + $builder.ToString() + '"'
}

function Invoke-BoundedProcess(
    [string]$FilePath,
    [string[]]$Arguments,
    [int]$TimeoutSeconds,
    [string]$StdOutPath,
    [string]$StdErrPath,
    [string]$Operation,
    [scriptblock]$OnStarted
) {
    $argumentLine=(@($Arguments | ForEach-Object { ConvertTo-WindowsProcessArgument ([string]$_) }) -join ' ')
    $startInfo=[Diagnostics.ProcessStartInfo]::new()
    $extension=[IO.Path]::GetExtension($FilePath)
    if ($extension -in @('.cmd','.bat')) {
        # CreateProcess cannot launch batch files directly; preserve their argument
        # boundaries through cmd.exe while retaining the actual cmd Process handle.
        $startInfo.FileName=$env:ComSpec
        $command='"' + $FilePath + '"'
        if ($argumentLine) { $command += ' ' + $argumentLine }
        $startInfo.Arguments='/d /s /c "' + $command + '"'
    } else {
        $startInfo.FileName=$FilePath
        $startInfo.Arguments=$argumentLine
    }
    $startInfo.UseShellExecute=$false
    $startInfo.CreateNoWindow=$true
    $startInfo.RedirectStandardOutput=$true
    $startInfo.RedirectStandardError=$true
    $process=[Diagnostics.Process]::new()
    $process.StartInfo=$startInfo
    $started=$false
    $retained=$false
    $stdout=[IO.File]::Open($StdOutPath,[IO.FileMode]::Create,[IO.FileAccess]::Write,[IO.FileShare]::Read)
    $stderr=[IO.File]::Open($StdErrPath,[IO.FileMode]::Create,[IO.FileAccess]::Write,[IO.FileShare]::Read)
    try {
        # Retain the Process instance/OS handle before waiting. Do not infer status
        # from Start-Process's nullable ExitCode wrapper.
        if (-not $process.Start()) { throw "$Operation failed to start." }
        $started=$true
        if ($OnStarted) { & $OnStarted $process.Id ([string]$process.StartTime.ToUniversalTime().Ticks) }
        $stdoutCopy=$process.StandardOutput.BaseStream.CopyToAsync($stdout)
        $stderrCopy=$process.StandardError.BaseStream.CopyToAsync($stderr)
        if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
            if (-not $script:orphanedProcesses) { $script:orphanedProcesses=@() }
            $script:orphanedProcesses+=@(@{Process=$process;StdOut=$stdout;StdErr=$stderr;StdOutCopy=$stdoutCopy;StdErrCopy=$stderrCopy})
            $retained=$true
            throw "$Operation timed out after ${TimeoutSeconds}s; process $($process.Id) left alone. Inspect $StdOutPath and $StdErrPath; do not retry."
        }
        # WaitAll observes copy failures without emitting .NET Framework's
        # VoidTaskResult objects alongside the native exit code.
        if (-not [Threading.Tasks.Task]::WaitAll([Threading.Tasks.Task[]]@($stdoutCopy,$stderrCopy), 5000)) {
            throw "$Operation output streams did not close within 5 seconds."
        }
        $stdout.Flush(); $stderr.Flush()
        return [int]$process.ExitCode
    } finally {
        if (-not $started) {
            $stdout.Dispose(); $stderr.Dispose(); $process.Dispose()
        } elseif ($process.HasExited) {
            $stdout.Dispose(); $stderr.Dispose(); $process.Dispose()
        } elseif (-not $retained) {
            if (-not $script:orphanedProcesses) { $script:orphanedProcesses=@() }
            $script:orphanedProcesses+=@(@{Process=$process;StdOut=$stdout;StdErr=$stderr;StdOutCopy=$stdoutCopy;StdErrCopy=$stderrCopy})
        }
        # A timed-out process is intentionally not killed or detached from its
        # readers; the script-level orphanedProcesses list retains all handles.
    }
}
