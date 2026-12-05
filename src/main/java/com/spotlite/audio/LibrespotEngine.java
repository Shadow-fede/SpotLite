package com.spotlite.audio;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Gestore dell'engine audio nativo librespot-java.
 * Avvia e gestisce il player Spotify Connect nativo per lo streaming audio
 * decodificato OGG Vorbis a 320 kbps direttamente sulle uscite audio locali.
 */
public class LibrespotEngine {

    private final String deviceName;
    private final File baseDir;
    private final File jarFile;
    private final File configFile;
    private Process process = null;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final AtomicBoolean isAnnounced = new AtomicBoolean(false);
    private int zeroconfPort = 0;
    /** Qualita' librespot: NORMAL (96 kbps), HIGH (160 kbps), VERY_HIGH (320 kbps). */
    private volatile String audioQuality = "VERY_HIGH";
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private static final int MAX_LOGS = 120;

    public LibrespotEngine(String deviceName) {
        this.deviceName = (deviceName != null && !deviceName.isBlank())
                ? deviceName
                : "SpotLite (Java Native)";

        File resolvedJar = findJarFile();
        if (resolvedJar != null && resolvedJar.exists()) {
            this.jarFile = resolvedJar;
            File parentDir = resolvedJar.getParentFile();
            this.baseDir = (parentDir != null && parentDir.getParentFile() != null)
                    ? parentDir.getParentFile()
                    : new File(".");
        } else {
            File cwd = new File(".").getAbsoluteFile();
            if (".".equals(cwd.getName())) cwd = cwd.getParentFile();
            this.baseDir = (cwd != null) ? cwd : new File(".");
            this.jarFile = new File(baseDir, "lib/librespot-player.jar");
        }
        this.configFile = new File(baseDir, "librespot_config.toml");
    }

    private File findJarFile() {
        // 1. Relativo diretto
        File f1 = new File("lib/librespot-player.jar");
        if (f1.exists()) return f1.getAbsoluteFile();

        // 2. Relativo al current working directory normalizzato
        File cwd = new File(".").getAbsoluteFile();
        if (".".equals(cwd.getName())) cwd = cwd.getParentFile();
        if (cwd != null) {
            File f2 = new File(cwd, "lib/librespot-player.jar");
            if (f2.exists()) return f2;
        }

        // 3. Rispetto alla classe/JAR in esecuzione
        try {
            var loc = LibrespotEngine.class.getProtectionDomain().getCodeSource().getLocation();
            if (loc != null) {
                File locFile = new File(loc.toURI());
                File dir = locFile.isDirectory() ? locFile : locFile.getParentFile();
                while (dir != null) {
                    File check = new File(dir, "lib/librespot-player.jar");
                    if (check.exists()) return check;
                    dir = dir.getParentFile();
                }
            }
        } catch (Exception ignored) {}

        // 4. Motore incluso nel JAR unico di SpotLite (build Gradle "fatJar" / release GitHub):
        //    viene estratto una sola volta nella cartella dati dell'app.
        File bundled = extractBundledJar();
        if (bundled != null) return bundled;

        return f1.getAbsoluteFile();
    }

