@echo off
cd /d "%~dp0"
call .venv\Scripts\activate.bat
python voice_mouse.py
pause
