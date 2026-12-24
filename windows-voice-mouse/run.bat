@echo off
cd /d "%~dp0"
if not exist .venv\Scripts\python.exe (echo Double-click setup.bat first. & pause & exit /b 1)
.venv\Scripts\python.exe voice_mouse.py
pause
