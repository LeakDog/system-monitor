param([string]$MavenVersion = '3.9.11')
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
$OutputEncoding = [Console]::OutputEncoding

$localJdk = Join-Path $PSScriptRoot '.tools\jdk-21'
if (Test-Path "$localJdk\bin\java.exe") { $env:JAVA_HOME = $localJdk }
if (!$env:JAVA_HOME) {
    $java = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($java) { $env:JAVA_HOME = Split-Path (Split-Path $java.Source -Parent) -Parent }
}
if (!$env:JAVA_HOME -or !(Test-Path "$env:JAVA_HOME\bin\javac.exe")) {
    throw 'Install JDK 21+ and set JAVA_HOME, or place it in .tools\jdk-21.'
}
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:TEMP = Join-Path $PSScriptRoot '.cache\tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force $env:TEMP, 'logs', '.tools' | Out-Null
$env:MAVEN_OPTS = "-Djava.io.tmpdir=`"$env:TEMP`" -Dfile.encoding=UTF-8"

# Pin Maven and verify the official archive before extracting it.
if ($MavenVersion -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid Maven version.' }
$maven = Join-Path $PSScriptRoot ".tools\apache-maven-$MavenVersion\bin\mvn.cmd"
$legacyMaven = Join-Path $PSScriptRoot ".tools\build\apache-maven-$MavenVersion\bin\mvn.cmd"
if (!(Test-Path $maven) -and (Test-Path $legacyMaven)) { $maven = $legacyMaven }
if (!(Test-Path $maven)) {
    $name = "apache-maven-$MavenVersion-bin.zip"
    $url = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MavenVersion/$name"
    $archive = Join-Path $env:TEMP $name
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $archive
    $checksum = (Invoke-WebRequest -UseBasicParsing -Uri "$url.sha512").Content
    if ($checksum -is [byte[]]) { $checksum = [Text.Encoding]::ASCII.GetString($checksum) }
    $expected = ([regex]::Match([string]$checksum, '(?i)\b[0-9a-f]{128}\b')).Value
    if (!$expected -or (Get-FileHash $archive -Algorithm SHA512).Hash -ne $expected) {
        Remove-Item $archive -Force
        throw 'Maven SHA-512 checksum mismatch.'
    }
    Expand-Archive -Path $archive -DestinationPath '.tools' -Force
    Remove-Item $archive -Force
}
& $maven "-Dmaven.repo.local=$PSScriptRoot\.cache\maven" --batch-mode --no-transfer-progress package | Tee-Object -FilePath 'logs\build.log'
exit $LASTEXITCODE
