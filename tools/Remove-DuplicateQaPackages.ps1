<#
.SYNOPSIS
Lists duplicate release packages under a QA directory. Add -Apply to remove them.
.DESCRIPTION
The delivery directory must already contain a byte-identical package with the same name.
QA .location files and those directly in the delivery directory are kept. A package
named by a pointer, or inside a directory named by a pointer, is kept as well.
An ambiguous pointer stops cleanup before any file changes.
Run cleanup before starting or after finishing builds and QA in the selected tree.
.EXAMPLE
./tools/Remove-DuplicateQaPackages.ps1 -QaRoot D:/qa -DeliveryDirectory D:/delivered
#>
[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)] [string] $QaRoot,
    [Parameter(Mandatory)] [string] $DeliveryDirectory,
    [switch] $Apply
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'PackageDelivery.ps1')

function Test-WithinDirectory([string] $Path, [string] $Directory) {
    $Path.Equals($Directory, [StringComparison]::OrdinalIgnoreCase) -or
        $Path.StartsWith($Directory.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)
}

function Read-LocationTarget([IO.FileInfo] $Pointer) {
    $target = ([string] (Get-Content -LiteralPath $Pointer.FullName -Raw -Encoding UTF8)).Trim()
    if (!$target -or $target -match '[\r\n*?]' -or $target.StartsWith('\\.\') -or
            $target.IndexOfAny([IO.Path]::GetInvalidPathChars()) -ge 0) {
        throw "Cannot read a single path from location pointer: $($Pointer.FullName)"
    }
    if ($target -notmatch '^(?:[A-Za-z]:[\\/]|\\\\)') {
        if ([IO.Path]::IsPathRooted($target) -or $target.Contains(':')) {
            throw "Location pointer has an ambiguous path: $($Pointer.FullName)"
        }
        $target = [IO.Path]::Combine($Pointer.DirectoryName, $target)
    }
    $target = [IO.Path]::GetFullPath($target)
    $existing = Get-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
    if ($existing) {
        if ($existing.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "Location pointer names a reparse point: $($Pointer.FullName)"
        }
        if ($existing.PSIsContainer) { $target = Confirm-PlainDirectory $existing.FullName }
        else { $target = Join-Path (Confirm-PlainDirectory $existing.DirectoryName) $existing.Name }
    }
    $target.TrimEnd('\', '/')
}

function Get-PlainFile([string] $Path) {
    $file = Get-Item -LiteralPath $Path -Force -ErrorAction SilentlyContinue
    if ($file -is [IO.FileInfo] -and -not ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $file }
}

$qa = Confirm-PlainDirectory $QaRoot
$delivery = Confirm-PlainDirectory $DeliveryDirectory
if (!(Get-Item -LiteralPath $qa).Parent -or (Test-WithinDirectory $qa $delivery)) {
    throw 'Choose a QA subdirectory that is separate from the delivery directory.'
}
$versionPart = '(?:0|[1-9][0-9]*)'
$version = "$versionPart\.$versionPart\.$versionPart"
$packageName = "^(?:easyddl|qingsonghui)-(?:android-$version\.apk|win-x64-$version\.zip|win-notifications-x64-$version\.msix)$"
$protectedPaths = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
$packages = [Collections.Generic.List[IO.FileInfo]]::new()
$pending = [Collections.Generic.Stack[string]]::new()
$pending.Push($qa)

# Read all pointers before removing any files. Only enumerate one plain directory at a time.
while ($pending.Count -gt 0) {
    $directory = Get-Item -LiteralPath $pending.Pop() -Force
    if ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }
    foreach ($entry in Get-ChildItem -LiteralPath $directory.FullName -Force) {
        if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) { continue }
        if ($entry.PSIsContainer) { $pending.Push($entry.FullName) }
        elseif ($entry.Extension -ieq '.location') { $null = $protectedPaths.Add((Read-LocationTarget $entry)) }
        elseif ($entry.Name -cmatch $packageName -and !(Test-WithinDirectory $entry.FullName $delivery)) { $packages.Add($entry) }
    }
}
if (!(Test-WithinDirectory $delivery $qa)) {
    foreach ($pointer in Get-ChildItem -LiteralPath $delivery -File -Filter '*.location' -Force) {
        if (!($pointer.Attributes -band [IO.FileAttributes]::ReparsePoint)) { $null = $protectedPaths.Add((Read-LocationTarget $pointer)) }
    }
}

foreach ($package in $packages) {
    if (!(Test-WithinDirectory $package.FullName $qa)) { continue }
    $copy = Get-PlainFile (Join-Path $delivery $package.Name)
    if (!$copy -or $copy.Name -cne $package.Name -or $copy.Length -eq 0 -or $copy.Length -ne $package.Length) { continue }
    $null = Confirm-PlainDirectory $package.DirectoryName
    $null = Confirm-PlainDirectory $delivery
    $source = Get-PlainFile $package.FullName
    if (!$source -or $source.Name -cne $package.Name) { continue }

    # Keep the delivered file locked against removal or writes until cleanup has finished.
    $kept = [IO.File]::Open($copy.FullName, 'Open', 'Read', 'Read')
    try {
        $original = [IO.File]::Open($source.FullName, 'Open', 'Read', 'Read')
        try {
            if ($original.Length -ne $kept.Length -or $original.Length -ne $source.Length -or
                    (Get-FileHash -InputStream $original -Algorithm SHA256).Hash -ne (Get-FileHash -InputStream $kept -Algorithm SHA256).Hash) { continue }
        } finally { $original.Dispose() }

        $action = 'WouldRemove'
        for ($path = $source.FullName; $path; $path = [IO.Path]::GetDirectoryName($path)) {
            if ($protectedPaths.Contains($path.TrimEnd('\', '/'))) { $action = 'KeepReferenced'; break }
        }
        if ($action -ne 'KeepReferenced' -and $Apply -and $PSCmdlet.ShouldProcess($source.FullName, 'Remove verified duplicate package')) {
            $null = Confirm-PlainDirectory $source.DirectoryName
            $current = Get-PlainFile $source.FullName
            if (!$current -or $current.Name -cne $source.Name -or $current.Length -ne $source.Length -or
                    $current.CreationTimeUtc -ne $source.CreationTimeUtc -or $current.LastWriteTimeUtc -ne $source.LastWriteTimeUtc) {
                throw "Package changed during verification: $($source.FullName)"
            }
            Remove-Item -LiteralPath $current.FullName
            $action = 'Removed'
        }
        [pscustomobject] @{ Action = $action; Path = $source.FullName; Delivery = $copy.FullName; Bytes = $source.Length }
    } finally { $kept.Dispose() }
}
