function Resolve-EasyDdlJavaJar([string] $Override, [string] $Cache, [string] $Name, [string] $Uri, [string] $Sha256) {
    $destination = if ($Override) { $Override } else { Join-Path $Cache $Name }
    if (!$Override -and !(Test-Path -LiteralPath $destination)) {
        $download = Join-Path $Cache ('.' + $Name + '.' + [guid]::NewGuid().ToString('N') + '.partial')
        try {
            Invoke-WebRequest -Uri $Uri -OutFile $download -UseBasicParsing -TimeoutSec 25
            if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $Sha256) {
                throw "The downloaded $Name does not match its pinned SHA-256."
            }
            try { [IO.File]::Move($download, $destination) }
            catch [IO.IOException] {
                # A simultaneous build may have populated the same cache entry.
                if (!(Test-Path -LiteralPath $destination -PathType Leaf)) { throw }
            }
        } finally {
            if (Test-Path -LiteralPath $download -PathType Leaf) { Remove-Item -LiteralPath $download -Force }
        }
    }
    $jar = Get-Item -LiteralPath $destination
    if ($jar.PSIsContainer -or (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash -ne $Sha256) {
        throw "The $Name dependency does not match its pinned SHA-256."
    }
    $jar.FullName
}

function Resolve-EasyDdlJavaDependencies([string] $Cache, [string] $JsonJar = '') {
    New-Item -Path $Cache -ItemType Directory -Force | Out-Null
    $jsonName = 'json-20251224.jar'
    $htmlName = 'jsoup-1.24.1.jar'
    $markdownName = 'commonmark-0.27.1.jar'
    $tablesName = 'commonmark-ext-gfm-tables-0.27.1.jar'
    $json = Resolve-EasyDdlJavaJar $JsonJar $Cache $jsonName "https://repo.maven.apache.org/maven2/org/json/json/20251224/$jsonName" `
        '2A3438FBF9293174EA82BDFA35E83D8B965CFE6BDDC034A1AC5D60107174C209'
    $html = Resolve-EasyDdlJavaJar '' $Cache $htmlName "https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.24.1/$htmlName" `
        'FABBB4AAF7FB5340AED0613826ECD110427999D765D8E0367CEDDE2950D7097C'
    $markdown = Resolve-EasyDdlJavaJar '' $Cache $markdownName "https://repo.maven.apache.org/maven2/org/commonmark/commonmark/0.27.1/$markdownName" `
        '22AEC6EEC3B8E2D078DD1AC205291BF0EC58168C68FCF95FDF39FE2D48650A8F'
    $tables = Resolve-EasyDdlJavaJar '' $Cache $tablesName "https://repo.maven.apache.org/maven2/org/commonmark/commonmark-ext-gfm-tables/0.27.1/$tablesName" `
        '49AA9EA21647D310684D599C3FCBA100BE4E7DD4F35F2AE001DB3CECB36E0F23'
    [pscustomobject]@{ JsonJar = $json; JsonName = $jsonName; HtmlJar = $html; HtmlName = $htmlName
        MarkdownJar = $markdown; MarkdownName = $markdownName; TablesJar = $tables; TablesName = $tablesName }
}
