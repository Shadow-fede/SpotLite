package com.spotlite.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Impedisce a Windows di spegnere lo schermo o sospendersi (SetThreadExecutionState).
 * La richiesta vive in un piccolo processo PowerShell che resta in attesa sul suo input:
 * termina quando lo si chiude e anche se SpotLite si chiude in modo imprevisto.
 */
public final class ScreenAwake {

    private static final Logger logger = LogManager.getLogger(ScreenAwake.class);
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    // 2147483651 = 0x80000003: ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED
    private static final String SCRIPT = """
            $p = Add-Type -PassThru -Name Power -Namespace SpotLite -MemberDefinition '[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint flags);'
            [void]$p::SetThreadExecutionState([uint32]2147483651)
            [void][Console]::In.ReadLine()
            """;

    private Process process;

    public synchronized void set(boolean awake) {
        if (!WINDOWS) return;
        if (!awake) {
            if (process != null) process.destroy();
            process = null;
            return;
        }
        if (process != null && process.isAlive()) return;
        try {
            String encoded = Base64.getEncoder().encodeToString(SCRIPT.getBytes(StandardCharsets.UTF_16LE));
            process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            logger.warn("[SCREEN] Impossibile tenere acceso lo schermo: {}", e.getMessage());
        }
    }
}
