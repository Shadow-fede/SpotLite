package com.spotlite.tui;

import com.spotlite.api.SpotifyApiClient;
import com.spotlite.engine.SpotifyEngine;
import com.spotlite.models.PlaybackState;
import com.spotlite.models.SearchResultItem;
import com.spotlite.models.SpotifyDevice;
import com.spotlite.models.TrackInfo;
import com.spotlite.models.UserPlaylist;
import com.spotlite.wrapped.PlayedTrackEntry;
import com.spotlite.wrapped.WrappedTracker;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;

public class TerminalUi implements SpotifyEngine.EngineListener {
    // ANSI Colors
    private static final String RESET = "\u001B[0m";
    private static final String BOLD = "\u001B[1m";
    private static final String GREEN = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";
    private static final String CYAN = "\u001B[36m";
    private static final String RED = "\u001B[31m";
    private static final String GRAY = "\u001B[90m";

    private final SpotifyEngine engine;
    private int currentTab = 1; // 1: Now Playing, 2: Search & Playlists, 3: Wrapped, 4: Device
    private volatile boolean running = true;
    private List<SearchResultItem> lastSearchResults = List.of();

    public TerminalUi(SpotifyEngine engine) {
        this.engine = engine;
        engine.addListener(this);
    }

    public void run() {
        System.out.println(GREEN + BOLD + "===============================================================" + RESET);
        System.out.println(GREEN + BOLD + " 🟢 SpotLite — Standalone Spotify Client in Java (TUI Mode)" + RESET);
        System.out.println(GREEN + BOLD + "===============================================================" + RESET);
        printCurrentTab();

        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        while (running) {
            try {
                System.out.print(CYAN + "\n[SpotLite]> " + RESET);
                String line = reader.readLine();
                if (line == null) break;
                line = line.trim();
                handleInput(line);
            } catch (Exception e) {
                break;
            }
        }
    }

    private void handleInput(String input) {
        if (input.equalsIgnoreCase("q") || input.equalsIgnoreCase("quit") || input.equalsIgnoreCase("exit")) {
            running = false;
            engine.shutdown();
            System.out.println(YELLOW + "Chiusura SpotLite..." + RESET);
            System.exit(0);
        } else if (input.equals("1")) {
            currentTab = 1;
            printCurrentTab();
        } else if (input.equals("2")) {
            currentTab = 2;
            printCurrentTab();
        } else if (input.equals("3")) {
            currentTab = 3;
            printCurrentTab();
        } else if (input.equals("4")) {
            currentTab = 4;
            printCurrentTab();
        } else if (input.equalsIgnoreCase("play") || input.equalsIgnoreCase("pause") || input.equals("p") || input.equals(" ")) {
            engine.playPause();
            System.out.println(GREEN + "Play / Pausa toggle eseguito." + RESET);
        } else if (input.equalsIgnoreCase("next") || input.equalsIgnoreCase("n")) {
            engine.next();
            System.out.println(GREEN + "Traccia successiva." + RESET);
        } else if (input.equalsIgnoreCase("prev")) {
            engine.prev();
            System.out.println(GREEN + "Traccia precedente." + RESET);
        } else if (input.equalsIgnoreCase("s") || input.equalsIgnoreCase("shuffle")) {
            engine.setShuffle(!engine.isShuffle());
            System.out.println(GREEN + "Shuffle: " + engine.isShuffle() + RESET);
        } else if (input.equalsIgnoreCase("r") || input.equalsIgnoreCase("repeat")) {
            engine.setRepeat(!engine.isRepeat());
            System.out.println(GREEN + "Repeat: " + engine.isRepeat() + RESET);
        } else if (input.equals("+")) {
            int newVol = Math.min(65535, engine.getVolume() + 3276);
            engine.setVolume(newVol);
            System.out.println(GREEN + "Volume: " + Math.round((newVol / 65535.0) * 100) + "%" + RESET);
        } else if (input.equals("-")) {
            int newVol = Math.max(0, engine.getVolume() - 3276);
            engine.setVolume(newVol);
            System.out.println(GREEN + "Volume: " + Math.round((newVol / 65535.0) * 100) + "%" + RESET);
        } else if (input.startsWith("/") || input.toLowerCase().startsWith("search ")) {
            String query = input.startsWith("/") ? input.substring(1).trim() : input.substring(7).trim();
            doSearch(query);
        } else if (input.equalsIgnoreCase("playlists") || input.equalsIgnoreCase("pl")) {
            doListPlaylists();
        } else if (input.equalsIgnoreCase("devices") || input.equalsIgnoreCase("dev")) {
            doListDevices();
        } else if (input.startsWith("play ") || input.startsWith("p ")) {
            int idx = -1;
            try {
                String sub = input.split(" ", 2)[1].trim();
                idx = Integer.parseInt(sub) - 1;
            } catch (Exception ignored) {}
            if (idx >= 0 && idx < lastSearchResults.size()) {
                engine.playTrack(lastSearchResults.get(idx));
                System.out.println(GREEN + "In riproduzione: " + lastSearchResults.get(idx).title() + RESET);
                currentTab = 1;
                printCurrentTab();
            } else {
                System.out.println(RED + "Indice traccia non valido." + RESET);
            }
        } else if (input.equalsIgnoreCase("login") || input.equalsIgnoreCase("oauth")) {
            engine.startOAuthLogin();
            System.out.println(YELLOW + "OAuth avviato. Apri il link nel browser o incolla il codice." + RESET);
        } else if (input.equalsIgnoreCase("help") || input.equalsIgnoreCase("h")) {
            printHelp();
        } else {
            printCurrentTab();
        }
    }

