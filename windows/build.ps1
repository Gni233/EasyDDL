param(
    [string] $WindowsSdk = '',
    [ValidatePattern('^([a-fA-F0-9]{40})?$')] [string] $SigningThumbprint = '',
    [string] $GitHubAppClientId = $env:EASYDDL_GITHUB_APP_CLIENT_ID,
    [string] $GitHubAppSlug = $env:EASYDDL_GITHUB_APP_SLUG,
    [string] $BuildRoot = '',
    [string] $InnoSetupCompiler = $env:EASYDDL_INNO_SETUP_COMPILER,
    [string] $InnoSetupChineseMessages = '',
    [switch] $Release,
    [switch] $KeepAppImage,
    [string] $DeliveryDirectory = '',
    [switch] $KeepStaging
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../tools/PackageDelivery.ps1')

function Build-WindowsBinaries([string] $TargetDirectory, [string] $SignerHash) {
    $client = $env:EASYDDL_GITHUB_APP_CLIENT_ID
    $slug = $env:EASYDDL_GITHUB_APP_SLUG
    $pin = $env:EASYDDL_UPDATE_SIGNER_SHA256
    $feedback = $env:EASYDDL_FEEDBACK_URL
    $resourceCompiler = $env:EASYDDL_RC
    $flags = $env:RUSTFLAGS
    $encoded = $env:CARGO_ENCODED_RUSTFLAGS
    try {
        $env:EASYDDL_GITHUB_APP_CLIENT_ID = $GitHubAppClientId
        $env:EASYDDL_GITHUB_APP_SLUG = $GitHubAppSlug
        $env:EASYDDL_UPDATE_SIGNER_SHA256 = if ($SignerHash) { $SignerHash } else { $null }
        if (!$feedback) { $env:EASYDDL_FEEDBACK_URL = $null }
        if (!$resourceCompiler -and !$env:RC) { $env:EASYDDL_RC = Join-Path $sdk.FullName 'x64/rc.exe' }
        # Keep the MSVC runtime and WebView2 loader inside the two native binaries.
        if ($encoded) {
            $env:CARGO_ENCODED_RUSTFLAGS = $encoded + [char]31 + '-Ctarget-feature=+crt-static'
        } else {
            $env:CARGO_ENCODED_RUSTFLAGS = $null
            $env:RUSTFLAGS = "$flags -Ctarget-feature=+crt-static".Trim()
        }
        $arguments = @('build', '--release', '--locked', '--workspace', '--manifest-path', $cargoManifest,
            '--target', 'x86_64-pc-windows-msvc', '--target-dir', $TargetDirectory,
            '--bin', 'easyddl-desktop', '--bin', 'easyddl-bridge')
        if ($SignerHash) { $arguments += @('--bin', 'easyddl-verify') }
        & $cargo @arguments
        if ($LASTEXITCODE -ne 0) { throw 'The Rust Windows release build failed.' }
    } finally {
        $env:EASYDDL_GITHUB_APP_CLIENT_ID = $client
        $env:EASYDDL_GITHUB_APP_SLUG = $slug
        $env:EASYDDL_UPDATE_SIGNER_SHA256 = $pin
        $env:EASYDDL_FEEDBACK_URL = $feedback
        $env:EASYDDL_RC = $resourceCompiler
        $env:RUSTFLAGS = $flags
        $env:CARGO_ENCODED_RUSTFLAGS = $encoded
    }
}

function Write-WindowsPackageLogos([string] $Source, [string] $Destination) {
    Add-Type -AssemblyName System.Drawing
    New-Item -ItemType Directory -Path $Destination | Out-Null
    $sizes = @{ 50 = 'StoreLogo'; 44 = 'Square44x44Logo'; 150 = 'Square150x150Logo' }
    $image = [Drawing.Image]::FromFile($Source)
    try {
        foreach ($size in @($sizes.Keys) + @(16, 20, 24, 30, 32, 36, 40, 48, 60, 64, 72, 80, 96, 256)) {
            $bitmap = [Drawing.Bitmap]::new($size, $size)
            try {
                $graphics = [Drawing.Graphics]::FromImage($bitmap)
                try {
                    $graphics.CompositingMode = [Drawing.Drawing2D.CompositingMode]::SourceCopy
                    $graphics.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
                    $graphics.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
                    $graphics.DrawImage($image, 0, 0, $size, $size)
                } finally { $graphics.Dispose() }
                if ($sizes.ContainsKey($size)) {
                    $names = @($sizes[$size])
                } else {
                    $target = "Square44x44Logo.targetsize-$size"
                    $names = @($target, ($target + '_altform-unplated'), ($target + '_altform-lightunplated'))
                }
                foreach ($name in $names) {
                    $bitmap.Save((Join-Path $Destination "$name.png"), [Drawing.Imaging.ImageFormat]::Png)
                }
            } finally { $bitmap.Dispose() }
        }
    } finally { $image.Dispose() }
}

function Sign-WindowsFiles([string[]] $Files) {
    & $signTool sign /fd SHA256 /s My /sha1 $cert.Thumbprint @Files
    if ($LASTEXITCODE -ne 0) { throw 'Could not sign the Windows release files.' }
    foreach ($file in $Files) { Confirm-WindowsSignature $file $cert.Thumbprint $verifier }
}

if ($Release -and !$InnoSetupCompiler) {
    $innoCommand = Get-Command ISCC.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($innoCommand) { $InnoSetupCompiler = $innoCommand.Source }
}
if ($Release -and !$InnoSetupCompiler) {
    throw 'A Windows release includes an EXE installer. Provide -InnoSetupCompiler or put ISCC.exe on PATH.'
}
if ($Release -and !$SigningThumbprint) {
    throw 'Provide -SigningThumbprint to sign the Windows release.'
}
if ($DeliveryDirectory) {
    if (!$SigningThumbprint) { throw 'Direct delivery requires -SigningThumbprint for a verified Windows package.' }
    $DeliveryDirectory = Confirm-PlainDirectory $DeliveryDirectory
}

$repo = Split-Path $PSScriptRoot -Parent
$nativeDir = Join-Path $PSScriptRoot 'native'
$manifestFile = Join-Path $nativeDir 'AppxManifest.xml'
[xml] $manifest = Get-Content -LiteralPath $manifestFile -Raw -Encoding UTF8
$packageVersion = [version] $manifest.Package.Identity.Version
if ($packageVersion.Revision -ne 0) { throw 'The MSIX version must end in .0.' }
$version = $packageVersion.ToString(3)
$cargoManifest = Join-Path $PSScriptRoot 'rust/Cargo.toml'
$cargo = (Get-Command cargo.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
if ($InnoSetupCompiler) {
    $InnoSetupCompiler = (Get-Item -LiteralPath $InnoSetupCompiler).FullName
    $icoPath = (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'rust/assets/EasyDDL.ico')).FullName
}
if ($InnoSetupChineseMessages) {
    if (!$InnoSetupCompiler) { throw 'Specify -InnoSetupCompiler to build a localized EXE installer.' }
    $InnoSetupChineseMessages = (Get-Item -LiteralPath $InnoSetupChineseMessages).FullName
}
if (!$GitHubAppClientId -and !$GitHubAppSlug) {
    $sharedConfig = Join-Path $repo 'core/src/main/resources/github-sync.properties'
    $registration = ConvertFrom-StringData (Get-Content -Raw -LiteralPath $sharedConfig)
    $GitHubAppClientId = $registration.client
    $GitHubAppSlug = $registration.slug
}
if ($GitHubAppClientId -cnotmatch '^[A-Za-z0-9._-]{8,120}$' -or $GitHubAppSlug -cnotmatch '^[a-z0-9][a-z0-9-]{0,99}$') {
    throw 'Provide both a valid GitHub App Client ID and the app slug.'
}
if ($env:EASYDDL_FEEDBACK_URL -and $env:EASYDDL_FEEDBACK_URL -notmatch '^https://[a-z0-9.-]+(?::[0-9]+)?/[a-z0-9/_-]+$') {
    throw 'EASYDDL_FEEDBACK_URL must be an HTTPS endpoint.'
}
if (!$WindowsSdk) {
    $WindowsSdk = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Windows Kits/10'
}
$sdk = Get-ChildItem -LiteralPath (Join-Path $WindowsSdk 'bin') -Directory |
    Where-Object { $_.Name -match '^10\.\d+\.\d+\.\d+$' -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'x64/makeappx.exe') -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'x64/makepri.exe') -PathType Leaf) } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (!$sdk) { throw 'Install the Windows SDK x64 makeappx and makepri tools.' }
