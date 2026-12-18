param(
    [Parameter(Mandatory = $true)][string]$SourceDirectory,
    [Parameter(Mandatory = $true)][string]$ArchivePath,
    [Parameter(Mandatory = $true)][string]$RootName
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$source = (Resolve-Path -LiteralPath $SourceDirectory).Path
$archive = [System.IO.Path]::GetFullPath($ArchivePath)
if (Test-Path -LiteralPath $archive) { throw 'Archive already exists; refusing overwrite' }
$manifestPath = Join-Path (Join-Path $source $RootName) 'portable-manifest.json'
$manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json

$archiveStream = [System.IO.File]::Open($archive, [System.IO.FileMode]::CreateNew)
try {
    $writer = [System.IO.Compression.ZipArchive]::new($archiveStream, [System.IO.Compression.ZipArchiveMode]::Create, $true)
    try {
        foreach ($file in Get-ChildItem -LiteralPath $source -File -Recurse -Force) {
            # .NET Framework's CreateFromDirectory uses Windows separators; ZIP entry names must use '/'.
            $entryName = $file.FullName.Substring($source.Length + 1).Replace('\', '/')
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $writer, $file.FullName, $entryName, [System.IO.Compression.CompressionLevel]::Optimal
            )
        }
    } finally { $writer.Dispose() }
} finally { $archiveStream.Dispose() }
$zip = [System.IO.Compression.ZipFile]::OpenRead($archive)
try {
    $expected = @{}
    foreach ($file in $manifest.files) { $expected[($RootName + '/' + $file.path)] = $file }
    $expected[($RootName + '/portable-manifest.json')] = $null
    $seen = @{}
    foreach ($entry in $zip.Entries) {
        if ($entry.FullName.EndsWith('/')) { continue }
        if (!$expected.ContainsKey($entry.FullName) -or $seen.ContainsKey($entry.FullName)) {
            throw 'Archive contains an undeclared or duplicate file'
        }
        $seen[$entry.FullName] = $true
        $record = $expected[$entry.FullName]
        if ($null -ne $record) {
            if ($entry.Length -ne $record.size) { throw 'Archive file size does not match manifest' }
            $stream = $entry.Open()
            $sha = [System.Security.Cryptography.SHA256]::Create()
            try {
                $hash = [System.BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '').ToLowerInvariant()
                if ($hash -ne $record.sha256) { throw 'Archive file hash does not match manifest' }
            } finally { $sha.Dispose(); $stream.Dispose() }
        } else {
            $stream = $entry.Open()
            $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8)
            try {
                $actualManifest = $reader.ReadToEnd()
                $expectedManifest = [System.IO.File]::ReadAllText($manifestPath, [System.Text.Encoding]::UTF8)
                if ($actualManifest -cne $expectedManifest) { throw 'Archive manifest differs from staging' }
            } finally { $reader.Dispose() }
        }
    }
    if ($seen.Count -ne $expected.Count) { throw 'Archive is missing declared files' }
} finally { $zip.Dispose() }
Write-Output 'Portable ZIP content and SHA-256 hashes verified'
