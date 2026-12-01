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

function Publish-VerifiedPackages([string] $Directory, [System.Collections.IDictionary] $Files) {
    $targetDirectory = Confirm-PlainDirectory $Directory
    $copies = foreach ($name in $Files.Keys) {
        if ($name -cne [IO.Path]::GetFileName($name) -or $name.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -ge 0) {
            throw "Invalid package name: $name"
        }
        $source = Get-Item -LiteralPath $Files[$name] -Force
        if ($source.PSIsContainer -or ($source.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Expected a regular package file: $($source.FullName)"
        }
        $destination = Join-Path $targetDirectory $name
        $existing = Get-Item -LiteralPath $destination -Force -ErrorAction SilentlyContinue
        $hash = (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash
        if ($existing -and ($existing.PSIsContainer -or ($existing.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
                (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash -ne $hash)) {
            throw "Delivery already contains a different file: $destination"
        }
        [pscustomobject]@{ Source = $source.FullName; Path = $destination; Hash = $hash; Exists = [bool] $existing; Temporary = $null }
    }
    # Verify all copies before exposing any new final filename. A retry can reuse an identical existing file.
    foreach ($copy in $copies) {
        if ($copy.Exists) { continue }
        $copy.Temporary = Join-Path $targetDirectory ('.' + [IO.Path]::GetFileName($copy.Path) + '.' + [guid]::NewGuid().ToString('N') + '.partial')
        [IO.File]::Copy($copy.Source, $copy.Temporary, $false)
        if ((Get-FileHash -LiteralPath $copy.Temporary -Algorithm SHA256).Hash -ne $copy.Hash) {
            throw "Copied package differs from the verified package: $($copy.Temporary)"
        }
    }
    foreach ($copy in $copies) {
        if (!$copy.Exists) { [IO.File]::Move($copy.Temporary, $copy.Path) }
    }
    $copies
}

function Get-AndroidPackageVersion([string] $Apk, [string] $Aapt, [string] $Metadata) {
    $declared = ConvertFrom-Json (Get-Content -Raw -LiteralPath $Metadata)
    $entry = @($declared.elements | Where-Object outputFile -ceq ([IO.Path]::GetFileName($Apk)))
    $badging = & $Aapt dump badging $Apk
    $package = $badging | Where-Object { $_.StartsWith('package: ') } | Select-Object -First 1
    if ($LASTEXITCODE -ne 0 -or $entry.Count -ne 1 -or $declared.applicationId -cne 'app.luohui.android' -or
            $package -cnotmatch "^package: name='app\.luohui\.android' versionCode='([0-9]+)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'") {
        throw 'Could not verify the Android package identity and version.'
    }
    if ($Matches[1] -cne [string] $entry[0].versionCode -or $Matches[2] -cne $entry[0].versionName) {
        throw 'The signed Android package version differs from the Gradle build metadata.'
    }
    $Matches[2]
}

function Read-PackageText($Archive, [string] $Path) {
    $entry = $Archive.GetEntry($Path)
    if (!$entry) { throw "Missing package entry: $Path" }
    $reader = [IO.StreamReader]::new($entry.Open())
    try { $reader.ReadToEnd() }
    finally { $reader.Dispose() }
}

function Confirm-WindowsPackages([string] $Portable, [string] $Msix, [string] $Version, [string] $Thumbprint) {
    $signature = Get-AuthenticodeSignature -LiteralPath $Msix
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Thumbprint -ne $Thumbprint) {
        throw 'The Windows notification package signature or signing certificate could not be verified.'
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $portableZip = [IO.Compression.ZipFile]::OpenRead($Portable)
    $msixZip = $null
    try {
        $msixZip = [IO.Compression.ZipFile]::OpenRead($Msix)
        [xml] $manifest = Read-PackageText $msixZip 'AppxManifest.xml'
        if ($manifest.Package.Identity.Name -cne 'Luohui.Workbench' -or $manifest.Package.Identity.Version -cne "$Version.0") {
            throw 'The Windows notification package identity or version differs from the current build.'
        }
        $versionOption = "java-options=-Dluohui.version=$Version"
        if (((Read-PackageText $portableZip 'Luohui/app/Luohui.cfg') -split '\r?\n') -cnotcontains $versionOption -or
                ((Read-PackageText $msixZip 'app/Luohui.cfg') -split '\r?\n') -cnotcontains $versionOption) {
            throw 'The Windows launcher version differs from the current build.'
        }
        $signedJars = @($msixZip.Entries | Where-Object FullName -cmatch '^app/[^/]+\.jar$')
        if ($signedJars.FullName -cnotcontains 'app/luohui.jar' -or
                @($portableZip.Entries | Where-Object FullName -cmatch '^Luohui/app/[^/]+\.jar$').Count -ne $signedJars.Count) {
            throw 'The Windows variants do not contain a matching set of app libraries.'
        }
        foreach ($entry in $signedJars) {
            $portableEntry = $portableZip.GetEntry('Luohui/' + $entry.FullName)
            if (!$portableEntry) { throw "Portable package is missing $($entry.FullName)." }
            $signed = $entry.Open()
            try {
                $unsigned = $portableEntry.Open()
                try {
                    if ((Get-FileHash -InputStream $signed -Algorithm SHA256).Hash -ne (Get-FileHash -InputStream $unsigned -Algorithm SHA256).Hash) {
                        throw "Windows variants contain different bytes for $($entry.FullName)."
                    }
                } finally { $unsigned.Dispose() }
            } finally { $signed.Dispose() }
        }
    } finally {
        if ($msixZip) { $msixZip.Dispose() }
        $portableZip.Dispose()
    }
}