    private void doSearch(String query) {
        String token = engine.getAccessToken();
        if (token == null) {
            System.out.println(RED + "Effettua prima il login digitando 'login'." + RESET);
            return;
        }
        System.out.println(CYAN + "Ricerca di \"" + query + "\" (max 10 risultati)..." + RESET);
        try {
            // REQUISITO 2: limit <= 10 conforme specifiche 2026
            SpotifyApiClient.SearchResultPage page = engine.getApiClient().search(token, query, 0, 10);
            this.lastSearchResults = page.items();
            System.out.println(GREEN + BOLD + "\n--- Risultati per \"" + query + "\" (" + page.total() + " brani totali) ---" + RESET);
            int i = 1;
            for (SearchResultItem item : page.items()) {
                long s = item.durationMs() / 1000;
                System.out.printf("[%d] %s%s%s - %s (%02d:%02d)\n",
                        i++, BOLD, item.title(), RESET, item.artist(), s / 60, s % 60);
            }
            System.out.println(GRAY + "Digita 'play <numero>' per avviare la riproduzione." + RESET);
        } catch (Exception e) {
            System.out.println(RED + "Errore di ricerca: " + e.getMessage() + RESET);
        }
    }

    private void doListPlaylists() {
        String token = engine.getAccessToken();
        if (token == null) {
            System.out.println(RED + "Effettua prima il login." + RESET);
            return;
        }
        String uid = engine.getCurrentUserId();
        if (uid == null || uid.isBlank()) {
            System.out.println(RED + "ID utente non disponibile. Riautenticati." + RESET);
            return;
        }
        System.out.println(CYAN + "Caricamento e filtraggio playlist create da te (owner.id === " + uid + ")..." + RESET);
        try {
            boolean collab = engine.getConfig().isIncludeCollaborativePlaylists();
            List<UserPlaylist> playlists = engine.getApiClient().fetchUserPlaylists(token, uid, collab);
            System.out.println(GREEN + BOLD + "\n--- Playlist Create da Te (" + playlists.size() + ") ---" + RESET);
            int i = 1;
            for (UserPlaylist p : playlists) {
                String col = p.isCollaborative() ? " [Collaborativa]" : "";
                System.out.printf("[%d] %s%s%s - %d brani%s\n", i++, BOLD, p.name(), RESET, p.totalTracks(), col);
            }
        } catch (Exception e) {
            System.out.println(RED + "Errore caricamento playlist: " + e.getMessage() + RESET);
        }
    }

