@echo off
setlocal enabledelayedexpansion

echo ========================================================
echo   Compilazione SpotLite Java (Java 17 / 21 / 25)
echo ========================================================

rem Trova comando jar.exe
set "JAR_CMD=jar"
where jar >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    if defined JAVA_HOME (
        if exist "%JAVA_HOME%\bin\jar.exe" set "JAR_CMD=%JAVA_HOME%\bin\jar.exe"
    )
)
if "!JAR_CMD!"=="jar" (
    where jar >nul 2>&1
    if %ERRORLEVEL% NEQ 0 (
        for /d %%D in ("C:\Program Files\Java\jdk*") do (
            if exist "%%D\bin\jar.exe" set "JAR_CMD=%%D\bin\jar.exe"
        )
    )
)

rem Pulisci e ricrea cartelle di output per garantire compilazione pulita
if exist "target\classes" rd /s /q "target\classes"
mkdir "target\classes"

echo Raccolta file sorgente...
dir /s /b "src\main\java\*.java" > "target\sources.txt"

rem Definizione classpath per la compilazione con Log4j
set "CP=lib/*"

echo Compilazione con javac (classpath: %CP%)...
javac -encoding UTF-8 -cp "%CP%" -d "target\classes" @"target\sources.txt"

if %ERRORLEVEL% NEQ 0 (
    echo [ERRORE] Compilazione fallita. Verifica gli errori sopra.
    exit /b %ERRORLEVEL%
)

rem Copia configurazione e risorse (log4j2.xml, asset, ecc.)
if exist "src\main\resources" (
    echo Copia risorse in target\classes...
    xcopy /s /y /q "src\main\resources\*" "target\classes\" >nul 2>&1
)

rem Estrazione dipendenze Log4j per generare un Fat JAR autonomo
if exist "lib\log4j*.jar" (
    echo Inclusione dipendenze Log4j nel pacchetto...
    pushd "target\classes"
    for %%j in (..\..\lib\log4j*.jar) do (
        "!JAR_CMD!" -xf "%%j"
    )
    rem Rimuove eventuali firme digitali di terze parti e module-info per evitare conflitti JPMS
    if exist "META-INF\*.SF" del /q "META-INF\*.SF" >nul 2>&1
    if exist "META-INF\*.DSA" del /q "META-INF\*.DSA" >nul 2>&1
    if exist "META-INF\*.RSA" del /q "META-INF\*.RSA" >nul 2>&1
    if exist "module-info.class" del /q "module-info.class" >nul 2>&1
    popd
)

echo Creazione archivio eseguibile SpotLite.jar con !JAR_CMD!...
"!JAR_CMD!" --create --file "SpotLite.jar" --main-class com.spotlite.Main -C "target\classes" .

if %ERRORLEVEL% EQU 0 (
    echo.
    echo ========================================================
    echo   [SUCCESSO] Compilazione completata con successo!
    echo   Eseguibile generato: SpotLite.jar
    echo   Per avviare l'applicazione esegui: run.bat
    echo ========================================================
) else (
    echo [AVVISO] jar.exe non trovato in PATH. Creazione JAR saltata.
    echo Puoi comunque avviare direttamente l'applicazione con:
    echo   java -cp "target\classes;lib/*" com.spotlite.Main
)
