; The standalone hammer.exe: one file that holds the whole app and runs without being installed.
; The first start of each build unpacks it to %LOCALAPPDATA%\Hammer\standalone; later starts go straight
; to the app there, which keeps them fast and gives the `hammer` terminal command a path that lasts.
;
; Defines: APP_IMAGE, OUTPUT, ICON, VERSION

Unicode true
!include "FileFunc.nsh"
!include "LogicLib.nsh"

!define /date BUILD "${VERSION} %Y%m%d%H%M%S"
!define HOME "$LOCALAPPDATA\Hammer\standalone"

Name "Hammer"
Caption "Hammer"
OutFile "${OUTPUT}"
Icon "${ICON}"
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Hammer"
VIAddVersionKey "FileDescription" "Hammer"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "CompanyName" "Dark Rock Studios"
VIAddVersionKey "LegalCopyright" "Dark Rock Studios"
RequestExecutionLevel user
SetCompressor /SOLID lzma
; The check reads the whole file on every start.
CRCCheck off
; A skipped file would leave a broken app that every later start takes for a complete one.
AllowSkipFiles off
ShowInstDetails nevershow
AutoCloseWindow true
BrandingText " "
SubCaption 3 ": getting ready"
Page instfiles

Var Unpacked
Var StartedIn

Function .onInit
	System::Call 'kernel32::GetCurrentDirectory(i ${NSIS_MAX_STRLEN}, t .r0)'
	StrCpy $StartedIn $0
	; A second start during the first unpacking waits for it. Windows releases the mutex on exit.
	System::Call 'kernel32::CreateMutex(p 0, i 0, t "HammerStandaloneUnpack") p .r1'
	System::Call 'kernel32::WaitForSingleObject(p r1, i -1)'
	ClearErrors
	FileOpen $0 "${HOME}\app\build.txt" r
	${IfNot} ${Errors}
		FileRead $0 $Unpacked
		FileClose $0
	${EndIf}
	${If} $Unpacked == "${BUILD}"
		SetSilent silent
	${EndIf}
FunctionEnd

; Windows refuses to rename the folder of a running program.
Function SetOldAppAside
	${If} ${FileExists} "${HOME}\app\*.*"
		ClearErrors
		Rename "${HOME}\app" "${HOME}\old"
		${If} ${Errors}
			MessageBox MB_OK|MB_ICONEXCLAMATION "Another version of Hammer is running. Close it, then open this one again."
			SetErrorLevel 1
			Quit
		${EndIf}
	${EndIf}
FunctionEnd

Section
	${If} $Unpacked != "${BUILD}"
		RMDir /r "${HOME}\unpacking"
		; Puts the old app back if the last swap was cut short; fails harmlessly when there is an app.
		Rename "${HOME}\old" "${HOME}\app"
		RMDir /r "${HOME}\old"
		; Finds a running app before the long unpacking rather than after it.
		Call SetOldAppAside
		Rename "${HOME}\old" "${HOME}\app"

		ClearErrors
		SetOutPath "${HOME}\unpacking"
		File /r "${APP_IMAGE}\*"
		FileOpen $0 "${HOME}\unpacking\build.txt" w
		FileWrite $0 "${BUILD}"
		FileClose $0
		SetOutPath $StartedIn
		${IfNot} ${Errors}
			Call SetOldAppAside
			Rename "${HOME}\unpacking" "${HOME}\app"
		${Else}
			; Reading the error flag cleared it.
			SetErrors
		${EndIf}
		${If} ${Errors}
			Rename "${HOME}\old" "${HOME}\app"
			MessageBox MB_OK|MB_ICONSTOP "Hammer could not be unpacked to ${HOME}. Check that the disk has space, then try again."
			SetErrorLevel 1
			Quit
		${EndIf}
		RMDir /r "${HOME}\old"
	${EndIf}

	${GetParameters} $0
	Exec '"${HOME}\app\hammer.exe" $0'
SectionEnd
