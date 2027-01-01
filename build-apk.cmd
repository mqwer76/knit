@echo off
rem One-click debug APK build for the knit fork (Windows).
rem Output: app\build\outputs\apk\debug\app-debug.apk ; full log: build-user.log
setlocal
cd /d "%~dp0"
set "JAVA_HOME=%~dp0..\knit-runtime\jdk-21.0.13.1+2"
set "ANDROID_HOME=%~dp0..\knit-runtime\android-sdk"
set "GRADLE=%~dp0..\knit-runtime\tools\gradle-9.9.3\bin\gradle.bat"
set "MIRROR="
if exist "%USERPROFILE%\.gradle\init-mirror.gradle.kts" set "MIRROR=--init-script %USERPROFILE%\.gradle\init-mirror.gradle.kts"
echo === gradle :app:assembleDebug ===
call "%GRADLE%" %MIRROR% :app:assembleDebug --console=plain %* > build-user.log 2>&1
set "RC=%ERRORLEVEL%"
echo exit=%RC%
if exist "app\build\outputs\apk\debug\app-debug.apk" (
  echo [OK] APK: app\build\outputs\apk\debug\app-debug.apk
) else (
  echo [FAIL] see build-user.log
)
exit /b %RC%
