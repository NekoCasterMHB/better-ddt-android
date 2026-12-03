@echo off
REM  NativeBridge ANEacompc(SWC) -> javac(jar) -> adt(-target ane)
setlocal
call "%~dp0env.bat"

set ANE=%~dp0..\app\android\NativeBridge
set OUT=%ANE%\build
set FRE_JAR=%AIR_SDK%\lib\android\FlashRuntimeExtensions.jar
set ANDROID_JAR=%ENV%\android\platforms\android-34\android.jar

if not exist "%OUT%" mkdir "%OUT%"
if not exist "%OUT%\as3" mkdir "%OUT%\as3"
if not exist "%OUT%\classes" mkdir "%OUT%\classes"

echo [1/4] acompc  AS3  SWC...
call "%AIR_SDK%\bin\acompc.bat" ^
  -source-path %ANE%\as3 ^
  -output "%OUT%\NativeBridge.swc" ^
  -include-classes com.betterddt.mobile.nativebridge.NativeBridgeLib || goto :fail

echo [2/4] javac ...
javac -source 11 -target 11 ^
  -bootclasspath "%ANDROID_JAR%" ^
  -classpath "%FRE_JAR%" ^
  -d "%OUT%\classes" ^
  "%ANE%\src\com\betterddt\mobile\nativebridge\*.java" || goto :fail

echo [3/4]  jar...
jar cf "%OUT%\libNativeBridge.jar" -C "%OUT%\classes" . || goto :fail

echo [4/4] adt  ANE...
call "%AIR_SDK%\bin\adt.bat" -package ^
  -target ane "%OUT%\NativeBridge.ane" "%ANE%\extension.xml" ^
  -swc "%OUT%\NativeBridge.swc" ^
  -platform Android-ARM -C "%OUT%" libNativeBridge.jar ^
  -platform Android-x86 -C "%OUT%" libNativeBridge.jar ^
  -platform Android-Aarch64 -C "%OUT%" libNativeBridge.jar || goto :fail

echo DONE
exit /b 0
:fail
echo BUILD-FAILED
exit /b 1
