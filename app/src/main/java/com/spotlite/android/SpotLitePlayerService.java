package com.spotlite.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;

/**
 * Android Foreground Service per la riproduzione audio e la sincronizzazione di stato.
 * Integra:
 * - Notification multimediale persistente con controlli
 * - WakeLock per riproduzione continua in background
 * - Hook Spotify Wrapped: registra lo scrobble quando il brano supera i 30 secondi
 */
public class SpotLitePlayerService extends Service {

    private static final String TAG = "SpotLite_Service";
    private static final String CHANNEL_ID = "spotlite_playback_channel";
    private static final int NOTIFICATION_ID = 5588;

    public static final String ACTION_PLAY = "com.spotlite.ACTION_PLAY";
    public static final String ACTION_PAUSE = "com.spotlite.ACTION_PAUSE";
    public static final String ACTION_NEXT = "com.spotlite.ACTION_NEXT";
    public static final String ACTION_PREVIOUS = "com.spotlite.ACTION_PREVIOUS";

    public interface PlaybackStateListener {
        void onTrackChanged(String title, String artist, String album, long durationMs);
        void onPlaybackStateChanged(boolean isPlaying);
        void onProgress(int currentMs, int totalMs);
        void onWrappedScrobbleEligible();
        void onTrackCompleted();
    }

    private final IBinder binder = new LocalBinder();
    private MediaPlayer mediaPlayer;
    private PowerManager.WakeLock wakeLock;
    private WrappedManager wrappedManager;
    private PlaybackStateListener listener;

    private boolean isPlaying = false;
    private boolean isPrepared = false;
    private String currentTitle = "Nessun brano";
    private String currentArtist = "SpotLite Android";
    private String currentAlbum = "";
    private long currentDurationMs = 0;
    private long trackListenStartTime = 0;
    private boolean scrobbleRegisteredForCurrent = false;

    public class LocalBinder extends Binder {
        public SpotLitePlayerService getService() {
            return SpotLitePlayerService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        wrappedManager = new WrappedManager(this);
        createNotificationChannel();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SpotLite:PlaybackWakeLock");
            wakeLock.setReferenceCounted(false);
        }

        initMediaPlayer();
    }

    private void initMediaPlayer() {
        if (mediaPlayer != null) {
            mediaPlayer.release();
        }
        isPrepared = false;
        mediaPlayer = new MediaPlayer();
        mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build());

