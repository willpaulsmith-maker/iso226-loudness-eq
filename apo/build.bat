@echo off
REM Build iso226_apo.dll (x64). Run from "x64 Native Tools Command Prompt for VS"
REM (Visual Studio with "Desktop development with C++" + a Windows 10/11 SDK).
cl /nologo /O2 /EHsc /MT /LD /std:c++17 /DUNICODE /D_UNICODE iso226_apo.cpp pc_vocal.c ^
   /link /DEF:iso226_apo.def /OUT:iso226_apo.dll advapi32.lib ole32.lib uuid.lib
if errorlevel 1 goto :err
echo.
echo Built iso226_apo.dll  - next: powershell -ExecutionPolicy Bypass -File install_apo.ps1 -Action List
exit /b 0
:err
echo Build failed.
exit /b 1
