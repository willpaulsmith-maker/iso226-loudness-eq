@echo off
REM Builds a single-file, auto-elevating ISO226Loudness.exe (needs Python 3.9+ on Windows)
py -m pip install --upgrade pyinstaller || goto :err
py -m PyInstaller --onefile --noconsole --uac-admin --name ISO226Loudness iso226_eq.py || goto :err
echo.
echo Done: dist\ISO226Loudness.exe
pause
exit /b 0
:err
echo Build failed.
pause
exit /b 1
