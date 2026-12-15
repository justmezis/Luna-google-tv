<#
.SYNOPSIS
  Buduje podpisany APK Luna TV i przygotowuje pliki wydania (dist/).

.EXAMPLE
  .\build.ps1                       # buduje biezaca wersje
  .\build.ps1 -VersionName 1.1.0    # podbija versionCode o 1 i ustawia nazwe wersji
  .\build.ps1 -Debug                # build debug (pl.lunatv.debug), bez podpisu wydania
#>
param(
    [string]$VersionName,
    [switch]$Debug
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Set-Location $root

if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'

# --- klucz podpisu (tworzony raz; BEZ NIEGO NIE DA SIE WYDAC AKTUALIZACJI) ---
$ksProps = Join-Path $root 'keystore.properties'
if (-not (Test-Path $ksProps)) {
    Write-Host 'Tworze nowy klucz podpisu w keystore\release.jks ...'
    New-Item -ItemType Directory -Force (Join-Path $root 'keystore') | Out-Null
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pass = [Convert]::ToBase64String($bytes) -replace '[+/=]', 'x'
    & $keytool -genkeypair -v -keystore (Join-Path $root 'keystore\release.jks') -alias lunatv `
        -keyalg RSA -keysize 4096 -validity 36500 -storepass $pass -keypass $pass `
        -dname 'CN=Luna TV, O=Personal, C=PL' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool nie powiodl sie' }
    @"
storeFile=keystore/release.jks
storePassword=$pass
keyAlias=lunatv
keyPassword=$pass
"@ | Set-Content -Encoding ASCII $ksProps
    Write-Warning 'Zrob kopie zapasowa folderu keystore\ i pliku keystore.properties!'
}

# --- wersja ---
$gp = Join-Path $root 'gradle.properties'
$text = Get-Content $gp -Raw
$code = [int]([regex]::Match($text, 'lunatv\.versionCode=(\d+)').Groups[1].Value)
$name = [regex]::Match($text, 'lunatv\.versionName=(.+)').Groups[1].Value.Trim()
if ($VersionName) {
    $code++
    $name = $VersionName
    $text = $text -replace 'lunatv\.versionCode=\d+', "lunatv.versionCode=$code"
    $text = $text -replace 'lunatv\.versionName=.+', "lunatv.versionName=$name"
    Set-Content -NoNewline -Encoding UTF8 $gp $text
}
Write-Host "Wersja: $name (versionCode $code)"

# --- build ---
$task = if ($Debug) { 'assembleDebug' } else { 'assembleRelease' }
& (Join-Path $root 'gradlew.bat') $task --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle $task nie powiodl sie" }

if ($Debug) {
    $apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
    Write-Host "Gotowe: $apk"
    return
}

# --- pliki wydania ---
$src = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$dist = Join-Path $root "dist\$name"
New-Item -ItemType Directory -Force $dist | Out-Null
$apkName = "luna-tv-$name.apk"
Copy-Item $src (Join-Path $dist $apkName) -Force
$sha = (Get-FileHash -Algorithm SHA256 (Join-Path $dist $apkName)).Hash.ToLower()
[ordered]@{ versionCode = $code; versionName = $name; apk = $apkName; sha256 = $sha } |
    ConvertTo-Json | Set-Content -Encoding ASCII (Join-Path $dist 'update.json')

Write-Host ''
Write-Host "Gotowe: $dist"
Write-Host "  $apkName"
Write-Host '  update.json'
Write-Host "Wydanie na GitHubie: utworz release z tagiem v$name i dolacz oba pliki."
