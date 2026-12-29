# Збирає APK для встановлення: res\DTEK.apk (release, підписаний ключем keystore\dtek-release.jks).
# Інструменти (JDK 17, Android SDK) — у D:\android_toolchain; інший шлях можна задати змінною DTEK_TOOLCHAIN.
$ErrorActionPreference = "Stop"
$tc = if ($env:DTEK_TOOLCHAIN) { $env:DTEK_TOOLCHAIN } else { "D:\android_toolchain" }
$env:JAVA_HOME = (Get-ChildItem $tc -Directory -Filter "jdk-17*" | Select-Object -First 1).FullName
$env:ANDROID_HOME = Join-Path $tc "sdk"
Set-Location $PSScriptRoot
if (-not (Test-Path keystore.properties)) { throw "keystore.properties not found: release APK cannot be signed" }
.\gradlew.bat --no-daemon testDebugUnitTest assembleRelease
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force res | Out-Null
# AGP при minSdk 26 пропускає підпис v1, а установник MIUI без нього може відмовити: переподписати v1+v2+v3
$p = @{}; Get-Content keystore.properties | ForEach-Object { $k, $v = $_ -split '=', 2; if ($v) { $p[$k.Trim()] = $v.Trim() } }
$signer = Get-ChildItem (Join-Path $env:ANDROID_HOME "build-tools") -Directory | Sort-Object Name | Select-Object -Last 1
& (Join-Path $signer.FullName "apksigner.bat") sign --ks $p.storeFile --ks-key-alias $p.keyAlias `
    --ks-pass "pass:$($p.storePassword)" --key-pass "pass:$($p.keyPassword)" `
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
    --out res\DTEK.apk app\build\outputs\apk\release\app-release.apk
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
Remove-Item res\DTEK.apk.idsig -ErrorAction SilentlyContinue
# для самооновлення: сервер віддає цей номер у /api/version (викладати на сервер разом з DTEK.apk)
$gradle = Get-Content app\build.gradle.kts -Raw -Encoding UTF8
$code = [regex]::Match($gradle, 'versionCode = (\d+)').Groups[1].Value
$name = [regex]::Match($gradle, 'versionName = "([^"]+)"').Groups[1].Value
[IO.File]::WriteAllText("$PSScriptRoot\res\version.json", "{`"version_code`": $code, `"version_name`": `"$name`"}")
Write-Host "APK: $PSScriptRoot\res\DTEK.apk"
