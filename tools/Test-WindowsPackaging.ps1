<#
.SYNOPSIS
Runs offline Windows packaging regressions without signing, installing or launching an app.
.DESCRIPTION
Optionally pass a local build directory to check its ZIP, MSIX, executable versions
and retained app image. For release trust checks use Invoke-WindowsPackageQa.ps1.
#>
[CmdletBinding()]
param(
    [string] $BuildDirectory,
    [string] $QaRoot = [IO.Path]::GetTempPath()
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PackageDelivery.ps1')
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Assert-PackageRejected([scriptblock] $Attempt, [string] $Message) {
    try { $null = & $Attempt }
    catch {
        if ($_.Exception.Message -notlike "*$Message*") { throw }
        return
    }
    throw "Expected rejection containing '$Message'."
}

function New-TestArchive([System.Collections.IDictionary] $Files, [string] $Duplicate) {
    $path = Join-Path $stage ([guid]::NewGuid().ToString('N') + '.zip')
    $zip = [IO.Compression.ZipFile]::Open($path, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $names = @($Files.Keys)
        if ($Duplicate) { $names += $Duplicate }
        foreach ($name in $names) {
            $stream = $zip.CreateEntry($name).Open()
            try {
                $bytes = [Text.Encoding]::UTF8.GetBytes([string] $Files[$name])
                $stream.Write($bytes, 0, $bytes.Length)
            } finally { $stream.Dispose() }
        }
    } finally { $zip.Dispose() }
    $path
}

function Test-PackageLayout {
    $files = @{}
    $portable = @{}
    foreach ($name in $expected) {
        $files[$name] = "fixture-$name"
        $portable["EasyDDL/$name"] = $files[$name]
    }
    $files['AppxManifest.xml'] = $manifest
    foreach ($name in @('resources.pri', 'assets/Square44x44Logo.png', 'assets/Square150x150Logo.png', 'assets/StoreLogo.png')) {
        $files[$name] = 'fixture'
    }
    $archive = [IO.Compression.ZipFile]::OpenRead((New-TestArchive $files))
    try {
        $entries = Get-WindowsPackageEntries $archive $version
        Compare-WindowsPortable (New-TestArchive $portable) $entries
        Assert-PackageRejected { Get-WindowsPackageEntries $archive '99.1.2' } 'identity'
        Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable 'EasyDDL/EasyDDL.exe') $entries } 'Duplicate'
        Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable 'EasyDDL/easyddl.exe') $entries } 'Duplicate'
        foreach ($name in @('EasyDDL/old.dll', 'EasyDDL/../escape', 'EasyDdl/new.js', 'EasyDDL\script.js')) {
            $portable[$name] = 'unexpected'
            Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable) $entries } 'Unexpected'
            $portable.Remove($name)
        }
        foreach ($name in $expected) {
            $path = "EasyDDL/$name"
            $portable[$path] = 'changed'
            Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable) $entries } 'different bytes'
            $portable[$path] = ''
            Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable) $entries } 'size'
            $portable.Remove($path)
            Assert-PackageRejected { Compare-WindowsPortable (New-TestArchive $portable) $entries } 'Missing'
            $portable[$path] = $files[$name]
        }
    } finally { $archive.Dispose() }
    foreach ($field in @('EasyDdl.Workbench', 'CN=EasyDdl Development', 'x64', 'EasyDDL.exe', 'userNotificationListener', 'runFullTrust')) {
        $files['AppxManifest.xml'] = $manifest.Replace($field, 'unexpected')
        $archive = [IO.Compression.ZipFile]::OpenRead((New-TestArchive $files))
        try { Assert-PackageRejected { Get-WindowsPackageEntries $archive $version } 'identity' }
        finally { $archive.Dispose() }
    }
}

