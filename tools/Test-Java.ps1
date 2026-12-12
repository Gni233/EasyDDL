# Run Android's shared Java core and the frozen Windows 0.5 compatibility
# reference. The shipping desktop does not need a JDK or compile these files.
param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $JsonJar = ''
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'JavaDependencies.ps1')
. (Join-Path $PSScriptRoot 'PackageDelivery.ps1')
$repo = Split-Path $PSScriptRoot -Parent
$windowsBuild = Join-Path $repo 'windows/build'

if (!$Jdk) {
    $compiler = Get-Command javac -CommandType Application
    $Jdk = Split-Path (Split-Path $compiler.Source -Parent) -Parent
}
$exe = if ([IO.Path]::DirectorySeparatorChar -eq '\') { '.exe' } else { '' }
$javac = Join-Path $Jdk "bin/javac$exe"
$java = Join-Path $Jdk "bin/java$exe"
if (!(Test-Path -LiteralPath $javac -PathType Leaf) -or !(Test-Path -LiteralPath $java -PathType Leaf)) {
    throw 'Use a JDK 21 or newer, and pass its directory with -Jdk or set JAVA_HOME.'
}

$dependencies = Resolve-EasyDdlJavaDependencies (Join-Path $windowsBuild 'dependencies') $JsonJar
$stageParent = (New-Item -ItemType Directory -Path (Join-Path $windowsBuild 'test-runs') -Force).FullName
$stageName = 'java-tests-' + [guid]::NewGuid().ToString('N')
$stage = (New-Item -ItemType Directory -Path (Join-Path $stageParent $stageName)).FullName
try {
    $classes = (New-Item -ItemType Directory -Path (Join-Path $stage 'classes')).FullName
    $mainRoots = @('core/src/main/java', 'tools/compat/windows-0.5/src/main/java') | ForEach-Object { Join-Path $repo $_ }
    $testRoots = @('core/src/test/java', 'tools/compat/windows-0.5/src/test/java') | ForEach-Object { Join-Path $repo $_ }
    $mainSources = @(Get-ChildItem -LiteralPath $mainRoots -Filter '*.java' -File -Recurse)
    $testSources = @(Get-ChildItem -LiteralPath $testRoots -Filter '*.java' -File -Recurse)
    $entries = foreach ($file in $testSources | Sort-Object FullName) {
        $source = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
        if ($source -cnotmatch '\bpublic\s+static\s+void\s+main\s*\(') {
            if ($file.BaseName.EndsWith('Cases')) { throw "Test case has no public main entry point: $($file.Name)" }
            continue
        }
        if ($source -cnotmatch '(?m)^package\s+([\w.]+)\s*;') { throw "Missing package in test entry point: $($file.Name)" }
        "$($Matches[1]).$($file.BaseName)"
    }
    if (!$entries) { throw 'No Java regression suites were discovered.' }

    $compilerInputs = Join-Path $stage 'sources.txt'
    $quotedPaths = @($mainSources + $testSources | ForEach-Object { '"' + $_.FullName.Replace('\', '/') + '"' })
    [IO.File]::WriteAllLines($compilerInputs, [string[]] $quotedPaths, [Text.UTF8Encoding]::new($false))
    $libraries = @($dependencies.JsonJar, $dependencies.HtmlJar, $dependencies.MarkdownJar, $dependencies.TablesJar) -join [IO.Path]::PathSeparator
    & $javac --release 21 -encoding UTF-8 -cp $libraries -d $classes "@$compilerInputs"
    if ($LASTEXITCODE -ne 0) { throw 'Java regression compilation failed.' }
    $windowsResources = Join-Path $classes 'app/easyddl/windows'
    Copy-Item -LiteralPath (Join-Path $repo 'core/src/main/res/drawable-nodpi/ic_easyddl.png') -Destination $windowsResources
    Copy-Item -LiteralPath (Join-Path $repo 'core/src/main/resources/github-sync.properties') -Destination $windowsResources

    $classpath = @($classes, $libraries) -join [IO.Path]::PathSeparator
    $bridge = Join-Path $stage 'no-native-bridge.exe'
    $count = 0
    foreach ($entry in $entries) {
        $case = (New-Item -ItemType Directory -Path (Join-Path $stage $entry)).FullName
        Write-Output "Running $entry"
        & $java '-Djava.awt.headless=true' '-Dfile.encoding=UTF-8' "-Djava.io.tmpdir=$case" "-Duser.home=$case" `
            "-Deasyddl.data=$case" "-Deasyddl.bridge=$bridge" -cp $classpath $entry
        if ($LASTEXITCODE -ne 0) { throw "Java regression suite failed: $entry (exit $LASTEXITCODE)." }
        $count++
    }
    Write-Output "PASS $count shared and Windows Java regression suites"
} finally {
    Remove-PackageStage -Path $stage -Parent $stageParent -Name $stageName | Out-Null
}
