@echo off
rem Moddy: Play with Friends, for Windows: double-click to open the window. It starts moddy-friends.jar (next to this
rem file) on a Java this computer already has, and never downloads one. It looks, in this order, for Java 21 or newer:
rem   1. the official Minecraft Launcher's own Javas (its runtime\java-runtime-* folders: the usual launcher, the
rem      Microsoft Store one, and the old installer's);
rem   2. Prism Launcher's, CurseForge's and the Modrinth App's Javas;
rem   3. JAVA_HOME, then the PATH.
rem With none, it says so and points to the terminal installer (install.ps1), which needs no Java.
rem   "Moddy Friends.cmd" join <code>    runs a command of the jar instead of the window
rem   set MODDY_FRIENDS_WHICH_JAVA=1     prints the Java it would use, and stops
setlocal EnableExtensions EnableDelayedExpansion
set "HERE=%~dp0"
set "JAR=%HERE%moddy-friends.jar"
set "NEED=21"
set "FOUND="
set "WHERE="

call :search "%APPDATA%\.minecraft\runtime" "the Minecraft Launcher"
call :search "%LOCALAPPDATA%\Packages\Microsoft.4297127D64EC6_8wekyb3d8bbwe\LocalCache\Local\runtime" "the Minecraft Launcher (Microsoft Store)"
call :search "%ProgramFiles(x86)%\Minecraft Launcher\runtime" "the Minecraft Launcher"
call :search "%APPDATA%\PrismLauncher\java" "Prism Launcher"
call :search "%USERPROFILE%\curseforge\minecraft\Install\runtime" "CurseForge"
call :search "%APPDATA%\com.modrinth.theseus\meta\java_versions" "the Modrinth App"
if not defined FOUND if defined JAVA_HOME call :try "%JAVA_HOME%" "JAVA_HOME"
if not defined FOUND (
    for /f "delims=" %%J in ('where java.exe 2^>nul') do call :trypath "%%~fJ"
)
if not defined FOUND (
    echo Moddy: Play with Friends needs Java %NEED% or newer to open its window, and none was found.
    echo Opening the Minecraft Launcher once installs one; then run this again.
    if exist "%HERE%install.ps1" (
        echo Or use the terminal installer, which needs no Java:
        echo   powershell -ExecutionPolicy Bypass -File "%HERE%install.ps1" join ^<code^>
    ) else (
        echo Or use the terminal installer, which needs no Java: see https://github.com/jivinstev/moddy-friends
    )
    if "%~1"=="" pause
    exit /b 1
)
if "%MODDY_FRIENDS_WHICH_JAVA%"=="1" (
    echo !FOUND!\java.exe ^(!WHERE!^)
    exit /b 0
)
if not exist "%JAR%" (
    echo moddy-friends.jar is not next to this file ^(%HERE%^)
    if "%~1"=="" pause
    exit /b 1
)
if "%~1"=="" (
    if exist "!FOUND!\javaw.exe" (
        start "" "!FOUND!\javaw.exe" -jar "%JAR%"
        exit /b 0
    )
)
"!FOUND!\java.exe" -jar "%JAR%" %*
exit /b %ERRORLEVEL%

rem :search DIR LABEL -- the newest Java home with bin\java.exe up to three folders under DIR
:search
if defined FOUND exit /b 0
if not exist "%~1" exit /b 0
set "BEST="
set "BESTM=0"
for /f "delims=" %%E in ('dir /b /s "%~1\java.exe" 2^>nul') do (
    set "B=%%~dpE"
    set "B=!B:~0,-1!"
    for %%H in ("!B!\..") do set "H=%%~fH"
    set "M=0"
    if exist "!H!\release" (
        for /f "tokens=2 delims==" %%V in ('findstr /b "JAVA_VERSION=" "!H!\release"') do set "V=%%~V"
        call :major "!V!"
    )
    if !M! GEQ %NEED% if !M! GTR !BESTM! (
        set "BEST=!B!"
        set "BESTM=!M!"
    )
)
if defined BEST (
    set "FOUND=!BEST!"
    set "WHERE=%~2"
)
exit /b 0

rem :try HOME LABEL -- a Java home, when it is new enough
:try
if defined FOUND exit /b 0
if not exist "%~1\bin\java.exe" exit /b 0
set "M=0"
if exist "%~1\release" (
    for /f "tokens=2 delims==" %%V in ('findstr /b "JAVA_VERSION=" "%~1\release"') do set "V=%%~V"
    call :major "!V!"
)
if !M! GEQ %NEED% (
    set "FOUND=%~1\bin"
    set "WHERE=%~2"
)
exit /b 0

rem :trypath EXE -- a java.exe on the PATH: its home's release file, else what "java -version" says
:trypath
if defined FOUND exit /b 0
set "M=0"
set "V="
for %%H in ("%~dp1..") do set "H=%%~fH"
if exist "!H!\release" (
    for /f "tokens=2 delims==" %%V in ('findstr /b "JAVA_VERSION=" "!H!\release"') do set "V=%%~V"
) else (
    "%~1" -version 2> "%TEMP%\moddy-friends-java-version.txt"
    for /f "tokens=3" %%V in ('findstr /i "version" "%TEMP%\moddy-friends-java-version.txt"') do if not defined V set "V=%%~V"
    del "%TEMP%\moddy-friends-java-version.txt" 2>nul
)
call :major "!V!"
if !M! GEQ %NEED% (
    set "FOUND=%~dp1"
    set "FOUND=!FOUND:~0,-1!"
    set "WHERE=the PATH"
)
exit /b 0

rem :major VERSION -- M = its feature number (21 for 21.0.3, 8 for 1.8.0_51)
:major
set "M=0"
set "T=%~1"
if "%T:~0,2%"=="1." set "T=%T:~2%"
for /f "tokens=1 delims=._-+" %%N in ("%T%") do set "M=%%N"
set /a "M=M+0" 2>nul
exit /b 0
