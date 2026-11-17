# SpotLite PowerShell Launcher
if (Test-Path "SpotLite.jar") {
    java -jar "SpotLite.jar" $args
} elseif (Test-Path "target\classes\com\spotlite\Main.class") {
    java -cp "target\classes" com.spotlite.Main $args
} else {
    Write-Host "[SpotLite] File compilati non trovati. Avvio compilazione..." -ForegroundColor Yellow
    cmd /c build.bat
    if (Test-Path "SpotLite.jar") {
        java -jar "SpotLite.jar" $args
    } else {
        java -cp "target\classes" com.spotlite.Main $args
    }
}
