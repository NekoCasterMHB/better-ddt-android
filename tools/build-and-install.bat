@echo off
REM Build AS3 - SWF - APK(with NativeBridge.ane) - install to device
setlocal
call "%~dp0env.bat"

set SRC=%~dp0..\app\src
set OUT=%~dp0..\app\build
set PKG=%~dp0..\app\package
set EXTDIR=%~dp0..\app\android\NativeBridge\ext
set ANE_SWC=%~dp0..\app\android\NativeBridge\build\NativeBridge.swc

if not exist "%OUT%" mkdir "%OUT%"

echo [1/4] amxmlc compile...
call "%AIR_SDK%\bin\amxmlc.bat" ^
  -compiler.source-path=%SRC% ^
  -swf-version=51 ^
  -output="%OUT%\BetterDDTMobile.swf" ^
  "%SRC%\com\betterddt\mobile\Main.as" || goto :fail

echo [2/4] adt package APK (captive runtime, debug sign, extdir)...
call "%AIR_SDK%\bin\adt.bat" -package ^
  -target apk-debug ^
  -storetype PKCS12 -keystore "%KEYSTORE%" -storepass %KS_PASS% ^
  "%OUT%\BetterDDTMobile.apk" "%PKG%\app.xml" -C "%OUT%" BetterDDTMobile.swf config.xml || goto :fail

echo [3/4] adb install...
"%ENV%\android\platform-tools\adb.exe" install -r "%OUT%\BetterDDTMobile.apk" || goto :fail

echo [4/4] launch app...
"%ENV%\android\platform-tools\adb.exe" shell am start -n air.com.betterddt.mobile/.AppEntry || goto :fail

echo DONE
exit /b 0

:fail
echo BUILD-FAILED
exit /b 1
