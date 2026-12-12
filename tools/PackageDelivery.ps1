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

function Remove-PackageStage([string] $Path, [string] $Parent, [string] $Name) {
    $parentDirectory = Confirm-PlainDirectory $Parent
    $stage = Confirm-PlainDirectory $Path
    if ($stage -ine (Join-Path $parentDirectory $Name) -or $Name -cne [IO.Path]::GetFileName($Name)) {
        throw "Refusing to clean outside the current build run: $stage"
    }
    $pending = [Collections.Generic.Stack[string]]::new()
    $pending.Push($stage)
    [long] $bytes = 0
    while ($pending.Count -gt 0) {
        $directory = Confirm-PlainDirectory ($pending.Pop())
        foreach ($item in Get-ChildItem -LiteralPath $directory -Force) {
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                throw "Reparse entries are not allowed in build staging: $($item.FullName)"
            }
            if ($item.PSIsContainer) { $pending.Push($item.FullName) }
            else { $bytes += $item.Length }
        }
    }
    Remove-Item -LiteralPath $stage -Recurse -Force
    $bytes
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
    try {
        # Verify every copy before exposing any final filename.
        foreach ($copy in $copies) {
            if ($copy.Exists) { continue }
            $temporary = Join-Path $targetDirectory ('.' + [IO.Path]::GetFileName($copy.Path) + '.' + [guid]::NewGuid().ToString('N') + '.partial')
            $output = [IO.File]::Open($temporary, 'CreateNew', 'Write', 'None')
            $copy.Temporary = $temporary
            try {
                $inputFile = [IO.File]::Open($copy.Source, 'Open', 'Read', 'Read')
                try { $inputFile.CopyTo($output) }
                finally { $inputFile.Dispose() }
            } finally { $output.Dispose() }
            if ((Get-FileHash -LiteralPath $temporary -Algorithm SHA256).Hash -ne $copy.Hash) {
                throw "Copied package differs from the verified package: $temporary"
            }
        }
        foreach ($copy in $copies) {
            if ($copy.Temporary) {
                [IO.File]::Move($copy.Temporary, $copy.Path)
                $copy.Temporary = $null
            }
        }
        $copies
    } finally {
        foreach ($copy in $copies) {
            if (!$copy.Temporary) { continue }
            try {
                $null = Confirm-PlainDirectory $targetDirectory
                $entry = Get-Item -LiteralPath $copy.Temporary -Force -ErrorAction SilentlyContinue
                if ($entry -is [IO.FileInfo] -and !($entry.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                    Remove-Item -LiteralPath $entry.FullName -Force
                }
            } catch {
                Write-Warning "Could not remove a partial package at '$($copy.Temporary)': $_"
            }
        }
    }
}

