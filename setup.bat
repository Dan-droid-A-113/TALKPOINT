@echo off
cd /d "%~dp0"
if not exist .venv (py -m venv .venv || python -m venv .venv)
call .venv\Scripts\activate.bat
python -m pip install --upgrade pip
pip install -r requirements.txt
echo.
choice /M "Use your NVIDIA GPU for faster, more accurate speech (about 1 GB extra download)"
if errorlevel 2 goto models
pip install nvidia-cublas-cu12 "nvidia-cudnn-cu12==9.*"
:models
python -c "import voice_mouse; voice_mouse.prepare()"
echo.
echo Setup done. Double-click run.bat to start.
pause
