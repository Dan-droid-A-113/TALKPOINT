@echo off
rem Talkpoint link: lets the paired phone ask this computer to do something. See README.md
cd /d "%~dp0"
set PY=..\..\skydive rep\.venv\Scripts\python.exe
if not exist "%PY%" set PY=python
"%PY%" -X utf8 link.py %*
if errorlevel 1 pause
