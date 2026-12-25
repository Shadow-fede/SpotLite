package com.spotlite.engine;

import com.spotlite.api.SpotifyApiClient;
import com.spotlite.api.SpotifyApiException;
import com.spotlite.audio.AudioPlayer;
import com.spotlite.audio.BackgroundPlayerEngine;
import com.spotlite.audio.LibrespotEngine;
import com.spotlite.config.AppConfig;
import com.spotlite.models.*;
import com.spotlite.monitor.SystemMonitor;
import com.spotlite.util.PkceHelper;
import com.spotlite.wrapped.WrappedTracker;
import com.sun.net.httpserver.HttpServer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class SpotifyEngine {

    private static final Logger logger = LogManager.getLogger(SpotifyEngine.class);

    public interface EngineListener {
        void onStateUpdated();
    }

    private final AppConfig config;
    private final WrappedTracker tracker;
    private final SystemMonitor monitor;
    private final SpotifyApiClient apiClient;
    private final AudioPlayer audioPlayer;
    private final LibrespotEngine librespotEngine;
    private final BackgroundPlayerEngine backgroundPlayer;
    private final List<EngineListener> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);

    private ConnectionStatus connectionStatus = new ConnectionStatus.Starting();
    private PlaybackState playbackState = PlaybackState.STOPPED;
    private TrackInfo currentTrack = new TrackInfo();
    private int volume = 32768; // 0..65535
    private boolean shuffle = false;
    private String repeatMode = "off"; // "off", "context" o "track"
    private String activeDevice = "";
    private String activeDeviceId = "";
    private List<SpotifyDevice> availableDevices = new CopyOnWriteArrayList<>();
    private OAuthTokens currentTokens = null;

    // PROBLEMA 1 (Requisito 1): Conserva l'id utente in memoria dopo il login
    private String currentUserId = "";
    private String currentUserDisplayName = "";

    private HttpServer localHttpServer = null;
    private PkceHelper.PkcePair activePkce = null;
    private String pendingAuthUrl = null;
    private volatile boolean isRunning = true;
    private long lastWebPlayerOpenTime = 0;

    // Modello di posizione: ultima posizione nota + istante di campionamento (interpolazione fluida
    // tra un polling e l'altro) e protezione dopo un seek, così uno stato "vecchio" restituito dalla
    // Web API non riporta la barra indietro.
    private long positionSampledAt = System.currentTimeMillis();
    private long pendingSeekMs = -1;
    private long pendingSeekAt = 0;
    // Stessa protezione per il volume: dopo una modifica il polling può restituire ancora il valore vecchio
    private int pendingVolumePct = -1;
    private long pendingVolumeAt = 0;
    private static final long VOLUME_GUARD_MS = 5000;
    /** Il volume salvato alla chiusura e' gia' stato riapplicato in questa sessione. */
    private boolean startupVolumeRestored = false;
    private long playStateGuardUntil = 0;

    // Frequenza delle richieste a Spotify. I Client ID in Development Mode hanno una quota bassa:
    // superarla porta a un blocco 429 di molte ore, valido per tutti i dispositivi che usano quel Client ID.
    private static final long TICK_MS = 1000;
    private static final long PLAYING_POLL_MS = 5000;
    private static final long IDLE_POLL_MS = 15000;
    private static final long TRACK_END_MARGIN_MS = 800;
    private static final long COMMAND_SETTLE_MS = 600;
    private static final long DEVICES_POLL_MS = 60000;
    private static final long DEVICES_SETTLE_MS = 1500;
    private volatile long lastPlayerPollAt = 0, nextPlayerPollAt = 0, lastDevicesPollAt = 0;
    private volatile boolean lastPollHadStatus = false;

    public SpotifyEngine(AppConfig config, WrappedTracker tracker) {
        this.config = config;
        this.tracker = tracker;
        tracker.configureSync(config.getWrappedServerUrl(), config.getWrappedServerToken());
        this.monitor = new SystemMonitor();
        this.apiClient = new SpotifyApiClient();
        this.audioPlayer = new AudioPlayer();
        this.librespotEngine = new LibrespotEngine(config.getDeviceName() + " (Java Native)");
        this.librespotEngine.setBitrate(config.getBitrate());
        this.backgroundPlayer = new BackgroundPlayerEngine();
        CompletableFuture.runAsync(this.librespotEngine::start);
        CompletableFuture.runAsync(this.backgroundPlayer::start);
        this.volume = config.getInitialVolume();
        this.audioPlayer.setVolume((float) (this.volume / 65535.0));

        // Configura callback centralizzato per il refresh del token su HTTP 401
        this.apiClient.setTokenRefreshCallback(this::getRefreshedAccessToken);

        init();
    }

    private void init() {
        startLocalHttpServer();

        OAuthTokens saved = OAuthTokens.loadTokens();
        if (saved != null) {
            if (!saved.getClientId().equalsIgnoreCase(config.effectiveClientId())) {
                OAuthTokens.clearTokens();
                setConnectionStatus(new ConnectionStatus.WaitingForConnect(config.getDeviceName()));
            } else {
                this.currentTokens = saved;
                setConnectionStatus(new ConnectionStatus.Connecting("Spotify User"));
                CompletableFuture.runAsync(this::verifyAndRefreshToken);
            }
        } else {
            setConnectionStatus(new ConnectionStatus.WaitingForConnect(config.getDeviceName()));
        }

        // Ciclo di sincronizzazione: le richieste a Spotify partono solo quando servono (vedi syncLoop)
        scheduler.scheduleWithFixedDelay(this::syncLoop, 1, TICK_MS, TimeUnit.MILLISECONDS);
    }

    public void addListener(EngineListener l) {
        listeners.add(l);
    }

    public void removeListener(EngineListener l) {
        listeners.remove(l);
    }

    private void notifyListeners() {
        for (EngineListener l : listeners) {
            try {
                l.onStateUpdated();
            } catch (Exception ignored) {}
        }
    }

    private synchronized void setConnectionStatus(ConnectionStatus status) {
        this.connectionStatus = status;
        notifyListeners();
    }

    public synchronized ConnectionStatus getConnectionStatus() {
        return connectionStatus;
    }

    public synchronized PlaybackState getPlaybackState() {
        return playbackState;
    }

    public synchronized TrackInfo getCurrentTrack() {
        return currentTrack;
    }

    /** Posizione corrente stimata (ultima posizione nota + tempo trascorso se in riproduzione). */
    public synchronized long getInterpolatedPositionMs() {
        long pos = currentTrack.getPositionMs();
        if (playbackState == PlaybackState.PLAYING) pos += System.currentTimeMillis() - positionSampledAt;
        long dur = currentTrack.getDurationMs();
        if (dur > 0) pos = Math.min(pos, dur);
        return Math.max(0, pos);
    }

    public synchronized String getActiveDeviceName() {
        return activeDevice != null ? activeDevice : "";
    }

    private void anchorPosition(long posMs) {
        currentTrack.setPositionMs(Math.max(0, posMs));
        positionSampledAt = System.currentTimeMillis();
    }

    /** Cambia lo stato mantenendo continua la posizione interpolata. */
    private void changePlaybackState(PlaybackState next) {
        if (next == playbackState) return;
        anchorPosition(getInterpolatedPositionMs());
        playbackState = next;
    }

    public synchronized int getVolume() {
        return volume;
    }

    public synchronized boolean isShuffle() {
        return shuffle;
    }

    public synchronized String getRepeatMode() {
        return repeatMode;
    }

    public synchronized String getPendingAuthUrl() {
        return pendingAuthUrl;
    }

    public synchronized String getAccessToken() {
        if (currentTokens == null) return null;
        if (!currentTokens.isValid()) {
            return getRefreshedAccessToken();
        }
        return currentTokens.getAccessToken();
    }

    public synchronized String getCurrentUserId() {
        return currentUserId;
    }

    public synchronized String getCurrentUserDisplayName() {
        return currentUserDisplayName;
    }

    public synchronized String getActiveDeviceId() {
        return activeDeviceId;
    }

    public synchronized List<SpotifyDevice> getAvailableDevices() {
        return Collections.unmodifiableList(availableDevices);
    }

    public SpotifyApiClient getApiClient() {
        return apiClient;
    }

    public SystemMonitor getMonitor() {
        return monitor;
    }

    public WrappedTracker getTracker() {
        return tracker;
    }

    public AppConfig getConfig() {
        return config;
    }

    // --- Sincronizzazione Riproduzione & Dispositivi Spotify Connect ---

    /**
     * Ogni quanto chiedere lo stato a Spotify. Tra un polling e l'altro la posizione è interpolata,
     * quindi basta un intervallo largo; verso la fine del brano si chiede subito dopo il cambio.
     */
    private synchronized long nextPlayerPollDelay() {
        if (playbackState != PlaybackState.PLAYING) return IDLE_POLL_MS;
        long dur = currentTrack.getDurationMs();
        if (dur <= 0) return PLAYING_POLL_MS;
        long remaining = dur - getInterpolatedPositionMs();
        return Math.max(TICK_MS, Math.min(PLAYING_POLL_MS, remaining + TRACK_END_MARGIN_MS));
    }

    private void syncLoop() {
        if (!isRunning) return;
        monitor.update();

        // Durante un blocco 429 non si chiede nulla a Spotify: ogni richiesta allungherebbe il blocco
        String token = apiClient.isRateLimited() ? null : getAccessToken();
        if (token != null) {
            long now = System.currentTimeMillis();
            long lastCommand = apiClient.getLastPlayerCommandAt();

            // 1. Stato riproduzione: poco dopo un comando, verso la fine del brano e a intervalli regolari
            boolean afterCommand = lastCommand > lastPlayerPollAt && now - lastCommand >= COMMAND_SETTLE_MS;
            if (afterCommand || now >= nextPlayerPollAt) {
                lastPlayerPollAt = now;
                SpotifyApiClient.PlaybackStatus status = apiClient.getCurrentlyPlaying(token);
                lastPollHadStatus = status != null;
                if (status != null) {
                    handlePlaybackUpdate(status);
                } else if (audioPlayer.isPlaying()) {
                    handleLocalPlaybackUpdate();
                }
                nextPlayerPollAt = System.currentTimeMillis() + nextPlayerPollDelay();
            } else if (!lastPollHadStatus && audioPlayer.isPlaying()) {
                handleLocalPlaybackUpdate();
            }

            // 2. Elenco dispositivi Connect (GET /v1/me/player/devices): cambia di rado, il dispositivo
            //    attivo arriva già con lo stato di riproduzione
            boolean devicesAfterCommand = lastCommand > lastDevicesPollAt && now - lastCommand >= DEVICES_SETTLE_MS;
            if (!devicesAfterCommand && now - lastDevicesPollAt < DEVICES_POLL_MS) return;
            lastDevicesPollAt = now;
            try {
                List<SpotifyDevice> devs = apiClient.getAvailableDevices(token);
                this.availableDevices = new CopyOnWriteArrayList<>(devs);
                boolean foundActive = false;
                for (SpotifyDevice d : devs) {
                    if (d.isActive()) {
                        this.activeDeviceId = d.id();
                        this.activeDevice = d.name();
                        foundActive = true;
                        break;
                    }
                }
                // Se nessun dispositivo è esplicitamente 'active' ma activeDeviceId è vuoto e ci sono dispositivi
                if (!foundActive && (activeDeviceId == null || activeDeviceId.isBlank()) && !devs.isEmpty()) {
                    this.activeDeviceId = devs.get(0).id();
                    this.activeDevice = devs.get(0).name();
                }
            } catch (Exception ignored) {}
        } else if (audioPlayer.isPlaying()) {
            handleLocalPlaybackUpdate();
        }
    }

    private synchronized void handlePlaybackUpdate(SpotifyApiClient.PlaybackStatus status) {
        String newUri = (status.trackUri() != null) ? status.trackUri() : "";
        boolean trackChanged = !newUri.isBlank() && !newUri.equalsIgnoreCase(currentTrack.getUri());
        // Stesso brano ripartito da capo dopo essere arrivato quasi alla fine (ripeti brano): è un nuovo ascolto
        long dur = currentTrack.getDurationMs();
        boolean restarted = !trackChanged && !newUri.isBlank() && dur > 0
                && currentTrack.getPositionMs() >= Math.max(dur - 15_000, dur / 2)
                && status.progressMs() < 5_000;

        if (trackChanged || restarted) {
            // Il brano precedente è finito: registralo (valido o scartato) prima di passare al successivo
            finishCurrentTrack();

            // Inizializza nuovo brano
            currentTrack = new TrackInfo(
                    status.trackUri(),
                    status.trackName(),
                    status.artistName(),
                    status.albumName(),
                    status.durationMs()
            );
            pendingSeekMs = -1;
        }
        if (status.imageUrl() != null && !status.imageUrl().isBlank()) {
            currentTrack.setImageUrl(status.imageUrl());
        }
        if (status.durationMs() > 0) currentTrack.setDurationMs(status.durationMs());

        long now = System.currentTimeMillis();
        PlaybackState reportedState = status.isPlaying() ? PlaybackState.PLAYING : PlaybackState.PAUSED;
        if (trackChanged || now >= playStateGuardUntil) {
            changePlaybackState(reportedState);
        }

        boolean acceptPosition = true;
        if (pendingSeekMs >= 0) {
            long elapsed = now - pendingSeekAt;
            long expected = pendingSeekMs + (playbackState == PlaybackState.PLAYING ? elapsed : 0);
            long reported = status.progressMs();
            if (Math.abs(reported - expected) < 2500 || Math.abs(reported - pendingSeekMs) < 2500 || elapsed > 6000) {
                pendingSeekMs = -1;
            } else {
                acceptPosition = false; // stato precedente al seek: ignorato
            }
        }
        if (acceptPosition) {
            currentTrack.updatePosition(status.progressMs());
            positionSampledAt = now;
        }

        this.shuffle = status.shuffle();
        this.repeatMode = status.repeatState();
        int reportedVol = status.volumePercent();
        restoreSavedVolumeOnce(status, reportedVol, now);
        if (pendingVolumePct >= 0) {
            if (Math.abs(reportedVol - pendingVolumePct) <= 2 || now - pendingVolumeAt > VOLUME_GUARD_MS) {
                pendingVolumePct = -1;
            }
        }
        if (pendingVolumePct < 0 && reportedVol >= 0) {
            this.volume = (int) ((reportedVol / 100.0) * 65535.0);
        }
        if (status.deviceId() != null && !status.deviceId().isBlank()) {
            this.activeDeviceId = status.deviceId();
        }
        if (status.deviceName() != null && !status.deviceName().isBlank()) {
            this.activeDevice = status.deviceName();
        }

        notifyListeners();
    }

    private synchronized void handleLocalPlaybackUpdate() {
        long pos = audioPlayer.getPositionMs();
        currentTrack.updatePosition(pos);
        positionSampledAt = System.currentTimeMillis();
        this.playbackState = audioPlayer.isPlaying() ? PlaybackState.PLAYING : PlaybackState.PAUSED;
        notifyListeners();
    }

    /** Chiamato quando il brano corrente sta per essere sostituito (successivo, nuovo brano, nuova playlist). */
    public synchronized void recordCurrentTrackIfEligible() {
        if (finishCurrentTrack()) notifyListeners();
    }

    /**
     * Registra una sola volta il brano corrente nel Wrapped: valido se ascoltato davvero per almeno 30 secondi,
     * altrimenti finisce nella cronologia come scartato. Le anteprime locali non contano.
     */
    private boolean finishCurrentTrack() {
        if (currentTrack.isScrobbled() || currentTrack.isPreview() || currentTrack.getTitle().isBlank()
                || currentTrack.getUri() == null || currentTrack.getUri().isBlank()
                || (!currentTrack.isWrappedEligible() && currentTrack.getListenedMs() < 5_000)) {
            return false;
        }
        currentTrack.setScrobbled(true);
        tracker.recordTrack(currentTrack, currentTrack.getListenedMs());
        return true;
    }

    // --- Comandi Player & Risoluzione Dispositivi Spotify Connect ---

    public synchronized String ensureActiveDeviceId(String token) {
        if (token == null || token.isBlank()) return null;

        // Interroga l'API per aggiornare i dispositivi
        try {
            List<SpotifyDevice> fresh = apiClient.getAvailableDevices(token);
            if (fresh != null && !fresh.isEmpty()) {
                this.availableDevices = new CopyOnWriteArrayList<>(fresh);
            }

            // Se activeDeviceId è già presente nei dispositivi noti, mantienilo
            if (activeDeviceId != null && !activeDeviceId.isBlank()) {
                for (SpotifyDevice d : this.availableDevices) {
                    if (d.id().equalsIgnoreCase(activeDeviceId)) {
                        return activeDeviceId;
                    }
                }
                // Se la lista è temporaneamente vuota dall'API ma abbiamo un ID appena registrato
                if (fresh == null || fresh.isEmpty()) {
                    return activeDeviceId;
                }
            }

            if (fresh == null) fresh = List.of();

            // Priorità 1: Se il nostro player Web Connect o nativo è presente, selezionalo!
            for (SpotifyDevice d : fresh) {
                if (d.name().toLowerCase().contains("web connect") || d.name().toLowerCase().contains("spotlite")) {
                    this.activeDeviceId = d.id();
                    this.activeDevice = d.name();
                    return d.id();
                }
            }

            // Priorità 2: Dispositivo già attivo
            for (SpotifyDevice d : fresh) {
                if (d.isActive() && !d.isRestricted()) {
                    this.activeDeviceId = d.id();
                    this.activeDevice = d.name();
                    return d.id();
                }
            }

            // Priorità 3: Qualsiasi dispositivo non ristretto (es. Spotify Desktop, speaker)
            for (SpotifyDevice d : fresh) {
                if (!d.isRestricted()) {
                    this.activeDeviceId = d.id();
                    this.activeDevice = d.name();
                    return d.id();
                }
            }

            if (fresh.isEmpty()) {
                if (backgroundPlayer != null) {
                    backgroundPlayer.start();
                }
                // Attendi fino a 3 secondi (polling ogni 250ms) che il player si registri via /device-ready
                for (int wait = 0; wait < 12; wait++) {
                    if (activeDeviceId != null && !activeDeviceId.isBlank()) {
                        logger.info("[DEVICE DISCOVERY] Player Web Connect registrato dopo {} ms: id={}", wait * 250, activeDeviceId);
                        return activeDeviceId;
                    }
                    try { Thread.sleep(250); } catch (InterruptedException ignored) {}
                }
                if (activeDeviceId != null && !activeDeviceId.isBlank()) {
                    return activeDeviceId;
                }
            }
        } catch (Exception ignored) {}

        return null;
    }

    public synchronized String getActiveDeviceNameOrId() {
        if (activeDevice != null && !activeDevice.isBlank()) return activeDevice;
        if (activeDeviceId != null && !activeDeviceId.isBlank()) return activeDeviceId;
        return "Dispositivo Spotify Connect";
    }

    public synchronized void setActiveDeviceId(String devId, String devName) {
        this.activeDeviceId = (devId != null) ? devId : "";
        if (devName != null && !devName.isBlank()) {
            this.activeDevice = devName;
        }
        notifyListeners();
    }

    public void openWebConnectPlayer() {
        // Tenta prima di avviare il player in background (nessuna scheda visibile nel browser)
        if (backgroundPlayer != null && backgroundPlayer.start()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastWebPlayerOpenTime < 8000) {
            return;
        }
        lastWebPlayerOpenTime = now;
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(new java.net.URI("http://127.0.0.1:5588/player"));
            }
        } catch (Exception e) {
            System.err.println("Impossibile aprire il browser per Web Connect Player: " + e.getMessage());
        }
    }

    public void openSpotifyDesktop() {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(new java.net.URI("spotify:"));
            }
        } catch (Exception ignored) {}
    }

    public PlayResult playPause() {
        String token = getAccessToken();
        if (token != null) {
            if (playbackState == PlaybackState.PLAYING) {
                apiClient.pause(token, activeDeviceId);
                if (audioPlayer.isPlaying()) audioPlayer.pause();
                synchronized (this) {
                    changePlaybackState(PlaybackState.PAUSED);
                    playStateGuardUntil = System.currentTimeMillis() + 2500;
                }
                notifyListeners();
                return PlayResult.ok("Riproduzione in pausa");
            } else {
                String devId = ensureActiveDeviceId(token);
                if (devId == null || devId.isBlank()) {
                    openWebConnectPlayer();
                    return PlayResult.noDevice("Nessun dispositivo Spotify Connect attivo. È stato aperto il Web Connect Player nel browser.");
                }

                SpotifyApiClient.PlayerCommandResult res = apiClient.play(token, devId, null, null, null, null);
                if (!res.success() && currentTrack != null && currentTrack.getUri() != null && !currentTrack.getUri().isBlank()) {
                    res = apiClient.play(token, devId, null, List.of(currentTrack.getUri()), null, null);
                }

                if (res.success()) {
                    if (!audioPlayer.isPlaying()) audioPlayer.resume();
                    synchronized (this) {
                        changePlaybackState(PlaybackState.PLAYING);
                        playStateGuardUntil = System.currentTimeMillis() + 2500;
                    }
                    notifyListeners();
                    return PlayResult.ok("Riproduzione ripresa su " + getActiveDeviceNameOrId());
                } else if (res.isNoActiveDevice()) {
                    apiClient.transferPlayback(token, devId, true);
                    this.playbackState = PlaybackState.PLAYING;
                    notifyListeners();
                    return PlayResult.ok("Riproduzione trasferita su " + getActiveDeviceNameOrId());
                } else {
                    return PlayResult.error("Impossibile riprendere: " + res.message(), res.statusCode());
                }
            }
        } else if (audioPlayer.isPlaying()) {
            audioPlayer.pause();
            this.playbackState = PlaybackState.PAUSED;
            notifyListeners();
            return PlayResult.ok("Riproduzione locale in pausa");
        }
        return PlayResult.error("Non autenticato su Spotify", 401);
    }

    public void next() {
        logger.info("[ENGINE PLAYER] Comando traccia successiva (next) richiesto");
        String token = getAccessToken();
        if (token != null) {
            recordCurrentTrackIfEligible();
            apiClient.next(token, activeDeviceId);
        }
    }

    public void prev() {
        logger.info("[ENGINE PLAYER] Comando traccia precedente (previous) richiesto");
        String token = getAccessToken();
        if (token != null) {
            recordCurrentTrackIfEligible();
            apiClient.previous(token, activeDeviceId);
        }
    }

    public void seek(long positionMs) {
        logger.info("[ENGINE PLAYER] Comando seek a {} ms richiesto", positionMs);
        String token = getAccessToken();
        if (token != null) {
            synchronized (this) {
                long dur = currentTrack.getDurationMs();
                long target = dur > 0 ? Math.max(0, Math.min(positionMs, dur - 500)) : Math.max(0, positionMs);
                anchorPosition(target);
                pendingSeekMs = target;
                pendingSeekAt = System.currentTimeMillis();
                positionMs = target;
            }
            notifyListeners();
            apiClient.seek(token, positionMs, activeDeviceId);
        }
    }

    /**
     * Salta in avanti di {@code count} brani nella coda di Spotify Connect (la Web API non permette di
     * saltare direttamente a un elemento della coda: si inviano comandi "next" consecutivi).
     */
    public PlayResult skipForward(int count) {
        String token = getAccessToken();
        if (token == null) return PlayResult.error("Non sei autenticato. Effettua il login a Spotify.", 401);
        int n = Math.max(1, Math.min(count, 30));
        recordCurrentTrackIfEligible();
        for (int i = 0; i < n; i++) {
            if (!apiClient.next(token, activeDeviceId)) {
                return i == 0 ? PlayResult.error("Impossibile passare al brano scelto", 500)
                        : PlayResult.ok("Saltati " + i + " brani");
            }
            try { Thread.sleep(180); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return PlayResult.ok(n == 1 ? "Brano successivo" : "Saltati " + n + " brani");
    }

    /**
     * Al primo stato ricevuto dopo l'avvio riporta il volume a quello salvato alla chiusura precedente,
     * se il dispositivo attivo e' uno dei player di SpotLite (Web Connect o librespot) e Spotify ne riporta
     * un altro. Il volume di altri dispositivi (telefono, casse) non viene toccato.
     */
    private void restoreSavedVolumeOnce(SpotifyApiClient.PlaybackStatus status, int reportedVol, long now) {
        if (startupVolumeRestored || reportedVol < 0) return;
        String devId = status.deviceId();
        if (devId == null || devId.isBlank()) return;
        startupVolumeRestored = true;
        if (!isSpotLiteDevice(status.deviceName())) return;
        int savedPct = (int) Math.round(config.getInitialVolume() / 65535.0 * 100.0);
        if (Math.abs(reportedVol - savedPct) <= 2) return;
        logger.info("[ENGINE PLAYER] Ripristino volume salvato: {}% (il dispositivo riportava {}%)", savedPct, reportedVol);
        this.volume = config.getInitialVolume();
        pendingVolumePct = savedPct;
        pendingVolumeAt = now;
        CompletableFuture.runAsync(() -> {
            String token = getAccessToken();
            if (token != null) apiClient.setVolume(token, savedPct, devId);
        });
    }

    private boolean isSpotLiteDevice(String name) {
        if (name == null || name.isBlank()) return false;
        return name.contains("SpotLite") || name.startsWith(config.getDeviceName());
    }

    /**
     * Imposta il volume (0..65535) sull'audio locale e sul dispositivo Spotify Connect attivo.
     * Il valore resta protetto per qualche secondo dal polling, che potrebbe restituire ancora quello vecchio.
     */
    public PlayResult setVolume(int vol) {
        int pct;
        synchronized (this) {
            this.volume = Math.max(0, Math.min(65535, vol));
            pct = (int) Math.round((this.volume / 65535.0) * 100.0);
            pendingVolumePct = pct;
            pendingVolumeAt = System.currentTimeMillis();
        }
        logger.info("[ENGINE PLAYER] Impostazione volume a: {}% (raw: {})", pct, this.volume);
        audioPlayer.setVolume(pct / 100.0f);
        if (config != null) {
            config.setInitialVolume(this.volume);
            config.save();
        }
        notifyListeners();
        String token = getAccessToken();
        if (token == null) return PlayResult.ok("Volume " + pct + "%");
        SpotifyApiClient.PlayerCommandResult res = apiClient.setVolume(token, pct, activeDeviceId);
        if (res.success()) return PlayResult.ok("Volume " + pct + "%");
        synchronized (this) { pendingVolumePct = -1; }
        if (res.isNoActiveDevice()) {
            return PlayResult.noDevice("Nessun dispositivo attivo: il volume verrà applicato all'avvio della riproduzione");
        }
        if (res.statusCode() == 403) {
            return PlayResult.error("Questo dispositivo non consente di regolare il volume da remoto", 403);
        }
        return PlayResult.error("Volume non applicato: " + res.message(), res.statusCode());
    }

    public void setShuffle(boolean shuf) {
        logger.info("[ENGINE PLAYER] Impostazione shuffle: {}", shuf);
        this.shuffle = shuf;
        String token = getAccessToken();
        if (token != null) {
            apiClient.setShuffle(token, shuf, activeDeviceId);
        }
        notifyListeners();
    }

    /** Passa al modo successivo: spento, playlist, brano. */
    public void cycleRepeat() {
        String mode;
        synchronized (this) {
            mode = switch (repeatMode) {
                case "off" -> "context";
                case "context" -> "track";
                default -> "off";
            };
            repeatMode = mode;
        }
        logger.info("[ENGINE PLAYER] Impostazione repeat: {}", mode);
        notifyListeners();
        String token = getAccessToken();
        if (token != null) {
            apiClient.setRepeat(token, mode, activeDeviceId);
        }
    }

    public PlayResult playTrack(SearchResultItem item) {
        return playTrack(item, null, -1, Collections.emptyList());
    }

    public PlayResult playTrackInPlaylist(SearchResultItem item, String playlistUri, int index, List<SearchResultItem> playlistTracks) {
        return playTrack(item, playlistUri, index, playlistTracks);
    }

    public PlayResult playTrack(SearchResultItem item, String playlistUri, int index, List<SearchResultItem> playlistTracks) {
        if (item == null) {
            return PlayResult.error("Nessun brano selezionato", 400);
        }
        recordCurrentTrackIfEligible();

        this.currentTrack = new TrackInfo(
                item.uri(),
                item.title(),
                item.artist(),
                item.album(),
                item.durationMs()
        );
        this.currentTrack.setPreviewUrl(item.previewUrl());
        this.currentTrack.setImageUrl(item.imageUrl());
        this.positionSampledAt = System.currentTimeMillis();
        this.pendingSeekMs = -1;

        String token = getAccessToken();
        if (token == null) {
            return PlayResult.error("Non sei autenticato. Effettua il login a Spotify.", 401);
        }

        String devId = ensureActiveDeviceId(token);
        if (devId == null || devId.isBlank()) {
            openWebConnectPlayer();
            setConnectionStatus(new ConnectionStatus.Connected(currentUserDisplayName.isBlank() ? "Spotify User" : currentUserDisplayName));
            notifyListeners();
            return PlayResult.noDevice("Nessun dispositivo Spotify Connect attivo. È stato aperto il Web Connect Player nel browser.");
        }

        SpotifyApiClient.PlayerCommandResult res;
        if (playlistUri != null && !playlistUri.isBlank()) {
            String normUri = toContextUri(playlistUri);
            res = apiClient.play(token, devId, normUri, null, item.uri(), (index >= 0 ? index : null));
            if (!res.success() && playlistTracks != null && !playlistTracks.isEmpty()) {
                res = apiClient.play(token, devId, null, uriWindow(playlistTracks, Math.max(0, index)), null, 0);
            }
        } else {
            res = apiClient.play(token, devId, null, List.of(item.uri()), null, null);
        }

        // Se errore 404 No Active Device, tenta un transferPlayback esplicito con play: true e riprova
        if (res.isNoActiveDevice()) {
            boolean transferred = apiClient.transferPlayback(token, devId, true);
            if (transferred) {
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                if (playlistUri != null && !playlistUri.isBlank()) {
                    String normUri = toContextUri(playlistUri);
                    res = apiClient.play(token, devId, normUri, null, item.uri(), (index >= 0 ? index : null));
                } else {
                    res = apiClient.play(token, devId, null, List.of(item.uri()), null, null);
                }
            }
        }

        if (res.success()) {
            this.playbackState = PlaybackState.PLAYING;
            notifyListeners();
            return PlayResult.ok("Riproduzione avviata: \"" + item.title() + "\" su " + getActiveDeviceNameOrId());
        }

        // Fallback anteprima audio locale se previewUrl è disponibile
        if (item.previewUrl() != null && !item.previewUrl().isBlank()) {
            currentTrack.setPreview(true);
            audioPlayer.playStream(item.previewUrl());
            this.playbackState = PlaybackState.PLAYING;
            notifyListeners();
            return PlayResult.ok("Riproduzione anteprima audio locale: \"" + item.title() + "\"");
        }

        if (res.isPremiumRequired()) {
            return PlayResult.error("Spotify Connect richiede un account Spotify Premium.", 403);
        }

        return PlayResult.error("Impossibile avviare: " + res.message(), res.statusCode());
    }

    /**
     * URI di contesto per Spotify Connect: gli URI completi (playlist, album, raccolta
     * "Brani preferiti" spotify:user:...:collection) restano invariati, un id nudo è una playlist.
     */
    private String toContextUri(String playlistUri) {
        if (playlistUri == null || playlistUri.isBlank()) return null;
        if (SpotifyApiClient.isLikedTracks(playlistUri) && !playlistUri.startsWith("spotify:")) {
            return SpotifyApiClient.likedTracksUri(currentUserId);
        }
        return playlistUri.startsWith("spotify:") ? playlistUri : "spotify:playlist:" + playlistUri;
    }

    /** Finestra di al massimo 100 URI a partire dal brano scelto (limite del body di /me/player/play). */
    private static List<String> uriWindow(List<SearchResultItem> tracks, int fromIndex) {
        int from = Math.min(Math.max(0, fromIndex), Math.max(0, tracks.size() - 1));
        return tracks.subList(from, Math.min(tracks.size(), from + 100)).stream()
                .map(SearchResultItem::uri).filter(u -> u != null && !u.isBlank()).toList();
    }

    public PlayResult playPlaylist(String playlistUri, List<SearchResultItem> playlistTracks) {
        recordCurrentTrackIfEligible();
        String token = getAccessToken();
        if (token == null) {
            return PlayResult.error("Non sei autenticato. Effettua il login a Spotify.", 401);
        }

        String devId = ensureActiveDeviceId(token);
        if (devId == null || devId.isBlank()) {
            openWebConnectPlayer();
            return PlayResult.noDevice("Nessun dispositivo Spotify Connect attivo. È stato aperto il Web Connect Player nel browser.");
        }

        String contextUri = toContextUri(playlistUri);

        SpotifyApiClient.PlayerCommandResult res = apiClient.play(token, devId, contextUri, null, null, 0);

        if (!res.success() && playlistTracks != null && !playlistTracks.isEmpty()) {
            List<String> uris = uriWindow(playlistTracks, 0);
            if (!uris.isEmpty()) {
                res = apiClient.play(token, devId, null, uris, null, 0);
            }
        }

        if (res.isNoActiveDevice()) {
            boolean transferred = apiClient.transferPlayback(token, devId, true);
            if (transferred) {
                try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                res = apiClient.play(token, devId, contextUri, null, null, 0);
            }
        }

        if (res.success()) {
            if (playlistTracks != null && !playlistTracks.isEmpty()) {
                SearchResultItem first = playlistTracks.get(0);
                this.currentTrack = new TrackInfo(first.uri(), first.title(), first.artist(), first.album(), first.durationMs());
                this.currentTrack.setImageUrl(first.imageUrl());
                this.positionSampledAt = System.currentTimeMillis();
            }
            this.playbackState = PlaybackState.PLAYING;
            notifyListeners();
            return PlayResult.ok("Riproduzione playlist avviata su " + getActiveDeviceNameOrId());
        }

        if (res.isPremiumRequired()) {
            return PlayResult.error("Spotify Connect richiede un account Spotify Premium per la riproduzione.", 403);
        }

        return PlayResult.error("Impossibile avviare la playlist: " + res.message(), res.statusCode());
    }

    public PlayResult playPlaylist(String playlistUri) {
        return playPlaylist(playlistUri, Collections.emptyList());
    }

    public boolean transferPlayback(String deviceId) {
        String token = getAccessToken();
        if (token != null && deviceId != null && !deviceId.isBlank()) {
            boolean ok = apiClient.transferPlayback(token, deviceId, false);
            if (ok) {
                this.activeDeviceId = deviceId;
                for (SpotifyDevice d : availableDevices) {
                    if (d.id().equalsIgnoreCase(deviceId)) {
                        this.activeDevice = d.name();
                        break;
                    }
                }
                notifyListeners();
            }
            return ok;
        }
        return false;
    }

    // --- Autenticazione OAuth 2.0 PKCE & Web Playback SDK Bridge ---

    private void startLocalHttpServer() {
        if (localHttpServer != null) return;
        try {
            logger.info("[HTTP SERVER] Avvio server HTTP locale su 127.0.0.1:5588...");
            this.localHttpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 5588), 0);

            // Handler per OAuth Login callback
            localHttpServer.createContext("/login", exchange -> {
                logger.info("[HTTP SERVER] Richiesta ricevuta: GET /login da {}", exchange.getRemoteAddress());
                String query = exchange.getRequestURI().getQuery();
                String code = PkceHelper.extractCodeFromInput(query);

                String html = """
                        <!DOCTYPE html><html><head><meta charset="utf-8"><title>SpotLite - Autenticato</title>
                        <style>body{background-color:#121212;color:#ffffff;font-family:-apple-system,BlinkMacSystemFont,sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;}
                        .card{background:#181818;padding:40px;border-radius:16px;text-align:center;max-width:420px;box-shadow:0 8px 24px rgba(0,0,0,0.5);}
                        h1{color:#1DB954;margin-top:0;font-size:26px;}
                        .badge{background:#1DB954;color:#000;font-weight:bold;padding:8px 16px;border-radius:20px;display:inline-block;margin:16px 0;}
                        p{color:#b3b3b3;line-height:1.5;}
                        </style></head><body><div class="card"><h1>🟢 SpotLite</h1>
                        <div class="badge">Accesso autorizzato!</div>
                        <p>Autenticazione Spotify completata con successo.<br>Puoi chiudere questa scheda e tornare all'applicazione.</p>
                        </div></body></html>
                        """;
                byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }

                if (code != null && !code.isBlank()) {
                    logger.info("[HTTP SERVER] Codice autorizzazione OAuth intercettato. Avvio scambio token in background...");
                    CompletableFuture.runAsync(() -> completeOAuthWithCode(code));
                }
            });

            // Endpoint per ottenere il token attuale (usato da Web Connect Player)
            localHttpServer.createContext("/current-token", exchange -> {
                logger.debug("[HTTP SERVER] Richiesta ricevuta: GET /current-token da {}", exchange.getRemoteAddress());
                String tok = getAccessToken();
                byte[] bytes = (tok != null ? tok : "").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });

            // Endpoint di log diagnostico dal Web Player
            localHttpServer.createContext("/player-log", exchange -> {
                String q = exchange.getRequestURI().getQuery();
                if (q != null) {
                    try {
                        String decoded = java.net.URLDecoder.decode(q, StandardCharsets.UTF_8);
                        logger.info("[WEB PLAYER LOG] {}", decoded);
                    } catch (Exception ignored) {
                        logger.info("[WEB PLAYER LOG] {}", q);
                    }
                }
                exchange.sendResponseHeaders(204, -1);
            });

            // Handler per Web Playback SDK Player integrato
            localHttpServer.createContext("/player", exchange -> {
                logger.info("[HTTP SERVER] Richiesta ricevuta: GET /player da {} (Web Playback SDK Player)", exchange.getRemoteAddress());
                String html = """
                        <!DOCTYPE html>
                        <html lang="it">
                        <head>
                            <meta charset="utf-8">
                            <title>SpotLite — Web Connect Player</title>
                            <style>
                                body {
                                    background-color: #121212;
                                    color: #ffffff;
                                    font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif;
                                    display: flex;
                                    align-items: center;
                                    justify-content: center;
                                    height: 100vh;
                                    margin: 0;
                                }
                                .card {
                                    background: #181818;
                                    padding: 24px;
                                    border-radius: 14px;
                                    text-align: center;
                                    max-width: 440px;
                                    width: 90%;
                                    box-shadow: 0 10px 28px rgba(0,0,0,0.7);
                                    border: 1px solid #282828;
                                }
                                h2 { color: #1DB954; margin: 0 0 8px 0; font-size: 20px; }
                                p { color: #b3b3b3; font-size: 13px; line-height: 1.4; margin: 6px 0; }
                                .badge {
                                    background: #242424;
                                    padding: 12px;
                                    border-radius: 8px;
                                    margin: 14px 0;
                                    font-size: 13px;
                                    border: 1px solid #333;
                                    word-break: break-all;
                                }
                                .btn {
                                    background: #1DB954;
                                    color: #000;
                                    font-weight: bold;
                                    font-size: 14px;
                                    border: none;
                                    padding: 12px 24px;
                                    border-radius: 24px;
                                    cursor: pointer;
                                    margin-top: 10px;
                                    transition: transform 0.1s ease, background 0.2s ease;
                                }
                                .btn:hover { background: #1ed760; transform: scale(1.03); }
                                .status-dot {
                                    display: inline-block;
                                    width: 10px;
                                    height: 10px;
                                    border-radius: 50%;
                                    background: #ffb800;
                                    margin-right: 6px;
                                }
                                .status-dot.active { background: #1DB954; }
                                .status-dot.error { background: #ff4444; }
                            </style>
                            <script>
                                function logToServer(msg, type) {
                                    type = type || 'info';
                                    fetch('/player-log?type=' + encodeURIComponent(type) + '&msg=' + encodeURIComponent(msg)).catch(function(){});
                                }
                                window.onerror = function(msg, url, line) {
                                    logToServer('JS Error: ' + msg + ' at ' + url + ':' + line, 'error');
                                };

                                var spotifyPlayer = null;
                                var playerInitialized = false;

                                function setStatus(text, type) {
                                    var el = document.getElementById('status');
                                    if (el) el.innerHTML = text;
                                    var dot = document.getElementById('dot');
                                    if (dot) dot.className = 'status-dot' + (type ? ' ' + type : '');
                                }

                                function initSpotifyPlayer() {
                                    if (playerInitialized) return;
                                    if (typeof Spotify === 'undefined' || !Spotify.Player) {
                                        logToServer('Attesa caricamento Spotify SDK...', 'warn');
                                        return;
                                    }
                                    playerInitialized = true;
                                    logToServer('Inizializzazione Spotify.Player...', 'info');

                                    spotifyPlayer = new Spotify.Player({
                                        name: 'SpotLite (Web Connect)',
                                        getOAuthToken: function(cb) {
                                            logToServer('Richiesta token per SDK via /current-token', 'info');
                                            fetch('/current-token')
                                                .then(function(r) { return r.text(); })
                                                .then(function(tok) {
                                                    if (tok && tok.length > 15) {
                                                        logToServer('Token ottenuto con successo (len=' + tok.length + ')', 'info');
                                                        cb(tok);
                                                    } else {
                                                        logToServer('Token vuoto o non valido ricevuto da /current-token', 'error');
                                                    }
                                                })
                                                .catch(function(err) {
                                                    logToServer('Errore fetch /current-token: ' + err.message, 'error');
                                                });
                                        },
                                        volume: __SPOTLITE_VOLUME__
                                    });

                                    spotifyPlayer.addListener('ready', function(data) {
                                        var devId = data.device_id;
                                        logToServer('READY! Registrato device_id=' + devId, 'ready');
                                        setStatus('<b>Dispositivo Connesso!</b><br><small>ID: ' + devId + '</small>', 'active');
                                        var actBtn = document.getElementById('activateBtn');
                                        if (actBtn) actBtn.style.display = 'inline-block';
                                        fetch('/device-ready?id=' + encodeURIComponent(devId));
                                    });

                                    spotifyPlayer.addListener('not_ready', function(data) {
                                        logToServer('NOT_READY: ' + data.device_id, 'warn');
                                        setStatus('Dispositivo disconnesso (' + data.device_id + ')', 'error');
                                    });

                                    spotifyPlayer.addListener('player_state_changed', function(state) {
                                        if (!state || !state.track_window || !state.track_window.current_track) return;
                                        var track = state.track_window.current_track;
                                        var info = document.getElementById('trackInfo');
                                        if (info) {
                                            info.style.display = 'block';
                                            var artists = track.artists ? track.artists.map(function(a){ return a.name; }).join(', ') : '';
                                            info.innerText = '🎵 In riproduzione: ' + track.name + (artists ? ' — ' + artists : '');
                                        }
                                        if (!state.paused) {
                                            setStatus('<b>In Riproduzione Attiva</b> 🔊', 'active');
                                        }
                                    });

                                    spotifyPlayer.addListener('initialization_error', function(e) {
                                        logToServer('initialization_error: ' + e.message, 'error');
                                        setStatus('Errore inizializzazione Widevine/DRM: ' + e.message, 'error');
                                    });

                                    spotifyPlayer.addListener('authentication_error', function(e) {
                                        logToServer('authentication_error: ' + e.message, 'error');
                                        setStatus('Errore autenticazione token: ' + e.message, 'error');
                                    });

                                    spotifyPlayer.addListener('account_error', function(e) {
                                        logToServer('account_error: ' + e.message, 'error');
                                        setStatus('Errore account (Richiesto Spotify Premium): ' + e.message, 'error');
                                    });

                                    spotifyPlayer.addListener('playback_error', function(e) {
                                        logToServer('playback_error: ' + e.message, 'error');
                                        setStatus('Errore riproduzione: ' + e.message, 'error');
                                    });

                                    logToServer('Avvio spotifyPlayer.connect()...', 'info');
                                    spotifyPlayer.connect().then(function(success) {
                                        logToServer('Risultato connect(): ' + success, 'info');
                                        if (!success) {
                                            setStatus('Connessione al server Spotify fallita. Verifica account Premium.', 'error');
                                        }
                                    }).catch(function(err) {
                                        logToServer('Eccezione connect(): ' + err.message, 'error');
                                    });
                                }

                                // Spotify SDK callback obbligatorio definito PRIMA del caricamento dello script
                                window.onSpotifyWebPlaybackSDKReady = function() {
                                    logToServer('Evento onSpotifyWebPlaybackSDKReady intercettato con successo!', 'info');
                                    initSpotifyPlayer();
                                };

                                // Fallback polling di sicurezza
                                var pollTimer = setInterval(function() {
                                    if (typeof Spotify !== 'undefined' && Spotify.Player && !playerInitialized) {
                                        clearInterval(pollTimer);
                                        logToServer('Fallback: Spotify.Player rilevato tramite polling', 'info');
                                        initSpotifyPlayer();
                                    }
                                }, 200);

                                function activatePlayer() {
                                    if (spotifyPlayer && typeof spotifyPlayer.activateElement === 'function') {
                                        spotifyPlayer.activateElement().then(function() {
                                            logToServer('activateElement() completato con successo', 'info');
                                        }).catch(function(e) {
                                            logToServer('activateElement() errore: ' + e.message, 'warn');
                                        });
                                    }
                                    var actBtn = document.getElementById('activateBtn');
                                    if (actBtn) {
                                        actBtn.innerText = '✔ Audio Sbloccato!';
                                        actBtn.style.background = '#282828';
                                        actBtn.style.color = '#1DB954';
                                    }
                                }
                            </script>
                            <script src="https://sdk.scdn.co/spotify-player.js"></script>
                        </head>
                        <body>
                            <div class="card">
                                <h2>🟢 SpotLite Web Connect Player</h2>
                                <p>Dispositivo Spotify Connect nativo per browser con supporto Widevine DRM.</p>
                                <div id="statusBox" class="badge">
                                    <span id="dot" class="status-dot"></span>
                                    <span id="status">Inizializzazione Spotify Web Playback SDK...</span>
                                </div>
                                <p id="trackInfo" style="font-weight:bold; color:#fff; display:none;"></p>
                                <button id="activateBtn" class="btn" style="display:none;" onclick="activatePlayer()">▶ Sblocca Audio del Browser</button>
                                <p style="color:#777; font-size:12px; margin-top:14px;">Mantieni questa finestra aperta in background per ascoltare l'audio.</p>
                            </div>
                        </body>
                        </html>
                        """;
                // Il player parte con il volume salvato alla chiusura precedente (non con un valore fisso)
                double savedVolume = Math.max(0.0, Math.min(1.0, config.getInitialVolume() / 65535.0));
                html = html.replace("__SPOTLITE_VOLUME__", String.format(java.util.Locale.ROOT, "%.3f", savedVolume));

                byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });

            // Endpoint di callback quando il Web Player riceve 'ready'
            localHttpServer.createContext("/device-ready", exchange -> {
                String q = exchange.getRequestURI().getQuery();
                logger.info("[HTTP SERVER] Richiesta ricevuta: GET /device-ready da {} (query: '{}')", exchange.getRemoteAddress(), q);
                if (q != null && q.contains("id=")) {
                    String devId = q.split("id=")[1].split("&")[0];
                    devId = java.net.URLDecoder.decode(devId, StandardCharsets.UTF_8);
                    logger.info("[HTTP SERVER] Web Player registrato con successo con device_id='{}'", devId);
                    this.activeDeviceId = devId;
                    this.activeDevice = "SpotLite (Web Connect)";
                    // Registra il Web Player senza avviare subito la riproduzione musicale
                    String tok = getAccessToken();
                    if (tok != null) {
                        logger.info("[HTTP SERVER] Associazione Web Player '{}' come target Connect (play=false)...", devId);
                        apiClient.transferPlayback(tok, devId, false);
                    }
                    notifyListeners();
                }
                exchange.sendResponseHeaders(200, 2);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write("OK".getBytes(StandardCharsets.UTF_8));
                }
            });

            localHttpServer.setExecutor(Executors.newSingleThreadExecutor());
            localHttpServer.start();
            logger.info("[HTTP SERVER] Server HTTP avviato con successo su http://127.0.0.1:5588/");
        } catch (IOException e) {
            logger.error("[HTTP SERVER] Impossibile avviare il server HTTP su porta 5588: {}", e.getMessage(), e);
            System.err.println("Impossibile avviare il server HTTP su porta 5588: " + e.getMessage());
        }
    }

    public synchronized void startOAuthLogin() {
        this.activePkce = PkceHelper.generatePkcePair();
        String clientId = config.effectiveClientId();
        String redirectUri = "http://127.0.0.1:5588/login";
        this.pendingAuthUrl = PkceHelper.buildAuthUrl(clientId, redirectUri, activePkce.challenge());
        setConnectionStatus(new ConnectionStatus.Connecting("In attesa di autorizzazione nel browser..."));
        notifyListeners();
    }

    public synchronized void submitOAuthCode(String input) {
        String code = PkceHelper.extractCodeFromInput(input);
        if (code != null && !code.isBlank()) {
            CompletableFuture.runAsync(() -> completeOAuthWithCode(code));
        }
    }

    private void completeOAuthWithCode(String code) {
        PkceHelper.PkcePair pkce;
        synchronized (this) {
            pkce = this.activePkce;
            this.activePkce = null;
            this.pendingAuthUrl = null;
        }

        if (pkce == null) {
            logger.warn("[AUTH FLOW] Sessione PKCE scaduta o non trovata. Impossibile completare lo scambio del token.");
            setConnectionStatus(new ConnectionStatus.Error("Sessione PKCE scaduta. Riprova l'accesso."));
            return;
        }

        setConnectionStatus(new ConnectionStatus.Connecting("Scambio token con Spotify..."));
        try {
            String clientId = config.effectiveClientId();
            String redirectUri = "http://127.0.0.1:5588/login";
            logger.info("[AUTH FLOW] Avvio scambio codice autorizzazione OAuth con Spotify API (client_id={})...", clientId);
            OAuthTokens tokens = apiClient.exchangeCodeForTokens(clientId, code, redirectUri, pkce.verifier());
            OAuthTokens.saveTokens(tokens);
            this.currentTokens = tokens;
            logger.info("[AUTH FLOW] Token OAuth salvati correttamente. Caricamento profilo utente...");

            // PROBLEMA 1 (Requisito 1): Salva id utente e display_name
            SpotifyApiClient.UserProfile profile = apiClient.fetchUserProfile(tokens.getAccessToken());
            if (profile != null) {
                this.currentUserId = profile.id();
                this.currentUserDisplayName = profile.displayName();
                logger.info("[AUTH FLOW] Profilo caricato: {} (ID: {})", profile.displayName(), profile.id());
                setConnectionStatus(new ConnectionStatus.Connected(profile.displayName()));
            } else {
                setConnectionStatus(new ConnectionStatus.Connected("Spotify User"));
            }
        } catch (Exception e) {
            logger.error("[AUTH FLOW ERROR] Errore durante completamento OAuth: {}", e.getMessage(), e);
            setConnectionStatus(new ConnectionStatus.Error("OAuth fallito: " + e.getMessage()));
        }
    }

    public synchronized void cancelOAuth() {
        this.activePkce = null;
        this.pendingAuthUrl = null;
        setConnectionStatus(new ConnectionStatus.WaitingForConnect(config.getDeviceName()));
    }

    public synchronized String getRefreshedAccessToken() {
        if (currentTokens == null || currentTokens.getRefreshToken().isBlank()) return null;
        try {
            logger.info("[AUTH FLOW] Tentativo rinnovo access token tramite refresh token...");
            OAuthTokens refreshed = apiClient.refreshTokens(config.effectiveClientId(), currentTokens.getRefreshToken());
            OAuthTokens.saveTokens(refreshed);
            this.currentTokens = refreshed;
            logger.info("[AUTH FLOW] Access token rinnovato e memorizzato con successo");
            return refreshed.getAccessToken();
        } catch (SpotifyApiException e) {
            if (e.isInvalidGrant()) {
                // PROBLEMA 2.g: Se invalid_grant, refresh token scaduto (> 6 mesi) -> reset credenziali e re-login
                logger.warn("[AUTH FLOW] Refresh token scaduto o revocato (invalid_grant). Richiesta disconnessione e re-login.");
                System.err.println("Refresh token scaduto o revocato (invalid_grant). Riconnessione richiesta.");
                disconnect();
            }
            return null;
        } catch (Exception e) {
            logger.error("[AUTH FLOW ERROR] Eccezione durante rinnovo token: {}", e.getMessage(), e);
            return null;
        }
    }

    public void verifyAndRefreshToken() {
        if (currentTokens == null) return;
        try {
            if (!currentTokens.isValid()) {
                String newTok = getRefreshedAccessToken();
                if (newTok == null) return;
            }
            // Recupera profilo e id utente
            SpotifyApiClient.UserProfile profile = apiClient.fetchUserProfile(currentTokens.getAccessToken());
            if (profile != null) {
                this.currentUserId = profile.id();
                this.currentUserDisplayName = profile.displayName();
                setConnectionStatus(new ConnectionStatus.Connected(profile.displayName()));
            } else {
                setConnectionStatus(new ConnectionStatus.Connected("Spotify User"));
            }
        } catch (Exception e) {
            setConnectionStatus(new ConnectionStatus.Error("Verifica sessione fallita: " + e.getMessage()));
        }
    }

    public synchronized void disconnect() {
        OAuthTokens.clearTokens();
        this.currentTokens = null;
        this.currentUserId = "";
        this.currentUserDisplayName = "";
        this.activeDeviceId = "";
        this.playbackState = PlaybackState.STOPPED;
        audioPlayer.stop();
        setConnectionStatus(new ConnectionStatus.Disconnected());
    }

    public void updateConfig(AppConfig newConfig) {
        boolean clientIdChanged = !this.config.effectiveClientId().equalsIgnoreCase(newConfig.effectiveClientId());
        this.config.setDeviceName(newConfig.getDeviceName());
        this.config.setBitrate(newConfig.getBitrate());
        this.config.setClientId(newConfig.getClientId());
        this.config.setPreferredUi(newConfig.getPreferredUi());
        this.config.setIncludeCollaborativePlaylists(newConfig.isIncludeCollaborativePlaylists());
        boolean wrappedChanged = !this.config.getWrappedServerUrl().equals(newConfig.getWrappedServerUrl())
                || !this.config.getWrappedServerToken().equals(newConfig.getWrappedServerToken());
        this.config.setWrappedServerUrl(newConfig.getWrappedServerUrl());
        this.config.setWrappedServerToken(newConfig.getWrappedServerToken());
        this.config.save();
        if (wrappedChanged) {
            tracker.configureSync(this.config.getWrappedServerUrl(), this.config.getWrappedServerToken());
        }

        // La qualita' di librespot si legge all'avvio: se cambia, il motore nativo viene riavviato
        if (librespotEngine.setBitrate(newConfig.getBitrate()) && librespotEngine.isRunning()) {
            logger.info("[ENGINE] Qualita' audio cambiata ({} kbps): riavvio del motore librespot", newConfig.getBitrate());
            CompletableFuture.runAsync(librespotEngine::restart);
        }

        if (clientIdChanged) {
            apiClient.clearRateLimit();
            disconnect();
        }
        notifyListeners();
    }

    public LibrespotEngine getLibrespotEngine() {
        return librespotEngine;
    }

    public void shutdown() {
        logger.info("[ENGINE] Chiusura controllata di SpotifyEngine in corso...");
        this.isRunning = false;
        if (tracker != null) {
            synchronized (this) { finishCurrentTrack(); }
            tracker.shutdown();
        }
        // Salva il volume di chiusura anche se e' stato cambiato da fuori (per esempio da Spotify sul telefono
        // mentre suonava il player di SpotLite), cosi' alla prossima apertura riparte da li'
        synchronized (this) {
            if (config != null && startupVolumeRestored && isSpotLiteDevice(activeDevice)
                    && config.getInitialVolume() != volume) {
                config.setInitialVolume(volume);
                config.save();
                logger.info("[ENGINE] Volume di chiusura salvato: {}%", Math.round(volume / 65535.0 * 100));
            }
        }
        if (backgroundPlayer != null) {
            logger.info("[ENGINE] Arresto background player...");
            backgroundPlayer.stop();
        }
        if (librespotEngine != null) {
            logger.info("[ENGINE] Arresto librespot engine...");
            librespotEngine.stop();
        }
        if (localHttpServer != null) {
            logger.info("[ENGINE] Arresto local HTTP server...");
            localHttpServer.stop(0);
            localHttpServer = null;
        }
        scheduler.shutdownNow();
        audioPlayer.stop();
        logger.info("[ENGINE] SpotifyEngine arrestato con successo.");
    }
}
