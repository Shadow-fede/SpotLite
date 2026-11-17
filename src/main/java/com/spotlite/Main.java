package com.spotlite;

import com.spotlite.config.AppConfig;
import com.spotlite.engine.SpotifyEngine;
import com.spotlite.gui.SpotLiteGuiApp;
import com.spotlite.models.OAuthTokens;
import com.spotlite.tui.TerminalUi;
import com.spotlite.wrapped.WrappedTracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Scanner;

public class Main {

    static {
        // Configura la directory di log prima che Log4j venga inizializzato
        Path logDir = AppConfig.getAppDir().resolve("logs");
        try {
            Files.createDirectories(logDir);
        } catch (Exception ignored) {}
        if (System.getProperty("spotlite.log.dir") == null) {
            System.setProperty("spotlite.log.dir", logDir.toAbsolutePath().toString());
        }
    }

    private static final Logger logger = LogManager.getLogger(Main.class);

    public static void main(String[] args) {
        logger.info("=============================================================");
        logger.info("  Avvio SpotLite (Java {} / OS: {})", System.getProperty("java.version"), System.getProperty("os.name"));
        logger.info("  Directory di configurazione: {}", AppConfig.getAppDir());
        logger.info("  Log delle richieste HTTP attivo su: {}/spotlite-requests.log", System.getProperty("spotlite.log.dir"));
        logger.info("=============================================================");

        AppConfig config = AppConfig.load();
        String explicitUi = null;

        int i = 0;
        while (i < args.length) {
            String arg = args[i];
            switch (arg) {
                case "--gui", "-g" -> explicitUi = "gui";
                case "--tui", "-t" -> explicitUi = "tui";
                case "--headless" -> explicitUi = "headless";
                case "--device-name", "-d" -> {
                    if (i + 1 < args.length) {
                        config.setDeviceName(args[++i]);
                    }
                }
                case "--bitrate", "-b" -> {
                    if (i + 1 < args.length) {
                        config.setBitrate(args[++i]);
                    }
                }
                case "--reset-credentials" -> {
                    OAuthTokens.clearTokens();
                    logger.info("Richiesta rimozione credenziali eseguita dall'utente.");
                    System.out.println("Credenziali e token Spotify salvati rimossi con successo.");
                }
                case "--help", "-h" -> {
                    printHelp();
                    return;
                }
                default -> {}
            }
            i++;
        }

        // Determinazione modalità UI:
        boolean hasDisplay = !GraphicsEnvironment.isHeadless();

        String uiMode;
        if (explicitUi != null) {
            uiMode = explicitUi;
        } else {
            if (hasDisplay && !"tui".equalsIgnoreCase(config.getPreferredUi())) {
                uiMode = "gui";
            } else {
                uiMode = "tui";
            }
        }

        logger.info("Modalità UI selezionata: {}", uiMode);
        config.save();

        WrappedTracker tracker = new WrappedTracker();
        SpotifyEngine engine = new SpotifyEngine(config, tracker);

        // Registra hook di chiusura pulita
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("Intercettato segnale di arresto applicazione (ShutdownHook)...");
            engine.shutdown();
            logger.info("SpotLite terminato correttamente.");
        }, "SpotLite-Shutdown"));

        switch (uiMode.toLowerCase()) {
            case "headless" -> {
                System.out.println("===============================================================");
                System.out.println(" 🟢 SpotLite Headless Daemon Started (Java)");
                System.out.println(" Device Name: " + config.getDeviceName());
                System.out.println(" Quality:     " + config.getBitrate() + " kbps");
                System.out.println(" Connettiti da qualsiasi app Spotify (telefono, tablet, PC).");
                System.out.println(" Gli ascolti verranno sincronizzati per lo Spotify Wrapped!");
                System.out.println(" Log richieste: " + System.getProperty("spotlite.log.dir") + "\\spotlite-requests.log");
                System.out.println(" Premi Invio o Ctrl+C per terminare.");
                System.out.println("===============================================================");
                try {
                    new Scanner(System.in).nextLine();
                } catch (Exception ignored) {}
                engine.shutdown();
                System.out.println("SpotLite Daemon terminato.");
            }
            case "gui" -> {
                SwingUtilities.invokeLater(() -> {
                    SpotLiteGuiApp app = new SpotLiteGuiApp(engine);
                    app.setVisible(true);
                });
            }
            default -> {
                // TUI mode
                TerminalUi tui = new TerminalUi(engine);
                tui.run();
            }
        }
    }

    private static void printHelp() {
        System.out.println("SpotLite — Standalone Ultra-Low Resource Spotify Client (Java)");
        System.out.println();
        System.out.println("Uso: java -jar SpotLite.jar [OPZIONI]");
        System.out.println();
        System.out.println("Opzioni Interfaccia:");
        System.out.println("  -g, --gui                  Avvia l'Interfaccia Grafica moderna (Swing Spotify Dark)");
        System.out.println("  -t, --tui                  Avvia l'Interfaccia da Terminale interattiva (TUI)");
        System.out.println("      --headless             Esegue solo il demone in background senza interfaccia");
        System.out.println();
        System.out.println("Opzioni Generali:");
        System.out.println("  -d, --device-name <NOME>   Nome visibile su Spotify Connect (default: 'SpotLite (Java)')");
        System.out.println("  -b, --bitrate <96|160|320> Qualità audio Vorbis (default: 320 kbps)");
        System.out.println("      --reset-credentials    Cancella i token e credenziali salvati in cache");
        System.out.println("  -h, --help                 Mostra questa guida");
        System.out.println();
        System.out.println("Autenticazione Spotify:");
        System.out.println("  SpotLite supporta il login ufficiale OAuth 2.0 PKCE con browser (1-click)");
        System.out.println("  e l'inserimento di un Client ID dedicato da sviluppatore per evitare rate limits 429.");
        System.out.println();
        System.out.println("Logging Log4j:");
        System.out.println("  Tutte le richieste HTTP e chiamate API sono tracciate in tempo reale nel file:");
        System.out.println("  %APPDATA%\\SpotLite\\logs\\spotlite-requests.log");
    }
}