$makeAppx = Join-Path $sdk.FullName 'x64/makeappx.exe'
$makePri = Join-Path $sdk.FullName 'x64/makepri.exe'
$signerHash = $null
if ($SigningThumbprint) {
    $signTool = (Get-Item -LiteralPath (Join-Path $sdk.FullName 'x64/signtool.exe')).FullName
    $cert = Get-Item -LiteralPath ("Cert:/CurrentUser/My/" + $SigningThumbprint)
    if ($cert.Subject -cne $manifest.Package.Identity.Publisher -or !$cert.HasPrivateKey) {
        throw 'The selected certificate must match the MSIX publisher and have a private key.'
    }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $signerHash = [BitConverter]::ToString($sha.ComputeHash($cert.RawData)).Replace('-', '') }
    finally { $sha.Dispose() }
}

$tag = [DateTime]::Now.ToString('yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
if (!$BuildRoot) { $BuildRoot = Join-Path $PSScriptRoot 'build' }
if (!(Test-Path -LiteralPath $BuildRoot)) { New-Item -ItemType Directory -Path $BuildRoot | Out-Null }
$build = (New-Item -ItemType Directory -Path (Join-Path (Confirm-PlainDirectory $BuildRoot) $tag)).FullName
$work = (New-Item -ItemType Directory -Path (Join-Path $build 'work')).FullName
$deliveryLog = Join-Path $build 'delivery.log'
try {
    $deliveryTarget = if ($DeliveryDirectory) { $DeliveryDirectory } else { $build }
    "Delivery: $deliveryTarget" | Set-Content -LiteralPath $deliveryLog
    $target = if ($env:CARGO_TARGET_DIR) {
        $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($env:CARGO_TARGET_DIR)
    } else { Join-Path $work 'rust' }
    Build-WindowsBinaries $target $signerHash
    $binaries = Join-Path $target 'x86_64-pc-windows-msvc/release'
    $verifier = Join-Path $binaries 'easyddl-verify.exe'
    $imageRoot = if ($KeepAppImage) { $build } else { $work }
    $appDir = (New-Item -ItemType Directory -Path (Join-Path $imageRoot 'image/EasyDDL')).FullName
    $desktop = Join-Path $appDir 'EasyDDL.exe'
    $bridge = Join-Path $appDir 'EasyDDLBridge.exe'
    Copy-Item -LiteralPath (Join-Path $binaries 'easyddl-desktop.exe') -Destination $desktop
    Copy-Item -LiteralPath (Join-Path $binaries 'easyddl-bridge.exe') -Destination $bridge
    $payload = Get-WindowsPayloadNames
    $courseAssets = Join-Path $repo 'core/src/main/assets'
    foreach ($name in $payload) {
        if ($name.EndsWith('.js')) {
            Copy-Item -LiteralPath (Join-Path $courseAssets $name) -Destination $appDir
        }
    }
    Confirm-WindowsExecutable $desktop $version
    Confirm-WindowsExecutable $bridge $version
    if ($SigningThumbprint) { Sign-WindowsFiles @($desktop, $bridge) }

    $installer = $null
    if ($InnoSetupCompiler) {
        $setupArgs = @(
            "/DEasyDDLVersion=$version", "/DEasyDDLImage=$appDir",
            "/DEasyDDLOutput=$work", "/DEasyDDLIcon=$icoPath"
        )
        if ($InnoSetupChineseMessages) { $setupArgs += "/DEasyDDLChineseMessages=$InnoSetupChineseMessages" }
        $setupArgs += Join-Path $nativeDir 'EasyDDL.iss'
        & $InnoSetupCompiler @setupArgs
        $installer = Join-Path $work "easyddl-win-setup-x64-$version.exe"
        if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $installer -PathType Leaf)) {
            throw 'Could not build the Windows EXE installer.'
        }
        Confirm-WindowsInstaller $installer $version
    }

    $zip = Join-Path $work "easyddl-win-x64-$version.zip"
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open($zip, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($name in $payload) {
            $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,
                (Join-Path $appDir $name), "EasyDDL/$name", [IO.Compression.CompressionLevel]::Optimal)
        }
    } finally { $archive.Dispose() }

    # Keep package identity and tile resources out of the portable image and installer.
    $msixRoot = (New-Item -ItemType Directory -Path (Join-Path $work 'msix')).FullName
    foreach ($name in $payload) { Copy-Item -LiteralPath (Join-Path $appDir $name) -Destination $msixRoot }
    $appxManifest = Join-Path $msixRoot 'AppxManifest.xml'
    Copy-Item -LiteralPath $manifestFile -Destination $appxManifest
    $brandIcon = Join-Path $repo 'core/src/main/res/drawable-nodpi/ic_easyddl.png'
    Write-WindowsPackageLogos $brandIcon (Join-Path $msixRoot 'assets')
    $priConfig = Join-Path $work 'priconfig.xml'
    & $makePri createconfig /cf $priConfig /dq en-US /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not configure Windows package resource indexing.' }
    & $makePri new /pr $msixRoot /cf $priConfig /mn $appxManifest /of (Join-Path $msixRoot 'resources.pri') /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not index Windows package resources.' }
    $msix = Join-Path $work "easyddl-win-notifications-x64-$version.msix"
    & $makeAppx pack /d $msixRoot /p $msix /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows notification package.' }

    $files = [ordered] @{}
    if ($SigningThumbprint) {
        $signTargets = @($msix)
        if ($installer) { $signTargets += $installer }
        Sign-WindowsFiles $signTargets
        Confirm-WindowsPackages $zip $msix $version $cert.Thumbprint $appDir $verifier
        $publicCert = Join-Path $work 'easyddl-notifications-dev.cer'
        [IO.File]::WriteAllBytes($publicCert, $cert.RawData)
        $files[[IO.Path]::GetFileName($publicCert)] = $publicCert
        "Verified release signatures against the public certificate." | Add-Content -LiteralPath $deliveryLog
    } else {
        $unsigned = [IO.Compression.ZipFile]::OpenRead($msix)
        try { Compare-WindowsPortable $zip (Get-WindowsPackageEntries $unsigned $version) $appDir }
        finally { $unsigned.Dispose() }
    }
    "Verified Windows $version executable versions, package identity and matching payloads." | Add-Content -LiteralPath $deliveryLog
    if ($installer) { $files[[IO.Path]::GetFileName($installer)] = $installer }
    foreach ($file in @($zip, $msix)) { $files[[IO.Path]::GetFileName($file)] = $file }
    if ($KeepAppImage) { Write-Output $desktop }
    foreach ($art in (Publish-VerifiedPackages $deliveryTarget $files)) {
        "Package: $($art.Path) (SHA-256 $($art.Hash))" | Add-Content -LiteralPath $deliveryLog
        Write-Output $art.Path
    }
} catch {
    $_.Exception.Message | Add-Content -LiteralPath $deliveryLog
    throw
} finally {
    if ($KeepStaging) {
        "Staging retained: $work" | Add-Content -LiteralPath $deliveryLog
    } else {
        try {
            $bytes = Remove-PackageStage $work $build 'work'
            "Removed $bytes bytes of staging files: $work" | Add-Content -LiteralPath $deliveryLog
        } catch {
            Write-Warning "Could not remove Windows build staging at '$work': $_"
        }
    }
}
