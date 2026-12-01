[CmdletBinding()]
param(
    [string] $AndroidSdk = $env:ANDROID_HOME,
    [switch] $Offline,
    [switch] $KeepStaging
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

function Confirm-PlainDirectory([string] $Path) {
    $item = Get-Item -LiteralPath $Path -Force
    if ($item -isnot [System.IO.DirectoryInfo]) { throw "Expected a directory: $Path" }
    for ($ancestor = $item; $null -ne $ancestor; $ancestor = $ancestor.Parent) {
        if ($ancestor.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
            throw "Reparse directories are not allowed in packaging paths: $($ancestor.FullName)"
        }
    }
    (Resolve-Path -LiteralPath $item.FullName).ProviderPath
}

function Open-PackageDirectory([string] $Path) {
    if (!(Test-Path -LiteralPath $Path)) { $null = New-Item -Path $Path -ItemType Directory -Force }
    Confirm-PlainDirectory $Path
}

function Get-StageSize([string] $Path) {
    $directories = [System.Collections.Generic.Stack[string]]::new()
    $directories.Push($Path)
    [long] $bytes = 0
    while ($directories.Count -gt 0) {
        foreach ($item in (Get-ChildItem -LiteralPath $directories.Pop() -Force)) {
            if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) {
                throw "Reparse entries are not allowed in staging: $($item.FullName)"
            }
            if ($item.PSIsContainer) { $directories.Push($item.FullName) }
            else { $bytes += $item.Length }
        }
    }
    $bytes
}

if (!$AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (!$AndroidSdk) { throw 'Set ANDROID_HOME or pass -AndroidSdk with Android SDK Build Tools installed.' }
$AndroidSdk = (Resolve-Path -LiteralPath $AndroidSdk).ProviderPath
$buildTools = Join-Path $AndroidSdk 'build-tools'
$signingTools = Get-ChildItem -LiteralPath $buildTools -Directory |
    Where-Object { $_.Name -match '^[0-9]+\.[0-9]+\.[0-9]+$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat') -PathType Leaf) } |
    Sort-Object { [version] $_.Name } -Descending | Select-Object -First 1
if (!$signingTools) { throw 'Android SDK Build Tools must provide apksigner.bat.' }
$apkSigner = Join-Path $signingTools.FullName 'apksigner.bat'

$repo = Confirm-PlainDirectory (Split-Path $PSScriptRoot -Parent)
$out = Open-PackageDirectory (Join-Path $repo 'out')
$android = Open-PackageDirectory (Join-Path $out 'android')
$stageParent = Open-PackageDirectory (Join-Path $android 'staging')
$packageParent = Open-PackageDirectory (Join-Path $android 'packages')
$run = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N')
$stage = (New-Item -ItemType Directory -Path (Join-Path $stageParent $run)).FullName
$packageDirectory = (New-Item -ItemType Directory -Path (Join-Path $packageParent $run)).FullName
$log = Join-Path $packageDirectory 'build.log'
$package = Join-Path $packageDirectory 'qingsonghui-android-debug.apk'
$temporaryPackage = "$package.partial"

"Staging: $stage" | Tee-Object -FilePath $log
$arguments = @('--no-daemon', '--console=plain', "-PluohuiLocalBuildRun=$run", ':app:assembleDebug')
if ($Offline) { $arguments = @('--offline') + $arguments }
$previousAndroidHome = $env:ANDROID_HOME
$previousAndroidSdkRoot = $env:ANDROID_SDK_ROOT
Push-Location -LiteralPath $repo
try {
    $env:ANDROID_HOME = $AndroidSdk
    $env:ANDROID_SDK_ROOT = $AndroidSdk
    & (Join-Path $repo 'gradlew.bat') @arguments 2>&1 | Tee-Object -FilePath $log -Append
    if ($LASTEXITCODE -ne 0) { throw "Android build failed. Staging and log retained: $log" }

    $apkDirectory = Confirm-PlainDirectory (Join-Path $stage 'outputs/apk/debug')
    $apk = Join-Path $apkDirectory 'app-debug.apk'
    $file = Get-Item -LiteralPath $apk -Force
    if ($file.PSIsContainer -or ($file.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular signed APK: $apk"
    }
    & $apkSigner verify --verbose --print-certs $apk 2>&1 | Tee-Object -FilePath $log -Append
    if ($LASTEXITCODE -ne 0) { throw "APK signature verification failed. Staging and log retained: $log" }

    $verifiedHash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    $null = Confirm-PlainDirectory $packageDirectory
    Copy-Item -LiteralPath $apk -Destination $temporaryPackage
    if ((Get-FileHash -LiteralPath $temporaryPackage -Algorithm SHA256).Hash -ne $verifiedHash) {
        throw "Copied APK differs from the verified APK. Staging and log retained: $log"
    }
    Move-Item -LiteralPath $temporaryPackage -Destination $package
    "Verified package: $package (SHA-256 $verifiedHash)" | Tee-Object -FilePath $log -Append

    if ($KeepStaging) {
        "Staging retained: $stage" | Tee-Object -FilePath $log -Append
    } else {
        $resolved = Confirm-PlainDirectory $stage
        if ([System.IO.Path]::GetDirectoryName($resolved) -ne $stageParent -or (Split-Path $resolved -Leaf) -ne $run) {
            throw "Refusing to clean staging outside this build run: $resolved"
        }
        $bytes = Get-StageSize $resolved
        Remove-Item -LiteralPath $resolved -Recurse -Force
        "Removed $bytes bytes of staging files: $resolved" | Tee-Object -FilePath $log -Append
    }
} catch {
    $_.Exception.Message | Tee-Object -FilePath $log -Append
    throw
} finally {
    $env:ANDROID_HOME = $previousAndroidHome
    $env:ANDROID_SDK_ROOT = $previousAndroidSdkRoot
    Pop-Location
}
