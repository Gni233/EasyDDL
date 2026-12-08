<#
.SYNOPSIS
Runs isolated QA against the application libraries in a signed Windows MSIX.
.DESCRIPTION
Run receives a context with Stage, AppDirectory, Msix, Version, PackageSha256,
SignerThumbprint and Files. Files maps exact archive entry names to extracted
paths. Run should wait for its work to finish and throw on failed assertions,
including failed native commands. Callback output is sent to the caller.
Use KeepStaging to keep this run's files. The default cleans the run on exit.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $Msix,
    [Parameter(Mandatory)] [ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+$')] [string] $Version,
    [Parameter(Mandatory)] [ValidatePattern('^[a-fA-F0-9]{40}$')] [string] $SignerThumbprint,
    [Parameter(Mandatory)] [string] $QaRoot,
    [Parameter(Mandatory)] [scriptblock] $Run,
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

function Get-QaEntry($Archive, [string] $Name, [long] $Limit) {
    $entries = @($Archive.Entries | Where-Object FullName -ieq $Name)
    if ($entries.Count -ne 1 -or $entries[0].FullName -cne $Name) {
        throw "Expected one exact package entry: $Name"
    }
    $entry = $entries[0]
    if ($entry.Length -le 0 -or $entry.Length -gt $Limit) {
        throw "Package entry outside the allowed size: $Name"
    }
    $entry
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

function Confirm-QaPortable([string] $Path, [string] $SignedPath, [string[]] $Jars) {
    $file = [IO.File]::Open($Path, 'Open', 'Read', 'Read')
    $zip = $null
    try {
        $zip = [IO.Compression.ZipArchive]::new($file, [IO.Compression.ZipArchiveMode]::Read, $true)
        $null = Get-QaEntry $zip 'EasyDdl/app/EasyDDL.cfg' 64KB
        foreach ($name in $Jars) { $null = Get-QaEntry $zip "EasyDdl/$name" 16MB }
        Confirm-WindowsPackages $Path $SignedPath $Version $SignerThumbprint
    } finally {
        if ($zip) { $zip.Dispose() }
        $file.Dispose()
    }
}

$root = Confirm-PlainDirectory $QaRoot
$msixPath = Confirm-QaArchivePath $Msix '.msix'
$portable = if ($PortableZip) { Confirm-QaArchivePath $PortableZip '.zip' }
$jarNames = @('app/easyddl.jar', 'app/json-20251224.jar', 'app/jsoup-1.24.1.jar', 'app/commonmark-0.27.1.jar',
    'app/commonmark-ext-gfm-tables-0.27.1.jar')
$optionalNames = @{
    Manifest = 'AppxManifest.xml'
    Launcher = 'app/EasyDDL.cfg'
    Bridge = 'EasyDDLBridge.exe'
    AssignmentHost = 'EasyDDLAssignmentHost.dll'
    CourseScripts = @('chaoxing-assignments.js', 'chaoxing-courses.js', 'chaoxing-work-detail.js', 'chaoxing-work-previews.js')
}
$requested = @($Payload | ForEach-Object { $optionalNames[$_] } | Select-Object -Unique)

# Keep a read lease so the verified package cannot be replaced during extraction.
$package = [IO.File]::Open($msixPath, 'Open', 'Read', 'Read')
$archive = $null
$stage = $null
$completed = $false
try {
    $signature = Get-AuthenticodeSignature -LiteralPath $msixPath
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Thumbprint -ne $SignerThumbprint) {
        throw 'The Windows package signature or pinned signing certificate could not be verified.'
    }
    $packageSha256 = (Get-FileHash -InputStream $package -Algorithm SHA256).Hash
    $package.Position = 0
    $archive = [IO.Compression.ZipArchive]::new($package, [IO.Compression.ZipArchiveMode]::Read, $true)
    $null = Get-QaEntry $archive 'AppxManifest.xml' 64KB
    $null = Get-QaEntry $archive 'app/EasyDDL.cfg' 64KB
    [xml] $manifest = Read-PackageText $archive 'AppxManifest.xml'
    $identity = $manifest.Package.Identity
    if ($identity.Name -cne 'EasyDdl.Workbench' -or $identity.Version -cne "$Version.0" -or
            $identity.ProcessorArchitecture -cne 'x64' -or
            ((Read-PackageText $archive 'app/EasyDDL.cfg') -split '\r?\n') -cnotcontains "java-options=-Deasyddl.version=$Version") {
        throw 'The Windows package identity, architecture or launcher version differs from the requested version.'
    }
    if (@($archive.Entries | Where-Object FullName -imatch '^app/[^/]+\.jar$').Count -ne $jarNames.Count) {
        throw 'The package does not contain the expected application libraries.'
    }
    $entries = @(foreach ($name in $jarNames) { Get-QaEntry $archive $name 16MB }
        foreach ($name in $requested) { Get-QaEntry $archive $name 2MB })
    if ($portable) { Confirm-QaPortable $portable $msixPath $jarNames }

    $runName = 'windows-package-qa-' + [guid]::NewGuid().ToString('N')
    $stage = (New-Item -ItemType Directory -Path (Join-Path $root $runName)).FullName
    $appDirectory = [IO.Directory]::CreateDirectory((Join-Path $stage 'app')).FullName
    $files = @{}
    foreach ($entry in $entries) {
        $destination = Join-Path $stage $entry.FullName
        Write-QaEntry $entry $destination
        $files[$entry.FullName] = $destination
    }
    Write-Verbose "Verified Windows $Version SHA-256 $packageSha256. QA directory: $stage"
    & $Run ([pscustomobject]@{
        Stage = $stage
        AppDirectory = $appDirectory
        Msix = $msixPath
        Version = $Version
        PackageSha256 = $packageSha256
        SignerThumbprint = $signature.SignerCertificate.Thumbprint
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
