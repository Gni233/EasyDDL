param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $JsonJar = '',
    [string] $WindowsSdk = '',
    [string] $SigningThumbprint = ''
)

$ErrorActionPreference = 'Stop'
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
$netFx = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319'
$csc = Join-Path $netFx 'csc.exe'
if (-not (Test-Path -LiteralPath $csc)) { throw 'The Windows .NET Framework compiler is missing.' }

$jsonName = 'json-20251224.jar'
if (-not $JsonJar) {
    $cache = Join-Path $PSScriptRoot 'build/dependencies'
    New-Item -Path $cache -ItemType Directory -Force | Out-Null
    $JsonJar = Join-Path $cache $jsonName
    if (-not (Test-Path -LiteralPath $JsonJar)) {
        $base = 'https://repo.maven.apache.org/maven2/org/json/json/20251224/'
        Invoke-WebRequest -Uri ($base + $jsonName) -OutFile $JsonJar -TimeoutSec 25
    }
}
$JsonJar = (Get-Item -LiteralPath $JsonJar).FullName
$jsonSha = '2A3438FBF9293174EA82BDFA35E83D8B965CFE6BDDC034A1AC5D60107174C209'
if ((Get-FileHash -LiteralPath $JsonJar -Algorithm SHA256).Hash -ne $jsonSha) {
    throw 'The JSON library does not match its pinned SHA-256.'
}

$tag = [DateTime]::Now.ToString('yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
$build = Join-Path $PSScriptRoot ('build/' + $tag)
$classes = Join-Path $build 'classes'
$inputDir = Join-Path $build 'input'
$imageDir = Join-Path $build 'image'
New-Item -ItemType Directory -Path $classes, $inputDir, $imageDir | Out-Null

$sourceRoots = (Join-Path $repo 'core/src/main/java'), (Join-Path $PSScriptRoot 'src/main/java')
$sources = @(Get-ChildItem -LiteralPath $sourceRoots -Filter '*.java' -File -Recurse | ForEach-Object FullName)
& $javac --release 21 -encoding UTF-8 -cp $JsonJar -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'Windows Java compilation failed.' }

$assembly = Join-Path $inputDir 'luohui.jar'
$manifest = Join-Path $build 'JarManifest.mf'
Set-Content -Encoding ascii -LiteralPath $manifest -Value @('Manifest-Version: 1.0', "Class-Path: $jsonName", '')
& $jar --create --file $assembly --manifest $manifest -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Could not assemble the app jar.' }
Copy-Item -LiteralPath $JsonJar -Destination (Join-Path $inputDir $jsonName)

$pngPath = Join-Path $build 'luohui.png'
$icoPath = Join-Path $build 'luohui.ico'
& $java -cp $classes app.luohui.windows.Workbench --write-icon $pngPath
if ($LASTEXITCODE -ne 0) { throw 'Could not create the app icon.' }
$png = [System.IO.File]::ReadAllBytes($pngPath)
$icon = [System.IO.BinaryWriter]::new([System.IO.File]::Create($icoPath))
try {
    $icon.Write([uint16]0)
    $icon.Write([uint16]1)
    $icon.Write([uint16]1)
    $icon.Write([byte]64)
    $icon.Write([byte]64)
    $icon.Write([byte]0)
    $icon.Write([byte]0)
    $icon.Write([uint16]1)
    $icon.Write([uint16]32)
    $icon.Write([uint32]$png.Length)
    $icon.Write([uint32]22)
    $icon.Write($png)
} finally {
    $icon.Dispose()
}

$packageArgs = @(
    '--type', 'app-image', '--name', 'Luohui', '--app-version', '0.1.1', '--dest', $imageDir, '--input', $inputDir,
    '--main-jar', 'luohui.jar', '--main-class', 'app.luohui.windows.Workbench', '--icon', $icoPath,
    '--java-options', '-Djava.net.useSystemProxies=true',
    '--add-modules', 'java.desktop,java.xml,jdk.crypto.ec,jdk.charsets'
)
& $jpackage @packageArgs
if ($LASTEXITCODE -ne 0) { throw 'Windows packaging failed.' }

$appDir = Join-Path $imageDir 'Luohui'
$bridge = Join-Path $appDir 'LuohuiBridge.exe'
$source = (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'native/LuohuiBridge.cs')).FullName
$metadata = Join-Path $sdkVersion.FullName 'Windows.winmd'
$references = @('System.Runtime', 'System.Threading.Tasks', 'System.Collections', 'System.Runtime.WindowsRuntime',
    'System.Runtime.InteropServices.WindowsRuntime') | ForEach-Object { '/reference:' + (Join-Path $netFx ($_ + '.dll')) }
$bridgeArgs = @('/nologo', '/codepage:65001', '/target:winexe', '/platform:x64', "/out:$bridge", "/reference:$metadata",
    '/reference:System.Windows.Forms.dll', '/reference:System.Drawing.dll', '/reference:System.Security.dll') + $references + $source
& $csc @bridgeArgs
if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows notification and credential component.' }

$zip = Join-Path $build 'luohui-win-x64-0.1.1.zip'
Compress-Archive -LiteralPath $appDir -DestinationPath $zip -CompressionLevel Optimal
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'native/AppxManifest.xml') -Destination $appDir
& $java -cp $classes app.luohui.windows.Workbench --write-msix-icons (Join-Path $appDir 'assets')
if ($LASTEXITCODE -ne 0) { throw 'Could not create Windows package images.' }
$msix = Join-Path $build 'luohui-win-notifications-x64-0.1.1.msix'
& $makeAppx pack /d $appDir /p $msix /o
if ($LASTEXITCODE -ne 0) { throw 'Could not build the Windows notification package.' }
if ($SigningThumbprint) {
    $cert = Get-Item -LiteralPath ("Cert:/CurrentUser/My/" + $SigningThumbprint)
    if ($cert.Subject -ne 'CN=Luohui Development' -or -not $cert.HasPrivateKey) {
        throw 'The selected certificate must have the Luohui Development publisher and a private key.'
    }
    $signTool = Join-Path (Split-Path $makeAppx -Parent) 'signtool.exe'
    & $signTool sign /fd SHA256 /s My /sha1 $cert.Thumbprint $msix
    if ($LASTEXITCODE -ne 0) { throw 'Could not sign the Windows notification package.' }
    $publicCert = Join-Path $build 'luohui-notifications-dev.cer'
    Export-Certificate -Cert $cert -FilePath $publicCert | Out-Null
    Write-Output $publicCert
}
Write-Output (Join-Path $appDir 'Luohui.exe')
Write-Output $zip
Write-Output $msix
