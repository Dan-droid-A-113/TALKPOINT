@echo off
rem Builds Talkpoint.apk. Needs Android Studio installed once (it brings Java and the Android SDK).
cd /d "%~dp0"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not defined JAVA_HOME if exist "%ProgramFiles%\Android\Android Studio\jbr" set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"
> local.properties echo sdk.dir=%ANDROID_HOME:\=\\%
call gradlew.bat assembleRelease
if errorlevel 1 (echo. & echo Build failed. See the messages above. & pause & exit /b 1)
copy /y app\build\outputs\apk\release\app-release.apk Talkpoint.apk >nul
echo. & echo Built Talkpoint.apk in this folder. Copy it to the phone and open it to install.
pause
