[CmdletBinding()]
param(
    [string] $AndroidSdk = $env:ANDROID_HOME,
    [switch] $Offline,
    [switch] $KeepStaging,
    [string] $DeliveryDirectory = ''
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

. (Join-Path $PSScriptRoot '../tools/PackageDelivery.ps1')
if ($DeliveryDirectory) { $DeliveryDirectory = Confirm-PlainDirectory $DeliveryDirectory }

function Open-PackageDirectory([string] $Path) {
    if (!(Test-Path -LiteralPath $Path)) { $null = New-Item -Path $Path -ItemType Directory -Force }
    Confirm-PlainDirectory $Path
}

if (!$AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (!$AndroidSdk) { throw 'Set ANDROID_HOME or pass -AndroidSdk with Android SDK Build Tools installed.' }
$AndroidSdk = (Resolve-Path -LiteralPath $AndroidSdk).ProviderPath
$buildTools = Join-Path $AndroidSdk 'build-tools'
$signingTools = Get-ChildItem -LiteralPath $buildTools -Directory |
    Where-Object {
        $_.Name -match '^[0-9]+\.[0-9]+\.[0-9]+$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat') -PathType Leaf) -and
            (!$DeliveryDirectory -or (Test-Path -LiteralPath (Join-Path $_.FullName 'aapt.exe') -PathType Leaf))
    } |
    Sort-Object { [version] $_.Name } -Descending | Select-Object -First 1
if (!$signingTools) { throw 'Android SDK Build Tools must provide apksigner.bat and, for direct delivery, aapt.exe.' }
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
    if ($LASTEXITCODE -ne 0) { throw "Android build failed. See log: $log" }

    $apkDirectory = Confirm-PlainDirectory (Join-Path $stage 'outputs/apk/debug')
    $apk = Join-Path $apkDirectory 'app-debug.apk'
    $file = Get-Item -LiteralPath $apk -Force
    if ($file.PSIsContainer -or ($file.Attributes -band [System.IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular signed APK: $apk"
    }
    & $apkSigner verify --verbose --print-certs $apk 2>&1 | Tee-Object -FilePath $log -Append
    if ($LASTEXITCODE -ne 0) { throw "APK signature verification failed. See log: $log" }

    $target = $packageDirectory
    $name = 'qingsonghui-android-debug.apk'
    if ($DeliveryDirectory) {
        $aapt = Join-Path $signingTools.FullName 'aapt.exe'
        $version = Get-AndroidPackageVersion $apk $aapt (Join-Path $apkDirectory 'output-metadata.json')
        $target = $DeliveryDirectory
        $name = "qingsonghui-android-$version.apk"
    }
    $package = Publish-VerifiedPackages $target @{ $name = $apk }
    "Verified package: $($package.Path) (SHA-256 $($package.Hash))" | Tee-Object -FilePath $log -Append

} catch {
    $_.Exception.Message | Tee-Object -FilePath $log -Append
    throw
} finally {
    $env:ANDROID_HOME = $previousAndroidHome
    $env:ANDROID_SDK_ROOT = $previousAndroidSdkRoot
    Pop-Location
    if ($KeepStaging) {
        "Staging retained: $stage" | Tee-Object -FilePath $log -Append
    } else {
        try {
            $bytes = Remove-PackageStage $stage $stageParent $run
            "Removed $bytes bytes of staging files: $stage" | Tee-Object -FilePath $log -Append
        } catch {
            Write-Warning "Could not remove Android build staging at '$stage': $_"
        }
    }
}
