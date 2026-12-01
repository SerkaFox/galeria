# Builds the APK with the shared toolchain in C:\work and installs it if a phone is attached.
$ErrorActionPreference = 'Stop'
$work = 'C:\work'
$env:JAVA_HOME = Join-Path $work 'toolchain\jdk-17.0.20.1+1'
$env:ANDROID_SDK_ROOT = Join-Path $work 'toolchain\android-sdk'
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
$env:GRADLE_USER_HOME = Join-Path $work '.gradle'
$env:TEMP = Join-Path $work 'tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null
& (Join-Path $work 'toolchain\gradle-8.13\bin\gradle.bat') --no-daemon -p $PSScriptRoot :app:assembleDebug
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$adb = Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe'
& $adb install -r (Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk')
exit $LASTEXITCODE
