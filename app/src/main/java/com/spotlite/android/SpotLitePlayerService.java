package com.spotlite.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

/**
 * Foreground Service di riproduzione.
 * - Riproduzione audio locale (fallback) tramite MediaPlayer
 * - Notifica multimediale con copertina e controlli (precedente / play-pausa / successivo)
 * - MediaSession per schermata di blocco, cuffie Bluetooth e controlli di sistema
 * - Conteggio Wrapped basato sul tempo di ascolto effettivo (le pause non contano)
 */
public class SpotLitePlayerService extends Service {

    private static final String TAG = "SpotLite_Service";
    private static final String CHANNEL_ID = "spotlite_playback_channel";
    private static final int NOTIFICATION_ID = 5588;

    public static final String ACTION_PLAY = "com.spotlite.ACTION_PLAY";
    public static final String ACTION_PAUSE = "com.spotlite.ACTION_PAUSE";
    public static final String ACTION_TOGGLE = "com.spotlite.ACTION_TOGGLE";
    public static final String ACTION_NEXT = "com.spotlite.ACTION_NEXT";
    public static final String ACTION_PREVIOUS = "com.spotlite.ACTION_PREVIOUS";

    public interface PlaybackStateListener {
        /** Stato del MediaPlayer locale cambiato (solo modalità audio locale). */
        void onLocalPlaybackStateChanged(boolean isPlaying);
        /** Il brano locale è terminato. */
        void onLocalTrackCompleted();
        /** Errore del MediaPlayer locale. */
        void onLocalPlaybackError(String message);
        /** Comando arrivato da notifica / schermata di blocco / cuffie. */
        void onRemoteCommand(String action, long seekPositionMs);
        /** Il brano corrente ha superato la soglia Wrapped ed è stato registrato. */
        void onWrappedScrobbleEligible();
    }

    private final IBinder binder = new LocalBinder();
    private MediaPlayer mediaPlayer;
    private PowerManager.WakeLock wakeLock;
    private WrappedManager wrappedManager;
    private PlaybackStateListener listener;
    private MediaSessionCompat mediaSession;

    private boolean localPrepared = false;
    private boolean localActive = false;
    private float volume = 1.0f;

    // Metadati e stato mostrati nella notifica
    private String currentTitle = "SpotLite";
    private String currentArtist = "Pronto per la riproduzione";
    private String currentAlbum = "";
    private long currentDurationMs = 0;
    private Bitmap currentCover = null;
    private boolean isPlaying = false;
    private long lastPositionMs = 0;

    // Conteggio Wrapped: tempo effettivamente ascoltato
    private long listenedMs = 0;
    private long playingSince = 0;
    private boolean scrobbleRegisteredForCurrent = false;
    private String currentUri = "";
    /** Id dell'ascolto Wrapped del brano corrente: la durata viene aggiornata a fine brano. */
    private String currentScrobbleId = null;
    /** Ora (epoch ms) di inizio del brano corrente, stimata dalla prima posizione in riproduzione. */
    private long trackStartWall = 0;
    private boolean hasTrack = false;

    public class LocalBinder extends Binder {
        public SpotLitePlayerService getService() {
            return SpotLitePlayerService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wrappedManager = WrappedManager.get(this);
        createNotificationChannel();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SpotLite:PlaybackWakeLock");
            wakeLock.setReferenceCounted(false);
        }

