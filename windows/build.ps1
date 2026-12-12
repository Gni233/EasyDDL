param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $JsonJar = '',
    [string] $WebView2Package = '',
    [string] $WindowsSdk = '',
    [string] $VCTools = $env:VCToolsInstallDir,
    [string] $SigningThumbprint = '',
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
. (Join-Path $PSScriptRoot '../tools/JavaDependencies.ps1')
if ($Release -and !$InnoSetupCompiler) {
    $innoCommand = Get-Command ISCC.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($innoCommand) { $InnoSetupCompiler = $innoCommand.Source }
}
if ($Release -and !$InnoSetupCompiler) {
    throw 'A Windows release includes an EXE installer. Provide -InnoSetupCompiler or put ISCC.exe on PATH.'
}
if ($Release -and !$SigningThumbprint) {
    throw 'Provide -SigningThumbprint to sign the Windows release installer and notification package.'
}
if ($DeliveryDirectory) {
    if (!$SigningThumbprint) { throw 'Direct delivery requires -SigningThumbprint for a verified Windows notification package.' }
    $DeliveryDirectory = Confirm-PlainDirectory $DeliveryDirectory
}
if (-not $Jdk) {
    $compiler = Get-Command javac -ErrorAction Stop
    $Jdk = Split-Path (Split-Path $compiler.Source -Parent) -Parent
}
$jdkBin = Join-Path $Jdk 'bin'
$javac = Join-Path $jdkBin 'javac.exe'
$java = Join-Path $jdkBin 'java.exe'
$jar = Join-Path $jdkBin 'jar.exe'
$jpackage = Join-Path $jdkBin 'jpackage.exe'
if (-not (Test-Path -LiteralPath $jpackage)) {
    throw 'Use a Windows JDK 21 or newer that includes jpackage.'
}

