<#
.SYNOPSIS
Runs isolated QA against the native application in a signed Windows MSIX.
.DESCRIPTION
Run receives a context with Stage, AppDirectory, Msix, Version, PackageSha256,
SignerThumbprint and Files. Files maps exact archive entry names to extracted
paths. Both EXEs and all course scripts are always present in AppDirectory.
Payload accepts older component selections and Manifest adds AppxManifest.xml.
Run should wait for its work to finish and throw on failed assertions,
including failed native commands. Callback output is sent to the caller.
Use KeepStaging to keep this run's files. The default cleans the run on exit.
SignatureVerifier may point to the locally built, pinned easyddl-verify.exe
when the test host does not trust the release certificate. Never use a verifier
distributed with the package under test.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Msix,
    [Parameter(Mandatory)] [ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+$')] [string] $Version,
    [Parameter(Mandatory)] [ValidatePattern('^[a-fA-F0-9]{40}$')] [string] $SignerThumbprint,
    [Parameter(Mandatory)] [string] $QaRoot,
    [Parameter(Mandatory)] [scriptblock] $Run,
    [string] $SignatureVerifier = '',
    [string] $PortableZip,
    [ValidateSet('Manifest', 'Launcher', 'Bridge', 'AssignmentHost', 'CourseScripts')] [string[]] $Payload = @(),
    [switch] $KeepStaging
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PackageDelivery.ps1')
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Confirm-QaArchivePath([string] $Path, [string] $Extension) {
    $file = Get-Item -LiteralPath $Path -Force
    if ($file -isnot [IO.FileInfo] -or $file.Extension -ine $Extension -or
            ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular $Extension file: $Path"
    }
    $null = Confirm-PlainDirectory $file.DirectoryName
    $file.FullName
}

function Write-QaEntry($Entry, [string] $Destination) {
    $inputStream = $Entry.Open()
    try {
        $outputStream = [IO.File]::Open($Destination, 'CreateNew', 'Write', 'None')
        try {
            $buffer = [byte[]]::new(64KB)
            [long] $written = 0
            while (($count = $inputStream.Read($buffer, 0, $buffer.Length)) -gt 0) {
                $written += $count
                if ($written -gt $Entry.Length) { throw "Decompressed size differs for $($Entry.FullName)." }
                $outputStream.Write($buffer, 0, $count)
            }
            if ($written -ne $Entry.Length) { throw "Truncated package entry: $($Entry.FullName)" }
        } finally { $outputStream.Dispose() }
    } finally { $inputStream.Dispose() }
}

$root = Confirm-PlainDirectory $QaRoot
if ($SignatureVerifier) {
    $SignatureVerifier = Confirm-QaArchivePath $SignatureVerifier '.exe'
}
$msixPath = Confirm-QaArchivePath $Msix '.msix'
$portable = if ($PortableZip) { Confirm-QaArchivePath $PortableZip '.zip' }

# Keep a read lease so the verified package cannot be replaced during extraction.
$package = [IO.File]::Open($msixPath, 'Open', 'Read', 'Read')
$archive = $null
$stage = $null
$completed = $false
try {
    Confirm-WindowsSignature $msixPath $SignerThumbprint $SignatureVerifier
    $packageSha256 = (Get-FileHash -InputStream $package -Algorithm SHA256).Hash
    $package.Position = 0
    $archive = [IO.Compression.ZipArchive]::new($package, [IO.Compression.ZipArchiveMode]::Read, $true)
    $entries = Get-WindowsPackageEntries $archive $Version
    if ($portable) { Compare-WindowsPortable $portable $entries }
    if ($Payload -contains 'Manifest') { $entries['AppxManifest.xml'] = $archive.GetEntry('AppxManifest.xml') }

    $runName = 'windows-package-qa-' + [guid]::NewGuid().ToString('N')
    $stage = (New-Item -ItemType Directory -Path (Join-Path $root $runName)).FullName
    $files = @{}
    foreach ($entry in $entries.Values) {
        $destination = Join-Path $stage $entry.FullName
        Write-QaEntry $entry $destination
        $files[$entry.FullName] = $destination
    }
    foreach ($name in @('EasyDDL.exe', 'EasyDDLBridge.exe')) {
        Confirm-WindowsExecutable $files[$name] $Version
        Confirm-WindowsSignature $files[$name] $SignerThumbprint $SignatureVerifier
    }
    Write-Verbose "Verified Windows $Version SHA-256 $packageSha256. QA directory: $stage"
    & $Run ([pscustomobject]@{
        Stage = $stage
        AppDirectory = $stage
        Msix = $msixPath
        Version = $Version
        PackageSha256 = $packageSha256
        SignerThumbprint = $SignerThumbprint
        Files = $files
    })
    $completed = $true
} finally {
    if ($archive) { $archive.Dispose() }
    $package.Dispose()
    if ($stage) {
        if ($KeepStaging) { Write-Host "Windows QA directory retained: $stage" }
        else {
            try {
                $bytes = Remove-PackageStage $stage $root $runName
                Write-Verbose "Removed $bytes bytes from the current Windows QA directory: $stage"
            } catch {
                if ($completed) { throw }
                Write-Warning "Could not remove the current Windows QA directory '$stage': $_"
            }
        }
    }
}
