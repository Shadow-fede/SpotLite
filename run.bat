@echo off
if exist "SpotLite.jar" (
    java -jar "SpotLite.jar" %*
) else if exist "target\classes\com\spotlite\Main.class" (
    java -cp "target\classes;lib/*" com.spotlite.Main %*
) else (
    echo [SpotLite] File compilati non trovati. Avvio compilazione...
    call build.bat
    if exist "SpotLite.jar" (
        java -jar "SpotLite.jar" %*
    ) else (
        java -cp "target\classes;lib/*" com.spotlite.Main %*
    )
)