function Test-InstallerLayout {
    $sources = foreach ($line in Get-Content -LiteralPath (Join-Path $windows 'native/EasyDDL.iss')) {
        if ($line -match '^\s*Source:') {
            if ($line -cnotmatch '^Source: "\{#EasyDDLImage\}\\([^"]+)"; DestDir: "\{app\}";') {
                throw "Unexpected setup source or destination: $line"
            }
            $Matches[1]
        }
    }
    if (Compare-Object $expected $sources -CaseSensitive) { throw 'EXE installer contents differ from portable.' }
    foreach ($line in Get-Content -LiteralPath (Join-Path $windows 'native/LegacyPayload.iss')) {
        if ($line -match '^\s*(//|$)') { continue }
        if ($line -cnotmatch "^\s*RemoveLegacyFile\('([a-zA-Z0-9_.\\-]+)', '[A-F0-9]{64}'\);$") {
            throw "Expected a file name and a pinned digest for each upgrade cleanup rule: $line"
        }
        $path = $Matches[1]
        if ([IO.Path]::IsPathRooted($path) -or $path -in $expected -or $path -match '(^|\\)\.{0,2}(\\|$)') {
            throw "Unsafe legacy cleanup path: $path"
        }
    }
}

function Test-LocalBuild([string] $Directory) {
    $portable = Join-Path $Directory "easyddl-win-x64-$version.zip"
    $msix = Join-Path $Directory "easyddl-win-notifications-x64-$version.msix"
    $image = Join-Path $Directory 'image/EasyDDL'
    if (Test-Path -LiteralPath $image) {
        $image = Confirm-PlainDirectory $image
        $children = @(Get-ChildItem -LiteralPath $image -Force)
        if (Compare-Object $expected $children.Name -CaseSensitive) { throw 'Unexpected app image contents.' }
    } else { $image = $null }
    $archive = [IO.Compression.ZipFile]::OpenRead($msix)
    try {
        $entries = Get-WindowsPackageEntries $archive $version
        Compare-WindowsPortable $portable $entries $image
        foreach ($name in $entries.Keys) {
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entries[$name], (Join-Path $stage $name))
        }
        foreach ($name in @('EasyDDL.exe', 'EasyDDLBridge.exe')) {
            $destination = Join-Path $stage $name
            Confirm-WindowsExecutable $destination $version
            Assert-PackageRejected { Confirm-WindowsExecutable $destination '99.1.2' } 'version'
        }
        $renamed = Join-Path $stage 'wrong-name.exe'
        Copy-Item -LiteralPath (Join-Path $stage 'EasyDDLBridge.exe') -Destination $renamed
        Assert-PackageRejected { Confirm-WindowsExecutable $renamed $version } 'original executable name'
        'tampered fixture' | Set-Content -LiteralPath (Join-Path $stage 'chaoxing-local-draft.js')
        foreach ($name in @('EasyDDL.exe', 'EasyDDLBridge.exe')) {
            Assert-PackageRejected { Confirm-WindowsExecutable (Join-Path $stage $name) $version } 'checksums differ'
        }
    } finally { $archive.Dispose() }
    $installer = Join-Path $Directory "easyddl-win-setup-x64-$version.exe"
    if (Test-Path -LiteralPath $installer) { Confirm-WindowsInstaller $installer $version }
}

$windows = Join-Path $PSScriptRoot '../windows'
$manifest = Get-Content -LiteralPath (Join-Path $windows 'native/AppxManifest.xml') -Encoding UTF8 -Raw
$version = ([version] ([xml] $manifest).Package.Identity.Version).ToString(3)
$expected = @('EasyDDL.exe', 'EasyDDLBridge.exe', 'chaoxing-assignments.js', 'chaoxing-courses.js',
    'chaoxing-local-draft.js', 'chaoxing-work-detail.js', 'chaoxing-work-previews.js')
if (Compare-Object $expected (Get-WindowsPayloadNames) -CaseSensitive) { throw 'Native payload contract changed.' }
$root = Confirm-PlainDirectory $QaRoot
$runName = 'windows-packaging-test-' + [guid]::NewGuid().ToString('N')
$stage = (New-Item -ItemType Directory -Path (Join-Path $root $runName)).FullName
try {
    $build = Join-Path $windows 'build.ps1'
    Assert-PackageRejected { & $build -Release -InnoSetupCompiler 'unavailable' } 'SigningThumbprint'
    Assert-PackageRejected { & $build -DeliveryDirectory $stage } 'SigningThumbprint'
    Test-PackageLayout
    Test-InstallerLayout
    if ($BuildDirectory) { Test-LocalBuild (Confirm-PlainDirectory $BuildDirectory) }
    Write-Output "Windows $version packaging checks passed."
} finally {
    $null = Remove-PackageStage $stage $root $runName
}
