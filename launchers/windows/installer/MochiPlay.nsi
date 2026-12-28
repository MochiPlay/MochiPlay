; MochiPlay Windows x64 NSIS Installer
; Dual-mode (per-user non-admin / all-users admin), defaulting to Current User.

Unicode true
SetCompressor /SOLID lzma

!ifndef APP_NAME
  !define APP_NAME "MochiPlay"
!endif
!ifndef APP_DIR_NAME
  !define APP_DIR_NAME "MochiPlay"
!endif
!ifndef APP_VERSION
  !define APP_VERSION "0.1.0"
!endif
!ifndef VI_VERSION
  !define VI_VERSION "0.1.0.0"
!endif
!ifndef APP_PUBLISHER
  !define APP_PUBLISHER "MochiPlay"
!endif
!ifndef APP_URL
  !define APP_URL "https://github.com/MochiPlay/MochiPlay"
!endif
!ifndef SOURCE_DIR
  !define SOURCE_DIR "..\build\windows-native-package"
!endif
!ifndef OUT_FILE
  !define OUT_FILE "..\..\..\build\distributions\MochiPlay-Windows-x64-Setup.exe"
!endif
!ifndef ICON_FILE
  !define ICON_FILE "..\..\desktop\src\main\icons\MochiPlay.ico"
!endif

!define REG_APP_KEY "Software\MochiPlay"
!define REG_UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\MochiPlay"

; MultiUser configuration (supports both non-admin CurrentUser and admin AllUsers)
!define MULTIUSER_EXECUTIONLEVEL Highest
!define MULTIUSER_MUI
!define MULTIUSER_INSTALLMODE_COMMANDLINE
!define MULTIUSER_INSTALLMODE_DEFAULT_CURRENTUSER
!define MULTIUSER_INSTALLMODE_DEFAULT_REGISTRY_KEY "${REG_APP_KEY}"
!define MULTIUSER_INSTALLMODE_DEFAULT_REGISTRY_VALUENAME "InstallMode"
!define MULTIUSER_INSTALLMODE_INSTDIR "${APP_DIR_NAME}"
!define MULTIUSER_INSTALLMODE_INSTDIR_REGISTRY_KEY "${REG_APP_KEY}"
!define MULTIUSER_INSTALLMODE_INSTDIR_REGISTRY_VALUE "InstallDir"
!define MULTIUSER_INSTALLMODE_FUNCTION OnInstallModeChanged
!define MULTIUSER_USE_PROGRAMFILES64

!include "MultiUser.nsh"
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"

Name "${APP_NAME} ${APP_VERSION}"
OutFile "${OUT_FILE}"
InstallDir "$LOCALAPPDATA\Programs\${APP_DIR_NAME}"
BrandingText "${APP_NAME} ${APP_VERSION}"
ShowInstDetails show
ShowUninstDetails show

VIProductVersion "${VI_VERSION}"
VIAddVersionKey "ProductName" "${APP_NAME}"
VIAddVersionKey "ProductVersion" "${APP_VERSION}"
VIAddVersionKey "CompanyName" "${APP_PUBLISHER}"
VIAddVersionKey "FileDescription" "${APP_NAME} Installer"
VIAddVersionKey "FileVersion" "${APP_VERSION}"
VIAddVersionKey "LegalCopyright" "${APP_PUBLISHER}"

; MUI2 settings
!define MUI_ICON "${ICON_FILE}"
!define MUI_UNICON "${ICON_FILE}"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\MochiPlay.exe"
!define MUI_FINISHPAGE_RUN_TEXT "$(LaunchApp)"

; Installer pages
!insertmacro MUI_PAGE_WELCOME
!insertmacro MULTIUSER_PAGE_INSTALLMODE
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

; Uninstaller pages
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

; Languages (auto-matched to Windows UI language)
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "SimpChinese"
!insertmacro MUI_LANGUAGE "TradChinese"

; Localized strings
LangString SecCoreName ${LANG_ENGLISH} "MochiPlay (required)"
LangString SecCoreName ${LANG_SIMPCHINESE} "MochiPlay（必选）"
LangString SecCoreName ${LANG_TRADCHINESE} "MochiPlay（必選）"

LangString SecCoreDesc ${LANG_ENGLISH} "Install MochiPlay and required media libraries."
LangString SecCoreDesc ${LANG_SIMPCHINESE} "安装 MochiPlay 主程序与必需的媒体库。"
LangString SecCoreDesc ${LANG_TRADCHINESE} "安裝 MochiPlay 主程式與必需的媒體庫。"

LangString SecDesktopName ${LANG_ENGLISH} "Desktop shortcut"
LangString SecDesktopName ${LANG_SIMPCHINESE} "创建桌面快捷方式"
LangString SecDesktopName ${LANG_TRADCHINESE} "建立桌面捷徑"

LangString SecDesktopDesc ${LANG_ENGLISH} "Create a shortcut on the desktop."
LangString SecDesktopDesc ${LANG_SIMPCHINESE} "在桌面创建 MochiPlay 快捷方式。"
LangString SecDesktopDesc ${LANG_TRADCHINESE} "在桌面建立 MochiPlay 捷徑。"

