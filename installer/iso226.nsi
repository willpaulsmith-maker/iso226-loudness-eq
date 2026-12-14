; ISO 226 Loudness Compensation - Windows installer (NSIS 3, Unicode)
; Build: installer/build_installer.sh (makensis on Linux, or makensis.exe on Windows)
; Installs the control program to Program Files with Start menu shortcuts and an entry in
; Settings > Apps. The filter driver itself is still attached from the program (Attach).
; An upgrade replaces an attached driver straight away (--update-driver); uninstalling first
; detaches the driver from every device and restores their settings (--uninstall).

Unicode true
!include "MUI2.nsh"
!include "x64.nsh"

!ifndef VERSION
  !define VERSION "26"
!endif
!define APPNAME "ISO 226 Loudness Compensation"
!define EXE "ISO226Loudness.exe"
!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\ISO226Loudness"

Name "${APPNAME}"
OutFile "..\bin\ISO226Loudness-Setup-v${VERSION}.exe"
InstallDir "$PROGRAMFILES64\ISO 226 Loudness"
InstallDirRegKey HKLM "${UNINST_KEY}" "InstallLocation"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
BrandingText "${APPNAME} v${VERSION}"
VIProductVersion "${VERSION}.0.0.0"
VIAddVersionKey "ProductName" "${APPNAME}"
VIAddVersionKey "FileDescription" "${APPNAME} setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" ""

!define MUI_ICON "../apo/iso226.ico"
!define MUI_UNICON "../apo/iso226.ico"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TEXT "This installs the ISO 226 loudness compensation program and adds it to the Start menu.$\r$\n$\r$\nAfter installing, open it, tick your playback devices and press Attach to add the filter to them.$\r$\n$\r$\nIf the filter is already attached from an earlier version, it is updated, and Windows Audio restarts briefly (sound drops for a few seconds).$\r$\n$\r$\nThe program then opens without asking for administrator rights; Windows asks only when you press Attach or Uninstall."
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_FUNCTION RunAsUser
!define MUI_FINISHPAGE_RUN_TEXT "Open ISO 226 Loudness now"
!define MUI_FINISHPAGE_SHOWREADME "$INSTDIR\ISO226_Loudness_User_Manual.pdf"
!define MUI_FINISHPAGE_SHOWREADME_TEXT "Open the user manual"
!define MUI_FINISHPAGE_SHOWREADME_NOTCHECKED

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; The installer runs as administrator; the program shouldn't (it asks only when it needs to), so it
; is started through Explorer, which runs it as the signed-in user.
Function RunAsUser
  Exec '"$WINDIR\explorer.exe" "$INSTDIR\${EXE}"'
FunctionEnd

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "${APPNAME} needs 64-bit Windows 10 or 11."
    Abort
  ${EndIf}
  SetRegView 64
  SetShellVarContext all   ; Program Files install: shortcuts for every user
FunctionEnd

Function un.onInit
  SetRegView 64
  SetShellVarContext all
FunctionEnd

Section "ISO 226 Loudness (required)" SecMain
  SectionIn RO
  SetOutPath "$INSTDIR"
  File "..\apo\${EXE}"
  File "..\docs\ISO226_Loudness_User_Manual.pdf"
  WriteUninstaller "$INSTDIR\Uninstall.exe"

  CreateDirectory "$SMPROGRAMS\ISO 226 Loudness"
  CreateShortcut "$SMPROGRAMS\ISO 226 Loudness\ISO 226 Loudness.lnk" "$INSTDIR\${EXE}"
  CreateShortcut "$SMPROGRAMS\ISO 226 Loudness\User Manual.lnk" "$INSTDIR\ISO226_Loudness_User_Manual.pdf"
  CreateShortcut "$SMPROGRAMS\ISO 226 Loudness\Uninstall ISO 226 Loudness.lnk" "$INSTDIR\Uninstall.exe"

  WriteRegStr HKLM "${UNINST_KEY}" "DisplayName" "${APPNAME}"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKLM "${UNINST_KEY}" "DisplayIcon" "$INSTDIR\${EXE}"
  WriteRegStr HKLM "${UNINST_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${UNINST_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${UNINST_KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoRepair" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "EstimatedSize" 2600

  ; lets the program save its slider settings without asking for administrator rights, and gives an
  ; attached driver from any earlier version (installer or the portable exe) this version's driver
  DetailPrint "Updating the filter driver if it is attached..."
  ExecWait '"$INSTDIR\${EXE}" --update-driver' $0
  ${If} $0 != 0
    DetailPrint "The driver couldn't be updated; open the program and press Attach again."
  ${EndIf}
SectionEnd

Section /o "Desktop shortcut" SecDesktop
  CreateShortcut "$DESKTOP\ISO 226 Loudness.lnk" "$INSTDIR\${EXE}"
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecMain} "The control program and its user manual."
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesktop} "A shortcut on the desktop."
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Section "Uninstall"
  ; detach the filter from every device and restore their settings before the program goes
  DetailPrint "Removing the filter from all devices (Windows Audio restarts briefly)..."
  ExecWait '"$INSTDIR\${EXE}" --uninstall'
  Delete "$INSTDIR\${EXE}"
  Delete "$INSTDIR\ISO226_Loudness_User_Manual.pdf"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\ISO 226 Loudness\*.lnk"
  RMDir "$SMPROGRAMS\ISO 226 Loudness"
  Delete "$DESKTOP\ISO 226 Loudness.lnk"
  DeleteRegKey HKLM "${UNINST_KEY}"
  ; the slider settings (HKLM\SOFTWARE\ISO226APO) stay, so a reinstall starts where you left off
SectionEnd
