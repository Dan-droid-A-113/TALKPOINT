@echo off
rem Installs the newest Talkpoint built here on a phone plugged in by USB, and shows the real error if it fails.
rem On the phone first: Settings > About device > tap "Version"/"Build number" 7 times,
rem then Settings > System > Developer options > turn on "USB debugging". Plug in, tap Allow.
cd /d "%~dp0"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not exist "%ADB%" (echo adb not found at %ADB%. Install "Android SDK Platform-Tools" in Android Studio's SDK Manager. & pause & exit /b 1)
set "APK=app\build\outputs\apk\release\app-release.apk"
if not exist "%APK%" set "APK=Talkpoint.apk"
if not exist "%APK%" (echo Nothing is built yet. Double-click build-apk.bat first. & pause & exit /b 1)
"%ADB%" devices
echo.
echo Installing %APK% ...
"%ADB%" install -r "%APK%"
echo.
echo If it failed, the line starting with "Failure [" above is the real reason. Send it to Claude.
pause
