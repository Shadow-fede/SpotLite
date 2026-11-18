package com.spotlite.android;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.*;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.List;

/**
 * Activity Principale di SpotLite per Android Studio e Dispositivi Mobili/Emulatori.
 * Conforme all'architettura Dark Spotify Theme e alle specifiche 2026.
 * Supporta riproduzione audio locale diretta tramite AudioStreamResolver e MediaPlayer,
 * navigazione playlist con visualizzazione brani interni e controlli player persistenti.
 */
public class MainActivity extends AppCompatActivity implements SpotLitePlayerService.PlaybackStateListener {

    private static final String TAG = "SpotLite_Main";

    private AndroidSpotifyClient apiClient;
    private WrappedManager wrappedManager;
    private SpotLitePlayerService playerService;
    private boolean isServiceBound = false;
    private WebView playerWebView;
    private boolean isWebPlayerReady = false;

    // Header Views
    private TextView tvHeaderStatus;
    private TextView tvHeaderDevice;

    // View Containers (Tabs)
    private View viewNowPlaying;
    private View viewPlaylists;
    private View viewSearch;
    private View viewWrapped;
    private View viewSettings;
    private BottomNavigationView bottomNav;

    // Now Playing Views
    private TextView tvTrackTitle;
    private TextView tvTrackArtist;
    private TextView tvWrappedBadge;
    private SeekBar seekBarProgress;
    private TextView tvCurrentTime;
    private TextView tvTotalDuration;
    private ImageButton btnShuffle;
    private ImageButton btnPrevious;
    private ImageButton btnPlayPause;
    private ImageButton btnNext;
    private ImageButton btnRepeat;
    private SeekBar seekBarVolume;
    private Button btnSelectDevice;

    // Playlists Master & Detail Views
    private View layoutPlaylistsMaster;
    private View layoutPlaylistDetail;
    private SwitchCompat switchCollaborative;
    private ProgressBar pbPlaylists;
    private TextView tvPlaylistsEmpty;
    private RecyclerView rvPlaylists;
    private PlaylistsAdapter playlistsAdapter;

    private Button btnBackToPlaylists;
    private TextView tvDetailPlaylistTitle;
    private TextView tvDetailPlaylistInfo;
    private Button btnPlayAllPlaylist;
    private ProgressBar pbPlaylistTracks;
    private TextView tvPlaylistTracksEmpty;
    private RecyclerView rvPlaylistTracks;
    private PlaylistTracksAdapter playlistTracksAdapter;

    // Search Views
    private EditText etSearchQuery;
    private ImageButton btnClearSearch;
    private ProgressBar pbSearch;
    private TextView tvSearchEmpty;
    private RecyclerView rvSearchResults;
    private SearchAdapter searchAdapter;
    private final Handler searchDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable searchRunnable;

    // Wrapped Views
    private TextView tvWrappedMinutes;
    private TextView tvWrappedScrobbles;
    private TextView tvWrappedStreak;
    private TextView tvTopArtists;
    private TextView tvTopTracks;

    // Settings Views
    private TextView tvUserAccountStatus;
    private Button btnLoginSpotify;
    private Button btnManualCode;
    private Button btnLogoutSpotify;
    private EditText etClientId;
    private Button btnSaveClientId;

    // State Variables
    private boolean isPlaying = false;
    private boolean isShuffle = false;
    private boolean isRepeat = false;
    private int currentProgressMs = 0;
    private int totalDurationMs = 180000;
    private boolean isUserSeeking = false;
    private long lastSeekTimestamp = 0;
    private String currentTrackTitle = "";
    private String currentTrackArtist = "";
    private String activeDeviceId = "";
    private String activeDeviceName = "SpotLite Android";

    // Coda di riproduzione attiva
    private final List<AndroidSpotifyClient.SpotifyTrack> activeQueue = new ArrayList<>();
    private int activeQueueIndex = -1;
    private final List<AndroidSpotifyClient.SpotifyTrack> currentPlaylistTracks = new ArrayList<>();

    private final Handler progressHandler = new Handler(Looper.getMainLooper());

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            SpotLitePlayerService.LocalBinder binder = (SpotLitePlayerService.LocalBinder) service;
            playerService = binder.getService();
            playerService.setListener(MainActivity.this);
            isServiceBound = true;
            // Applica volume iniziale persistito
            int savedVol = apiClient.getSavedVolume();
            playerService.setVolume(savedVol / 100.0f);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            isServiceBound = false;
            playerService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        apiClient = new AndroidSpotifyClient(this);
        wrappedManager = new WrappedManager(this);

        initViews();
        setupNavigation();
        setupPlayerControls();
        setupSearch();
        setupPlaylists();
        setupSettings();
        setupProgressTicker();
        setupBackNavigation();