    private static File extractBundledJar() {
        try (var in = LibrespotEngine.class.getResourceAsStream("/bundled/librespot-player.jar")) {
            if (in == null) return null;
            java.nio.file.Path dir = com.spotlite.config.AppConfig.getAppDir().resolve("engine").resolve("lib");
            Files.createDirectories(dir);
            java.nio.file.Path target = dir.resolve("librespot-player.jar");
            byte[] data = in.readAllBytes();
            if (!Files.isRegularFile(target) || Files.size(target) != data.length) {
                java.nio.file.Path tmp = dir.resolve("librespot-player.jar.tmp");
                Files.write(tmp, data);
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return target.toFile();
        } catch (Exception e) {
            return null;
        }
    }

    public boolean isJarAvailable() {
        return jarFile.exists() && jarFile.isFile() && jarFile.length() > 1000000;
    }

    public synchronized boolean start() {
        if (isRunning.get() && process != null && process.isAlive()) {
            return true;
        }

        if (!isJarAvailable()) {
            addLog("[librespot-java] JAR non presente in " + jarFile.getAbsolutePath() + " - avvio ignorato.");
            return false;
        }

        ensureConfigFile();

        String javaCmd = findJavaBinary();
        addLog("[librespot-java] Avvio engine nativo con: " + javaCmd);

        try {
            ProcessBuilder pb = new ProcessBuilder(
                    javaCmd,
                    "-jar",
                    jarFile.getAbsolutePath(),
                    "--conf-file=" + configFile.getAbsolutePath()
            );
            pb.directory(baseDir);
            pb.redirectErrorStream(true);

            this.process = pb.start();
            this.isRunning.set(true);
            this.isAnnounced.set(false);

            Thread logThread = new Thread(this::readProcessOutput, "SpotLite-LibrespotLogger");
            logThread.setDaemon(true);
            logThread.start();

            // Hook per chiusura pulita
            Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "SpotLite-LibrespotShutdownHook"));

            return true;
        } catch (IOException e) {
            addLog("[librespot-java] Errore avvio processo: " + e.getMessage());
            this.isRunning.set(false);
            return false;
        }
    }

    public synchronized void stop() {
        if (process != null) {
            try {
                process.destroy();
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            } catch (Exception ignored) {}
            process = null;
        }
        isRunning.set(false);
        isAnnounced.set(false);
        addLog("[librespot-java] Engine nativo arrestato.");
    }

    public synchronized void restart() {
        stop();
        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
        start();
    }

    /** Converte il bitrate scelto nelle impostazioni (96/160/320) nella qualita' di librespot-java. */
    public static String qualityForBitrate(String bitrate) {
        String b = bitrate == null ? "" : bitrate.trim();
        return switch (b) {
            case "96" -> "NORMAL";
            case "160" -> "HIGH";
            default -> "VERY_HIGH";
        };
    }

    /** Imposta la qualita' audio; restituisce true se e' cambiata (serve un riavvio del motore per applicarla). */
    public boolean setBitrate(String bitrate) {
        String q = qualityForBitrate(bitrate);
        if (q.equals(audioQuality)) return false;
        audioQuality = q;
        return true;
    }

    private void ensureConfigFile() {
        try {
            String toml = """
                    deviceName = "%s"
                    deviceType = "COMPUTER"
                    preferredLocale = "it"

                    [auth]
                    strategy = "ZEROCONF"

                    [cache]
                    enabled = true
                    dir = "cache"

                    [player]
                    preferredAudioQuality = "%s"
                    volumeSteps = 64
                    preload = { enabled = true }
                    """.formatted(deviceName, audioQuality);

            Files.writeString(configFile.toPath(), toml, StandardCharsets.UTF_8);
        } catch (IOException e) {
            addLog("[librespot-java] Impossibile scrivere config.toml: " + e.getMessage());
        }
    }

    private String findJavaBinary() {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            File winExe = new File(javaHome, "bin/java.exe");
            if (winExe.exists()) return winExe.getAbsolutePath();
            File unixBin = new File(javaHome, "bin/java");
            if (unixBin.exists()) return unixBin.getAbsolutePath();
        }
        return "java";
    }

    private void readProcessOutput() {
        if (process == null) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                addLog(line);

                if (line.contains("Zeroconf HTTP server started successfully on port")) {
                    this.isAnnounced.set(true);
                    try {
                        String[] parts = line.split("port ");
                        if (parts.length > 1) {
                            this.zeroconfPort = Integer.parseInt(parts[1].replaceAll("[^0-9]", ""));
                        }
                    } catch (Exception ignored) {}
                } else if (line.contains("Announced Service")) {
                    this.isAnnounced.set(true);
                }
            }
        } catch (IOException ignored) {}

        isRunning.set(false);
        isAnnounced.set(false);
        addLog("[librespot-java] Processo terminato.");
    }

    private void addLog(String message) {
        String entry = String.format("[%tT] %s", System.currentTimeMillis(), message);
        logs.add(0, entry);
        if (logs.size() > MAX_LOGS) {
            logs.remove(logs.size() - 1);
        }
        System.out.println(entry);
    }

    public boolean isRunning() {
        return isRunning.get() && process != null && process.isAlive();
    }

    public boolean isAnnounced() {
        return isAnnounced.get();
    }

    public String getDeviceName() {
        return deviceName;
    }

    public int getZeroconfPort() {
        return zeroconfPort;
    }

    public List<String> getRecentLogs() {
        return Collections.unmodifiableList(logs);
    }
}
