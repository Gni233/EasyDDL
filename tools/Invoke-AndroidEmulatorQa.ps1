<#
.SYNOPSIS
Cold-boots an existing dedicated Android AVD for a test, then closes that session.
.DESCRIPTION
The test receives the SDK adb path and verified emulator serial. Use that serial
for every command. Create and remove any isolated Android test user in the test's
own try/finally. No AVD or system image is provisioned by this script.
By default Android disk writes are temporary. Place LogDirectory on the desired
test drive for temporary emulator files. Use -PersistData for tests that need
their guest data across emulator starts.
.LINK
https://developer.android.com/studio/run/emulator-commandline
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $SdkDirectory,
    [Parameter(Mandatory)] [string] $AvdHome,
    [Parameter(Mandatory)] [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9_.-]*$')] [string] $AvdName,
    [Parameter(Mandatory)] [string] $LogDirectory,
    [Parameter(Mandatory)] [scriptblock] $Test,
    [ValidateRange(5554, 5682)] [int] $Port = 5554,
    [ValidateRange(1, 600)] [int] $BootTimeoutSeconds = 120,
    [switch] $PersistData
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PackageDelivery.ps1')
if ($Port % 2) { throw 'Choose an even emulator console port.' }

function Read-AvdSetting([string] $File, [string] $Name) {
    $item = Get-Item -LiteralPath $File -Force
    if ($item -isnot [IO.FileInfo] -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular AVD configuration file: $File"
    }
    $settings = @(Select-String -LiteralPath $File -Pattern ('^\s*' + [regex]::Escape($Name) + '\s*=\s*(.+)$'))
    if ($settings.Count -ne 1) { throw "Expected one $Name setting in $File" }
    $settings[0].Matches[0].Groups[1].Value.Trim()
}

