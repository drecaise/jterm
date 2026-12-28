@echo off
rem Builds jterm_msi_ca.dll, the MSI custom action that restores jterm.jar's time after install
rem (see jterm_msi_ca.c). Usage: build.cmd <output dir>
rem Same toolchain lookup and exploit mitigations as native\rdp-helper\build-windows.cmd; the DLL
rem runs inside msiexec, so it gets the same checks (check-hardening.py) as the helper.
setlocal
if "%~1"=="" (echo usage: build.cmd ^<output dir^> & exit /b 2)
set OUT=%~1
for /f "usebackq delims=" %%i in (`"%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set VSPATH=%%i
if not defined VSPATH (echo MSVC not found & exit /b 1)
call "%VSPATH%\VC\Auxiliary\Build\vcvars64.bat" >nul || exit /b 1
if not exist "%OUT%" mkdir "%OUT%" || exit /b 1
cl /nologo /W4 /WX /O2 /GS /guard:cf /sdl /MT /LD /D UNICODE /D _UNICODE ^
   "%~dp0jterm_msi_ca.c" /Fo"%OUT%\\" /Fe"%OUT%\jterm_msi_ca.dll" ^
   /link /DYNAMICBASE /HIGHENTROPYVA /NXCOMPAT /GUARD:CF /CETCOMPAT msi.lib || exit /b 1
del "%OUT%\jterm_msi_ca.exp" "%OUT%\jterm_msi_ca.lib" "%OUT%\jterm_msi_ca.obj" 2>nul
echo built %OUT%\jterm_msi_ca.dll