        mediaPlayer.setOnCompletionListener(mp -> {
            isPrepared = false;
            setPlaying(false);
            checkAndRegisterWrappedScrobble();
            if (listener != null) {
                listener.onTrackCompleted();
            }
        });
        mediaPlayer.setOnErrorListener((mp, what, extra) -> {
            Log.e(TAG, "MediaPlayer errore: what=" + what + ", extra=" + extra);
            isPrepared = false;
            setPlaying(false);
            return true;
        });
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "SpotLite Riproduzione",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Controlli multimediali di SpotLite in riproduzione");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {
        Intent contentIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, contentIntent, PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_play)
                .setContentTitle(currentTitle)
                .setContentText(currentArtist + (currentAlbum.isBlank() ? "" : " • " + currentAlbum))
                .setContentIntent(pi)
                .setOngoing(isPlaying)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_PLAY -> resumePlayback();
                case ACTION_PAUSE -> pausePlayback();
                case ACTION_NEXT -> {
                    checkAndRegisterWrappedScrobble();
                    if (listener != null) listener.onPlaybackStateChanged(false);
                }
                case ACTION_PREVIOUS -> {
                    checkAndRegisterWrappedScrobble();
                    if (listener != null) listener.onPlaybackStateChanged(false);
                }
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification());
        return START_STICKY;
    }

    public void setListener(PlaybackStateListener l) {
        this.listener = l;
    }

    public void updateTrack(String title, String artist, String album, long durationMs) {
        String safeTitle = (title != null && !title.isBlank()) ? title : "Brano Spotify";
        String safeArtist = (artist != null && !artist.isBlank()) ? artist : "Artista";
        String safeAlbum = (album != null) ? album : "";

        if (safeTitle.equals(this.currentTitle) && safeArtist.equals(this.currentArtist) && safeAlbum.equals(this.currentAlbum)) {
            return;
        }

        checkAndRegisterWrappedScrobble();

        this.currentTitle = safeTitle;
        this.currentArtist = safeArtist;
        this.currentAlbum = safeAlbum;
        this.currentDurationMs = durationMs;
        this.trackListenStartTime = System.currentTimeMillis();
        this.scrobbleRegisteredForCurrent = false;

        if (listener != null) {
            listener.onTrackChanged(currentTitle, currentArtist, currentAlbum, currentDurationMs);
        }
        updateNotification();
    }

    public void setPlaying(boolean playing) {
        if (this.isPlaying == playing) {
            return;
        }
        this.isPlaying = playing;
        if (wakeLock != null) {
            if (playing && !wakeLock.isHeld()) wakeLock.acquire(10 * 60 * 1000L);
            else if (!playing && wakeLock.isHeld()) {
                try { wakeLock.release(); } catch (Exception ignored) {}
            }
        }
        if (listener != null) {
            listener.onPlaybackStateChanged(playing);
        }
        updateNotification();
    }

    public void pausePlayback() {
        setPlaying(false);
        if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
            try {
                mediaPlayer.pause();
            } catch (Exception ignored) {}
        }
    }

    public void resumePlayback() {
        setPlaying(true);
        if (mediaPlayer != null && isPrepared && !mediaPlayer.isPlaying()) {
            try {
                mediaPlayer.start();
            } catch (Exception ignored) {}
        }
    }

    public void seekTo(int positionMs) {
        if (mediaPlayer != null && isPrepared) {
            try {
                mediaPlayer.seekTo(positionMs);
            } catch (Exception ignored) {}
        }
    }

    public int getCurrentPosition() {
        if (mediaPlayer != null && isPrepared && isPlaying) {
            try { return mediaPlayer.getCurrentPosition(); } catch (Exception ignored) {}
        }
        return 0;
    }

    public int getDuration() {
        if (mediaPlayer != null && isPrepared) {
            try {
                int dur = mediaPlayer.getDuration();
                if (dur > 30000 || currentDurationMs <= 0) return dur;
            } catch (Exception ignored) {}
        }
        return (int) currentDurationMs;
    }

    public void setVolume(float volume) {
        if (mediaPlayer != null) {
            float v = Math.max(0.0f, Math.min(1.0f, volume));
            mediaPlayer.setVolume(v, v);
        }
    }

    public void playAudioStream(String url) {
        if (url == null || url.isBlank()) return;
        try {
            isPrepared = false;
            if (mediaPlayer == null) {
                initMediaPlayer();
            } else {
                mediaPlayer.reset();
                mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build());
            }
            mediaPlayer.setDataSource(url);
            mediaPlayer.setOnPreparedListener(mp -> {
                isPrepared = true;
                try {
                    mp.start();
                    setPlaying(true);
                } catch (Exception e) {
                    Log.e(TAG, "Errore avvio MediaPlayer onPrepared: " + e.getMessage());
                }
            });
            mediaPlayer.setOnCompletionListener(mp -> {
                isPrepared = false;
                setPlaying(false);
                checkAndRegisterWrappedScrobble();
                if (listener != null) {
                    listener.onTrackCompleted();
                }
            });
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                Log.e(TAG, "MediaPlayer errore stream: what=" + what + ", extra=" + extra);
                isPrepared = false;
                setPlaying(false);
                return true;
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            Log.e(TAG, "Errore riproduzione stream locale: " + e.getMessage(), e);
            isPrepared = false;
            setPlaying(false);
        }
    }

    /**
     * Verifica e registra l'ascolto per lo Spotify Wrapped se ha superato la soglia dei 30s.
     * Corregge il bug Rust in cui la traccia veniva registrata solo su EndOfTrack!
     */
    public void checkAndRegisterWrappedScrobble() {
        if (scrobbleRegisteredForCurrent) return;
        if (trackListenStartTime <= 0) return;

        long listenedSeconds = (System.currentTimeMillis() - trackListenStartTime) / 1000;
        if (listenedSeconds >= 30) {
            scrobbleRegisteredForCurrent = true;
            if (wrappedManager != null) {
                wrappedManager.recordScrobble(currentTitle, currentArtist, listenedSeconds);
            }
            if (listener != null) {
                listener.onWrappedScrobbleEligible();
            }
            Log.i(TAG, "Scrobble Spotify Wrapped registrato con successo: " + currentTitle + " (" + listenedSeconds + "s)");
        }
    }

    private void updateNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification());
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        checkAndRegisterWrappedScrobble();
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        if (mediaPlayer != null) {
            mediaPlayer.release();
            mediaPlayer = null;
        }
        super.onDestroy();
    }
}