function Get-AndroidPackageVersion([string] $Apk, [string] $Aapt, [string] $Metadata,
        [string] $GradleOutputFile = ([IO.Path]::GetFileName($Apk))) {
    $declared = ConvertFrom-Json (Get-Content -Raw -LiteralPath $Metadata)
    $entry = @($declared.elements | Where-Object outputFile -ceq $GradleOutputFile)
    $badging = & $Aapt dump badging $Apk
    $package = $badging | Where-Object { $_.StartsWith('package: ') } | Select-Object -First 1
    if ($LASTEXITCODE -ne 0 -or $entry.Count -ne 1 -or $declared.applicationId -cne 'app.easyddl.android' -or
            $package -cnotmatch "^package: name='app\.easyddl\.android' versionCode='([0-9]+)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'") {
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

function Get-WindowsPayloadNames {
    'EasyDDL.exe', 'EasyDDLBridge.exe', 'chaoxing-assignments.js', 'chaoxing-courses.js',
        'chaoxing-local-draft.js', 'chaoxing-work-detail.js', 'chaoxing-work-previews.js'
}

# Resolve RT_RCDATA / 1421 / LANG_NEUTRAL directly in the PE. Do not load code
# or accept a checksum string merely because it occurs somewhere in the image.
function Read-WindowsScriptResource([IO.BinaryReader] $Reader, [long] $Optional, [int] $Sections, [int] $HeaderSize) {
    $invalid = 'Missing or invalid course script checksums in the Windows executable.'
    $stream = $Reader.BaseStream
    $stream.Position = $Optional + 112 + 2 * 8
    [long] $rva = $Reader.ReadUInt32()
    [long] $size = $Reader.ReadUInt32()
    if (!$rva -or $size -lt 16) { throw $invalid }
    $base = $null
    for ($i = 0; $i -lt $Sections; $i++) {
        $stream.Position = $Optional + $HeaderSize + $i * 40 + 12
        $delta = $rva - $Reader.ReadUInt32()
        $rawSize = $Reader.ReadUInt32()
        $rawStart = $Reader.ReadUInt32()
        if ($delta -ge 0 -and $delta + $size -le $rawSize) {
            $base = $delta + $rawStart
            break
        }
    }
    if ($null -eq $base -or $base + $size -gt $stream.Length) { throw $invalid }
    $offset = 0
    foreach ($id in @(10, 1421, 0)) {
        if ($offset + 16 -gt $size) { throw $invalid }
        $stream.Position = $base + $offset + 12
        $named = $Reader.ReadUInt16()
        $numeric = $Reader.ReadUInt16()
        if ($offset + 16 + ($named + $numeric) * 8 -gt $size) { throw $invalid }
        if ($id -eq 0 -and ($named -ne 0 -or $numeric -ne 1)) { throw $invalid }
        $stream.Position += $named * 8
        $offset = $null
        for ($i = 0; $i -lt $numeric; $i++) {
            $key = $Reader.ReadUInt32()
            $value = $Reader.ReadUInt32()
            if ($key -ne $id) { continue }
            # High bit means a subdirectory, which is valid only above the language level.
            if ($null -ne $offset -or (($value -gt 0x7fffffff) -ne ($id -ne 0))) { throw $invalid }
            $offset = $value -band 0x7fffffff
        }
        if ($null -eq $offset) { throw $invalid }
    }
    if ($offset + 16 -gt $size) { throw $invalid }
    $stream.Position = $base + $offset
    $start = [long] $Reader.ReadUInt32() - $rva
    $length = $Reader.ReadUInt32()
    if ($length -le 0 -or $length -gt 4KB -or $start -lt 0 -or $start + $length -gt $size) { throw $invalid }
    $stream.Position = $base + $start
    [Text.Encoding]::ASCII.GetString($Reader.ReadBytes($length))
}

function Get-WindowsVersionInfo([string] $Path, [string] $Version) {
    $info = [Diagnostics.FileVersionInfo]::GetVersionInfo($Path)
    if ("$($info.FileMajorPart).$($info.FileMinorPart).$($info.FileBuildPart).$($info.FilePrivatePart)" -cne "$Version.0") {
        throw "The executable version differs from Windows $Version.0 in $Path"
    }
    if (([string] $info.ProductName).Trim() -cne 'EasyDDL') { throw "Unexpected Windows product name: $Path" }
    $info
}

function Confirm-WindowsInstaller([string] $Path, [string] $Version) {
    $info = Get-WindowsVersionInfo $Path $Version
    if (([string] $info.FileDescription).Trim() -cne 'EasyDDL Setup') {
        throw "Unexpected Windows installer description: $Path"
    }
}

function Confirm-WindowsExecutable([string] $Path, [string] $Version) {
    $file = Get-Item -LiteralPath $Path -Force
    if ($file -isnot [IO.FileInfo] -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw "Expected a regular Windows executable: $Path"
    }
    $reader = [IO.BinaryReader]::new($file.OpenRead())
    try {
        if ($reader.ReadUInt16() -ne 0x5a4d) { throw "Invalid executable: $Path" }
        $reader.BaseStream.Position = 0x3c
        $pe = $reader.ReadUInt32()
        $reader.BaseStream.Position = $pe
        if ($reader.ReadUInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne 0x8664) {
            throw "Expected an x64 PE image: $Path"
        }
        $sections = $reader.ReadUInt16()
        $reader.BaseStream.Position = $pe + 20
        $headerSize = $reader.ReadUInt16()
        if ($sections -lt 1 -or $sections -gt 96 -or $headerSize -lt 232 -or
                ($reader.ReadUInt16() -band 0x2002) -ne 2) {
            throw "Expected a Windows executable image: $Path"
        }
        $optional = $pe + 24
        $reader.BaseStream.Position = $optional
        if ($reader.ReadUInt16() -ne 0x20b) { throw "Expected a PE32+ image: $Path" }
        $reader.BaseStream.Position = $optional + 68
        if ($reader.ReadUInt16() -ne 2) { throw "Expected a Windows GUI executable: $Path" }
        # The PE32+ CLR runtime header directory must be empty.
        $reader.BaseStream.Position = $optional + 112 + 14 * 8
        if ($reader.ReadUInt64() -ne 0) { throw "Expected a native Windows executable: $Path" }
        $info = Get-WindowsVersionInfo $file.FullName $Version
        if ($info.OriginalFilename -cne $file.Name) {
            throw "The original executable name differs from the expected application: $Path"
        }
        $hashes = foreach ($name in Get-WindowsPayloadNames) {
            if (!$name.EndsWith('.js')) { continue }
            $source = Get-Item -LiteralPath (Join-Path $file.DirectoryName $name) -Force
            if ($source -isnot [IO.FileInfo] -or ($source.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
                    $source.Length -le 0 -or $source.Length -gt 2MB) { throw "Invalid course script: $name" }
            $hash = (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            "$hash  $name"
        }
        $embedded = Read-WindowsScriptResource $reader $optional $sections $headerSize
        if (!$embedded.Equals(($hashes -join [char]10) + [char]10, [StringComparison]::Ordinal)) {
            throw "The embedded course script checksums differ from the packaged scripts: $Path"
        }
    } finally { $reader.Dispose() }
}

function Confirm-WindowsSignature([string] $Path, [string] $Thumbprint, [string] $Verifier = '') {
    $signature = Get-AuthenticodeSignature -LiteralPath $Path
    if (!$Thumbprint -or $signature.SignatureType -ne 'Authenticode' -or $signature.SignerCertificate.Thumbprint -ne $Thumbprint) {
        throw "The Windows signature or pinned signing certificate could not be verified: $Path"
    }
    if ($Verifier) {
        # Use the locally built verifier, never a file from the payload.
        # Verify the signed digest and the exact SHA-256 pin even on a host
        # where our self-signed development certificate is not installed.
        & $Verifier $signature.Path
        if ($LASTEXITCODE -ne 0) { throw "Signed digest or pinned publisher verification failed: $Path" }
    } elseif ($signature.Status -ne 'Valid') {
        throw "The Windows signature is not trusted on this host: $Path"
    }
}

function Get-WindowsPackageEntries($Archive, [string] $Version, [switch] $Portable) {
    $expected = Get-WindowsPayloadNames
    $seen = @{}
    $entries = [ordered] @{}
    foreach ($entry in $Archive.Entries) {
        $path = $entry.FullName
        if ($seen.ContainsKey($path)) { throw "Duplicate Windows package entry: $path" }
        $seen[$path] = $true
        if ($Portable) {
            if (!$path.StartsWith('EasyDDL/', [StringComparison]::Ordinal)) {
                throw "Unexpected Windows portable entry: $path"
            }
            $path = $path.Substring('EasyDDL/'.Length)
        } elseif ($path -cin @('AppxManifest.xml', 'AppxBlockMap.xml', 'AppxSignature.p7x',
                'AppxMetadata/CodeIntegrity.cat', '[Content_Types].xml', 'resources.pri') -or
                $path -cmatch '^assets/(StoreLogo|Square150x150Logo|Square44x44Logo(\.targetsize-[0-9]{2,3}(_altform-(light)?unplated)?)?)\.png$') {
            continue
        }
        if ($path -cnotin $expected) { throw "Unexpected Windows package entry: $path" }
        $limit = if ($path.EndsWith('.exe')) { 128MB } else { 2MB }
        if ($entry.Length -le 0 -or $entry.Length -gt $limit) { throw "Invalid package entry size: $path" }
        $entries[$path] = $entry
    }
    foreach ($name in $expected) {
        if (!$entries.Contains($name)) { throw "Missing Windows package entry: $name" }
    }
    if (!$Portable) {
        foreach ($path in @('AppxManifest.xml', 'resources.pri', 'assets/StoreLogo.png',
                'assets/Square44x44Logo.png', 'assets/Square150x150Logo.png')) {
            if ($Archive.GetEntry($path).Length -le 0) { throw "Missing Windows notification package resource: $path" }
        }
        if ($Archive.GetEntry('AppxManifest.xml').Length -gt 64KB) { throw 'Windows package manifest is too large.' }
        [xml] $manifest = Read-PackageText $Archive 'AppxManifest.xml'
        $identity = $manifest.Package.Identity
        $application = $manifest.Package.Applications.Application
        $capabilities = $manifest.Package.Capabilities.Capability.Name
        if ($identity.Name -cne 'EasyDdl.Workbench' -or $identity.Publisher -cne 'CN=EasyDdl Development' -or
                $identity.Version -cne "$Version.0" -or $identity.ProcessorArchitecture -cne 'x64' -or
                $application.Id -cne 'Workbench' -or $application.Executable -cne 'EasyDDL.exe' -or
                $application.EntryPoint -cne 'Windows.FullTrustApplication' -or
                $capabilities -cnotcontains 'userNotificationListener' -or $capabilities -cnotcontains 'runFullTrust') {
            throw 'The Windows notification package identity, version, application or capabilities differ from the expected build.'
        }
    }
    $entries
}

function Get-WindowsEntryHash($Entry) {
    $stream = $Entry.Open()
    try { (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
    finally { $stream.Dispose() }
}

function Compare-WindowsPortable([string] $Portable, $MsixEntries, [string] $ImageDirectory) {
    $archive = [IO.Compression.ZipFile]::OpenRead($Portable)
    try {
        $entries = Get-WindowsPackageEntries $archive -Portable
        foreach ($name in $entries.Keys) {
            $hash = Get-WindowsEntryHash $entries[$name]
            if ($hash -ne (Get-WindowsEntryHash $MsixEntries[$name]) -or
                    ($ImageDirectory -and $hash -ne (Get-FileHash -LiteralPath (Join-Path $ImageDirectory $name) -Algorithm SHA256).Hash)) {
                throw "Windows variants contain different bytes for $name."
            }
        }
    } finally { $archive.Dispose() }
}

function Confirm-WindowsPackages([string] $Portable, [string] $Msix, [string] $Version, [string] $Thumbprint,
        [string] $ImageDirectory, [string] $Verifier = '') {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead($Msix)
    try {
        Confirm-WindowsSignature $Msix $Thumbprint $Verifier
        $entries = Get-WindowsPackageEntries $archive $Version
        Compare-WindowsPortable $Portable $entries $ImageDirectory
    } finally { $archive.Dispose() }
}
