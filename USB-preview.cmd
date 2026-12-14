@echo off
setlocal
pushd "%~dp0" || exit /b 1
echo Loop Live USB monitor. Enable USB monitor in Settings, connect the phone and tap Start display.
echo Tap Stop display on the phone to finish. Closing this window leaves the camera running.
python -B -u receiver.py --preview
if errorlevel 1 pause
popd