    private void doListDevices() {
        String token = engine.getAccessToken();
        if (token == null) {
            System.out.println(RED + "Effettua prima il login." + RESET);
            return;
        }
        try {
            List<SpotifyDevice> devs = engine.getApiClient().getAvailableDevices(token);
            System.out.println(GREEN + BOLD + "\n--- Dispositivi Spotify Connect (" + devs.size() + ") ---" + RESET);
            for (SpotifyDevice d : devs) {
                String act = d.isActive() ? (GREEN + " [ATTIVO]" + RESET) : "";
                System.out.printf("• %s%s%s (ID: %s, Tipo: %s, Vol: %d%%)%s\n",
                        BOLD, d.name(), RESET, d.id(), d.type(), d.volumePercent(), act);
            }
        } catch (Exception e) {
            System.out.println(RED + "Errore lettura dispositivi: " + e.getMessage() + RESET);
        }
    }

    private void printCurrentTab() {
        switch (currentTab) {
            case 1 -> printNowPlaying();
            case 2 -> printSearchLibrary();
            case 3 -> printWrapped();
            case 4 -> printDeviceSettings();
        }
    }

    private void printNowPlaying() {
        TrackInfo t = engine.getCurrentTrack();
        boolean isPlaying = engine.getPlaybackState() == PlaybackState.PLAYING;
        long posSecs = t.getPositionMs() / 1000;
        long durSecs = t.getDurationMs() / 1000;
        int pct = durSecs > 0 ? (int) ((posSecs * 100) / durSecs) : 0;

        int barsCount = pct / 5;
        String bar = "█".repeat(barsCount) + "░".repeat(Math.max(0, 20 - barsCount));

        System.out.println("\n" + GREEN + "---------------------------------------------------------------" + RESET);
        System.out.println(BOLD + (isPlaying ? "▶ IN RIPRODUZIONE: " : "⏸ IN PAUSA: ") + RESET + t.getTitle());
        System.out.println(CYAN + "Artista: " + t.getArtist() + (t.getAlbum().isBlank() ? "" : "  •  Album: " + t.getAlbum()) + RESET);
        System.out.printf("Progresso: [%s] %02d:%02d / %02d:%02d (%d%%)\n", bar, posSecs / 60, posSecs % 60, durSecs / 60, durSecs % 60, pct);

        if (t.isWrappedEligible()) {
            System.out.println(GREEN + BOLD + "✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO (≥ 30 secondi)" + RESET);
        } else if (isPlaying) {
            long rem = Math.max(0, (t.wrappedThresholdMs() - t.getListenedMs() + 999) / 1000);
            System.out.println(YELLOW + "⏳ SPOTIFY WRAPPED: Ascolto in corso (" + rem + "s rimanenti per registrare)" + RESET);
        } else {
            System.out.println(GRAY + "⚪ SPOTIFY WRAPPED: In attesa di riproduzione" + RESET);
        }

        int vol = (int) Math.round((engine.getVolume() / 65535.0) * 100);
        System.out.printf(GRAY + "Volume: %d%% | Shuffle: %s | Repeat: %s | RAM: %.1f MB | CPU: %.1f%%\n" + RESET,
                vol, engine.isShuffle() ? "ON" : "OFF", engine.isRepeat() ? "ON" : "OFF",
                engine.getMonitor().getRamMb(), engine.getMonitor().getCpuPct());
        System.out.println(GREEN + "---------------------------------------------------------------" + RESET);
        System.out.println(GRAY + "Comandi: [p] Play/Pause | [n] Next | [prev] Prev | [+/-] Vol | [/testo] Cerca | [pl] Playlist | [dev] Dispositivi | [q] Esci" + RESET);
    }

