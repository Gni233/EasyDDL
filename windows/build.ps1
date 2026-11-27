param(
    [string] $Jdk = $env:JAVA_HOME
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
$tag = [DateTime]::Now.ToString('yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 6)
$build = Join-Path $PSScriptRoot ('build/' + $tag)
$classes = Join-Path $build 'classes'
$inputDir = Join-Path $build 'input'
$imageDir = Join-Path $build 'image'
New-Item -ItemType Directory -Path $classes, $inputDir, $imageDir | Out-Null

$sourceRoots = (Join-Path $repo 'core/src/main/java'), (Join-Path $PSScriptRoot 'src/main/java')
$sources = @(Get-ChildItem -LiteralPath $sourceRoots -Filter '*.java' -File -Recurse | ForEach-Object FullName)
& $javac --release 21 -encoding UTF-8 -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw 'Windows Java compilation failed.' }

$assembly = Join-Path $inputDir 'luohui.jar'
& $jar --create --file $assembly -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Could not assemble the app jar.' }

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
    '--type', 'app-image', '--name', 'Luohui', '--app-version', '0.1.0', '--dest', $imageDir, '--input', $inputDir,
    '--main-jar', 'luohui.jar', '--main-class', 'app.luohui.windows.Workbench', '--icon', $icoPath,
    '--java-options', '-Djava.net.useSystemProxies=true',
    '--add-modules', 'java.desktop,java.xml,jdk.crypto.ec,jdk.charsets'
)
& $jpackage @packageArgs
if ($LASTEXITCODE -ne 0) { throw 'Windows packaging failed.' }

$appDir = Join-Path $imageDir 'Luohui'
$zip = Join-Path $build 'luohui-win-x64-0.1.0.zip'
Compress-Archive -LiteralPath $appDir -DestinationPath $zip -CompressionLevel Optimal
Write-Output (Join-Path $appDir 'Luohui.exe')
Write-Output $zip