        mediaSession = new MediaSessionCompat(this, "SpotLite");
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() { dispatchRemote(ACTION_PLAY, -1); }
            @Override public void onPause() { dispatchRemote(ACTION_PAUSE, -1); }
            @Override public void onSkipToNext() { dispatchRemote(ACTION_NEXT, -1); }
            @Override public void onSkipToPrevious() { dispatchRemote(ACTION_PREVIOUS, -1); }
            @Override public void onSeekTo(long pos) { dispatchRemote("seek", pos); }
        });
        mediaSession.setActive(true);

        startInForeground();
    }

    private void startInForeground() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Exception e) {
            Log.w(TAG, "startForeground non riuscito: " + e.getMessage());
        }
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Riproduzione", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Controlli multimediali di SpotLite");
        channel.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(channel);
    }

    private PendingIntent actionIntent(String action, int requestCode) {
        Intent i = new Intent(this, SpotLitePlayerService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification() {
        Intent contentIntent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, contentIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(currentTitle)
                .setContentText(currentArtist)
                .setSubText(currentAlbum.isBlank() ? null : currentAlbum)
                .setLargeIcon(currentCover)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(isPlaying)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(R.drawable.ic_skip_previous, "Precedente", actionIntent(ACTION_PREVIOUS, 1))
                .addAction(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play,
                        isPlaying ? "Pausa" : "Riproduci", actionIntent(ACTION_TOGGLE, 2))
                .addAction(R.drawable.ic_skip_next, "Successivo", actionIntent(ACTION_NEXT, 3))
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startInForeground();
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_TOGGLE.equals(action)) action = isPlaying ? ACTION_PAUSE : ACTION_PLAY;
            dispatchRemote(action, -1);
        }
        // Dopo una chiusura del processo il brano non può ripartire da solo (e Android vieta il servizio in primo piano
        // avviato dal background): niente riavvio automatico
        return START_NOT_STICKY;
    }

    private void dispatchRemote(String action, long pos) {
        if (listener != null) {
            listener.onRemoteCommand(action, pos);
        } else if (localActive) {
            // Activity non collegata: gestione minima della sola riproduzione locale
            if (ACTION_PAUSE.equals(action)) pauseLocal();
            else if (ACTION_PLAY.equals(action)) resumeLocal();
        }
    }

    public void setListener(PlaybackStateListener l) {
        this.listener = l;
    }

    // ---------------------------------------------------------------- Metadati & stato

    /** Imposta il brano corrente (azzera il conteggio Wrapped se è un brano diverso). */
    public void updateTrack(String title, String artist, String album, long durationMs) {
        updateTrack(null, title, artist, album, durationMs);
    }

    public void updateTrack(String uri, String title, String artist, String album, long durationMs) {
        String safeTitle = (title != null && !title.isBlank()) ? title : "Brano";
        String safeArtist = (artist != null && !artist.isBlank()) ? artist : "";
        String safeAlbum = album != null ? album : "";
        boolean sameUri = uri != null && !uri.isBlank() && !currentUri.isEmpty();
        boolean changed = !hasTrack || (sameUri ? !uri.equals(currentUri)
                : !safeTitle.equals(currentTitle) || !safeArtist.equals(currentArtist));
        if (changed) {
            startNewPlay();
            currentUri = "";
            currentCover = null;
            hasTrack = true;
        }
        currentTitle = safeTitle;
        currentArtist = safeArtist;
        currentAlbum = safeAlbum;
        if (uri != null && !uri.isBlank()) currentUri = uri;
        if (durationMs > 0) currentDurationMs = durationMs;
        publishMetadata();
        updateNotification();
    }

    public void updateCover(Bitmap cover) {
        currentCover = cover;
        publishMetadata();
        updateNotification();
    }

    /** Chiude l'ascolto in corso (registrandolo se valido) e azzera il conteggio per un nuovo ascolto. */
    private void startNewPlay() {
        checkAndRegisterWrappedScrobble();
        finalizeWrappedScrobble();
        currentScrobbleId = null;
        listenedMs = 0;
        playingSince = isPlaying ? SystemClock.elapsedRealtime() : 0;
        scrobbleRegisteredForCurrent = false;
        trackStartWall = 0;
        lastPositionMs = 0;
    }

    /** Stato di riproduzione complessivo (locale o Spotify Connect) per notifica e Wrapped. */
    public void setPlaybackState(boolean playing, long positionMs) {
        long pos = Math.max(0, positionMs);
        // Stesso brano ripartito da capo dopo essere arrivato quasi alla fine (ripeti brano): nuovo ascolto
        if (hasTrack && playing && currentDurationMs > 0 && pos < 5_000
                && lastPositionMs >= Math.max(currentDurationMs - 15_000, currentDurationMs / 2)) {
            startNewPlay();
        }
        if (hasTrack && playing && trackStartWall == 0) trackStartWall = System.currentTimeMillis() - pos;
        lastPositionMs = pos;
        if (playing != isPlaying) {
            long now = SystemClock.elapsedRealtime();
            if (playing) {
                playingSince = now;
            } else if (playingSince > 0) {
                listenedMs += now - playingSince;
                playingSince = 0;
                finalizeWrappedScrobble();
            }
            isPlaying = playing;
            if (wakeLock != null) {
                if (playing && !wakeLock.isHeld()) wakeLock.acquire(3 * 60 * 60 * 1000L);
                else if (!playing && wakeLock.isHeld()) {
                    try { wakeLock.release(); } catch (Exception ignored) {}
                }
            }
            updateNotification();
        }
        publishPlaybackState();
    }

    /** Chiamato periodicamente dall'Activity: registra lo scrobble appena si supera la soglia. */
    public void tick() {
        checkAndRegisterWrappedScrobble();
    }

    private long listenedNow() {
        long extra = (isPlaying && playingSince > 0) ? SystemClock.elapsedRealtime() - playingSince : 0;
        return listenedMs + extra;
    }

    public void checkAndRegisterWrappedScrobble() {
        if (!hasTrack || scrobbleRegisteredForCurrent) return;
        long threshold = (currentDurationMs > 0 && currentDurationMs < 60_000) ? currentDurationMs / 2 : 30_000;
        long listened = listenedNow();
        if (listened >= threshold) {
            scrobbleRegisteredForCurrent = true;
            long startedAt = trackStartWall > 0 ? trackStartWall : System.currentTimeMillis() - listened;
            currentScrobbleId = wrappedManager.recordScrobble(currentUri, currentTitle, currentArtist, currentAlbum,
                    startedAt, listened / 1000, currentDurationMs / 1000);
            if (listener != null) listener.onWrappedScrobbleEligible();
            Log.i(TAG, "Ascolto Wrapped registrato: " + currentTitle + " (" + listened / 1000 + "s)");
        }
    }

    /** Aggiorna l'ascolto già registrato con il tempo effettivo (limitato alla durata del brano). */
    private void finalizeWrappedScrobble() {
        if (currentScrobbleId == null) return;
        long sec = listenedNow() / 1000;
        if (currentDurationMs > 0) sec = Math.min(sec, currentDurationMs / 1000);
        wrappedManager.extendScrobble(currentScrobbleId, sec);
    }

    public boolean isCurrentScrobbled() {
        return scrobbleRegisteredForCurrent;
    }

    public long getListenedMs() {
        return listenedNow();
    }

    private void publishMetadata() {
        MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, currentAlbum)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs);
        if (currentCover != null) mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, currentCover);
        mediaSession.setMetadata(mb.build());
    }

    private void publishPlaybackState() {
        PlaybackStateCompat state = new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE
                        | PlaybackStateCompat.ACTION_PLAY_PAUSE | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                        | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS | PlaybackStateCompat.ACTION_SEEK_TO)
                .setState(isPlaying ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED,
                        lastPositionMs, isPlaying ? 1f : 0f, SystemClock.elapsedRealtime())
                .build();
        mediaSession.setPlaybackState(state);
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(NOTIFICATION_ID, buildNotification());
            } catch (SecurityException ignored) {
                // POST_NOTIFICATIONS negato: la riproduzione continua comunque
            }
        }
    }

    // ---------------------------------------------------------------- Audio locale (fallback)

    public void playAudioStream(String url) {
        if (url == null || url.isBlank()) return;
        try {
            releasePlayer();
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build());
            mediaPlayer.setVolume(volume, volume);
            mediaPlayer.setDataSource(url);
            localActive = true;
            mediaPlayer.setOnPreparedListener(mp -> {
                localPrepared = true;
                try {
                    mp.start();
                    if (listener != null) listener.onLocalPlaybackStateChanged(true);
                } catch (Exception e) {
                    Log.e(TAG, "Avvio MediaPlayer fallito: " + e.getMessage());
                }
            });
            mediaPlayer.setOnCompletionListener(mp -> {
                if (listener != null) listener.onLocalPlaybackStateChanged(false);
                checkAndRegisterWrappedScrobble();
                if (listener != null) listener.onLocalTrackCompleted();
            });
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "MediaPlayer errore: what=" + what + ", extra=" + extra);
                localPrepared = false;
                if (listener != null) listener.onLocalPlaybackError("Errore di riproduzione (" + what + ")");
                return true;
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            Log.e(TAG, "Errore riproduzione stream locale: " + e.getMessage(), e);
            localPrepared = false;
            if (listener != null) listener.onLocalPlaybackError(e.getMessage());
        }
    }

    /** Ferma e rilascia l'audio locale (usato quando la riproduzione passa a Spotify Connect). */
    public void stopLocal() {
        localActive = false;
        releasePlayer();
    }

    private void releasePlayer() {
        localPrepared = false;
        if (mediaPlayer != null) {
            try { mediaPlayer.reset(); } catch (Exception ignored) {}
            try { mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    public void pauseLocal() {
        if (mediaPlayer != null && localPrepared) {
            try {
                if (mediaPlayer.isPlaying()) mediaPlayer.pause();
            } catch (Exception ignored) {}
        }
        if (listener != null) listener.onLocalPlaybackStateChanged(false);
    }

    public void resumeLocal() {
        if (mediaPlayer != null && localPrepared) {
            try {
                if (!mediaPlayer.isPlaying()) mediaPlayer.start();
                if (listener != null) listener.onLocalPlaybackStateChanged(true);
            } catch (Exception ignored) {}
        }
    }

    public void seekLocal(int positionMs) {
        if (mediaPlayer != null && localPrepared) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    mediaPlayer.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST);
                } else {
                    mediaPlayer.seekTo(positionMs);
                }
            } catch (Exception ignored) {}
        }
    }

    public boolean isLocalActive() {
        return localActive;
    }

    public boolean isLocalPrepared() {
        return localPrepared;
    }

    public boolean isLocalPlaying() {
        try {
            return mediaPlayer != null && localPrepared && mediaPlayer.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    /** Posizione attuale del MediaPlayer, -1 se non disponibile. */
    public int getLocalPosition() {
        if (mediaPlayer != null && localPrepared) {
            try { return mediaPlayer.getCurrentPosition(); } catch (Exception ignored) {}
        }
        return -1;
    }

    /** Durata del MediaPlayer, -1 se non disponibile. */
    public int getLocalDuration() {
        if (mediaPlayer != null && localPrepared) {
            try { return mediaPlayer.getDuration(); } catch (Exception ignored) {}
        }
        return -1;
    }

    public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        if (mediaPlayer != null) {
            try { mediaPlayer.setVolume(volume, volume); } catch (Exception ignored) {}
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        checkAndRegisterWrappedScrobble();
        finalizeWrappedScrobble();
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) {}
        }
        releasePlayer();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
        }
        super.onDestroy();
    }
}
