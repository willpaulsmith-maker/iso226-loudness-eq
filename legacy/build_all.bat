@echo off
REM One-step build of a single self-contained ISO226Loudness.exe (driver DLL + installer + GUI bundled).
REM Run from "x64 Native Tools Command Prompt for VS" with Python ("py") installed.
where cl >nul 2>&1 || (echo Run this from the "x64 Native Tools Command Prompt for VS". & exit /b 1)
pushd apo
call build.bat
if errorlevel 1 (popd & goto :err)
popd
py -m pip install --upgrade pyinstaller || goto :err
py -m PyInstaller --onefile --noconsole --uac-admin --name ISO226Loudness ^
   --add-data "apo\iso226_apo.dll;." --add-data "apo\install_apo.ps1;." iso226_eq.py || goto :err
echo.
echo Done: dist\ISO226Loudness.exe  (double-click it; it asks for admin, then offers to attach to your devices)
exit /b 0
:err
echo Build failed.
exit /b 1
