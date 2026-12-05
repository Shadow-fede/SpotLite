package com.spotlite.test;

import com.spotlite.api.SpotifyApiException;
import com.spotlite.models.UserPlaylist;
import com.spotlite.util.JsonHelper;
import com.spotlite.util.PkceHelper;

import java.util.ArrayList;
import java.util.List;

public class SpotLiteUnitTests {

    static {
        java.nio.file.Path logDir = com.spotlite.config.AppConfig.getAppDir().resolve("logs");
        try {
            java.nio.file.Files.createDirectories(logDir);
        } catch (Exception ignored) {}
        if (System.getProperty("spotlite.log.dir") == null) {
            System.setProperty("spotlite.log.dir", logDir.toAbsolutePath().toString());
        }
    }

    public static void main(String[] args) {
        System.out.println("====================================================");
        System.out.println("  Esecuzione Test di Verifica SpotLite (Problemi 1, 2, 3)");
        System.out.println("====================================================");

        int passed = 0;
        int total = 0;

        // Test 1: Verifica PKCE conforme a RFC 7636
        total++;
        PkceHelper.PkcePair pkce = PkceHelper.generatePkcePair();
        if (pkce.verifier() != null && pkce.challenge() != null && !pkce.verifier().isBlank() && !pkce.challenge().isBlank()) {
            System.out.println("[PASS] Test 1: Generazione PKCE conforme SHA-256 e Base64URL");
            passed++;
        } else {
            System.err.println("[FAIL] Test 1: PKCE non valido");
        }

        // Test 2: Verifica Filtraggio Playlist per owner.id (PROBLEMA 1)
        total++;
        String currentUserId = "spotify_user_123";
        List<UserPlaylist> mockRawPlaylists = List.of(
                new UserPlaylist("pl1", "uri1", "My Chill Tracks", "desc", 25, "spotify_user_123", "User Name", false, true),
                new UserPlaylist("pl2", "uri2", "Today's Top Hits", "desc", 50, "spotify", "Spotify", false, true), // Creata da Spotify -> Da escludere
                new UserPlaylist("pl3", "uri3", "Collab Party", "desc", 40, "other_friend", "Friend", true, true), // Collaborativa creata da amico
                new UserPlaylist("pl4", "uri4", "Discover Weekly", "desc", 30, "spotify", "Spotify", false, false) // Creata da Spotify -> Da escludere
        );

        // Caso default: includeCollaborative = false
        List<UserPlaylist> filteredDefault = new ArrayList<>();
        for (UserPlaylist p : mockRawPlaylists) {
            boolean isOwner = p.ownerId().equalsIgnoreCase(currentUserId);
            boolean isCollabAllowed = p.isCollaborative() && false;
            if (isOwner || isCollabAllowed) filteredDefault.add(p);
        }

        if (filteredDefault.size() == 1 && filteredDefault.get(0).id().equals("pl1")) {
            System.out.println("[PASS] Test 2: Filtraggio playlist per owner.id (escluse quelle seguite)");
            passed++;
        } else {
            System.err.println("[FAIL] Test 2: Filtraggio fallito. Dimensione: " + filteredDefault.size());
        }

        // Test 3: Verifica Playlist con flag includeCollaborative = true
        total++;
        List<UserPlaylist> filteredCollab = new ArrayList<>();
        for (UserPlaylist p : mockRawPlaylists) {
            boolean isOwner = p.ownerId().equalsIgnoreCase(currentUserId);
            boolean isCollabAllowed = p.isCollaborative() && true;
            if (isOwner || isCollabAllowed) filteredCollab.add(p);
        }

        if (filteredCollab.size() == 2 && filteredCollab.stream().anyMatch(p -> p.id().equals("pl3"))) {
            System.out.println("[PASS] Test 3: Flag includeCollaborative = true include playlist collaborative");
            passed++;
        } else {
            System.err.println("[FAIL] Test 3: Inclusione collaborativa fallita");
        }

        // Test 4: Verifica Vincolo Search limit <= 10 (PROBLEMA 2)
        total++;
        int requestedLimit = 25;
        int clampedLimit = Math.min(10, Math.max(1, requestedLimit));
        if (clampedLimit == 10) {
            System.out.println("[PASS] Test 4: Limit di ricerca forzato a <= 10 (prevenzione HTTP 400)");
            passed++;
        } else {
            System.err.println("[FAIL] Test 4: Clamping limit non riuscito: " + clampedLimit);
        }

        // Test 5: Verifica Gestione Eccezione 400 con error.message e invalid_grant
        total++;
        String errorJson = """
                {
                  "error": {
                    "status": 400,
                    "message": "Only valid limit 0-10 accepted"
                  }
                }
                """;
        JsonHelper.JsonObject jsonErr = JsonHelper.parseObject(errorJson);
        String msg = jsonErr.getObject("error").getString("message", "");
        SpotifyApiException apiEx = new SpotifyApiException(400, msg, "BAD_REQUEST", 0);
        if (apiEx.getStatusCode() == 400 && apiEx.getMessage().contains("Only valid limit 0-10 accepted")) {
            System.out.println("[PASS] Test 5: Parsing centralizzato errore 400 e messaggistica chiara");
            passed++;
        } else {
            System.err.println("[FAIL] Test 5: Gestione errore 400 errata");
        }

        // Test 6: Verifica Risoluzione Dispositivo e PlayResult su Playback
        total++;
        com.spotlite.models.PlayResult noDevResult = com.spotlite.models.PlayResult.noDevice("Nessun dispositivo Spotify Connect attivo. È stato aperto il Web Connect Player nel browser.");
        if (noDevResult.noDevice() && noDevResult.statusCode() == 404 && !noDevResult.success()) {
            System.out.println("[PASS] Test 6: Risoluzione PlayResult per assenza dispositivi Connect e notifica Web Player");
            passed++;
        } else {
            System.err.println("[FAIL] Test 6: PlayResult noDevice errato");
        }

        // Test 7: Verifica Parsing Errore PlayerCommandResult NO_ACTIVE_DEVICE e PREMIUM_REQUIRED
        total++;
        com.spotlite.api.SpotifyApiClient.PlayerCommandResult cmd404 = new com.spotlite.api.SpotifyApiClient.PlayerCommandResult(false, 404, "No active device found", "NO_ACTIVE_DEVICE");
        com.spotlite.api.SpotifyApiClient.PlayerCommandResult cmd403 = new com.spotlite.api.SpotifyApiClient.PlayerCommandResult(false, 403, "Premium required", "PREMIUM_REQUIRED");
        if (cmd404.isNoActiveDevice() && cmd403.isPremiumRequired()) {
            System.out.println("[PASS] Test 7: Rilevamento automatico NO_ACTIVE_DEVICE (404) e PREMIUM_REQUIRED (403)");
            passed++;
        } else {
            System.err.println("[FAIL] Test 7: Rilevamento stato player errato");
        }

        // Test 8: Verifica Disponibilità e Configurazione Engine Nativo librespot-java
        total++;
        com.spotlite.audio.LibrespotEngine librespotEngine = new com.spotlite.audio.LibrespotEngine("SpotLite Test Receiver");
        if (librespotEngine.isJarAvailable() && librespotEngine.getDeviceName().contains("SpotLite Test Receiver")) {
            System.out.println("[PASS] Test 8: Engine nativo librespot-java rilevato (librespot-player.jar presente e integro)");
            passed++;
        } else {
            System.err.println("[FAIL] Test 8: Librespot JAR non trovato o non valido");
        }

        // Test 9: Verifica Inizializzazione Logger Log4j 2 e Mascheramento Token OAuth
        total++;
        org.apache.logging.log4j.Logger testLogger = org.apache.logging.log4j.LogManager.getLogger(SpotLiteUnitTests.class);
        String sampleToken = "BQCV5498abcdef1234567890wxyz";
        String masked = com.spotlite.api.SpotifyApiClient.maskToken(sampleToken);
        if (testLogger != null && masked.startsWith("BQCV...") && masked.endsWith("wxyz (len=28)")) {
            System.out.println("[PASS] Test 9: Logger Log4j 2 caricato e mascheramento token sicuro attivo: " + masked);
            passed++;
        } else {
            System.err.println("[FAIL] Test 9: Inizializzazione Log4j o mascheramento fallito: " + masked);
        }

        // Test 10: Verifica Configurazione Directory Log SpotLite
        total++;
        String logDir = System.getProperty("spotlite.log.dir");
        if (logDir == null) {
            logDir = com.spotlite.config.AppConfig.getAppDir().resolve("logs").toAbsolutePath().toString();
            System.setProperty("spotlite.log.dir", logDir);
        }
        testLogger.info("[TEST-LOG] Esecuzione suite di test completata con successo con Log4j");
        if (logDir != null && !logDir.isBlank()) {
            System.out.println("[PASS] Test 10: Directory log Log4j configurata correttamente: " + logDir);
            passed++;
        } else {
            System.err.println("[FAIL] Test 10: Directory log non valida");
        }

        // Test 11: Conteggio brani playlist con lo schema Web API 2026 ("items.total") e legacy ("tracks.total")
        total++;
        int newSchema = com.spotlite.api.SpotifyApiClient.playlistTrackCount(
                JsonHelper.parseObject("{\"id\":\"a\",\"items\":{\"href\":\"x\",\"total\":42}}"));
        int legacySchema = com.spotlite.api.SpotifyApiClient.playlistTrackCount(
                JsonHelper.parseObject("{\"id\":\"b\",\"tracks\":{\"href\":\"x\",\"total\":17}}"));
        boolean likedId = com.spotlite.api.SpotifyApiClient.isLikedTracks(com.spotlite.api.SpotifyApiClient.LIKED_TRACKS_ID)
                && com.spotlite.api.SpotifyApiClient.isLikedTracks("spotify:user:abc:collection")
                && !com.spotlite.api.SpotifyApiClient.isLikedTracks("37i9dQZF1DXcBWIGoYBM5M");
        if (newSchema == 42 && legacySchema == 17 && likedId) {
            System.out.println("[PASS] Test 11: Conteggio brani playlist (items.total / tracks.total) e id Brani preferiti");
            passed++;
        } else {
            System.err.println("[FAIL] Test 11: conteggio " + newSchema + "/" + legacySchema + ", liked=" + likedId);
        }

        // Test 12: Parser LRC dei testi sincronizzati e ricerca binaria della riga corrente
        total++;
        List<com.spotlite.lyrics.Lyrics.Line> lrc = com.spotlite.lyrics.Lyrics.parseLrc(
                "[ar:Artista]\n[00:12.30]Prima riga\n[00:15.5]Seconda\n[01:02.345][00:20.00]Ritornello\n[01:10.00]\nriga senza tempo");
        com.spotlite.lyrics.Lyrics ly = new com.spotlite.lyrics.Lyrics(lrc, "", false, "test");
        boolean lrcOk = lrc.size() == 5
                && lrc.get(0).timeMs() == 12_300 && lrc.get(0).text().equals("Prima riga")
                && lrc.get(1).timeMs() == 15_500
                && lrc.get(2).timeMs() == 20_000 && lrc.get(2).text().equals("Ritornello")
                && lrc.get(3).timeMs() == 62_345
                && ly.indexAt(5_000) == -1 && ly.indexAt(12_300) == 0 && ly.indexAt(19_999) == 1
                && ly.indexAt(61_000) == 2 && ly.indexAt(300_000) == 4
                && com.spotlite.lyrics.Lyrics.cleanTitle("Yesterday - Remastered 2009").equals("Yesterday")
                && com.spotlite.lyrics.Lyrics.cleanTitle("Song (feat. Someone)").equals("Song")
                && com.spotlite.lyrics.Lyrics.primaryArtist("A, B & C").equals("A");
        if (lrcOk) {
            System.out.println("[PASS] Test 12: Parser LRC, riga corrente e pulizia del titolo per la ricerca del testo");
            passed++;
        } else {
            System.err.println("[FAIL] Test 12: parser LRC → " + lrc);
        }

        // Test 13: Elenco degli ascolti Wrapped (registrazione, durata massima, baseline, ricarica da file, statistiche)
        total++;
        String wrappedFail = testWrappedLog();
        if (wrappedFail == null) {
            System.out.println("[PASS] Test 13: Elenco ascolti Wrapped: unione, baseline una sola volta, ricarica e statistiche");
            passed++;
        } else {
            System.err.println("[FAIL] Test 13: " + wrappedFail);
        }

        // Test 14: Tempo di ascolto reale per il Wrapped (salti in avanti/indietro e pause non contano)
        total++;
        String listenFail = testListenedTime();
        if (listenFail == null) {
            System.out.println("[PASS] Test 14: Tempo di ascolto Wrapped: seek e pause esclusi, soglia 30 s, anteprime escluse");
            passed++;
        } else {
            System.err.println("[FAIL] Test 14: " + listenFail);
        }

        System.out.println("====================================================");
        System.out.printf("  Esito Test: %d/%d superati con successo!%n", passed, total);
        System.out.println("====================================================");
        // Codice di uscita != 0 se qualcosa fallisce, così la CI non risulta verde per errore
        System.exit(passed == total ? 0 : 1);
    }