    private void printSearchLibrary() {
        System.out.println("\n" + CYAN + BOLD + "--- Scheda [2] Ricerca & Libreria Spotify ---" + RESET);
        System.out.println("Digita '/nome brano' o '/artista' per cercare sul catalogo Spotify (max 10 brani).");
        System.out.println("Digita 'pl' per visualizzare le sole playlist create da te.");
    }

    private void printWrapped() {
        WrappedTracker tr = engine.getTracker();
        long mins = tr.getStats().totalListeningSeconds / 60;
        System.out.println("\n" + GREEN + BOLD + "--- Scheda [3] Spotify Wrapped Insights ---" + RESET);
        System.out.printf("Minuti totali: %d min (%.1f ore) | Brani convalidati (≥30s): %d | Streak: %d giorni\n",
                mins, mins / 60.0, tr.getStats().totalTracksCompleted, tr.getStats().streakDays);

        System.out.println(YELLOW + "\nTop Artisti (Previsione):" + RESET);
        int r = 1;
        for (WrappedTracker.LeaderEntry e : tr.topArtists(5)) {
            System.out.printf("  %d. %s (%d plays, %dm)\n", r++, e.name(), e.count(), e.durationSecs() / 60);
        }

        System.out.println(YELLOW + "\nTop Brani (Previsione):" + RESET);
        r = 1;
        for (WrappedTracker.LeaderEntry e : tr.topTracks(5)) {
            System.out.printf("  %d. %s (%d plays, %dm)\n", r++, e.name(), e.count(), e.durationSecs() / 60);
        }

        System.out.println(GRAY + "\nCronologia Recente (ultime tracce):" + RESET);
        for (PlayedTrackEntry e : tr.getStats().recentHistory.stream().limit(5).toList()) {
            String badge = e.qualifiedForWrapped() ? (GREEN + "✓ COUNTED" + RESET) : (GRAY + "✗ SKIPPED" + RESET);
            System.out.printf("  [%s] %s - %s [%s]\n", e.timestamp(), e.title(), e.artist(), badge);
        }
    }

    private void printDeviceSettings() {
        System.out.println("\n" + CYAN + BOLD + "--- Scheda [4] Dispositivo & Impostazioni ---" + RESET);
        System.out.println("Nome Endpoint:   " + engine.getConfig().getDeviceName());
        System.out.println("Bitrate Vorbis:  " + engine.getConfig().getBitrate() + " kbps");
        System.out.println("Stato Account:   " + engine.getConnectionStatus().displayText());
        System.out.println("User ID:         " + engine.getCurrentUserId());
        System.out.println("Client ID:       " + engine.getConfig().effectiveClientId());
        System.out.println(GRAY + "Digita 'dev' per elenco dispositivi Spotify Connect | 'login' per OAuth." + RESET);
    }

    private void printHelp() {
        System.out.println(BOLD + "\nComandi da Terminale SpotLite:" + RESET);
        System.out.println("  1, 2, 3, 4      - Passa alla scheda");
        System.out.println("  p, play, pause  - Play / Pausa toggle");
        System.out.println("  n, next         - Brano successivo");
        System.out.println("  prev            - Brano precedente");
        System.out.println("  +, -            - Volume su / giù");
        System.out.println("  s               - Toggle Shuffle");
        System.out.println("  r               - Toggle Repeat");
        System.out.println("  /<testo>        - Cerca brani su Spotify (max 10)");
        System.out.println("  play <num>      - Riproduci risultato di ricerca");
        System.out.println("  pl, playlists   - Mostra solo le playlist create da te");
        System.out.println("  dev, devices    - Elenco dispositivi Spotify Connect");
        System.out.println("  login           - Avvia autenticazione Spotify OAuth via browser");
        System.out.println("  q, quit         - Esci dall'applicazione");
    }

    @Override
    public void onStateUpdated() {}
}
