@echo off
setlocal

echo ========================================================
echo   Compilazione SpotLite Desktop (Gradle fatJar)
echo ========================================================
echo Il wrapper Gradle scarica automaticamente Gradle; e' richiesto un JDK 25
echo (vedi gradle\gradle-daemon-jvm.properties). Il JAR prodotto gira su Java 17+.
echo.

call "%~dp0gradlew.bat" fatJar
if errorlevel 1 (
    echo [ERRORE] Compilazione fallita. Verifica gli errori sopra.
    exit /b 1
)

rem Il fat JAR include Log4j e il motore librespot (estratto al primo avvio)
for %%F in ("%~dp0build\dist\SpotLite-*.jar") do copy /y "%%F" "%~dp0SpotLite.jar" >nul

if exist "%~dp0SpotLite.jar" (
    echo.
    echo ========================================================
    echo   [SUCCESSO] Eseguibile generato: SpotLite.jar
    echo   Per avviare l'applicazione esegui: run.bat
    echo ========================================================
) else (
    echo [ERRORE] JAR non trovato in build\dist.
    exit /b 1
)