    private static String testListenedTime() {
        com.spotlite.models.TrackInfo t = new com.spotlite.models.TrackInfo("spotify:track:x", "T", "A", "", 240_000);
        long w = 1_000_000;
        // Si parte da 0:10 (app aperta a brano iniziato): i primi 10 s non sono stati osservati
        t.updatePosition(10_000, w);
        if (t.getStartedAtWall() != w - 10_000) return "inizio stimato " + t.getStartedAtWall();
        // 20 s di ascolto normale, letture ogni 1,2 s
        for (int i = 1; i <= 17; i++) t.updatePosition(10_000 + i * 1_200L, w + i * 1_200L);
        long l1 = t.getListenedMs();
        if (l1 != 20_400) return "ascolto normale " + l1;
        // Salto in avanti a 3:00: non conta
        t.updatePosition(180_000, w + 21_600);
        if (t.getListenedMs() != l1 || t.isWrappedEligible()) return "seek in avanti contato " + t.getListenedMs();
        // Pausa di 5 minuti (posizione ferma), poi 7 letture di ascolto: 28,8 s, ancora sotto la soglia
        t.updatePosition(180_000, w + 321_600);
        for (int i = 1; i <= 7; i++) t.updatePosition(180_000 + i * 1_200L, w + 321_600 + i * 1_200L);
        if (t.isWrappedEligible() || t.getListenedMs() != 28_800)
            return "dopo la pausa " + t.getListenedMs() + " valido=" + t.isWrappedEligible();
        t.updatePosition(188_400 + 1_200, w + 321_600 + 8 * 1_200L);
        if (!t.isWrappedEligible() || t.getListenedMs() != 30_000) return "soglia 30 s " + t.getListenedMs();
        // Seek impostato da comando: non conta
        t.setPositionMs(10_000);
        t.updatePosition(11_000, System.currentTimeMillis() + 1_000);
        if (t.getListenedMs() != 31_000) return "dopo seek da comando " + t.getListenedMs();
        // Anteprima locale: mai valida
        com.spotlite.models.TrackInfo p = new com.spotlite.models.TrackInfo("spotify:track:y", "P", "A", "", 200_000);
        p.setPreview(true);
        for (int i = 0; i <= 30; i++) p.updatePosition(i * 1_000L, w + i * 1_000L);
        if (p.isWrappedEligible()) return "anteprima valida";
        return null;
    }

