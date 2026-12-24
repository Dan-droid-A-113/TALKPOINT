@echo off
cd /d "%~dp0"
if not exist .venv (py -m venv .venv || python -m venv .venv)
set "PY=.venv\Scripts\python.exe"
%PY% -m pip install --upgrade pip
%PY% -m pip install -r requirements.txt
echo.
choice /M "Use your NVIDIA GPU for faster, more accurate speech (about 1 GB extra download)"
if errorlevel 2 goto models
%PY% -m pip install nvidia-cublas-cu12 "nvidia-cudnn-cu12==9.*"
:models
%PY% -c "import voice_mouse; voice_mouse.prepare()"
echo.
echo Setup done. Double-click run.bat to start.
pause