LangString LaunchApp ${LANG_ENGLISH} "Launch MochiPlay"
LangString LaunchApp ${LANG_SIMPCHINESE} "立即启动 MochiPlay"
LangString LaunchApp ${LANG_TRADCHINESE} "立即啟動 MochiPlay"

LangString ErrNot64Bit ${LANG_ENGLISH} "MochiPlay requires 64-bit Windows."
LangString ErrNot64Bit ${LANG_SIMPCHINESE} "MochiPlay 仅支持 64 位 Windows 系统。"
LangString ErrNot64Bit ${LANG_TRADCHINESE} "MochiPlay 僅支援 64 位元 Windows 系統。"

LangString UninstallShortcut ${LANG_ENGLISH} "Uninstall MochiPlay"
LangString UninstallShortcut ${LANG_SIMPCHINESE} "卸载 MochiPlay"
LangString UninstallShortcut ${LANG_TRADCHINESE} "解除安裝 MochiPlay"

Function OnInstallModeChanged
  ReadRegStr $0 SHCTX "${REG_APP_KEY}" "InstallDir"
  ${If} $0 != ""
    StrCpy $INSTDIR $0
  ${ElseIf} $MultiUser.InstallMode == "AllUsers"
    StrCpy $INSTDIR "$PROGRAMFILES64\${APP_DIR_NAME}"
  ${Else}
    ; Keep per-user install dir separate from app data (%LOCALAPPDATA%\MochiPlay)
    StrCpy $INSTDIR "$LOCALAPPDATA\Programs\${APP_DIR_NAME}"
  ${EndIf}
FunctionEnd

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_OK|MB_ICONSTOP "$(ErrNot64Bit)"
    Abort
  ${EndIf}
  SetRegView 64
  !insertmacro MULTIUSER_INIT
FunctionEnd

Function un.onInit
  SetRegView 64
  !insertmacro MULTIUSER_UNINIT
FunctionEnd

Section "$(SecCoreName)" SecCore
  SectionIn RO
  SetOutPath "$INSTDIR"

  File "${SOURCE_DIR}\*.*"

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  ; Remember install mode and location (SHCTX maps to HKCU or HKLM)
  WriteRegStr SHCTX "${REG_APP_KEY}" "InstallDir" "$INSTDIR"
  WriteRegStr SHCTX "${REG_APP_KEY}" "InstallMode" "$MultiUser.InstallMode"
  WriteRegStr SHCTX "${REG_APP_KEY}" "Version" "${APP_VERSION}"

  ; Apps & Features / Add or Remove Programs entry
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "DisplayName" "${APP_NAME}"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "Publisher" "${APP_PUBLISHER}"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "URLInfoAbout" "${APP_URL}"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\MochiPlay.exe,0"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe" /$MultiUser.InstallMode'
  WriteRegStr SHCTX "${REG_UNINSTALL_KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /$MultiUser.InstallMode /S'
  WriteRegDWORD SHCTX "${REG_UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD SHCTX "${REG_UNINSTALL_KEY}" "NoRepair" 1
!ifdef ESTIMATED_SIZE_KB
  WriteRegDWORD SHCTX "${REG_UNINSTALL_KEY}" "EstimatedSize" ${ESTIMATED_SIZE_KB}
!endif

  ; Start Menu shortcuts (SHCTX shell context managed by MultiUser.nsh)
  CreateDirectory "$SMPROGRAMS\${APP_NAME}"
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk" "$INSTDIR\MochiPlay.exe" "" "$INSTDIR\MochiPlay.exe" 0
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\$(UninstallShortcut).lnk" "$INSTDIR\Uninstall.exe" "/$MultiUser.InstallMode" "$INSTDIR\Uninstall.exe" 0
SectionEnd

Section "$(SecDesktopName)" SecDesktop
  CreateShortcut "$DESKTOP\${APP_NAME}.lnk" "$INSTDIR\MochiPlay.exe" "" "$INSTDIR\MochiPlay.exe" 0
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecCore} "$(SecCoreDesc)"
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesktop} "$(SecDesktopDesc)"
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Section "Uninstall"
  ; Remove shortcuts
  Delete "$DESKTOP\${APP_NAME}.lnk"
  Delete "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk"
  Delete "$SMPROGRAMS\${APP_NAME}\$(UninstallShortcut).lnk"
  RMDir "$SMPROGRAMS\${APP_NAME}"

  ; Remove installed program files only (never wipe user data in %LOCALAPPDATA%\MochiPlay)
  Delete "$INSTDIR\MochiPlay.exe"
  Delete "$INSTDIR\*.dll"
  Delete "$INSTDIR\icudtl.dat"
  Delete "$INSTDIR\data.kres"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"

  ; Remove registry entries
  DeleteRegKey SHCTX "${REG_UNINSTALL_KEY}"
  DeleteRegKey SHCTX "${REG_APP_KEY}"
SectionEnd