$repo = Split-Path $PSScriptRoot -Parent
$version = '0.5.173'
if ($InnoSetupCompiler) {
    $InnoSetupCompiler = (Get-Item -LiteralPath $InnoSetupCompiler).FullName
}
if ($InnoSetupChineseMessages) {
    if (!$InnoSetupCompiler) { throw 'Specify -InnoSetupCompiler to build a localized EXE installer.' }
    $InnoSetupChineseMessages = (Get-Item -LiteralPath $InnoSetupChineseMessages).FullName
}
if (-not $GitHubAppClientId -and -not $GitHubAppSlug) {
    $sharedConfig = Join-Path $repo 'core/src/main/resources/github-sync.properties'
    $registration = ConvertFrom-StringData (Get-Content -Raw -LiteralPath $sharedConfig)
    $GitHubAppClientId = $registration.client
    $GitHubAppSlug = $registration.slug
}
if ($GitHubAppClientId -cnotmatch '^[A-Za-z0-9._-]{8,120}$' -or $GitHubAppSlug -cnotmatch '^[a-z0-9][a-z0-9-]{0,99}$') {
    throw 'Provide both a valid GitHub App Client ID and the app slug.'
}
if (-not $WindowsSdk) {
    $WindowsSdk = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Windows Kits/10'
}
$metadataRoot = Join-Path $WindowsSdk 'UnionMetadata'
$sdkVersion = Get-ChildItem -LiteralPath $metadataRoot -Directory |
    Where-Object { $_.Name -match '^10\.\d+\.\d+\.\d+$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'Windows.winmd')) } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $sdkVersion) { throw 'A Windows SDK with the WinRT metadata is required.' }
$makeAppx = Join-Path $WindowsSdk ("bin/" + $sdkVersion.Name + "/x64/makeappx.exe")
if (-not (Test-Path -LiteralPath $makeAppx)) { throw 'The Windows SDK makeappx tool is missing.' }
$makePri = Join-Path (Split-Path $makeAppx -Parent) 'makepri.exe'
if (-not (Test-Path -LiteralPath $makePri)) { throw 'The Windows SDK makepri tool is missing.' }
$netFx = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319'
$csc = Join-Path $netFx 'csc.exe'
if (-not (Test-Path -LiteralPath $csc)) { throw 'The Windows .NET Framework compiler is missing.' }
if (-not $VCTools) {
    $vswhere = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Microsoft Visual Studio/Installer/vswhere.exe'
    if (Test-Path -LiteralPath $vswhere) {
        $installation = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
        if ($installation) {
            $toolVersion = (Get-Content -LiteralPath (Join-Path $installation 'VC/Auxiliary/Build/Microsoft.VCToolsVersion.default.txt') -Raw).Trim()
            $VCTools = Join-Path $installation ('VC/Tools/MSVC/' + $toolVersion)
        }
    }
}
if (-not $VCTools) { throw 'Install the Visual Studio x64 C++ build tools to package Windows assignment forms.' }
$nativeCompiler = Join-Path $VCTools 'bin/Hostx64/x64/cl.exe'
if (-not (Test-Path -LiteralPath $nativeCompiler)) { throw 'The Visual Studio x64 C compiler is missing.' }

$cache = Join-Path $PSScriptRoot 'build/dependencies'
$javaDependencies = Resolve-EasyDdlJavaDependencies $cache $JsonJar
$JsonJar = $javaDependencies.JsonJar
$jsonName = $javaDependencies.JsonName
$htmlJar = $javaDependencies.HtmlJar
$markdownJar = $javaDependencies.MarkdownJar
$markdownName = $javaDependencies.MarkdownName
$tablesJar = $javaDependencies.TablesJar
$tablesName = $javaDependencies.TablesName
$htmlName = $javaDependencies.HtmlName
$webviewVersion = '1.0.3800.47'
$webviewName = "microsoft.web.webview2.$webviewVersion.nupkg"
if (-not $WebView2Package) {
    $WebView2Package = Join-Path $cache $webviewName
    if (-not (Test-Path -LiteralPath $WebView2Package)) {
        $nuget = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$webviewVersion/"
        Invoke-WebRequest -Uri ($nuget + $webviewName) -OutFile $WebView2Package -TimeoutSec 25
    }
}
$WebView2Package = (Get-Item -LiteralPath $WebView2Package).FullName
$webViewSha = '56C9F26BDD07916A2D1949FB58A5C7E434DFA1173577DCA879206050C4E718DB'
if ((Get-FileHash -LiteralPath $WebView2Package -Algorithm SHA256).Hash -ne $webViewSha) {
    throw 'The WebView2 SDK does not match its pinned SHA-256.'
}

$tag = [DateTime]::Now.ToString('yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
if (-not $BuildRoot) { $BuildRoot = Join-Path $PSScriptRoot 'build' }
$build = (New-Item -ItemType Directory -Path (Join-Path $BuildRoot $tag)).FullName
$work = Join-Path $build 'work'
$classes = Join-Path $work 'classes'
$inputDir = Join-Path $work 'input'
$imageRoot = if ($KeepAppImage) { $build } else { $work }
$imageDir = Join-Path $imageRoot 'image'
New-Item -ItemType Directory -Path $work | Out-Null
$deliveryLog = Join-Path $build 'delivery.log'

try {
    $deliveryTarget = if ($DeliveryDirectory) { $DeliveryDirectory } else { $build }
    "Delivery: $deliveryTarget" | Set-Content -LiteralPath $deliveryLog
    New-Item -ItemType Directory -Path $classes, $inputDir, $imageDir | Out-Null

    $sourceRoots = (Join-Path $repo 'core/src/main/java'), (Join-Path $PSScriptRoot 'src/main/java')
    $sources = @(Get-ChildItem -LiteralPath $sourceRoots -Filter '*.java' -File -Recurse | ForEach-Object FullName)
    & $javac --release 21 -encoding UTF-8 -cp "$JsonJar;$htmlJar;$markdownJar;$tablesJar" -d $classes @sources
    if ($LASTEXITCODE -ne 0) { throw 'Windows Java compilation failed.' }
    $brandIcon = Join-Path $repo 'core/src/main/res/drawable-nodpi/ic_easyddl.png'
    Copy-Item -LiteralPath $brandIcon -Destination (Join-Path $classes 'app/easyddl/windows/ic_easyddl.png')
    Set-Content -Encoding ascii -LiteralPath (Join-Path $classes 'app/easyddl/windows/github-sync.properties') -Value @(
        "client=$GitHubAppClientId", "slug=$GitHubAppSlug"
    )

    $icoPath = Join-Path $work 'easyddl.ico'
    $iconClasspath = "$classes;$JsonJar"
    $icons = Join-Path $classes 'app/easyddl/windows/icons'
    & $java -cp $iconClasspath app.easyddl.windows.Workbench --write-icon $icoPath $icons
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the app icons.' }

    $assembly = Join-Path $inputDir 'easyddl.jar'
    $manifest = Join-Path $work 'JarManifest.mf'
    Set-Content -Encoding ascii -LiteralPath $manifest -Value @('Manifest-Version: 1.0', "Class-Path: $jsonName $htmlName $markdownName $tablesName", '')
    & $jar --create --file $assembly --manifest $manifest -C $classes .
    if ($LASTEXITCODE -ne 0) { throw 'Could not assemble the app jar.' }
    Copy-Item -LiteralPath $JsonJar -Destination (Join-Path $inputDir $jsonName)
    Copy-Item -LiteralPath $htmlJar -Destination (Join-Path $inputDir $htmlName)
    Copy-Item -LiteralPath $markdownJar -Destination (Join-Path $inputDir $markdownName)
    Copy-Item -LiteralPath $tablesJar -Destination (Join-Path $inputDir $tablesName)

    $packageArgs = @(
        '--type', 'app-image', '--name', 'EasyDDL', '--app-version', $version, '--dest', $imageDir, '--input', $inputDir,
        '--main-jar', 'easyddl.jar', '--main-class', 'app.easyddl.windows.Workbench', '--icon', $icoPath,
        '--java-options', '-Djava.net.useSystemProxies=true', '--java-options', "-Deasyddl.version=$version",
        '--java-options', '-Xms12m', '--java-options', '-XX:+UseSerialGC',
        '--java-options', '-XX:MinHeapFreeRatio=15', '--java-options', '-XX:MaxHeapFreeRatio=30',
        '--java-options', '-XX:TieredStopAtLevel=1',
        '--add-modules', 'java.desktop,java.xml,jdk.crypto.ec,jdk.charsets'
    )
    if ($env:EASYDDL_FEEDBACK_URL) {
        if ($env:EASYDDL_FEEDBACK_URL -notmatch '^https://[a-z0-9.-]+(?::[0-9]+)?/[a-z0-9/_-]+$') {
            throw 'EASYDDL_FEEDBACK_URL must be an HTTPS endpoint.'
        }
        $packageArgs += @('--java-options', "-Deasyddl.feedback.url=$($env:EASYDDL_FEEDBACK_URL)")
    }
    & $jpackage @packageArgs
    if ($LASTEXITCODE -ne 0) { throw 'Windows packaging failed.' }

    $appDir = Join-Path $imageDir 'EasyDDL'
    $resident = Join-Path $PSScriptRoot 'resident'
    if (Get-Command cargo -CommandType Application -ErrorAction SilentlyContinue) {
        $residentTarget = Join-Path $work 'rust'
        & cargo build --release --locked --manifest-path (Join-Path $resident 'Cargo.toml') --target-dir $residentTarget
        if ($LASTEXITCODE -ne 0) { throw 'Rust resident build failed.' }
        Copy-Item -LiteralPath (Join-Path $residentTarget 'release/easyddl-resident.exe') -Destination (Join-Path $appDir 'EasyDDLResident.exe')
    } elseif ($Release) {
        throw 'Windows release builds require the Rust MSVC toolchain.'
    } else {
        Write-Warning 'Rust toolchain unavailable. This local build will use the built-in tray.'
    }
    $bridge = Join-Path $appDir 'EasyDDLBridge.exe'
    $nativeDir = Join-Path $PSScriptRoot 'native'
    $nativeSources = @(Get-ChildItem -LiteralPath $nativeDir -Filter '*.cs' -File | ForEach-Object FullName)
    $webViewFiles = @('lib/net462/Microsoft.Web.WebView2.Core.dll', 'lib/net462/Microsoft.Web.WebView2.WinForms.dll',
        'runtimes/win-x64/native/WebView2Loader.dll', 'LICENSE.txt')
    $webViewDir = Join-Path $work 'webview2'
    New-Item -ItemType Directory -Path $webViewDir | Out-Null
    & tar.exe -xf $WebView2Package -C $webViewDir @webViewFiles
    if ($LASTEXITCODE -ne 0) { throw 'Could not extract the WebView2 SDK.' }
    foreach ($file in $webViewFiles) {
        $target = if ($file -eq 'LICENSE.txt') { 'WebView2-LICENSE.txt' } else { Split-Path $file -Leaf }
        Copy-Item -LiteralPath (Join-Path $webViewDir $file) -Destination (Join-Path $appDir $target)
    }
    $courseAssets = Join-Path $repo 'core/src/main/assets'
    Copy-Item -LiteralPath (Join-Path $courseAssets 'chaoxing-assignments.js'),(Join-Path $courseAssets 'chaoxing-courses.js'),
        (Join-Path $courseAssets 'chaoxing-work-detail.js'),(Join-Path $courseAssets 'chaoxing-work-previews.js'),
        (Join-Path $courseAssets 'chaoxing-local-draft.js') -Destination $appDir
    $metadata = Join-Path $sdkVersion.FullName 'Windows.winmd'
    $references = @('System.Runtime', 'System.Threading.Tasks', 'System.Collections', 'System.Runtime.WindowsRuntime',
        'System.Runtime.InteropServices.WindowsRuntime') | ForEach-Object { '/reference:' + (Join-Path $netFx ($_ + '.dll')) }
    $automation = @('UIAutomationClient', 'UIAutomationTypes', 'WindowsBase') |
        ForEach-Object { '/reference:' + (Join-Path $netFx ('WPF/' + $_ + '.dll')) }
    $bridgeArgs = @('/nologo', '/codepage:65001', '/target:winexe', '/platform:x64', "/out:$bridge", "/reference:$metadata",
        '/reference:System.Windows.Forms.dll', '/reference:System.Drawing.dll', '/reference:System.Security.dll',
        '/reference:System.Web.dll', '/reference:System.Web.Extensions.dll',
        ('/reference:' + (Join-Path $appDir 'Microsoft.Web.WebView2.Core.dll')),
        ('/reference:' + (Join-Path $appDir 'Microsoft.Web.WebView2.WinForms.dll'))) + $references + $automation + $nativeSources
    & $csc @bridgeArgs
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows bridge.' }

    $sdkIncludes = Join-Path $WindowsSdk ('Include/' + $sdkVersion.Name)
    $sdkLibraries = Join-Path $WindowsSdk ('Lib/' + $sdkVersion.Name)
    $hostIncludes = @((Join-Path $Jdk 'include'), (Join-Path $Jdk 'include/win32'), (Join-Path $VCTools 'include')) +
        @('shared', 'ucrt', 'um' | ForEach-Object { Join-Path $sdkIncludes $_ })
    $hostLibraries = @((Join-Path $VCTools 'lib/x64'), (Join-Path $sdkLibraries 'um/x64'), (Join-Path $sdkLibraries 'ucrt/x64'))
    $hostArguments = @('/nologo', '/LD', '/O2', '/MT', ('/Fo' + (Join-Path $work 'AssignmentHost.obj')),
        ('/Fe' + (Join-Path $appDir 'EasyDDLAssignmentHost.dll'))) +
        @($hostIncludes | ForEach-Object { '/I' + $_ }) +
        @((Join-Path $nativeDir 'AssignmentHost.c'), (Join-Path $Jdk 'lib/jawt.lib'), 'user32.lib', 'dwmapi.lib', '/link',
            ('/IMPLIB:' + (Join-Path $work 'AssignmentHost.lib'))) +
        @($hostLibraries | ForEach-Object { '/LIBPATH:' + $_ })
    & $nativeCompiler @hostArguments
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows assignment host.' }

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
    }

    $zip = Join-Path $work "easyddl-win-x64-$version.zip"
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::Open($zip, [IO.Compression.ZipArchiveMode]::Create)
    try {
        # Existing portable updaters require this exact ZIP prefix.
        foreach ($file in Get-ChildItem -LiteralPath $appDir -File -Recurse) {
            $path = $file.FullName.Substring($appDir.Length + 1).Replace('\', '/')
            $null = [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, "EasyDdl/$path",
                [IO.Compression.CompressionLevel]::Optimal)
        }
    } finally { $archive.Dispose() }
    [xml] $packageManifest = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'native/AppxManifest.xml') -Raw
    $packageManifest.Package.Identity.Version = "$version.0"
    $appxManifest = Join-Path $appDir 'AppxManifest.xml'
    $packageManifest.Save($appxManifest)
    & $java -cp $iconClasspath app.easyddl.windows.Workbench --write-msix-icons (Join-Path $appDir 'assets')
    if ($LASTEXITCODE -ne 0) { throw 'Could not create Windows package images.' }
    $priConfig = Join-Path $work 'priconfig.xml'
    & $makePri createconfig /cf $priConfig /dq en-US /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not configure Windows package resource indexing.' }
    & $makePri new /pr $appDir /cf $priConfig /mn $appxManifest /of (Join-Path $appDir 'resources.pri') /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not index Windows package resources.' }
    $msix = Join-Path $work "easyddl-win-notifications-x64-$version.msix"
    & $makeAppx pack /d $appDir /p $msix /o
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows notification package.' }
    if ($SigningThumbprint) {
        $cert = Get-Item -LiteralPath ("Cert:/CurrentUser/My/" + $SigningThumbprint)
        if ($cert.Subject -ne 'CN=EasyDdl Development' -or -not $cert.HasPrivateKey) {
            throw 'The selected certificate must have the EasyDdl Development publisher and a private key.'
        }
        $signTool = Join-Path (Split-Path $makeAppx -Parent) 'signtool.exe'
        $signTargets = @($msix)
        if ($installer) { $signTargets += $installer }
        & $signTool sign /fd SHA256 /s My /sha1 $cert.Thumbprint @signTargets
        if ($LASTEXITCODE -ne 0) { throw 'Could not sign the Windows packages.' }
        $publicCert = Join-Path $work 'easyddl-notifications-dev.cer'
        Export-Certificate -Cert $cert -FilePath $publicCert | Out-Null
    }
    if ($DeliveryDirectory) {
        Confirm-WindowsPackages $zip $msix $version $cert.Thumbprint
        "Verified Windows version $version, signature and matching app libraries." | Add-Content -LiteralPath $deliveryLog
    }
    $files = [ordered] @{}
    if ($SigningThumbprint) { $files[[IO.Path]::GetFileName($publicCert)] = $publicCert }
    if ($installer) { $files[[IO.Path]::GetFileName($installer)] = $installer }
    foreach ($file in @($zip, $msix)) { $files[[IO.Path]::GetFileName($file)] = $file }
    if ($KeepAppImage) { Write-Output (Join-Path $appDir 'EasyDDL.exe') }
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
