package com.spotlite.audio;

import com.spotlite.config.AppConfig;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gestore del player audio in background.
 * Avvia il ricevitore audio Spotify Connect nativo Widevine in modalità applicazione
 * headless/minimizzata con Edge/Chrome, consentendo la riproduzione diretta e nativa
 * dagli altoparlanti del PC senza richiedere che l'app ufficiale Spotify sia aperta
 * e senza aprire alcuna scheda del browser.
 */
public class BackgroundPlayerEngine {

    private static final Logger logger = LogManager.getLogger(BackgroundPlayerEngine.class);

    private Process process = null;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private static final String PLAYER_URL = "http://127.0.0.1:5588/player";

    public synchronized boolean start() {
        if (isRunning() && process != null && process.isAlive()) {
            return true;
        }

        File browserExe = findBrowserBinary();
        if (browserExe == null || !browserExe.exists()) {
            logger.warn("[BACKGROUND PLAYER] Nessun browser compatibile con Widevine trovato per il player in background.");
            System.err.println("[BackgroundPlayer] Nessun browser compatibile con Widevine trovato per il player in background.");
            return false;
        }

        try {
            Path profileDir = AppConfig.getCacheDir().resolve("player_profile");
            logger.info("[BACKGROUND PLAYER] Avvio processo player con binario: {} (URL: {})", browserExe.getAbsolutePath(), PLAYER_URL);

            // Finestra del web player configurata per non essere visibile su Windows (off-screen 1x1)
            // mantenendo i flag di background audio attivi per garantire la riproduzione continua.
            ProcessBuilder pb = new ProcessBuilder(
                    browserExe.getAbsolutePath(),
                    "--app=" + PLAYER_URL,
                    "--no-first-run",
                    "--no-default-browser-check",
                    "--window-size=1,1",
                    "--window-position=-10000,-10000",
                    "--autoplay-policy=no-user-gesture-required",
                    "--disable-background-timer-throttling",
                    "--disable-backgrounding-occluded-windows",
                    "--disable-renderer-backgrounding",
                    "--user-data-dir=" + profileDir.toAbsolutePath()
            );

            this.process = pb.start();
            this.isRunning.set(true);
            logger.info("[BACKGROUND PLAYER] Processo browser avviato con PID: {}", process.pid());
            hideFromTaskbar(process.pid());
            System.out.println("[BackgroundPlayer] Player audio avviato in background con: " + browserExe.getName());

            // Hook per chiusura pulita del processo
            Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "SpotLite-BackgroundPlayerShutdown"));

            return true;
        } catch (IOException e) {
            logger.error("[BACKGROUND PLAYER] Errore avvio processo browser: {}", e.getMessage(), e);
            System.err.println("[BackgroundPlayer] Errore avvio player: " + e.getMessage());
            this.isRunning.set(false);
            return false;
        }
    }

    public synchronized void stop() {
        if (process != null) {
            try {
                logger.info("[BACKGROUND PLAYER] Arresto processo browser (PID: {})...", process.pid());
                process.destroy();
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            } catch (Exception ignored) {}
            process = null;
        }
        isRunning.set(false);
        logger.info("[BACKGROUND PLAYER] Player in background terminato.");
        System.out.println("[BackgroundPlayer] Player audio in background arrestato.");
    }

    /**
     * Su Windows la finestra del player (fuori schermo, 1x1) compariva comunque nella barra delle applicazioni
     * con l'icona generica del globo. Lo script hide_taskbar.ps1 la trasforma in "tool window": resta aperta
     * (l'audio continua) ma non appare piu' ne' nella barra ne' in Alt+Tab. Gira in background senza finestra.
     */
    private void hideFromTaskbar(long pid) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return;
        Thread t = new Thread(() -> {
            try {
                Path script = AppConfig.getCacheDir().resolve("hide_taskbar.ps1");
                try (InputStream in = BackgroundPlayerEngine.class.getResourceAsStream("/hide_taskbar.ps1")) {
                    if (in == null) {
                        logger.warn("[BACKGROUND PLAYER] Script hide_taskbar.ps1 non trovato nelle risorse");
                        return;
                    }
                    Files.createDirectories(script.getParent());
                    Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
                }
                Process p = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                        "-ExecutionPolicy", "Bypass", "-File", script.toAbsolutePath().toString(), String.valueOf(pid), "30")
                        .redirectErrorStream(true)
                        .start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                int code = p.waitFor();
                if (code == 0) {
                    logger.info("[BACKGROUND PLAYER] Finestra del player tolta dalla barra delle applicazioni ({})", out);
                } else {
                    logger.warn("[BACKGROUND PLAYER] Finestra del player non nascosta (codice {}): {}", code, out);
                }
            } catch (Exception e) {
                logger.warn("[BACKGROUND PLAYER] Impossibile togliere il player dalla barra: {}", e.getMessage());
            }
        }, "SpotLite-HidePlayerWindow");
        t.setDaemon(true);
        t.start();
    }

    public synchronized boolean isRunning() {
        return isRunning.get() && process != null && process.isAlive();
    }

    private File findBrowserBinary() {
        // 1. Microsoft Edge (presente di default su Windows 10 e 11)
        String[] edgePaths = {
                "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
                "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
                System.getenv("LOCALAPPDATA") + "\\Microsoft\\Edge\\Application\\msedge.exe"
        };
        for (String p : edgePaths) {
            if (p != null) {
                File f = new File(p);
                if (f.exists() && f.isFile()) return f;
            }
        }

        // 2. Google Chrome
        String[] chromePaths = {
                "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
                "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
                System.getenv("LOCALAPPDATA") + "\\Google\\Chrome\\Application\\chrome.exe"
        };
        for (String p : chromePaths) {
            if (p != null) {
                File f = new File(p);
                if (f.exists() && f.isFile()) return f;
            }
        }

        // 3. Brave Browser
        String[] bravePaths = {
                "C:\\Program Files\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
                System.getenv("LOCALAPPDATA") + "\\BraveSoftware\\Brave-Browser\\Application\\brave.exe"
        };
        for (String p : bravePaths) {
            if (p != null) {
                File f = new File(p);
                if (f.exists() && f.isFile()) return f;
            }
        }

        return null;
    }
}
