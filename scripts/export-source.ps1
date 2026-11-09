param([string]$Name = 'system-monitor-source')
$ErrorActionPreference = 'Stop'
if ($Name -notmatch '^[a-zA-Z0-9][a-zA-Z0-9_-]*$') { throw 'Invalid export name.' }
$root = Split-Path $PSScriptRoot -Parent
$dist = Join-Path $root 'dist'
$destination = Join-Path $dist $Name
$archive = Join-Path $dist "$Name.zip"
New-Item -ItemType Directory -Force $dist | Out-Null
if ((Test-Path $destination) -or (Test-Path $archive)) {
    throw "Export already exists. Remove it explicitly or choose another -Name: $Name"
}
New-Item -ItemType Directory -Path $destination | Out-Null

# Explicit allowlist: never copy local configuration, caches, binaries or logs.
$files = @(
    '.gitignore', '.gitattributes', 'pom.xml', 'README.md', 'THIRD_PARTY.md',
    'build.ps1', 'start.bat',
    'config/monitor.example.json', 'config/secrets.example.json', 'config/deployment.example.json',
    'deployment/mcsm.mjs', 'scripts/export-source.ps1'
)
foreach ($relative in $files) {
    $target = Join-Path $destination $relative
    New-Item -ItemType Directory -Force (Split-Path $target -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $root $relative) -Destination $target
}
$sourceFiles = Get-ChildItem (Join-Path $root 'src') -Recurse -File | Where-Object { $_.Extension -in @('.kt', '.xml') }
foreach ($file in $sourceFiles) {
    $relative = $file.FullName.Substring($root.Length + 1)
    $target = Join-Path $destination $relative
    New-Item -ItemType Directory -Force (Split-Path $target -Parent) | Out-Null
    Copy-Item -LiteralPath $file.FullName -Destination $target
}

# Use the .NET ZIP API so dotfiles such as .gitignore are included on Windows.
Add-Type -AssemblyName System.IO.Compression.FileSystem
Add-Type -AssemblyName System.IO.Compression
$zip = [IO.Compression.ZipFile]::Open($archive, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($file in Get-ChildItem $destination -Recurse -File -Force) {
        $entry = $file.FullName.Substring($destination.Length + 1).Replace('\', '/')
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $file.FullName, $entry) | Out-Null
    }
} finally { $zip.Dispose() }
$count = @(Get-ChildItem $destination -Recurse -File -Force).Count
Write-Output "Exported $count files to $destination"
Write-Output "Archive: $archive"
Write-Output "SHA256: $((Get-FileHash $archive -Algorithm SHA256).Hash)"