        // Avvio Foreground Service
        Intent serviceIntent = new Intent(this, SpotLitePlayerService.class);
        startForegroundService(serviceIntent);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);

        // Controllo Intent per eventuale deep-link OAuth
        handleIncomingIntent(getIntent());

        updateUiState();
        autoDiscoverDevices(false);
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (layoutPlaylistDetail != null && layoutPlaylistDetail.getVisibility() == View.VISIBLE) {
                    closePlaylistDetail();
                } else if (viewNowPlaying.getVisibility() != View.VISIBLE) {
                    bottomNav.setSelectedItemId(R.id.nav_item_player);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        String code = uri.getQueryParameter("code");
        if (code == null || code.isBlank()) {
            code = AndroidSpotifyClient.extractCodeFromInput(uri.toString());
        }
        if (code != null && !code.isBlank()) {
            exchangeAuthorizationCode(code);
        }
    }

    private void exchangeAuthorizationCode(String code) {
        Toast.makeText(this, "Autenticazione in corso con Spotify...", Toast.LENGTH_SHORT).show();
        apiClient.exchangeCodeForToken(code, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(String accessToken) {
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Accesso a Spotify completato con successo!", Toast.LENGTH_SHORT).show();
                    updateUiState();
                    loadWebPlayer();
                    autoDiscoverDevices(true);
                    loadPlaylists();
                });
            }

            @Override
            public void onError(String error, int code) {
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Errore autenticazione: " + error, Toast.LENGTH_LONG).show();
                    updateUiState();
                });
            }
        });
    }

    private void initViews() {
        tvHeaderStatus = findViewById(R.id.tvHeaderStatus);
        tvHeaderDevice = findViewById(R.id.tvHeaderDevice);
        View headerBar = findViewById(R.id.headerBar);
        if (headerBar != null) {
            ViewCompat.setOnApplyWindowInsetsListener(headerBar, (v, windowInsets) -> {
                Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars());
                int defaultBottom = (int) (12 * getResources().getDisplayMetrics().density);
                v.setPadding(v.getPaddingLeft(), insets.top + (int) (6 * getResources().getDisplayMetrics().density), v.getPaddingRight(), defaultBottom);
                return windowInsets;
            });
        }

        viewNowPlaying = findViewById(R.id.viewNowPlaying);
        viewPlaylists = findViewById(R.id.viewPlaylists);
        viewSearch = findViewById(R.id.viewSearch);
        viewWrapped = findViewById(R.id.viewWrapped);
        viewSettings = findViewById(R.id.viewSettings);
        bottomNav = findViewById(R.id.bottomNav);
        if (bottomNav != null) {
            ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, windowInsets) -> {
                Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars());
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), insets.bottom);
                return windowInsets;
            });
        }

        // Now Playing
        tvTrackTitle = viewNowPlaying.findViewById(R.id.tvTrackTitle);
        tvTrackArtist = viewNowPlaying.findViewById(R.id.tvTrackArtist);
        tvWrappedBadge = viewNowPlaying.findViewById(R.id.tvWrappedBadge);
        seekBarProgress = viewNowPlaying.findViewById(R.id.seekBarProgress);
        tvCurrentTime = viewNowPlaying.findViewById(R.id.tvCurrentTime);
        tvTotalDuration = viewNowPlaying.findViewById(R.id.tvTotalDuration);
        btnShuffle = viewNowPlaying.findViewById(R.id.btnShuffle);
        btnPrevious = viewNowPlaying.findViewById(R.id.btnPrevious);
        btnPlayPause = viewNowPlaying.findViewById(R.id.btnPlayPause);
        btnNext = viewNowPlaying.findViewById(R.id.btnNext);
        btnRepeat = viewNowPlaying.findViewById(R.id.btnRepeat);
        seekBarVolume = viewNowPlaying.findViewById(R.id.seekBarVolume);
        btnSelectDevice = viewNowPlaying.findViewById(R.id.btnSelectDevice);

        // Playlists Master & Detail
        layoutPlaylistsMaster = viewPlaylists.findViewById(R.id.layoutPlaylistsMaster);
        layoutPlaylistDetail = viewPlaylists.findViewById(R.id.layoutPlaylistDetail);
        switchCollaborative = viewPlaylists.findViewById(R.id.switchCollaborative);
        pbPlaylists = viewPlaylists.findViewById(R.id.pbPlaylists);
        tvPlaylistsEmpty = viewPlaylists.findViewById(R.id.tvPlaylistsEmpty);
        rvPlaylists = viewPlaylists.findViewById(R.id.rvPlaylists);

        btnBackToPlaylists = viewPlaylists.findViewById(R.id.btnBackToPlaylists);
        tvDetailPlaylistTitle = viewPlaylists.findViewById(R.id.tvDetailPlaylistTitle);
        tvDetailPlaylistInfo = viewPlaylists.findViewById(R.id.tvDetailPlaylistInfo);
        btnPlayAllPlaylist = viewPlaylists.findViewById(R.id.btnPlayAllPlaylist);
        pbPlaylistTracks = viewPlaylists.findViewById(R.id.pbPlaylistTracks);
        tvPlaylistTracksEmpty = viewPlaylists.findViewById(R.id.tvPlaylistTracksEmpty);
        rvPlaylistTracks = viewPlaylists.findViewById(R.id.rvPlaylistTracks);

        // Search
        etSearchQuery = viewSearch.findViewById(R.id.etSearchQuery);
        btnClearSearch = viewSearch.findViewById(R.id.btnClearSearch);
        pbSearch = viewSearch.findViewById(R.id.pbSearch);
        tvSearchEmpty = viewSearch.findViewById(R.id.tvSearchEmpty);
        rvSearchResults = viewSearch.findViewById(R.id.rvSearchResults);

        // Wrapped
        tvWrappedMinutes = viewWrapped.findViewById(R.id.tvWrappedMinutes);
        tvWrappedScrobbles = viewWrapped.findViewById(R.id.tvWrappedScrobbles);
        tvWrappedStreak = viewWrapped.findViewById(R.id.tvWrappedStreak);
        tvTopArtists = viewWrapped.findViewById(R.id.tvTopArtists);
        tvTopTracks = viewWrapped.findViewById(R.id.tvTopTracks);

        // Settings
        tvUserAccountStatus = viewSettings.findViewById(R.id.tvUserAccountStatus);
        btnLoginSpotify = viewSettings.findViewById(R.id.btnLoginSpotify);
        btnManualCode = viewSettings.findViewById(R.id.btnManualCode);
        btnLogoutSpotify = viewSettings.findViewById(R.id.btnLogoutSpotify);
        etClientId = viewSettings.findViewById(R.id.etClientId);
        btnSaveClientId = viewSettings.findViewById(R.id.btnSaveClientId);

        initWebPlayer();
    }

    private void initWebPlayer() {
        playerWebView = findViewById(R.id.playerWebView);
        if (playerWebView == null) return;

        WebSettings s = playerWebView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");

        playerWebView.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public String getToken() {
                return apiClient.getAccessToken();
            }

            @JavascriptInterface
            public void onDeviceReady(String deviceId) {
                runOnUiThread(() -> {
                    Log.i(TAG, "[WEB PLAYER] Spotify Web Playback SDK pronto con Device ID: " + deviceId);
                    isWebPlayerReady = true;
                    activeDeviceId = deviceId;
                    activeDeviceName = "SpotLite Android (Locale)";
                    tvHeaderDevice.setText("🎧 Locale");
                    tvHeaderDevice.setBackgroundResource(R.drawable.badge_connected);
                    apiClient.transferPlayback(activeDeviceId, false, dummyCallback());
                });
            }

            @JavascriptInterface
            public void onDeviceNotReady(String deviceId) {
                runOnUiThread(() -> {
                    Log.w(TAG, "[WEB PLAYER] Device non pronto: " + deviceId);
                    isWebPlayerReady = false;
                });
            }

            @JavascriptInterface
            public void onPlaybackStateChanged(boolean isPlaying, String title, String artist, String album, long durationMs) {
                onPlaybackStateChanged(isPlaying, title, artist, album, durationMs, -1);
            }

            @JavascriptInterface
            public void onPlaybackStateChanged(boolean isPlaying, String title, String artist, String album, long durationMs, long positionMs) {
                runOnUiThread(() -> {
                    setPlayingState(isPlaying);
                    if (title != null && !title.isBlank()) {
                        boolean isNewTrack = !title.equalsIgnoreCase(currentTrackTitle) || !artist.equalsIgnoreCase(currentTrackArtist);
                        if (isNewTrack) {
                            updateNowPlayingTrack(title, artist, album, durationMs);
                            if (positionMs > 0) {
                                currentProgressMs = (int) positionMs;
                                tvCurrentTime.setText(formatTime(currentProgressMs));
                                int progress = (int) ((currentProgressMs / (double) Math.max(1, totalDurationMs)) * 1000);
                                seekBarProgress.setProgress(progress);
                            }
                        } else {
                            if (durationMs > 0) {
                                totalDurationMs = (int) durationMs;
                                tvTotalDuration.setText(formatTime(totalDurationMs));
                            }
                            long now = System.currentTimeMillis();
                            if (!isUserSeeking && (now - lastSeekTimestamp >= 1200)) {
                                if (positionMs >= 0) {
                                    currentProgressMs = (int) positionMs;
                                    tvCurrentTime.setText(formatTime(currentProgressMs));
                                    int progress = (int) ((currentProgressMs / (double) Math.max(1, totalDurationMs)) * 1000);
                                    seekBarProgress.setProgress(progress);
                                }
                            }
                        }
                    }
                });
            }

            @JavascriptInterface
            public void onTrackCompleted() {
                runOnUiThread(() -> {
                    Log.i(TAG, "[WEB PLAYER] Notifica fine traccia dal Web Player SDK");
                    MainActivity.this.onTrackCompleted();
                });
            }

            @JavascriptInterface
            public void onPlayerError(String error) {
                Log.w(TAG, "[WEB PLAYER SDK] Errore: " + error);
                if (error != null && error.contains("account")) {
                    isWebPlayerReady = false;
                }
            }

            @JavascriptInterface
            public void log(String msg) {
                Log.d(TAG, "[WEB PLAYER JS] " + msg);
            }
        }, "SpotLiteBridge");

        playerWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    for (String resource : request.getResources()) {
                        if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(resource)) {
                            request.grant(new String[]{PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID});
                            return;
                        }
                    }
                    request.grant(request.getResources());
                });
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                Log.d(TAG, "[WEB PLAYER CONSOLE] " + consoleMessage.message() + " (" + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber() + ")");
                return true;
            }
        });
        playerWebView.setWebViewClient(new WebViewClient());

        if (apiClient.isAuthenticated()) {
            loadWebPlayer();
        }
    }

    private void loadWebPlayer() {
        if (playerWebView == null || !apiClient.isAuthenticated()) return;
        String html = "<!DOCTYPE html><html><head><meta charset='utf-8'>"
                + "<title>SpotLite Player</title></head>"
                + "<body style='background:#121212;color:#fff;'>"
                + "<script>"
                + "var spotifyPlayer = null;"
                + "var playerInitialized = false;"
                + "function log(msg) {"
                + "    if (window.SpotLiteBridge && window.SpotLiteBridge.log) window.SpotLiteBridge.log(msg);"
                + "}"
                + "function initPlayer() {"
                + "    if (playerInitialized) return;"
                + "    if (typeof Spotify === 'undefined' || !Spotify.Player) {"
                + "        log('Attesa caricamento Spotify SDK...');"
                + "        return;"
                + "    }"
                + "    playerInitialized = true;"
                + "    log('Inizializzazione Spotify.Player nativo...');"
                + "    spotifyPlayer = new Spotify.Player({"
                + "        name: 'SpotLite Android',"
                + "        getOAuthToken: function(cb) {"
                + "            var t = window.SpotLiteBridge ? window.SpotLiteBridge.getToken() : '';"
                + "            if (t && t.length > 10) cb(t);"
                + "            else log('Nessun token valido');"
                + "        },"
                + "        volume: 1.0"
                + "    });"
                + "    spotifyPlayer.addListener('ready', function(d) {"
                + "        log('READY! device_id=' + d.device_id);"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onDeviceReady(d.device_id);"
                + "    });"
                + "    spotifyPlayer.addListener('not_ready', function(d) {"
                + "        log('NOT_READY: ' + d.device_id);"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onDeviceNotReady(d.device_id);"
                + "    });"
                + "    var lastTrackUri = '';"
                + "    var lastTrackEnded = false;"
                + "    spotifyPlayer.addListener('player_state_changed', function(s) {"
                + "        if (!s) return;"
                + "        if (!s.track_window || !s.track_window.current_track) {"
                + "            if (lastTrackUri && !lastTrackEnded) {"
                + "                lastTrackEnded = true;"
                + "                if (window.SpotLiteBridge) window.SpotLiteBridge.onTrackCompleted();"
                + "            }"
                + "            return;"
                + "        }"
                + "        var tr = s.track_window.current_track;"
                + "        if (lastTrackUri && lastTrackUri !== tr.uri) {"
                + "            lastTrackUri = tr.uri;"
                + "            lastTrackEnded = false;"
                + "        } else if (!lastTrackUri) {"
                + "            lastTrackUri = tr.uri;"
                + "            lastTrackEnded = false;"
                + "        }"
                + "        if (s.paused && (s.position === 0 || (s.duration && s.position >= s.duration - 1500)) && lastTrackUri && !lastTrackEnded) {"
                + "            lastTrackEnded = true;"
                + "            log('Fine traccia intercettata dal Web Player SDK');"
                + "            if (window.SpotLiteBridge) window.SpotLiteBridge.onTrackCompleted();"
                + "        }"
                + "        var art = tr.artists ? tr.artists.map(function(a){ return a.name; }).join(', ') : '';"
                + "        var alb = tr.album ? tr.album.name : '';"
                + "        var pos = (typeof s.position === 'number') ? s.position : -1;"
                + "        if (window.SpotLiteBridge) {"
                + "            window.SpotLiteBridge.onPlaybackStateChanged(!s.paused, tr.name, art, alb, tr.duration_ms || 0, pos);"
                + "        }"
                + "    });"
                + "    spotifyPlayer.addListener('initialization_error', function(e) {"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onPlayerError('init: ' + e.message);"
                + "    });"
                + "    spotifyPlayer.addListener('authentication_error', function(e) {"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onPlayerError('auth: ' + e.message);"
                + "    });"
                + "    spotifyPlayer.addListener('account_error', function(e) {"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onPlayerError('account: ' + e.message);"
                + "    });"
                + "    spotifyPlayer.addListener('playback_error', function(e) {"
                + "        if (window.SpotLiteBridge) window.SpotLiteBridge.onPlayerError('playback: ' + e.message);"
                + "    });"
                + "    spotifyPlayer.connect();"
                + "}"
                + "window.onSpotifyWebPlaybackSDKReady = function() {"
                + "    log('onSpotifyWebPlaybackSDKReady intercettato!');"
                + "    initPlayer();"
                + "};"
                + "var timer = setInterval(function() {"
                + "    if (typeof Spotify !== 'undefined' && Spotify.Player && !playerInitialized) {"
                + "        clearInterval(timer);"
                + "        initPlayer();"
                + "    }"
                + "}, 250);"
                + "</script>"
                + "<script src='https://sdk.scdn.co/spotify-player.js'></script>"
                + "</body></html>";
        playerWebView.loadDataWithBaseURL("https://sdk.scdn.co", html, "text/html", "UTF-8", "https://sdk.scdn.co");
    }

    private void setupNavigation() {
        bottomNav.setOnItemSelectedListener(item -> {
            viewNowPlaying.setVisibility(View.GONE);
            viewPlaylists.setVisibility(View.GONE);
            viewSearch.setVisibility(View.GONE);
            viewWrapped.setVisibility(View.GONE);
            viewSettings.setVisibility(View.GONE);

            int itemId = item.getItemId();
            if (itemId == R.id.nav_item_player) {
                viewNowPlaying.setVisibility(View.VISIBLE);
                return true;
            } else if (itemId == R.id.nav_item_playlists) {
                viewPlaylists.setVisibility(View.VISIBLE);
                loadPlaylists();
                return true;
            } else if (itemId == R.id.nav_item_search) {
                viewSearch.setVisibility(View.VISIBLE);
                return true;
            } else if (itemId == R.id.nav_item_wrapped) {
                viewWrapped.setVisibility(View.VISIBLE);
                updateWrappedUi();
                return true;
            } else if (itemId == R.id.nav_item_settings) {
                viewSettings.setVisibility(View.VISIBLE);
                return true;
            }
            return false;
        });
    }

    private void setupPlayerControls() {
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        btnPrevious.setOnClickListener(v -> playPreviousTrack());
        btnNext.setOnClickListener(v -> playNextTrack());

        btnShuffle.setOnClickListener(v -> {
            isShuffle = !isShuffle;
            btnShuffle.setColorFilter(isShuffle ? getColor(R.color.spotify_green) : getColor(R.color.text_gray));
            Toast.makeText(this, isShuffle ? "Riproduzione casuale attiva" : "Riproduzione ordinata", Toast.LENGTH_SHORT).show();
        });

        btnRepeat.setOnClickListener(v -> {
            isRepeat = !isRepeat;
            btnRepeat.setColorFilter(isRepeat ? getColor(R.color.spotify_green) : getColor(R.color.text_gray));
            Toast.makeText(this, isRepeat ? "Ripeti brano attivo" : "Ripetizione disattivata", Toast.LENGTH_SHORT).show();
        });

        seekBarProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    int targetMs = (int) ((progress / 1000.0) * totalDurationMs);
                    currentProgressMs = targetMs;
                    tvCurrentTime.setText(formatTime(targetMs));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                isUserSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int targetMs = (int) ((seekBar.getProgress() / 1000.0) * totalDurationMs);
                currentProgressMs = targetMs;
                lastSeekTimestamp = System.currentTimeMillis();
                isUserSeeking = false;

                tvCurrentTime.setText(formatTime(targetMs));
                seekBar.setProgress(seekBar.getProgress());

                if (playerService != null) {
                    playerService.seekTo(targetMs);
                }
                if (playerWebView != null && isWebPlayerReady) {
                    playerWebView.evaluateJavascript("if (window.spotifyPlayer) { window.spotifyPlayer.seek(" + targetMs + "); }", null);
                }
                if (apiClient.isAuthenticated()) {
                    apiClient.seek(targetMs, activeDeviceId, dummyCallback());
                }
            }
        });

        int savedVol = apiClient.getSavedVolume();
        seekBarVolume.setProgress(savedVol);
        seekBarVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    apiClient.saveVolume(progress);
                    if (playerService != null) {
                        playerService.setVolume(progress / 100.0f);
                    }
                    if (apiClient.isAuthenticated()) {
                        apiClient.setVolume(progress, activeDeviceId, dummyCallback());
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        btnSelectDevice.setOnClickListener(v -> showDeviceSelectionDialog());
    }

    private void togglePlayPause() {
        if (isPlaying) {
            setPlayingState(false, false);
            if (playerService != null) {
                playerService.pausePlayback();
            }
            if (apiClient.isAuthenticated()) {
                apiClient.pause(activeDeviceId, dummyCallback());
            }
        } else {
            setPlayingState(true, false);
            if (playerService != null) {
                playerService.resumePlayback();
            }
            if (apiClient.isAuthenticated()) {
                apiClient.play(activeDeviceId, null, null, new AndroidSpotifyClient.ApiCallback<>() {
                    @Override public void onSuccess(Boolean res) {}
                    @Override public void onError(String msg, int code) {
                        Log.d(TAG, "Comando Connect play: " + msg);
                    }
                });
            }
        }
    }

    private void setPlayingState(boolean playing) {
        setPlayingState(playing, false);
    }

    private void setPlayingState(boolean playing, boolean notifyService) {
        if (this.isPlaying == playing && !notifyService) {
            return;
        }
        this.isPlaying = playing;
        runOnUiThread(() -> btnPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play));
        if (notifyService && playerService != null) {
            playerService.setPlaying(playing);
        }
    }

    private int findTrackIndexInQueue(AndroidSpotifyClient.SpotifyTrack track) {
        if (track == null || activeQueue.isEmpty()) return -1;
        for (int i = 0; i < activeQueue.size(); i++) {
            AndroidSpotifyClient.SpotifyTrack t = activeQueue.get(i);
            if (t.uri() != null && t.uri().equalsIgnoreCase(track.uri())) return i;
            if (t.id() != null && !t.id().isBlank() && t.id().equalsIgnoreCase(track.id())) return i;
        }
        return -1;
    }

    /**
     * Avvia la riproduzione diretta e affidabile del brano sull'app Android.
     * Risolve lo stream tramite CDN audio (iTunes/Deezer) o preview Spotify,
     * consentendo l'emissione diretta dagli altoparlanti del telefono senza richiedere
     * altri dispositivi Connect esterni.
     */
    private void startTrackPlayback(AndroidSpotifyClient.SpotifyTrack track) {
        if (track == null) return;
        this.currentTrackTitle = "";
        this.currentTrackArtist = "";

        // Assicura che la traccia sia presente nella coda attiva e sincronizza l'indice
        int currIdx = findTrackIndexInQueue(track);
        if (currIdx >= 0) {
            activeQueueIndex = currIdx;
        } else {
            if (activeQueue.isEmpty()) {
                if (!currentPlaylistTracks.isEmpty()) {
                    activeQueue.addAll(currentPlaylistTracks);
                    currIdx = findTrackIndexInQueue(track);
                    activeQueueIndex = (currIdx >= 0) ? currIdx : 0;
                } else {
                    activeQueue.add(track);
                    activeQueueIndex = 0;
                }
            } else {
                activeQueue.add(track);
                activeQueueIndex = activeQueue.size() - 1;
            }
        }

        runOnUiThread(() -> {
            updateNowPlayingTrack(track.name(), track.artist(), track.album(), track.durationMs(), true);
            setPlayingState(true, false);
            bottomNav.setSelectedItemId(R.id.nav_item_player);
            Toast.makeText(this, "Avvio riproduzione: " + track.name(), Toast.LENGTH_SHORT).show();
        });

        // Prepara la sequenza di URI successivi per consentire a Spotify Connect l'avanzamento continuo
        List<String> urisToPlay = new ArrayList<>();
        urisToPlay.add(track.uri());
        if (!activeQueue.isEmpty() && activeQueueIndex >= 0) {
            for (int i = activeQueueIndex + 1; i < Math.min(activeQueue.size(), activeQueueIndex + 40); i++) {
                urisToPlay.add(activeQueue.get(i).uri());
            }
        }

        // Avvio primario tramite Spotify Connect per riproduzione completa al 100%
        if (apiClient.isAuthenticated()) {
            apiClient.play(activeDeviceId, null, urisToPlay, new AndroidSpotifyClient.ApiCallback<>() {
                @Override
                public void onSuccess(Boolean res) {
                    Log.i(TAG, "[CONNECT] Comando inviato con successo (" + urisToPlay.size() + " brani in sequenza) al device Connect attivo: " + activeDeviceName);
                }

                @Override
                public void onError(String msg, int code) {
                    Log.d(TAG, "[CONNECT] Device Connect non attivo (" + msg + "), avvio fallback audio locale");
                    playFallbackAudioStream(track);
                }
            });
        } else {
            playFallbackAudioStream(track);
        }
    }

    private void playFallbackAudioStream(AndroidSpotifyClient.SpotifyTrack track) {
        AudioStreamResolver.resolveStreamUrl(track.name(), track.artist(), track.previewUrl(), audio -> {
            runOnUiThread(() -> {
                if (audio != null && audio.url() != null && !audio.url().isBlank()) {
                    if (playerService != null) {
                        playerService.playAudioStream(audio.url());
                    }
                    if (audio.isFullLength()) {
                        Log.i(TAG, "[AUDIO LOCALE] Stream COMPLETO (" + audio.source() + ") per " + track.name());
                        Toast.makeText(MainActivity.this, "▶ Riproduzione completa: " + track.name(), Toast.LENGTH_SHORT).show();
                    } else {
                        Log.w(TAG, "[AUDIO LOCALE] Stream anteprima (" + audio.source() + ") per " + track.name());
                        Toast.makeText(MainActivity.this, "ℹ️ Riproduzione anteprima 30s (" + audio.source() + ")", Toast.LENGTH_SHORT).show();
                    }
                } else {
                    Log.w(TAG, "[AUDIO LOCALE] Stream non disponibile per: " + track.name());
                    Toast.makeText(MainActivity.this, "Stream audio non disponibile per questa traccia", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private synchronized void playNextTrack() {
        if (activeQueue.isEmpty()) {
            if (!currentPlaylistTracks.isEmpty()) {
                activeQueue.addAll(currentPlaylistTracks);
                activeQueueIndex = -1;
            } else {
                Log.w(TAG, "playNextTrack: nessuna traccia in coda");
                return;
            }
        }
        if (isShuffle) {
            activeQueueIndex = (int) (Math.random() * activeQueue.size());
        } else {
            activeQueueIndex = (activeQueueIndex + 1) % activeQueue.size();
        }
        Log.i(TAG, "playNextTrack: avanzamento a brano #" + (activeQueueIndex + 1) + "/" + activeQueue.size());
        startTrackPlayback(activeQueue.get(activeQueueIndex));
    }

    private void playPreviousTrack() {
        if (activeQueue.isEmpty()) return;
        if (activeQueueIndex > 0) {
            activeQueueIndex--;
        } else {
            activeQueueIndex = activeQueue.size() - 1;
        }
        startTrackPlayback(activeQueue.get(activeQueueIndex));
    }

    private void setupSearch() {
        rvSearchResults.setLayoutManager(new LinearLayoutManager(this));
        searchAdapter = new SearchAdapter(track -> {
            // Imposta i risultati della ricerca come coda attiva
            activeQueue.clear();
            activeQueue.addAll(searchAdapter.getTracks());
            activeQueueIndex = activeQueue.indexOf(track);
            startTrackPlayback(track);
        });
        rvSearchResults.setAdapter(searchAdapter);

        etSearchQuery.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                btnClearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                searchDebounceHandler.removeCallbacks(searchRunnable);
                if (s.length() >= 2) {
                    searchRunnable = () -> performSearch(s.toString());
                    searchDebounceHandler.postDelayed(searchRunnable, 400); // 400ms debounce specifica 2026
                } else {
                    searchAdapter.setTracks(new ArrayList<>());
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        btnClearSearch.setOnClickListener(v -> {
            etSearchQuery.setText("");
            searchAdapter.setTracks(new ArrayList<>());
            tvSearchEmpty.setVisibility(View.VISIBLE);
        });
    }

    private void performSearch(String query) {
        if (!apiClient.isAuthenticated()) {
            tvSearchEmpty.setText("Effettua l'accesso a Spotify in Impostazioni per cercare brani.");
            tvSearchEmpty.setVisibility(View.VISIBLE);
            return;
        }

        pbSearch.setVisibility(View.VISIBLE);
        tvSearchEmpty.setVisibility(View.GONE);

        // Clamping <= 10 elementi come da specifica Spotify Febbraio 2026
        apiClient.searchTracks(query, 10, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyTrack> tracks) {
                runOnUiThread(() -> {
                    pbSearch.setVisibility(View.GONE);
                    searchAdapter.setTracks(tracks);
                    tvSearchEmpty.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
                    if (tracks.isEmpty()) tvSearchEmpty.setText("Nessun risultato trovato per: " + query);
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbSearch.setVisibility(View.GONE);
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                    tvSearchEmpty.setText("Errore ricerca: " + message);
                });
            }
        });
    }

    private void setupPlaylists() {
        rvPlaylists.setLayoutManager(new LinearLayoutManager(this));
        playlistsAdapter = new PlaylistsAdapter(new PlaylistsAdapter.OnPlaylistClickListener() {
            @Override
            public void onOpen(AndroidSpotifyClient.SpotifyPlaylist playlist) {
                openPlaylistDetail(playlist, false);
            }

            @Override
            public void onPlay(AndroidSpotifyClient.SpotifyPlaylist playlist) {
                openPlaylistDetail(playlist, true);
            }
        });
        rvPlaylists.setAdapter(playlistsAdapter);

        // Configurazione Dettaglio Brani Playlist
        rvPlaylistTracks.setLayoutManager(new LinearLayoutManager(this));
        playlistTracksAdapter = new PlaylistTracksAdapter(track -> {
            activeQueue.clear();
            activeQueue.addAll(currentPlaylistTracks);
            activeQueueIndex = activeQueue.indexOf(track);
            startTrackPlayback(track);
        });
        rvPlaylistTracks.setAdapter(playlistTracksAdapter);

        btnBackToPlaylists.setOnClickListener(v -> closePlaylistDetail());

        btnPlayAllPlaylist.setOnClickListener(v -> {
            if (!currentPlaylistTracks.isEmpty()) {
                activeQueue.clear();
                activeQueue.addAll(currentPlaylistTracks);
                activeQueueIndex = 0;
                startTrackPlayback(currentPlaylistTracks.get(0));
            } else {
                Toast.makeText(this, "Nessun brano presente nella playlist", Toast.LENGTH_SHORT).show();
            }
        });

        switchCollaborative.setOnCheckedChangeListener((buttonView, isChecked) -> loadPlaylists());
    }

    private void openPlaylistDetail(AndroidSpotifyClient.SpotifyPlaylist playlist, boolean autoPlayFirst) {
        layoutPlaylistsMaster.setVisibility(View.GONE);
        layoutPlaylistDetail.setVisibility(View.VISIBLE);

        if ("__LIKED_TRACKS__".equals(playlist.id())) {
            tvDetailPlaylistTitle.setText("💚 Brani preferiti");
            tvDetailPlaylistInfo.setText(playlist.trackCount() + " brani • Raccolta personale Spotify");
        } else {
            tvDetailPlaylistTitle.setText(playlist.name());
            tvDetailPlaylistInfo.setText(playlist.trackCount() + " brani • " + (playlist.isCollaborative() ? "Collaborativa" : "Personale"));
        }
        pbPlaylistTracks.setVisibility(View.VISIBLE);
        tvPlaylistTracksEmpty.setVisibility(View.GONE);
        playlistTracksAdapter.setTracks(new ArrayList<>());
        currentPlaylistTracks.clear();

        apiClient.fetchPlaylistTracks(playlist.id(), new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyTrack> tracks) {
                runOnUiThread(() -> {
                    pbPlaylistTracks.setVisibility(View.GONE);
                    currentPlaylistTracks.clear();
                    currentPlaylistTracks.addAll(tracks);
                    playlistTracksAdapter.setTracks(tracks);
                    if ("__LIKED_TRACKS__".equals(playlist.id())) {
                        tvDetailPlaylistInfo.setText(tracks.size() + " brani • Raccolta personale Spotify");
                    } else {
                        tvDetailPlaylistInfo.setText(tracks.size() + " brani • " + (playlist.isCollaborative() ? "Collaborativa" : "Personale"));
                    }
                    tvPlaylistTracksEmpty.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);

                    if (playlistsAdapter != null && !tracks.isEmpty()) {
                        playlistsAdapter.updateTrackCount(playlist.id(), tracks.size());
                    }

                    if (autoPlayFirst && !tracks.isEmpty()) {
                        activeQueue.clear();
                        activeQueue.addAll(tracks);
                        activeQueueIndex = 0;
                        startTrackPlayback(tracks.get(0));
                    }
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbPlaylistTracks.setVisibility(View.GONE);
                    tvPlaylistTracksEmpty.setVisibility(View.VISIBLE);
                    tvPlaylistTracksEmpty.setText("Errore caricamento brani: " + message);
                });
            }
        });
    }

    private void closePlaylistDetail() {
        layoutPlaylistDetail.setVisibility(View.GONE);
        layoutPlaylistsMaster.setVisibility(View.VISIBLE);
    }

    private void loadPlaylists() {
        if (!apiClient.isAuthenticated()) {
            tvPlaylistsEmpty.setVisibility(View.VISIBLE);
            return;
        }
        pbPlaylists.setVisibility(View.VISIBLE);
        tvPlaylistsEmpty.setVisibility(View.GONE);
        apiClient.fetchPlaylists(switchCollaborative.isChecked(), new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyPlaylist> playlists) {
                runOnUiThread(() -> {
                    pbPlaylists.setVisibility(View.GONE);
                    playlistsAdapter.setPlaylists(playlists);
                    tvPlaylistsEmpty.setVisibility(playlists.isEmpty() ? View.VISIBLE : View.GONE);
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbPlaylists.setVisibility(View.GONE);
                    tvPlaylistsEmpty.setVisibility(View.VISIBLE);
                    tvPlaylistsEmpty.setText("Errore caricamento: " + message);
                });
            }
        });
    }

    private void setupSettings() {
        btnLoginSpotify.setOnClickListener(v -> {
            Toast.makeText(this, "Avvio server locale su 127.0.0.1:5588 e apertura browser...", Toast.LENGTH_SHORT).show();
            apiClient.startLocalAuthServer(new AndroidSpotifyClient.AuthListener() {
                @Override
                public void onAuthSuccess(String accessToken) {
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this, "Accesso a Spotify completato con successo!", Toast.LENGTH_SHORT).show();
                        updateUiState();
                        loadWebPlayer();
                        autoDiscoverDevices(true);
                        loadPlaylists();
                    });
                }

                @Override
                public void onAuthError(String error) {
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this, "Errore: " + error, Toast.LENGTH_LONG).show();
                        updateUiState();
                    });
                }
            });
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(apiClient.buildAuthorizeUrl()));
            startActivity(browserIntent);
        });

        btnManualCode.setOnClickListener(v -> showManualCodeDialog());

        btnLogoutSpotify.setOnClickListener(v -> {
            apiClient.logout();
            isWebPlayerReady = false;
            activeDeviceId = "";
            activeDeviceName = "Nessuno";
            updateUiState();
            Toast.makeText(this, "Disconnesso da Spotify.", Toast.LENGTH_SHORT).show();
        });

        etClientId.setText(apiClient.getClientId());
        btnSaveClientId.setOnClickListener(v -> {
            String newId = etClientId.getText().toString().trim();
            if (!newId.isBlank()) {
                apiClient.saveClientId(newId);
                Toast.makeText(this, "Client ID salvato!", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showManualCodeDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("Incolla URL di Redirect o Codice");
        builder.setMessage("Se il browser non reindirizza automaticamente a SpotLite, copia l'URL della barra degli indirizzi o il parametro 'code' e incollalo qui sotto:");

        final EditText input = new EditText(this);
        input.setHint("http://127.0.0.1:5588/login?code=... oppure solo il codice");
        input.setTextColor(getColor(R.color.text_white));
        input.setHintTextColor(getColor(R.color.text_gray));
        builder.setView(input);

        builder.setPositiveButton("Autentica", (dialog, which) -> {
            String raw = input.getText().toString().trim();
            String code = AndroidSpotifyClient.extractCodeFromInput(raw);
            if (code != null && !code.isBlank()) {
                exchangeAuthorizationCode(code);
            } else {
                Toast.makeText(MainActivity.this, "Codice di autorizzazione non valido.", Toast.LENGTH_SHORT).show();
            }
        });
        builder.setNegativeButton("Annulla", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void setupProgressTicker() {
        progressHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isPlaying) {
                    long now = System.currentTimeMillis();
                    if (isUserSeeking) {
                        progressHandler.postDelayed(this, 500);
                        return;
                    }

                    boolean inSeekGrace = (now - lastSeekTimestamp < 1500);
                    if (inSeekGrace) {
                        currentProgressMs += 500;
                        if (currentProgressMs > totalDurationMs) {
                            currentProgressMs = totalDurationMs;
                        }
                    } else if (playerService != null && playerService.getCurrentPosition() > 0) {
                        currentProgressMs = playerService.getCurrentPosition();
                        int dur = playerService.getDuration();
                        if (dur > 30000 || totalDurationMs <= 0) totalDurationMs = dur;
                    } else {
                        currentProgressMs += 500;
                        if (currentProgressMs > totalDurationMs) {
                            currentProgressMs = totalDurationMs;
                        }
                    }
                    tvCurrentTime.setText(formatTime(currentProgressMs));
                    tvTotalDuration.setText(formatTime(totalDurationMs));
                    int progress = (int) ((currentProgressMs / (double) Math.max(1, totalDurationMs)) * 1000);
                    seekBarProgress.setProgress(progress);

                    if (currentProgressMs >= 30000) {
                        tvWrappedBadge.setText("✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO SUI SERVER (≥30s)");
                        tvWrappedBadge.setTextColor(getColor(R.color.spotify_green));
                    }

                    if (totalDurationMs > 3000 && currentProgressMs >= totalDurationMs) {
                        Log.i(TAG, "Ticker: durata traccia completata, avvio avanzamento automatico");
                        setPlayingState(false, false);
                        onTrackCompleted();
                    }
                }
                progressHandler.postDelayed(this, 500);
            }
        }, 500);
    }

    private void updateUiState() {
        boolean authed = apiClient.isAuthenticated();
        if (authed) {
            tvHeaderStatus.setText("🟢 Connesso");
            tvHeaderStatus.setBackgroundResource(R.drawable.badge_connected);
            tvUserAccountStatus.setText("Stato: Autenticato con successo su Spotify");
            btnLoginSpotify.setEnabled(false);
            btnLogoutSpotify.setEnabled(true);
        } else {
            tvHeaderStatus.setText("In attesa login");
            tvHeaderStatus.setBackgroundResource(R.drawable.badge_disconnected);
            tvUserAccountStatus.setText("Stato: Non connesso. Effettua il login.");
            btnLoginSpotify.setEnabled(true);
            btnLogoutSpotify.setEnabled(false);
        }
        tvHeaderDevice.setText("🎧 " + (activeDeviceName.isBlank() ? "SpotLite Android" : activeDeviceName));
    }

    private void updateNowPlayingTrack(String title, String artist, String album, long durationMs) {
        updateNowPlayingTrack(title, artist, album, durationMs, true);
    }

    private void updateNowPlayingTrack(String title, String artist, String album, long durationMs, boolean notifyService) {
        String safeTitle = (title != null && !title.isBlank()) ? title : "Brano Spotify";
        String safeArtist = (artist != null && !artist.isBlank()) ? artist : "Artista";
        String safeAlbum = (album != null) ? album : "";

        boolean isNewTrack = !safeTitle.equalsIgnoreCase(currentTrackTitle) || !safeArtist.equalsIgnoreCase(currentTrackArtist);
        this.currentTrackTitle = safeTitle;
        this.currentTrackArtist = safeArtist;

        tvTrackTitle.setText(safeTitle);
        tvTrackArtist.setText(safeArtist + (safeAlbum.isBlank() ? "" : " • " + safeAlbum));
        if (durationMs > 0) {
            this.totalDurationMs = (int) durationMs;
        }
        tvTotalDuration.setText(formatTime(totalDurationMs));

        if (isNewTrack) {
            this.currentProgressMs = 0;
            tvCurrentTime.setText("0:00");
            seekBarProgress.setProgress(0);
            tvWrappedBadge.setText("⏳ ASCOLTO IN CORSO (Soglia Wrapped: 30s)");
            tvWrappedBadge.setTextColor(getColor(R.color.warning_yellow));
        }

        if (notifyService && playerService != null && isNewTrack) {
            playerService.updateTrack(safeTitle, safeArtist, safeAlbum, totalDurationMs);
        }
    }

    private void updateWrappedUi() {
        tvWrappedMinutes.setText(wrappedManager.getTotalMinutes() + " min");
        tvWrappedScrobbles.setText(String.valueOf(wrappedManager.getTotalTracks()));
        tvWrappedStreak.setText(wrappedManager.getStreakDays() + " giorni");

        var artists = wrappedManager.getTopArtists(5);
        if (artists.isEmpty()) {
            tvTopArtists.setText("Nessun artista ancora registrato.\nAscolta musica per almeno 30s!");
        } else {
            StringBuilder sb = new StringBuilder();
            for (String a : artists) {
                sb.append(a).append("\n");
            }
            tvTopArtists.setText(sb.toString().trim());
        }

        var tracks = wrappedManager.getTopTracks(5);
        if (tracks.isEmpty()) {
            tvTopTracks.setText("Nessun brano registrato.");
        } else {
            StringBuilder sb = new StringBuilder();
            for (String t : tracks) {
                sb.append(t).append("\n");
            }
            tvTopTracks.setText(sb.toString().trim());
        }
    }

    private void autoDiscoverDevices(boolean autoTransferIfFound) {
        if (!apiClient.isAuthenticated()) return;
        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    if (devices != null && !devices.isEmpty()) {
                        AndroidSpotifyClient.SpotifyDevice target = null;
                        for (AndroidSpotifyClient.SpotifyDevice d : devices) {
                            if (d.isActive()) { target = d; break; }
                        }
                        if (target == null) target = devices.get(0);

                        activeDeviceId = target.id();
                        activeDeviceName = target.name();
                        tvHeaderDevice.setText("🎧 " + activeDeviceName);
                        tvHeaderDevice.setBackgroundResource(R.drawable.badge_connected);
                        if (autoTransferIfFound && !target.isActive()) {
                            apiClient.transferPlayback(activeDeviceId, false, dummyCallback());
                        }
                    }
                });
            }

            @Override
            public void onError(String message, int statusCode) {}
        });
    }

    private void showDeviceSelectionDialog() {
        if (!apiClient.isAuthenticated()) {
            Toast.makeText(this, "Effettua prima l'accesso a Spotify.", Toast.LENGTH_SHORT).show();
            return;
        }

        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    if (devices == null || devices.isEmpty()) {
                        Toast.makeText(MainActivity.this, "Nessun dispositivo Spotify Connect trovato in rete.", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    String[] names = new String[devices.size()];
                    for (int i = 0; i < devices.size(); i++) {
                        AndroidSpotifyClient.SpotifyDevice d = devices.get(i);
                        names[i] = d.name() + " (" + d.type() + ")" + (d.isActive() ? " [ATTIVO]" : "");
                    }

                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Seleziona Ricevitore Spotify Connect")
                            .setItems(names, (dialog, which) -> {
                                AndroidSpotifyClient.SpotifyDevice chosen = devices.get(which);
                                activeDeviceId = chosen.id();
                                activeDeviceName = chosen.name();
                                tvHeaderDevice.setText("🎧 " + activeDeviceName);
                                apiClient.transferPlayback(activeDeviceId, true, dummyCallback());
                                Toast.makeText(MainActivity.this, "Audio trasferito a: " + chosen.name(), Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton("Annulla", null)
                            .show();
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Errore dispositivi: " + message, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private String formatTime(long ms) {
        long totalSeconds = ms / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return String.format("%d:%02d", minutes, seconds);
    }

    private <T> AndroidSpotifyClient.ApiCallback<T> dummyCallback() {
        return new AndroidSpotifyClient.ApiCallback<>() {
            @Override public void onSuccess(T result) {}
            @Override public void onError(String message, int statusCode) {}
        };
    }

    // --- PlaybackStateListener Impl ---

    @Override
    public void onTrackChanged(String title, String artist, String album, long durationMs) {
        runOnUiThread(() -> updateNowPlayingTrack(title, artist, album, durationMs, false));
    }

    @Override
    public void onPlaybackStateChanged(boolean isPlaying) {
        runOnUiThread(() -> setPlayingState(isPlaying, false));
    }

    @Override
    public void onProgress(int currentMs, int totalMs) {
        runOnUiThread(() -> {
            if (isUserSeeking || (System.currentTimeMillis() - lastSeekTimestamp < 1500)) {
                return;
            }
            this.currentProgressMs = currentMs;
            this.totalDurationMs = totalMs;
            tvCurrentTime.setText(formatTime(currentMs));
            tvTotalDuration.setText(formatTime(totalMs));
            seekBarProgress.setProgress((int) ((currentMs / (double) Math.max(1, totalMs)) * 1000));
        });
    }

    @Override
    public void onWrappedScrobbleEligible() {
        runOnUiThread(() -> {
            tvWrappedBadge.setText("✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO SUI SERVER (≥30s)");
            tvWrappedBadge.setTextColor(getColor(R.color.spotify_green));
            updateWrappedUi();
        });
    }

    @Override
    public void onTrackCompleted() {
        runOnUiThread(() -> {
            Log.i(TAG, "Brano terminato: avanzamento traccia automatico");
            if (!activeQueue.isEmpty()) {
                if (isRepeat) {
                    currentTrackTitle = "";
                    currentTrackArtist = "";
                    startTrackPlayback(activeQueue.get(activeQueueIndex));
                } else {
                    playNextTrack();
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (apiClient != null) {
            apiClient.stopLocalAuthServer();
        }
        if (isServiceBound) {
            unbindService(serviceConnection);
            isServiceBound = false;
        }
        if (playerWebView != null) {
            playerWebView.loadUrl("about:blank");
            playerWebView.destroy();
        }
        super.onDestroy();
    }

    // --- Adapters ---

    private static class PlaylistsAdapter extends RecyclerView.Adapter<PlaylistsAdapter.ViewHolder> {
        interface OnPlaylistClickListener {
            void onOpen(AndroidSpotifyClient.SpotifyPlaylist playlist);
            void onPlay(AndroidSpotifyClient.SpotifyPlaylist playlist);
        }
        private List<AndroidSpotifyClient.SpotifyPlaylist> list = new ArrayList<>();
        private final OnPlaylistClickListener listener;
        PlaylistsAdapter(OnPlaylistClickListener l) { this.listener = l; }
        void setPlaylists(List<AndroidSpotifyClient.SpotifyPlaylist> p) { this.list = p; notifyDataSetChanged(); }

        void updateTrackCount(String playlistId, int count) {
            for (int i = 0; i < list.size(); i++) {
                AndroidSpotifyClient.SpotifyPlaylist cur = list.get(i);
                if (cur.id().equals(playlistId)) {
                    list.set(i, new AndroidSpotifyClient.SpotifyPlaylist(
                            cur.id(), cur.uri(), cur.name(), cur.ownerId(), cur.ownerName(), count, cur.isCollaborative()
                    ));
                    notifyItemChanged(i);
                    break;
                }
            }
        }

        @NonNull @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_playlist, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            AndroidSpotifyClient.SpotifyPlaylist p = list.get(position);
            holder.tvName.setText(p.name());
            if ("__LIKED_TRACKS__".equals(p.id())) {
                holder.tvDetails.setText(p.trackCount() + " brani • La tua raccolta preferiti • Tocca per aprire");
            } else {
                holder.tvDetails.setText(p.trackCount() + " brani • " + (p.isCollaborative() ? "Collaborativa" : "Personale") + " • Tocca per aprire");
            }
            holder.itemView.setOnClickListener(v -> listener.onOpen(p));
            holder.btnPlay.setOnClickListener(v -> listener.onPlay(p));
        }

        @Override public int getItemCount() { return list.size(); }
        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView tvName, tvDetails;
            Button btnPlay;
            ViewHolder(View v) {
                super(v);
                tvName = v.findViewById(R.id.tvPlaylistName);
                tvDetails = v.findViewById(R.id.tvPlaylistDetails);
                btnPlay = v.findViewById(R.id.btnPlayPlaylist);
            }
        }
    }

    private static class PlaylistTracksAdapter extends RecyclerView.Adapter<PlaylistTracksAdapter.ViewHolder> {
        interface OnTrackClickListener { void onPlay(AndroidSpotifyClient.SpotifyTrack track); }
        private List<AndroidSpotifyClient.SpotifyTrack> list = new ArrayList<>();
        private final OnTrackClickListener listener;
        PlaylistTracksAdapter(OnTrackClickListener l) { this.listener = l; }
        void setTracks(List<AndroidSpotifyClient.SpotifyTrack> t) { this.list = t; notifyDataSetChanged(); }

        @NonNull @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_playlist_track, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            AndroidSpotifyClient.SpotifyTrack t = list.get(position);
            holder.tvIndex.setText(String.valueOf(position + 1));
            holder.tvTitle.setText(t.name());
            holder.tvArtist.setText(t.artist() + (t.album().isBlank() ? "" : " • " + t.album()));
            holder.tvDuration.setText(formatTrackDuration(t.durationMs()));
            holder.btnPlay.setOnClickListener(v -> listener.onPlay(t));
            holder.itemView.setOnClickListener(v -> listener.onPlay(t));
        }

        private String formatTrackDuration(long ms) {
            long totalSeconds = ms / 1000;
            long minutes = totalSeconds / 60;
            long seconds = totalSeconds % 60;
            return String.format("%d:%02d", minutes, seconds);
        }

        @Override public int getItemCount() { return list.size(); }
        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView tvIndex, tvTitle, tvArtist, tvDuration;
            ImageButton btnPlay;
            ViewHolder(View v) {
                super(v);
                tvIndex = v.findViewById(R.id.tvTrackIndex);
                tvTitle = v.findViewById(R.id.tvTrackTitle);
                tvArtist = v.findViewById(R.id.tvTrackArtist);
                tvDuration = v.findViewById(R.id.tvTrackDuration);
                btnPlay = v.findViewById(R.id.btnPlayTrack);
            }
        }
    }

    private static class SearchAdapter extends RecyclerView.Adapter<SearchAdapter.ViewHolder> {
        interface OnTrackClickListener { void onPlay(AndroidSpotifyClient.SpotifyTrack track); }
        private List<AndroidSpotifyClient.SpotifyTrack> list = new ArrayList<>();
        private final OnTrackClickListener listener;
        SearchAdapter(OnTrackClickListener l) { this.listener = l; }
        void setTracks(List<AndroidSpotifyClient.SpotifyTrack> t) { this.list = t; notifyDataSetChanged(); }
        List<AndroidSpotifyClient.SpotifyTrack> getTracks() { return list; }

        @NonNull @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_search_result, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            AndroidSpotifyClient.SpotifyTrack t = list.get(position);
            holder.tvTitle.setText(t.name());
            holder.tvSubtitle.setText(t.artist() + " • " + t.album());
            holder.btnPlay.setOnClickListener(v -> listener.onPlay(t));
            holder.itemView.setOnClickListener(v -> listener.onPlay(t));
        }

        @Override public int getItemCount() { return list.size(); }
        static class ViewHolder extends RecyclerView.ViewHolder {
            TextView tvTitle, tvSubtitle;
            Button btnPlay;
            ViewHolder(View v) {
                super(v);
                tvTitle = v.findViewById(R.id.tvTrackTitle);
                tvSubtitle = v.findViewById(R.id.tvTrackSubtitle);
                btnPlay = v.findViewById(R.id.btnPlayTrack);
            }
        }
    }
}