function Get-OwnedEngines {
    Get-CimInstance Win32_Process -Filter "ParentProcessId = $($launched.Id) AND Name LIKE 'qemu-system-%'" | Where-Object {
        $_.CreationDate -ge $launchTime -and $_.ExecutablePath -and
        $_.ExecutablePath.StartsWith($engineRoot + '\', [StringComparison]::OrdinalIgnoreCase) -and
        $_.CommandLine -match $avdArgument -and $_.CommandLine -match $portArgument
    }
}

function Test-OwnedConsole {
    $owners = @(Get-NetTCPConnection -State Listen | Where-Object LocalPort -eq $Port | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($owners.Count -ne 1) { return $false }
    if (!$launched.HasExited -and $owners[0] -eq $launched.Id) { return $true }
    $owners[0] -in @(Get-OwnedEngines | Select-Object -ExpandProperty ProcessId)
}

function Read-Adb {
    $start = [Diagnostics.ProcessStartInfo]::new($adb, ($args -join ' '))
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $start.RedirectStandardError = $true
    $query = [Diagnostics.Process]::Start($start)
    try {
        $output = $query.StandardOutput.ReadToEndAsync()
        $null = $query.StandardError.ReadToEndAsync()
        if (!$query.WaitForExit(5000)) { $query.Kill(); return }
        if ($query.ExitCode -eq 0 -and $output.Wait(1000)) { $output.Result.Replace("`r", '') -split "`n" }
    } finally { $query.Dispose() }
}

function Limit-EmulatorLog([string] $Path) {
    if ((Get-Item -LiteralPath $Path -ErrorAction SilentlyContinue).Length -gt 64KB) {
        $tail = (Get-Content -LiteralPath $Path -Tail 100) -join [Environment]::NewLine
        Set-Content -LiteralPath $Path -Value $tail.Substring([Math]::Max(0, $tail.Length - 16KB)) -Encoding UTF8
    }
}

$sdk = Confirm-PlainDirectory $SdkDirectory
$avds = Confirm-PlainDirectory $AvdHome
$logs = Confirm-PlainDirectory $LogDirectory
$avd = Confirm-PlainDirectory (Join-Path $avds "$AvdName.avd")
$registered = Read-AvdSetting (Join-Path $avds "$AvdName.ini") 'path'
if ([IO.Path]::GetFullPath($registered).TrimEnd('\', '/') -ine $avd) { throw 'The AVD must use its dedicated directory in AvdHome.' }
$imageRoot = Confirm-PlainDirectory (Join-Path $sdk 'system-images')
$imageSetting = Read-AvdSetting (Join-Path $avd 'config.ini') 'image.sysdir.1'
$image = (Confirm-PlainDirectory ([IO.Path]::Combine($sdk, $imageSetting))).TrimEnd('\', '/')
if (!$image.StartsWith($imageRoot + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'The AVD system image must be inside the selected SDK.' }
$engineRoot = Confirm-PlainDirectory (Join-Path $sdk 'emulator/qemu')
$emulator = (Get-Item -LiteralPath (Join-Path $sdk 'emulator/emulator.exe')).FullName
$adb = (Get-Item -LiteralPath (Join-Path $sdk 'platform-tools/adb.exe')).FullName
$serial = "emulator-$Port"
$avdArgument = '(?:^|\s)(?:"?-avd"?\s+"?|"?@)' + [regex]::Escape($AvdName) + '"?(?=\s|$)'
$portArgument = '(?:^|\s)"?-port"?\s+"?' + $Port + '"?(?=\s|$)'
if (Get-CimInstance Win32_Process -Filter "Name = 'emulator.exe' OR Name LIKE 'qemu-system-%'" | Where-Object CommandLine -Match $avdArgument) {
    throw "The AVD is already running: $AvdName"
}
if (Get-NetTCPConnection -State Listen | Where-Object LocalPort -In @($Port, ($Port + 1))) { throw "Emulator port pair already occupied: $Port" }

$envChanges = @{ ANDROID_AVD_HOME = $avds; ANDROID_HOME = $sdk; ANDROID_SDK_ROOT = $sdk; ADB_SERVER_SOCKET = 'tcp:5037'; ANDROID_SERIAL = $serial }
if (!$PersistData) {
    $envChanges.TEMP = $logs
    $envChanges.TMP = $logs
}
$savedEnv = @{}
$logName = Join-Path $logs ('emulator-' + [guid]::NewGuid().ToString('N'))
$stdout = "$logName.log"
$stderr = "$logName.err.log"
$launched = $null
try {
    foreach ($name in $envChanges.Keys) {
        $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $envChanges[$name], 'Process')
    }
    $devices = @(Read-Adb devices)
    if ($devices -notcontains 'List of devices attached') { throw 'Could not query the local SDK adb server.' }
    if ($devices -match ('^' + $serial + '\s')) { throw "ADB already knows the target serial: $serial" }
    $launchTime = Get-Date
    $launchArgs = @('-avd', $AvdName, '-port', $Port, '-no-snapshot', '-no-window', '-gpu', 'swiftshader_indirect', '-no-audio',
        '-sysdir', ('"' + $image + '"'), '-datadir', ('"' + $avd + '"'))
    if (!$PersistData) { $launchArgs += '-read-only' }
    $launched = Start-Process -FilePath $emulator -ArgumentList $launchArgs -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    Write-Verbose "Emulator output: $stdout and $stderr"
    $deadline = $launchTime.AddSeconds($BootTimeoutSeconds)
    do {
        if ((Test-OwnedConsole) -and (Read-Adb -s $serial emu avd name | Select-Object -First 1) -ceq $AvdName -and
                (Read-Adb -s $serial shell getprop sys.boot_completed | Select-Object -First 1) -eq '1') {
            & $Test $adb $serial
            return
        }
        if ($launched.HasExited -and $launched.ExitCode -ne 0 -and !(Get-OwnedEngines)) { throw "Emulator launch failed. See $stderr" }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Timed out waiting for the owned AVD $AvdName. See $stdout and $stderr"
} finally {
    try {
        if ($launched) {
            try {
                if ((Test-OwnedConsole) -and (Read-Adb -s $serial emu avd name | Select-Object -First 1) -ceq $AvdName) {
                    $null = Read-Adb -s $serial emu kill
                }
            } finally {
                if (!$launched.WaitForExit(5000)) { $launched.Kill(); $null = $launched.WaitForExit(5000) }
                foreach ($engine in Get-OwnedEngines) {
                    $process = Get-Process -Id $engine.ProcessId -ErrorAction SilentlyContinue
                    if ($process -and [Math]::Abs(($process.StartTime - $engine.CreationDate).TotalMilliseconds) -lt 1 -and !$process.WaitForExit(2000)) {
                        $process.Kill()
                        $null = $process.WaitForExit(5000)
                    }
                }
            }
        }
    } finally {
        foreach ($name in $savedEnv.Keys) { [Environment]::SetEnvironmentVariable($name, $savedEnv[$name], 'Process') }
        foreach ($log in @($stdout, $stderr)) { Limit-EmulatorLog $log }
    }
}