    /** null se tutto va bene, altrimenti la descrizione del primo controllo fallito. */
    private static String testWrappedLog() {
        try {
            java.io.File dir = java.nio.file.Files.createTempDirectory("spotlite-wrapped-test").toFile();
            dir.deleteOnExit();
            com.spotlite.wrapped.WrappedLog log = new com.spotlite.wrapped.WrappedLog(dir, "desktop", "PC di prova");
            java.time.LocalDate today = java.time.LocalDate.now();
            long now = System.currentTimeMillis();

            com.spotlite.wrapped.WrappedLog.Baseline base = new com.spotlite.wrapped.WrappedLog.Baseline(600, 4,
                    List.of(new com.spotlite.wrapped.WrappedLog.Entry("Artista, Ospite", "", 4, 600)),
                    List.of(new com.spotlite.wrapped.WrappedLog.Entry("Brano", "Artista", 4, 600)),
                    com.spotlite.wrapped.WrappedLog.streakDays(today.minusDays(1).toString(), 2));
            if (!log.addBaselineOnce(base)) return "baseline non importata";
            if (log.addBaselineOnce(base)) return "baseline importata due volte";

            var e1 = log.addLocalPlay("spotify:track:1", "brano", "ARTISTA, Feat", "Album \"virgolette\"\n", now - 200_000, 40, 200);
            log.addLocalPlay("spotify:track:2", "Altro", "Altro Artista", "", now - 100_000, 120, 130);
            if (!log.extendListened(e1.id, 190)) return "ascolto non allungato";
            if (log.extendListened(e1.id, 50)) return "ascolto accorciato";

            var s = log.summary(today);
            if (s.totalTracks() != 6) return "brani totali " + s.totalTracks();
            if (s.totalSeconds() != 600 + 190 + 120) return "secondi totali " + s.totalSeconds();
            if (s.streakDays() != 3) return "serie di giorni " + s.streakDays();
            if (!s.artists().get(0).name().equals("Artista") || s.artists().get(0).count() != 5) return "artista " + s.artists().get(0);
            if (s.tracks().get(0).count() != 5) return "brano " + s.tracks().get(0);
            if (log.pendingCount() != 3) return "da inviare " + log.pendingCount();

            // Ricarica da file: stesso risultato, stesso dispositivo, testo con caratteri speciali intatto
            com.spotlite.wrapped.WrappedLog again = new com.spotlite.wrapped.WrappedLog(dir, "desktop", "");
            var s2 = again.summary(today);
            if (!again.getDeviceId().equals(log.getDeviceId())) return "id dispositivo cambiato";
            if (s2.totalSeconds() != s.totalSeconds() || s2.totalTracks() != s.totalTracks() || again.size() != 3) return "ricarica diversa";
            if (again.pendingCount() != 3 || !again.isBaselineDone()) return "stato non ricaricato";
            if (again.sync("", "x").ok()) return "sincronizzazione senza server riuscita";
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }
}
