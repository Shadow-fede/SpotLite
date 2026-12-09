package com.spotlite.android;

import android.Manifest;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Activity principale di SpotLite Android.
 *
 * Modello di riproduzione:
 *  - LOCAL   : audio riprodotto dal MediaPlayer del Service (fallback senza Spotify Connect)
 *  - WEB_SDK : Spotify Web Playback SDK nella WebView invisibile (questo telefono come dispositivo Connect)
 *  - REMOTE  : un altro dispositivo Spotify Connect (PC, smart speaker, app ufficiale...)
 *
 * La posizione del brano è gestita da un unico modello "ancora + tempo trascorso": ogni sorgente
 * (MediaPlayer, SDK, Web API) aggiorna l'ancora e la UI la legge sempre da qui. Dopo un seek
 * dell'utente le posizioni riportate che non sono ancora coerenti con il punto scelto vengono
 * ignorate: in precedenza uno stato "vecchio" (posizione 0 mentre il player bufferizzava, oppure
 * il MediaPlayer inattivo interrogato in modalità Connect) riportava la barra a 0:00.
 */
public class MainActivity extends AppCompatActivity implements SpotLitePlayerService.PlaybackStateListener {

    private static final String TAG = "SpotLite_Main";
    private static final String LIKED_ID = "__LIKED_TRACKS__";
    private static final int SEEK_MAX = 1000;
    private static final long TICK_MS = 250;
    private static final long REMOTE_POLL_MS = 3000;
    private static final int WINDOW_SIZE = 50;

    private enum Mode { NONE, LOCAL, WEB_SDK, REMOTE }

    private static final int REPEAT_OFF = 0;
    private static final int REPEAT_ALL = 1;
    private static final int REPEAT_ONE = 2;

    // Servizi
    private AndroidSpotifyClient apiClient;
    private WrappedManager wrappedManager;
    private ImageLoader imageLoader;
    private SpotLitePlayerService playerService;
    private boolean isServiceBound = false;
    private WebView playerWebView;
    private boolean isWebPlayerReady = false;
    private String webSdkDeviceId = "";
    private static final long SDK_RECOVERY_TIMEOUT_MS = 10_000;
    /** Azioni in attesa che il player web torni pronto dopo un ricollegamento. */
    private Runnable afterSdkReady, afterSdkFailed;
    /** Cresce a ogni WebView del player ricreata (letto anche dal thread del bridge JavaScript). */
    private volatile int webViewGeneration = 0;
    private ConnectivityManager.NetworkCallback networkCallback;
    private Network lastDefaultNetwork;
    private long webPlayerLoadedAt = 0, lastSdkCheckAt = 0;

    // Viste generali
    private View ambientBackground;
    private View viewNowPlaying, viewPlaylists, viewSearch, viewWrapped, viewSettings;
    private BottomNavigationView bottomNav;
    private View miniPlayer;
    private ImageView ivMiniCover;
    private TextView tvMiniTitle, tvMiniArtist;
    private ImageButton btnMiniPlayPause;
    private LinearProgressIndicator pbMiniProgress;

    // Player
    private TextView tvPlayingFrom, tvTrackTitle, tvTrackArtist, tvTrackAlbum, tvCurrentTime, tvTotalDuration;
    private TextView tvWrappedBadge;
    private ImageView ivWrappedIcon, ivAlbumArt;
    private View rowAlbum;
    private Slider seekBarProgress, seekBarVolume;
    private ImageButton btnShuffle, btnPrevious, btnPlayPause, btnNext, btnRepeat;
    private MaterialButton btnSelectDevice;

    // Libreria
    private View layoutPlaylistsMaster, layoutPlaylistDetail;
    private Chip chipCollaborative;
    private ProgressBar pbPlaylists, pbPlaylistTracks;
    private TextView tvPlaylistsEmpty, tvPlaylistTracksEmpty, tvDetailPlaylistTitle, tvDetailPlaylistInfo;
    private ImageView ivDetailCover;
    private RecyclerView rvPlaylists, rvPlaylistTracks;
    private PlaylistsAdapter playlistsAdapter;
    private TrackAdapter playlistTracksAdapter;
    private AndroidSpotifyClient.SpotifyPlaylist openedPlaylist;

    // Ricerca
    private EditText etSearchQuery;
    private ImageButton btnClearSearch;
    private ProgressBar pbSearch;
    private TextView tvSearchEmpty;
    private TrackAdapter searchAdapter;
    private final Handler searchDebounceHandler = new Handler(Looper.getMainLooper());
    private Runnable searchRunnable;
    private int searchGeneration = 0;

    // Wrapped
    private TextView tvWrappedMinutes, tvWrappedScrobbles, tvWrappedStreak;
    private LinearLayout llTopArtists, llTopTracks;

    // Account
    private TextView tvUserName, tvUserAccountStatus, tvPlaybackEngine, tvAppVersion;
    private MaterialButton btnLoginSpotify, btnManualCode, btnLogoutSpotify, btnSaveClientId, btnSettingsDevices;
    private EditText etClientId, etWrappedUrl, etWrappedToken;
    private TextView tvWrappedSubtitle, tvWrappedSync, tvWrappedSyncStatus;
    private MaterialButton btnWrappedSave, btnWrappedCheck;
    /** Aggiorna Wrapped e stato della sincronizzazione quando cambiano le statistiche. */
    private final Runnable wrappedChanged = () -> {
        if (viewWrapped != null && viewWrapped.getVisibility() == View.VISIBLE) updateWrappedUi();
        if (tvWrappedSyncStatus != null) tvWrappedSyncStatus.setText(wrappedManager.syncStatus());
    };
    private MaterialButtonToggleGroup toggleQuality;
    private TextView tvQualityInfo;

    // ---- Coda (pannello inferiore) ----
    private ImageButton btnQueue;
    private BottomSheetDialog queueSheet;
    private TrackAdapter queueAdapter;

    // Testo del brano (scaricato solo con il pannello aperto)
    private ImageButton btnLyrics;
    private BottomSheetDialog lyricsSheet;
    private NestedScrollView lyricsScroll;
    private LinearLayout lyricsContainer;
    private TextView tvLyricsTrack, tvLyricsMessage, tvLyricsSource;
    private LyricsRepository lyricsRepo;
    private Lyrics shownLyrics = Lyrics.NONE;
    private String lyricsKey = null;
    private int lyricsGen = 0;
    private int lyricsActive = -1;
    private long lyricsUserScrollUntil = 0;
    private TextView tvQueueSource, tvQueueEmpty, tvQueueNextLabel;
    private FrameLayout queueCurrentContainer;
    /** true se il pannello mostra la coda letta da Spotify Connect (e non quella interna dell'app). */
    private boolean queueFromSpotify = false;
    private int queueRequestGen = 0;

    // ---- Audio locale: stream di ripiego se quello scelto non e' riproducibile dal dispositivo ----
    private String localFallbackUrl = "";
    private String localQualityLabel = "";

    // ---- Stato di riproduzione ----
    private Mode mode = Mode.NONE;
    private AndroidSpotifyClient.SpotifyTrack currentTrack = null;
    private String currentUri = "";
    private String playingFromLabel = "";
    private boolean isPlaying = false;
    private long anchorPosMs = 0;
    private long anchorAt = 0;
    private long durationMs = 0;
    private long pendingSeekMs = -1;
    private long pendingSeekAt = 0;
    private boolean userDragging = false;
    private String expectedUri = "";
    /**
     * La finestra di brani inviata a Spotify Connect segue ancora il vecchio ordine (casuale
     * attivato/disattivato durante l'ascolto): al prossimo cambio brano si corregge la coda,
     * senza interrompere il brano in corso.
     */
    private boolean connectWindowStale = false;
    private long expectedAt = 0;
    private boolean isShuffle = false;
    private int repeatMode = REPEAT_OFF;
    private String activeDeviceId = "";
    private String activeDeviceName = "";
    private int ambientColor = 0xFF1E1E28;
    private ValueAnimator ambientAnimator;

    // Ultimo stato esterno ricevuto (rilevamento fine coda Spotify Connect)
    private boolean lastExtPlaying = false;
    private long lastExtPos = 0;
    private long lastExtDuration = 0;
    private String lastExtUri = "";

    // Coda attiva
    private final List<AndroidSpotifyClient.SpotifyTrack> activeQueue = new ArrayList<>();
    private final List<Integer> playOrder = new ArrayList<>();
    private int orderPos = -1;
    private final List<AndroidSpotifyClient.SpotifyTrack> currentPlaylistTracks = new ArrayList<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean isResumed = false;
    private long lastRemotePoll = 0;
    private long lastRateLimitNoticeAt = 0;
    private long lastServiceSync = 0;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            playerService = ((SpotLitePlayerService.LocalBinder) service).getService();
            playerService.setListener(MainActivity.this);
            playerService.setVolume(apiClient.getSavedVolume() / 100f);
            isServiceBound = true;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            isServiceBound = false;
            playerService = null;
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            onTick();
            handler.postDelayed(this, TICK_MS);
        }
    };

    // =====================================================================================
    // Ciclo di vita
    // =====================================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        apiClient = new AndroidSpotifyClient(this);
        wrappedManager = WrappedManager.get(this);
        wrappedManager.addListener(wrappedChanged);
        imageLoader = ImageLoader.get(this);

        initViews();
        applyWindowInsets();
        setupNavigation();
        setupPlayerControls();
        setupSearch();
        setupPlaylists();
        setupSettings();
        setupBackNavigation();
        initWebPlayer();
        watchNetworkChanges();
        setAmbientColor(ambientColor, false);

        Intent serviceIntent = new Intent(this, SpotLitePlayerService.class);
        ContextCompat.startForegroundService(this, serviceIntent);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);

        requestNotificationPermissionIfNeeded();
        handleIncomingIntent(getIntent());

        updateAccountUi();
        renderTrackInfo();
        renderPlayState();
        autoDiscoverDevices();
        handler.post(ticker);
    }

    @Override
    protected void onResume() {
        super.onResume();
        isResumed = true;
        lastRemotePoll = 0;
        wrappedManager.syncNow();
        verifyWebPlayerRegistered();
    }

    @Override
    protected void onPause() {
        isResumed = false;
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        wrappedManager.removeListener(wrappedChanged);
        if (networkCallback != null) {
            try {
                getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
            networkCallback = null;
        }
        handler.removeCallbacksAndMessages(null);
        searchDebounceHandler.removeCallbacksAndMessages(null);
        if (apiClient != null) apiClient.stopLocalAuthServer();
        if (playerService != null) playerService.setListener(null);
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

    /**
     * Quando cambia la rete predefinita (Wi-Fi/dati, Tailscale acceso o spento) il Web Playback SDK
     * va in errore e il telefono sparisce da Spotify Connect: ricrea subito il player, cosi' il prossimo
     * brano parte completo invece di ripiegare sull'anteprima.
     */
    private void watchNetworkChanges() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                runOnUiThread(() -> {
                    // Dopo lo spegnimento di una VPN la WebView puo' restare convinta di essere offline
                    // (navigator.onLine = false) e l'SDK non si collega piu': la rete c'e', diciamolo noi.
                    if (playerWebView != null) playerWebView.setNetworkAvailable(true);
                    Network previous = lastDefaultNetwork;
                    lastDefaultNetwork = network;
                    if (previous != null && !previous.equals(network)) {
                        handler.removeCallbacks(networkChangedRecovery);
                        handler.postDelayed(networkChangedRecovery, 3000);
                    }
                });
            }
        };
        try {
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception e) {
            Log.w(TAG, "Impossibile seguire i cambi di rete: " + e.getMessage());
            networkCallback = null;
        }
    }

    private final Runnable networkChangedRecovery = () -> {
        if (playerWebView == null || !apiClient.isAuthenticated()) return;
        if (mode == Mode.WEB_SDK && isPlaying) return;
        if (afterSdkReady != null) return;
        Log.i(TAG, "[WEB PLAYER] rete cambiata: ricreo la WebView del player");
        recreateWebPlayer();
    };

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 42);
        }
    }

    // =====================================================================================
    // Inizializzazione viste
    // =====================================================================================

    private void initViews() {
        ambientBackground = findViewById(R.id.ambientBackground);
        viewNowPlaying = findViewById(R.id.viewNowPlaying);
        viewPlaylists = findViewById(R.id.viewPlaylists);
        viewSearch = findViewById(R.id.viewSearch);
        viewWrapped = findViewById(R.id.viewWrapped);
        viewSettings = findViewById(R.id.viewSettings);
        bottomNav = findViewById(R.id.bottomNav);

        miniPlayer = findViewById(R.id.miniPlayer);
        ivMiniCover = miniPlayer.findViewById(R.id.ivMiniCover);
        tvMiniTitle = miniPlayer.findViewById(R.id.tvMiniTitle);
        tvMiniArtist = miniPlayer.findViewById(R.id.tvMiniArtist);
        btnMiniPlayPause = miniPlayer.findViewById(R.id.btnMiniPlayPause);
        pbMiniProgress = miniPlayer.findViewById(R.id.pbMiniProgress);

        tvPlayingFrom = viewNowPlaying.findViewById(R.id.tvPlayingFrom);
        btnSelectDevice = viewNowPlaying.findViewById(R.id.btnSelectDevice);
        btnQueue = viewNowPlaying.findViewById(R.id.btnQueue);
        btnLyrics = viewNowPlaying.findViewById(R.id.btnLyrics);
        ivAlbumArt = viewNowPlaying.findViewById(R.id.ivAlbumArt);
        tvTrackTitle = viewNowPlaying.findViewById(R.id.tvTrackTitle);
        tvTrackArtist = viewNowPlaying.findViewById(R.id.tvTrackArtist);
        tvTrackAlbum = viewNowPlaying.findViewById(R.id.tvTrackAlbum);
        rowAlbum = viewNowPlaying.findViewById(R.id.rowAlbum);
        seekBarProgress = viewNowPlaying.findViewById(R.id.seekBarProgress);
        tvCurrentTime = viewNowPlaying.findViewById(R.id.tvCurrentTime);
        tvTotalDuration = viewNowPlaying.findViewById(R.id.tvTotalDuration);
        btnShuffle = viewNowPlaying.findViewById(R.id.btnShuffle);
        btnPrevious = viewNowPlaying.findViewById(R.id.btnPrevious);
        btnPlayPause = viewNowPlaying.findViewById(R.id.btnPlayPause);
        btnNext = viewNowPlaying.findViewById(R.id.btnNext);
        btnRepeat = viewNowPlaying.findViewById(R.id.btnRepeat);
        seekBarVolume = viewNowPlaying.findViewById(R.id.seekBarVolume);
        tvWrappedBadge = viewNowPlaying.findViewById(R.id.tvWrappedBadge);
        ivWrappedIcon = viewNowPlaying.findViewById(R.id.ivWrappedIcon);

        layoutPlaylistsMaster = viewPlaylists.findViewById(R.id.layoutPlaylistsMaster);
        layoutPlaylistDetail = viewPlaylists.findViewById(R.id.layoutPlaylistDetail);
        chipCollaborative = viewPlaylists.findViewById(R.id.chipCollaborative);
        pbPlaylists = viewPlaylists.findViewById(R.id.pbPlaylists);
        tvPlaylistsEmpty = viewPlaylists.findViewById(R.id.tvPlaylistsEmpty);
        rvPlaylists = viewPlaylists.findViewById(R.id.rvPlaylists);
        tvDetailPlaylistTitle = viewPlaylists.findViewById(R.id.tvDetailPlaylistTitle);
        tvDetailPlaylistInfo = viewPlaylists.findViewById(R.id.tvDetailPlaylistInfo);
        ivDetailCover = viewPlaylists.findViewById(R.id.ivDetailCover);
        pbPlaylistTracks = viewPlaylists.findViewById(R.id.pbPlaylistTracks);
        tvPlaylistTracksEmpty = viewPlaylists.findViewById(R.id.tvPlaylistTracksEmpty);
        rvPlaylistTracks = viewPlaylists.findViewById(R.id.rvPlaylistTracks);

        etSearchQuery = viewSearch.findViewById(R.id.etSearchQuery);
        btnClearSearch = viewSearch.findViewById(R.id.btnClearSearch);
        pbSearch = viewSearch.findViewById(R.id.pbSearch);
        tvSearchEmpty = viewSearch.findViewById(R.id.tvSearchEmpty);

        tvWrappedMinutes = viewWrapped.findViewById(R.id.tvWrappedMinutes);
        tvWrappedScrobbles = viewWrapped.findViewById(R.id.tvWrappedScrobbles);
        tvWrappedStreak = viewWrapped.findViewById(R.id.tvWrappedStreak);
        llTopArtists = viewWrapped.findViewById(R.id.llTopArtists);
        llTopTracks = viewWrapped.findViewById(R.id.llTopTracks);
        tvWrappedSubtitle = viewWrapped.findViewById(R.id.tvWrappedSubtitle);
        tvWrappedSync = viewWrapped.findViewById(R.id.tvWrappedSync);

        tvUserName = viewSettings.findViewById(R.id.tvUserName);
        tvUserAccountStatus = viewSettings.findViewById(R.id.tvUserAccountStatus);
        tvPlaybackEngine = viewSettings.findViewById(R.id.tvPlaybackEngine);
        tvAppVersion = viewSettings.findViewById(R.id.tvAppVersion);
        btnLoginSpotify = viewSettings.findViewById(R.id.btnLoginSpotify);
        btnManualCode = viewSettings.findViewById(R.id.btnManualCode);
        btnLogoutSpotify = viewSettings.findViewById(R.id.btnLogoutSpotify);
        btnSaveClientId = viewSettings.findViewById(R.id.btnSaveClientId);
        btnSettingsDevices = viewSettings.findViewById(R.id.btnSettingsDevices);
        etClientId = viewSettings.findViewById(R.id.etClientId);
        etWrappedUrl = viewSettings.findViewById(R.id.etWrappedUrl);
        etWrappedToken = viewSettings.findViewById(R.id.etWrappedToken);
        tvWrappedSyncStatus = viewSettings.findViewById(R.id.tvWrappedSyncStatus);
        btnWrappedSave = viewSettings.findViewById(R.id.btnWrappedSave);
        btnWrappedCheck = viewSettings.findViewById(R.id.btnWrappedCheck);
        toggleQuality = viewSettings.findViewById(R.id.toggleQuality);
        tvQualityInfo = viewSettings.findViewById(R.id.tvQualityInfo);

        tvTrackTitle.setSelected(true); // marquee
        tvAppVersion.setText("SpotLite " + BuildConfig.VERSION_NAME + " • Android");
    }

    private void applyWindowInsets() {
        View content = findViewById(R.id.contentFrame);
        ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            return insets;
        });
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, insets) -> {
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(nav.left, 0, nav.right, nav.bottom);
            return insets;
        });
    }

    private void setupNavigation() {
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            viewNowPlaying.setVisibility(id == R.id.nav_item_player ? View.VISIBLE : View.GONE);
            viewPlaylists.setVisibility(id == R.id.nav_item_playlists ? View.VISIBLE : View.GONE);
            viewSearch.setVisibility(id == R.id.nav_item_search ? View.VISIBLE : View.GONE);
            viewWrapped.setVisibility(id == R.id.nav_item_wrapped ? View.VISIBLE : View.GONE);
            viewSettings.setVisibility(id == R.id.nav_item_settings ? View.VISIBLE : View.GONE);

            if (id == R.id.nav_item_playlists && playlistsAdapter.getItemCount() == 0) {
                loadPlaylists();
            } else if (id == R.id.nav_item_wrapped) {
                updateWrappedUi();
                wrappedManager.syncNow();
            } else if (id == R.id.nav_item_settings) {
                updateAccountUi();
            }
            if (id != R.id.nav_item_search) hideKeyboard();
            ambientBackground.animate().alpha(id == R.id.nav_item_player ? 1f : 0.35f).setDuration(250).start();
            updateMiniPlayerVisibility();
            return true;
        });
        miniPlayer.setOnClickListener(v -> bottomNav.setSelectedItemId(R.id.nav_item_player));
        btnMiniPlayPause.setOnClickListener(v -> togglePlayPause());
        miniPlayer.findViewById(R.id.btnMiniNext).setOnClickListener(v -> skipNext());
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (layoutPlaylistDetail.getVisibility() == View.VISIBLE && viewPlaylists.getVisibility() == View.VISIBLE) {
                    closePlaylistDetail();
                } else if (viewNowPlaying.getVisibility() != View.VISIBLE) {
                    bottomNav.setSelectedItemId(R.id.nav_item_player);
                } else {
                    // Lascia la musica in riproduzione: l'app va in background
                    moveTaskToBack(true);
                }
            }
        });
    }

    // =====================================================================================
    // OAuth
    // =====================================================================================

    private void handleIncomingIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        String code = uri.getQueryParameter("code");
        if (code == null || code.isBlank()) code = AndroidSpotifyClient.extractCodeFromInput(uri.toString());
        if (code != null && !code.isBlank()) exchangeAuthorizationCode(code);
    }

    private void exchangeAuthorizationCode(String code) {
        toast("Autenticazione in corso…");
        apiClient.exchangeCodeForToken(code, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(String accessToken) {
                runOnUiThread(MainActivity.this::onLoggedIn);
            }

            @Override
            public void onError(String error, int statusCode) {
                runOnUiThread(() -> {
                    toast("Errore di autenticazione: " + error);
                    updateAccountUi();
                });
            }
        });
    }

    private void onLoggedIn() {
        toast("Accesso a Spotify completato");
        updateAccountUi();
        loadWebPlayer();
        autoDiscoverDevices();
        loadPlaylists();
    }

    // =====================================================================================
    // Web Playback SDK
    // =====================================================================================

    /** Bridge JavaScript → Java. I metodi vengono invocati su un thread in background della WebView. */
    private class WebBridge {
        /** WebView a cui appartiene: gli eventi di una WebView gia' sostituita vengono ignorati. */
        private final int generation;

        WebBridge(int generation) { this.generation = generation; }

        private boolean stale() { return generation != webViewGeneration; }

        @JavascriptInterface
        public String getToken() {
            if (stale()) return "";
            String t = apiClient.getValidAccessTokenBlocking();
            return t != null ? t : "";
        }

        @JavascriptInterface
        public void onDeviceReady(String deviceId) {
            runOnUiThread(() -> {
                if (stale()) return;
                Log.i(TAG, "[WEB PLAYER] pronto, device_id=" + deviceId);
                String previous = webSdkDeviceId;
                isWebPlayerReady = true;
                webSdkDeviceId = deviceId;
                // Dopo un ricollegamento il vecchio device_id non esiste piu': passa al nuovo
                if (activeDeviceId.isBlank() || activeDeviceId.equals(previous)) {
                    activeDeviceId = deviceId;
                    activeDeviceName = "Questo telefono";
                }
                renderDevice();
                handler.removeCallbacks(sdkRecoveryTimeout);
                Runnable then = afterSdkReady;
                afterSdkReady = null;
                afterSdkFailed = null;
                if (then != null) then.run();
            });
        }

        @JavascriptInterface
        public void onDeviceNotReady(String deviceId) {
            runOnUiThread(() -> {
                if (stale()) return;
                Log.w(TAG, "[WEB PLAYER] non pronto, device_id=" + deviceId);
                isWebPlayerReady = false;
            });
        }

        @JavascriptInterface
        public void onState(String json) {
            runOnUiThread(() -> { if (!stale()) handleSdkState(json); });
        }

        @JavascriptInterface
        public void onSeekFailed(double ms) {
            runOnUiThread(() -> {
                if (apiClient.isAuthenticated()) apiClient.seek((int) ms, activeDeviceId, noop());
            });
        }

        @JavascriptInterface
        public void onPlayerError(String error) {
            if (stale()) return;
            Log.w(TAG, "[WEB PLAYER] errore: " + error);
            if (error != null && (error.startsWith("account") || error.startsWith("init"))) {
                runOnUiThread(() -> isWebPlayerReady = false);
            }
        }

        @JavascriptInterface
        public void log(String msg) {
            Log.d(TAG, "[WEB PLAYER JS] " + msg);
        }
    }

    private void initWebPlayer() {
        playerWebView = findViewById(R.id.playerWebView);
        configureWebView(playerWebView);
        if (apiClient.isAuthenticated()) loadWebPlayer();
    }

    /**
     * Sostituisce la WebView del player con una nuova e ricarica il Web Playback SDK.
     * Dopo un cambio di rete (per esempio accendendo o spegnendo Tailscale) l'SDK va in errore e,
     * ricaricato nella stessa WebView, non torna piu' pronto: serve una WebView nuova.
     */
    private void recreateWebPlayer() {
        WebView old = playerWebView;
        if (old == null || !(old.getParent() instanceof ViewGroup)) {
            loadWebPlayer();
            return;
        }
        ViewGroup parent = (ViewGroup) old.getParent();
        int index = parent.indexOfChild(old);
        ViewGroup.LayoutParams lp = old.getLayoutParams();
        float alpha = old.getAlpha();
        webViewGeneration++;
        isWebPlayerReady = false;
        parent.removeView(old);
        try {
            old.removeJavascriptInterface("SpotLiteBridge");
            old.loadUrl("about:blank");
            old.destroy();
        } catch (Exception e) {
            Log.w(TAG, "[WEB PLAYER] chiusura della vecchia WebView: " + e.getMessage());
        }
        WebView fresh = new WebView(this);
        fresh.setId(R.id.playerWebView);
        fresh.setAlpha(alpha);
        parent.addView(fresh, index, lp);
        playerWebView = fresh;
        configureWebView(fresh);
        Log.i(TAG, "[WEB PLAYER] WebView ricreata");
        loadWebPlayer();
    }

    private void configureWebView(WebView view) {
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
        view.addJavascriptInterface(new WebBridge(webViewGeneration), "SpotLiteBridge");
        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    for (String r : request.getResources()) {
                        if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) {
                            request.grant(new String[]{PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID});
                            return;
                        }
                    }
                    request.deny();
                });
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.d(TAG, "[WEB PLAYER CONSOLE] " + m.message());
                return true;
            }
        });
        view.setWebViewClient(new WebViewClient());
    }

    private void loadWebPlayer() {
        if (playerWebView == null || !apiClient.isAuthenticated()) return;
        String js = ""
                + "var spotifyPlayer=null,playerInitialized=false;"
                + "function log(m){try{SpotLiteBridge.log(String(m));}catch(e){}}"
                + "log('online='+navigator.onLine);window.addEventListener('online',function(){log('evento online');});window.addEventListener('offline',function(){log('evento offline');});"
                + "function report(s){"
                + " if(!s||!s.track_window||!s.track_window.current_track){SpotLiteBridge.onState('null');return;}"
                + " var t=s.track_window.current_track,img='',best=0;"
                + " if(t.album&&t.album.images){for(var i=0;i<t.album.images.length;i++){var im=t.album.images[i];var w=im.width||1;if(w>best){best=w;img=im.url;}}}"
                + " var o={paused:s.paused,loading:!!s.loading,position:s.position||0,duration:s.duration||t.duration_ms||0,"
                + "  uri:t.uri||'',linkedUri:(t.linked_from&&t.linked_from.uri)||'',name:t.name||'',"
                + "  artists:(t.artists||[]).map(function(a){return a.name;}).join(', '),album:(t.album&&t.album.name)||'',image:img};"
                + " SpotLiteBridge.onState(JSON.stringify(o));"
                + "}"
                + "function initPlayer(){"
                + " if(playerInitialized||typeof Spotify==='undefined'||!Spotify.Player)return;"
                + " playerInitialized=true;"
                + " spotifyPlayer=new Spotify.Player({name:'SpotLite Android',volume:" + (apiClient.getSavedVolume() / 100.0) + ","
                + "  getOAuthToken:function(cb){log('token richiesto');var t=SpotLiteBridge.getToken();if(t&&t.length>10)cb(t);else log('token assente');}});"
                + " spotifyPlayer.addListener('ready',function(d){SpotLiteBridge.onDeviceReady(d.device_id);});"
                + " spotifyPlayer.addListener('not_ready',function(d){SpotLiteBridge.onDeviceNotReady(d.device_id);});"
                + " spotifyPlayer.addListener('player_state_changed',report);"
                + " ['initialization_error','authentication_error','account_error','playback_error'].forEach(function(n){"
                + "  spotifyPlayer.addListener(n,function(e){SpotLiteBridge.onPlayerError(n.split('_')[0]+': '+e.message);});});"
                + " spotifyPlayer.connect().then(function(ok){log('connect: '+ok);});"
                + " setInterval(function(){if(spotifyPlayer){spotifyPlayer.getCurrentState().then(function(s){if(s)report(s);});}},1000);"
                + "}"
                + "window.slSeek=function(ms){if(spotifyPlayer){spotifyPlayer.seek(ms).catch(function(){SpotLiteBridge.onSeekFailed(ms);});}else{SpotLiteBridge.onSeekFailed(ms);}};"
                + "window.slToggle=function(){if(spotifyPlayer)spotifyPlayer.togglePlay();};"
                + "window.slPause=function(){if(spotifyPlayer)spotifyPlayer.pause();};"
                + "window.slResume=function(){if(spotifyPlayer)spotifyPlayer.resume();};"
                + "window.slVolume=function(v){if(spotifyPlayer)spotifyPlayer.setVolume(v);};"
                + "window.onSpotifyWebPlaybackSDKReady=initPlayer;"
                + "var timer=setInterval(function(){if(typeof Spotify!=='undefined'&&Spotify.Player){clearInterval(timer);initPlayer();}},250);";
        String html = "<!DOCTYPE html><html><head><meta charset='utf-8'><title>SpotLite</title></head><body>"
                + "<script>" + js + "</script>"
                + "<script src='https://sdk.scdn.co/spotify-player.js'></script></body></html>";
        isWebPlayerReady = false;
        webPlayerLoadedAt = now();
        if (hasNetwork()) playerWebView.setNetworkAvailable(true);
        playerWebView.loadDataWithBaseURL("https://sdk.scdn.co", html, "text/html", "UTF-8", null);
    }

    /**
     * Ricarica il player web e, appena Spotify lo registra di nuovo, esegue {@code onReady};
     * se non torna pronto entro {@link #SDK_RECOVERY_TIMEOUT_MS} esegue {@code onFail}.
     * Serve quando il dispositivo "SpotLite Android" sparisce da Spotify Connect (cambio di rete,
     * VPN come Tailscale, WebView sospesa a lungo): senza ricollegarlo ogni brano finirebbe sull'audio locale.
     */
    private void recoverWebPlayerThen(Runnable onReady, Runnable onFail) {
        handler.removeCallbacks(sdkRecoveryTimeout);
        afterSdkReady = onReady;
        afterSdkFailed = onFail;
        recreateWebPlayer();
        handler.postDelayed(sdkRecoveryTimeout, SDK_RECOVERY_TIMEOUT_MS);
    }

    private final Runnable sdkRecoveryTimeout = () -> {
        Runnable fail = afterSdkFailed;
        afterSdkReady = null;
        afterSdkFailed = null;
        Log.w(TAG, "[WEB PLAYER] non tornato pronto entro " + SDK_RECOVERY_TIMEOUT_MS + " ms");
        if (fail != null) fail.run();
    };

    /**
     * Al ritorno nell'app controlla che il player del telefono sia ancora tra i dispositivi Spotify Connect;
     * se e' sparito lo ricarica subito, cosi' il prossimo brano parte completo.
     */
    private void verifyWebPlayerRegistered() {
        if (playerWebView == null || !apiClient.isAuthenticated()) return;
        if (mode == Mode.WEB_SDK && isPlaying) return;
        if (afterSdkReady != null) return;
        long t = now();
        if (t - webPlayerLoadedAt < 20_000 || t - lastSdkCheckAt < 60_000) return;
        lastSdkCheckAt = t;
        final String id = webSdkDeviceId;
        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    if (!id.equals(webSdkDeviceId) || afterSdkReady != null) return;
                    if (mode == Mode.WEB_SDK && isPlaying) return;
                    boolean found = false;
                    if (devices != null) for (AndroidSpotifyClient.SpotifyDevice d : devices) {
                        if (d.id().equals(id)) { found = true; break; }
                    }
                    if (!found) {
                        Log.i(TAG, "[WEB PLAYER] non registrato su Spotify Connect: lo ricarico");
                        recreateWebPlayer();
                    }
                });
            }

            @Override
            public void onError(String message, int statusCode) {}
        });
    }

    private void js(String code) {
        if (playerWebView != null) playerWebView.evaluateJavascript(code, null);
    }

    private void handleSdkState(String json) {
        if (json == null || "null".equals(json)) {
            // La riproduzione non è (più) su questo telefono: se eravamo in WEB_SDK passiamo al polling remoto
            if (mode == Mode.WEB_SDK && !isExpectingTrack()) {
                mode = Mode.REMOTE;
                lastRemotePoll = 0;
            }
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            if (mode != Mode.WEB_SDK && mode != Mode.NONE && !isExpectingTrack()) {
                // Lo stato del SDK conta solo se la riproduzione è effettivamente su questo dispositivo
                if (!webSdkDeviceId.equals(activeDeviceId)) return;
            }
            if (mode == Mode.NONE || mode == Mode.REMOTE) {
                if (!webSdkDeviceId.isBlank() && webSdkDeviceId.equals(activeDeviceId)) mode = Mode.WEB_SDK;
                else if (mode == Mode.NONE) return;
            }
            boolean loading = o.optBoolean("loading", false);
            String uri = o.optString("uri", "");
            String linked = o.optString("linkedUri", "");
            onExternalState(
                    !linked.isBlank() ? linked : uri,
                    uri,
                    o.optString("name", ""),
                    o.optString("artists", ""),
                    o.optString("album", ""),
                    o.optString("image", ""),
                    o.optLong("duration", 0),
                    loading ? -1 : o.optLong("position", 0),
                    !o.optBoolean("paused", true),
                    1500);
        } catch (Exception e) {
            Log.w(TAG, "Stato SDK non valido: " + e.getMessage());
        }
    }

    // =====================================================================================
    // Modello di posizione
    // =====================================================================================

    private long now() {
        return SystemClock.elapsedRealtime();
    }

    private long currentPositionMs() {
        long pos = anchorPosMs;
        if (isPlaying) pos += now() - anchorAt;
        if (durationMs > 0) pos = Math.min(pos, durationMs);
        return Math.max(0, pos);
    }

    private void setAnchor(long posMs) {
        anchorPosMs = Math.max(0, posMs);
        anchorAt = now();
    }

    /** Cambia lo stato play/pausa mantenendo continua la posizione. */
    private void setPlaying(boolean playing) {
        if (playing == isPlaying) return;
        setAnchor(currentPositionMs());
        isPlaying = playing;
        renderPlayState();
    }

    /**
     * Applica una posizione riportata da una sorgente (MediaPlayer, SDK, Web API).
     * Dopo un seek, le posizioni non ancora coerenti con il punto scelto vengono scartate.
     */
    private void applyReportedPosition(long reportedMs, boolean playing) {
        if (reportedMs < 0) { // stato senza posizione affidabile (es. buffering)
            setPlaying(playing);
            return;
        }
        if (pendingSeekMs >= 0) {
            long elapsed = now() - pendingSeekAt;
            long expected = pendingSeekMs + (isPlaying ? elapsed : 0);
            boolean confirmed = Math.abs(reportedMs - expected) < 2500 || Math.abs(reportedMs - pendingSeekMs) < 2500;
            if (!confirmed && elapsed < 6000) {
                setPlaying(playing);
                return;
            }
            pendingSeekMs = -1;
        }
        if (playing != isPlaying) {
            isPlaying = playing;
            renderPlayState();
        }
        setAnchor(reportedMs);
    }

    private void performUserSeek(long targetMs) {
        if (currentTrack == null) return;
        if (durationMs > 0) targetMs = Math.min(targetMs, Math.max(0, durationMs - 500));
        setAnchor(targetMs);
        pendingSeekMs = targetMs;
        pendingSeekAt = now();
        switch (mode) {
            case LOCAL:
                if (playerService != null) playerService.seekLocal((int) targetMs);
                break;
            case WEB_SDK:
                js("window.slSeek&&window.slSeek(" + targetMs + ")");
                break;
            case REMOTE:
                apiClient.seek((int) targetMs, activeDeviceId, noop());
                break;
            default:
                break;
        }
        renderProgress();
    }

    private boolean isExpectingTrack() {
        return !expectedUri.isBlank() && now() - expectedAt < 6000;
    }

    // =====================================================================================
    // Ticker (UI + sincronizzazione)
    // =====================================================================================

    private void onTick() {
        if (lyricsSheet != null && lyricsSheet.isShowing() && shownLyrics.isSynced()) updateLyricsLine(currentPositionMs());
        if (mode == Mode.LOCAL && playerService != null && playerService.isLocalPrepared()) {
            int dur = playerService.getLocalDuration();
            if (dur > 0) durationMs = dur;
            int pos = playerService.getLocalPosition();
            if (pos >= 0) applyReportedPosition(pos, playerService.isLocalPlaying());
        }

        // Con la coda Connect da correggere, verso la fine del brano lo stato si legge ogni secondo
        long pollEvery = REMOTE_POLL_MS;
        if (connectWindowStale && durationMs > 0 && durationMs - currentPositionMs() < REMOTE_POLL_MS + 2000) pollEvery = 1000;
        if (isResumed && apiClient.isAuthenticated() && (mode == Mode.REMOTE || mode == Mode.NONE)
                && now() - lastRemotePoll >= pollEvery) {
            lastRemotePoll = now();
            pollRemoteState();
        }

        if (!userDragging) renderProgress();

        if (playerService != null && now() - lastServiceSync >= 1000) {
            lastServiceSync = now();
            playerService.setPlaybackState(isPlaying, currentPositionMs());
            playerService.tick();
            renderWrappedChip();
        }
    }

    private void pollRemoteState() {
        apiClient.fetchPlaybackState(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(AndroidSpotifyClient.PlaybackSnapshot s) {
                runOnUiThread(() -> {
                    if (s == null || s.uri().isBlank()) return;
                    if (mode == Mode.LOCAL || mode == Mode.WEB_SDK) return;
                    if (!s.deviceId().isBlank()) {
                        if (!s.deviceId().equals(activeDeviceId)) {
                            activeDeviceId = s.deviceId();
                            activeDeviceName = s.deviceName();
                            renderDevice();
                        }
                        if (s.deviceId().equals(webSdkDeviceId)) {
                            mode = Mode.WEB_SDK;
                            return;
                        }
                    }
                    if (mode == Mode.NONE) {
                        if (!s.isPlaying()) return;
                        mode = Mode.REMOTE;
                        if (playingFromLabel.isBlank()) playingFromLabel = "Spotify Connect";
                    }
                    onExternalState(s.uri(), s.uri(), s.name(), s.artist(), s.album(), s.coverUrl(),
                            s.durationMs(), s.progressMs(), s.isPlaying(), 4500);
                });
            }

            @Override
            public void onError(String message, int statusCode) {}
        });
    }

    /** Stato proveniente da Spotify Connect (SDK locale o dispositivo remoto). */
    private void onExternalState(String uri, String altUri, String name, String artist, String album, String cover,
                                 long dur, long pos, boolean playing, long endTolerance) {
        if (isExpectingTrack() && !sameUri(expectedUri, uri) && !sameUri(expectedUri, altUri)) {
            return; // stato ancora relativo al brano precedente
        }
        if (sameUri(expectedUri, uri) || sameUri(expectedUri, altUri)) expectedUri = "";

        // Spotify è passato al brano successivo della vecchia finestra: se non coincide con il
        // successivo nel nuovo ordine (casuale/in ordine) si riparte da quello corretto.
        if (connectWindowStale && !uri.isBlank() && !sameUri(uri, currentUri) && !sameUri(altUri, currentUri)
                && currentQueueIndex() >= 0) {
            int next = orderPos + 1;
            if (next >= playOrder.size()) next = repeatMode == REPEAT_ALL ? 0 : -1;
            if (next >= 0) {
                AndroidSpotifyClient.SpotifyTrack expected = activeQueue.get(playOrder.get(next));
                if (!sameUri(expected.uri(), uri) && !sameUri(expected.uri(), altUri)) {
                    Log.i(TAG, "Coda Connect non aggiornata: riproduco il brano successivo del nuovo ordine");
                    playAtOrderPos(next);
                    return;
                }
            }
            connectWindowStale = false;
        }

        // Fine della coda inviata a Spotify: il player si ferma a 0 sullo stesso brano
        boolean ended = lastExtPlaying && !playing && pos >= 0 && pos < 1500
                && lastExtDuration > 0 && lastExtPos >= lastExtDuration - endTolerance
                && sameUri(lastExtUri, uri);

        if (!uri.isBlank() && !sameUri(uri, currentUri) && !sameUri(altUri, currentUri)) {
            AndroidSpotifyClient.SpotifyTrack fromQueue = syncQueueToUri(uri, altUri);
            AndroidSpotifyClient.SpotifyTrack t = fromQueue != null ? fromQueue
                    : new AndroidSpotifyClient.SpotifyTrack("", uri, name, artist, album, dur, cover, "");
            if (fromQueue != null && (t.coverUrl() == null || t.coverUrl().isBlank()) && !cover.isBlank()) {
                t = new AndroidSpotifyClient.SpotifyTrack(t.id(), t.uri(), t.name(), t.artist(), t.album(), t.durationMs(), cover, t.previewUrl());
            }
            setCurrentTrack(t);
            pendingSeekMs = -1;
        }
        if (dur > 0) durationMs = dur;
        applyReportedPosition(pos, playing);

        lastExtPlaying = playing;
        if (pos >= 0) lastExtPos = pos;
        lastExtDuration = dur;
        lastExtUri = uri;

        if (ended) {
            Log.i(TAG, "Fine della coda Spotify Connect: avanzamento automatico");
            lastExtPlaying = false;
            advanceAfterTrackEnd();
        }
    }

    private static boolean sameUri(String a, String b) {
        return a != null && b != null && !a.isBlank() && a.equalsIgnoreCase(b);
    }

    private AndroidSpotifyClient.SpotifyTrack syncQueueToUri(String uri, String altUri) {
        for (int p = 0; p < playOrder.size(); p++) {
            AndroidSpotifyClient.SpotifyTrack t = activeQueue.get(playOrder.get(p));
            if (sameUri(t.uri(), uri) || sameUri(t.uri(), altUri)) {
                orderPos = p;
                return t;
            }
        }
        return null;
    }

    // =====================================================================================
    // Coda e avvio riproduzione
    // =====================================================================================

    private void setQueue(List<AndroidSpotifyClient.SpotifyTrack> tracks, int startIndex, String source) {
        activeQueue.clear();
        activeQueue.addAll(tracks);
        playingFromLabel = source;
        rebuildPlayOrder(Math.max(0, Math.min(startIndex, tracks.size() - 1)));
    }

    /** Ricostruisce l'ordine di riproduzione (casuale o sequenziale) mantenendo il brano indicato come corrente. */
    private void rebuildPlayOrder(int currentIndex) {
        playOrder.clear();
        for (int i = 0; i < activeQueue.size(); i++) playOrder.add(i);
        if (activeQueue.isEmpty()) {
            orderPos = -1;
            return;
        }
        if (isShuffle) {
            playOrder.remove(Integer.valueOf(currentIndex));
            Collections.shuffle(playOrder);
            playOrder.add(0, currentIndex);
            orderPos = 0;
        } else {
            orderPos = currentIndex;
        }
    }

    private int currentQueueIndex() {
        return (orderPos >= 0 && orderPos < playOrder.size()) ? playOrder.get(orderPos) : -1;
    }

    private void playAtOrderPos(int p) {
        if (p < 0 || p >= playOrder.size()) return;
        orderPos = p;
        startTrackPlayback(activeQueue.get(playOrder.get(p)), 0);
    }

    private void startTrackPlayback(AndroidSpotifyClient.SpotifyTrack track, long startPosMs) {
        startTrackPlayback(track, startPosMs, true);
    }

    /**
     * @param recoverSdk se Spotify Connect non trova nessun dispositivo, ricollega prima il player del telefono
     *                   e riprova una volta; solo dopo ripiega sull'audio locale
     */
    private void startTrackPlayback(AndroidSpotifyClient.SpotifyTrack track, long startPosMs, boolean recoverSdk) {
        if (track == null) return;
        setCurrentTrack(track);
        durationMs = track.durationMs();
        isPlaying = false;
        setAnchor(startPosMs);
        pendingSeekMs = startPosMs > 0 ? startPosMs : -1;
        pendingSeekAt = now();
        expectedUri = track.uri();
        expectedAt = now();
        connectWindowStale = false;
        lastExtPlaying = false;
        renderPlayState();
        renderProgress();

        if (!apiClient.isAuthenticated()) {
            playFallbackAudioStream(track);
            return;
        }

        String target = activeDeviceId;
        if (target.isBlank() && isWebPlayerReady) target = webSdkDeviceId;
        final String targetDevice = target;

        List<String> uris = new ArrayList<>();
        for (int p = Math.max(orderPos, 0); p < playOrder.size() && uris.size() < WINDOW_SIZE; p++) {
            uris.add(activeQueue.get(playOrder.get(p)).uri());
        }
        if (uris.isEmpty() || !sameUri(uris.get(0), track.uri())) {
            uris.clear();
            uris.add(track.uri());
        }

        apiClient.play(targetDevice, null, uris, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(Boolean res) {
                runOnUiThread(() -> {
                    if (!sameUri(currentUri, track.uri())) return;
                    if (playerService != null) playerService.stopLocal();
                    mode = (!webSdkDeviceId.isBlank() && webSdkDeviceId.equals(targetDevice)) ? Mode.WEB_SDK : Mode.REMOTE;
                    if (mode == Mode.REMOTE) lastRemotePoll = now() - REMOTE_POLL_MS + 1200;
                    setPlaying(true);
                    if (startPosMs > 0) performUserSeek(startPosMs);
                    apiClient.setRepeat(repeatMode == REPEAT_ONE ? "track" : "off", targetDevice, noop());
                    apiClient.setShuffle(false, targetDevice, noop());
                });
            }

            @Override
            public void onError(String msg, int code) {
                runOnUiThread(() -> {
                    if (!sameUri(currentUri, track.uri())) return;
                    if (code == 404 && recoverSdk && playerWebView != null) {
                        // Nessun dispositivo raggiungibile: il player del telefono si e' scollegato da Spotify
                        Log.i(TAG, "[CONNECT] nessun dispositivo (" + msg + "): ricollego il player del telefono");
                        if (!targetDevice.isBlank() && !targetDevice.equals(webSdkDeviceId)) activeDeviceId = "";
                        recoverWebPlayerThen(
                                () -> { if (sameUri(currentUri, track.uri())) startTrackPlayback(track, startPosMs, false); },
                                () -> { if (sameUri(currentUri, track.uri())) playFallbackAudioStream(track); });
                        return;
                    }
                    Log.d(TAG, "[CONNECT] non disponibile (" + msg + "): uso l'audio locale");
                    if (code == 403) toast("Spotify Connect richiede Premium: uso l'audio locale");
                    if (code == 429) showRateLimitNotice();
                    playFallbackAudioStream(track);
                });
            }
        });
    }

    /** Spotify ha bloccato il Client ID (429): spiega perche' si sente solo l'anteprima, al massimo una volta al minuto. */
    private void showRateLimitNotice() {
        if (now() - lastRateLimitNoticeAt < 60_000) return;
        lastRateLimitNoticeAt = now();
        long secs = apiClient.getRateLimitRemainingSeconds();
        String wait = secs > 0 ? " per altre " + AndroidSpotifyClient.formatWait(secs) : "";
        toast("Spotify ha bloccato le richieste di questo Client ID" + wait + ": riproduco solo l'anteprima");
    }

    private void playFallbackAudioStream(AndroidSpotifyClient.SpotifyTrack track) {
        mode = Mode.LOCAL;
        expectedUri = "";
        localFallbackUrl = "";
        AudioStreamResolver.Quality quality = effectiveQuality();
        AudioStreamResolver.resolveStreamUrl(track.name(), track.artist(), track.previewUrl(), quality, audio -> runOnUiThread(() -> {
            if (!sameUri(currentUri, track.uri()) || mode != Mode.LOCAL) return;
            if (audio != null && audio.url() != null && !audio.url().isBlank()) {
                localFallbackUrl = audio.fallbackUrl() != null ? audio.fallbackUrl() : "";
                localQualityLabel = audio.bitrateKbps() > 0 ? "~" + audio.bitrateKbps() + " kbps" : "";
                renderQualityInfo();
                if (playerService != null) playerService.playAudioStream(audio.url());
                if (!audio.isFullLength()) toast("Anteprima di 30 secondi (" + audio.source() + ")");
            } else {
                toast("Audio non disponibile per questo brano");
                setPlaying(false);
            }
        }));
    }

    private void togglePlayPause() {
        if (currentTrack == null) {
            if (!activeQueue.isEmpty()) playAtOrderPos(Math.max(0, orderPos));
            else toast("Scegli un brano dalla libreria o dalla ricerca");
            return;
        }
        boolean target = !isPlaying;
        switch (mode) {
            case LOCAL:
                if (playerService != null && playerService.isLocalPrepared()) {
                    if (target) playerService.resumeLocal(); else playerService.pauseLocal();
                } else if (target) {
                    startTrackPlayback(currentTrack, currentPositionMs());
                    return;
                }
                break;
            case WEB_SDK:
                js(target ? "window.slResume&&window.slResume()" : "window.slPause&&window.slPause()");
                break;
            case REMOTE:
                if (target) apiClient.play(activeDeviceId, null, null, noop());
                else apiClient.pause(activeDeviceId, noop());
                break;
            default:
                startTrackPlayback(currentTrack, currentPositionMs());
                return;
        }
        setPlaying(target);
    }

    private void skipNext() {
        if (playOrder.isEmpty()) {
            if (mode == Mode.REMOTE || mode == Mode.WEB_SDK) apiClient.nextTrack(activeDeviceId, noop());
            return;
        }
        int p = orderPos + 1;
        if (p >= playOrder.size()) p = 0;
        playAtOrderPos(p);
    }

    private void skipPrevious() {
        if (currentTrack != null && currentPositionMs() > 3000) {
            performUserSeek(0);
            return;
        }
        if (playOrder.isEmpty()) {
            if (mode == Mode.REMOTE || mode == Mode.WEB_SDK) apiClient.previousTrack(activeDeviceId, noop());
            return;
        }
        int p = orderPos - 1;
        if (p < 0) p = playOrder.size() - 1;
        playAtOrderPos(p);
    }

    /** Fine naturale del brano (audio locale o fine della coda inviata a Spotify Connect). */
    private void advanceAfterTrackEnd() {
        if (repeatMode == REPEAT_ONE && currentTrack != null) {
            startTrackPlayback(currentTrack, 0);
            return;
        }
        int p = orderPos + 1;
        if (p >= playOrder.size()) {
            if (repeatMode == REPEAT_ALL && !playOrder.isEmpty()) {
                p = 0;
            } else {
                setPlaying(false);
                setAnchor(0);
                renderProgress();
                return;
            }
        }
        playAtOrderPos(p);
    }

    // =====================================================================================
    // Controlli player
    // =====================================================================================

    private void setupPlayerControls() {
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        btnNext.setOnClickListener(v -> skipNext());
        btnPrevious.setOnClickListener(v -> skipPrevious());

        btnShuffle.setOnClickListener(v -> {
            isShuffle = !isShuffle;
            int idx = currentQueueIndex();
            if (idx >= 0) {
                // Solo il nuovo ordine della coda: il brano in corso continua senza ripartire.
                // In modalità Connect la finestra già inviata a Spotify si corregge al prossimo brano.
                rebuildPlayOrder(idx);
                if (mode == Mode.WEB_SDK || mode == Mode.REMOTE) connectWindowStale = true;
                if (queueSheet != null && queueSheet.isShowing()) renderQueueSheet();
            }
            renderModes();
            toast(isShuffle ? "Riproduzione casuale attiva" : "Riproduzione in ordine");
        });

        btnRepeat.setOnClickListener(v -> {
            repeatMode = (repeatMode + 1) % 3;
            if (mode == Mode.WEB_SDK || mode == Mode.REMOTE) {
                apiClient.setRepeat(repeatMode == REPEAT_ONE ? "track" : "off", activeDeviceId, noop());
            }
            renderModes();
            toast(repeatMode == REPEAT_OFF ? "Ripetizione disattivata"
                    : repeatMode == REPEAT_ALL ? "Ripeti la coda" : "Ripeti il brano");
        });

        seekBarProgress.addOnChangeListener((slider, value, fromUser) -> {
            if (fromUser && durationMs > 0) tvCurrentTime.setText(formatTime((long) (value / SEEK_MAX * durationMs)));
        });
        seekBarProgress.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull Slider slider) {
                userDragging = true;
            }

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                userDragging = false;
                if (durationMs > 0) performUserSeek((long) (slider.getValue() / SEEK_MAX * durationMs));
            }
        });

        seekBarVolume.setValue(Math.max(0, Math.min(100, apiClient.getSavedVolume())));
        seekBarVolume.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser) return;
            int vol = (int) value;
            apiClient.saveVolume(vol);
            if (playerService != null) playerService.setVolume(vol / 100f);
            if (mode == Mode.WEB_SDK) js("window.slVolume&&window.slVolume(" + (vol / 100.0) + ")");
        });
        seekBarVolume.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override public void onStartTrackingTouch(@NonNull Slider slider) {}

            @Override
            public void onStopTrackingTouch(@NonNull Slider slider) {
                if (mode == Mode.REMOTE) apiClient.setVolume((int) slider.getValue(), activeDeviceId, noop());
            }
        });

        btnSelectDevice.setOnClickListener(v -> showDeviceSelectionDialog());
        btnQueue.setOnClickListener(v -> showQueueSheet());
        btnLyrics.setOnClickListener(v -> showLyricsSheet());
        renderModes();
    }

    // =====================================================================================
    // Rendering
    // =====================================================================================

    private void setCurrentTrack(AndroidSpotifyClient.SpotifyTrack t) {
        currentTrack = t;
        currentUri = t != null ? t.uri() : "";
        if (t != null && t.durationMs() > 0) durationMs = t.durationMs();
        renderTrackInfo();
        if (playerService != null && t != null) {
            playerService.updateTrack(t.uri(), t.name(), t.artist(), t.album(), t.durationMs());
        }
        if (searchAdapter != null) searchAdapter.setCurrentUri(currentUri);
        if (playlistTracksAdapter != null) playlistTracksAdapter.setCurrentUri(currentUri);
        if (queueSheet != null && queueSheet.isShowing()) renderQueueSheet();
        if (lyricsSheet != null && lyricsSheet.isShowing()) loadLyricsForCurrent();
    }

    private void renderTrackInfo() {
        if (currentTrack == null) {
            tvTrackTitle.setText("Nessun brano in riproduzione");
            tvTrackArtist.setText("Scegli un brano dalla libreria o dalla ricerca");
            rowAlbum.setVisibility(View.GONE);
            ivAlbumArt.setImageResource(R.drawable.bg_cover_placeholder);
            tvPlayingFrom.setText("SpotLite");
            updateMiniPlayerVisibility();
            return;
        }
        tvTrackTitle.setText(currentTrack.name());
        tvTrackArtist.setText(currentTrack.artist());
        String album = currentTrack.album();
        rowAlbum.setVisibility(album != null && !album.isBlank() ? View.VISIBLE : View.GONE);
        tvTrackAlbum.setText(album);
        tvPlayingFrom.setText(playingFromLabel.isBlank() ? "Spotify" : playingFromLabel);
        tvMiniTitle.setText(currentTrack.name());
        tvMiniArtist.setText(currentTrack.artist());

        String cover = currentTrack.coverUrl();
        int big = Math.min(getResources().getDisplayMetrics().widthPixels, 900);
        imageLoader.load(cover, ivAlbumArt, R.drawable.bg_cover_placeholder, big);
        imageLoader.load(cover, ivMiniCover, R.drawable.bg_cover_placeholder, dp(44));
        final String forUri = currentUri;
        imageLoader.loadBitmap(cover, big, bmp -> {
            if (!sameUri(forUri, currentUri)) return;
            setAmbientColor(ImageLoader.dominantColor(bmp, 0xFF1E1E28), true);
            if (playerService != null) playerService.updateCover(bmp);
        });
        updateMiniPlayerVisibility();
    }

    private void renderPlayState() {
        int icon = isPlaying ? R.drawable.ic_pause : R.drawable.ic_play;
        btnPlayPause.setImageResource(icon);
        btnMiniPlayPause.setImageResource(icon);
    }

    private void renderModes() {
        int on = ContextCompat.getColor(this, R.color.sl_accent);
        int off = ContextCompat.getColor(this, R.color.sl_text_secondary);
        btnShuffle.setColorFilter(isShuffle ? on : off);
        btnRepeat.setColorFilter(repeatMode != REPEAT_OFF ? on : off);
        btnRepeat.setAlpha(repeatMode == REPEAT_ONE ? 1f : (repeatMode == REPEAT_ALL ? 0.95f : 1f));
        btnRepeat.setContentDescription(repeatMode == REPEAT_ONE ? "Ripeti il brano" : "Ripeti");
        btnRepeat.setScaleX(repeatMode == REPEAT_ONE ? 0.85f : 1f);
        btnRepeat.setScaleY(repeatMode == REPEAT_ONE ? 0.85f : 1f);
    }

    private void renderProgress() {
        long pos = currentPositionMs();
        long dur = Math.max(durationMs, 0);
        tvCurrentTime.setText(formatTime(pos));
        tvTotalDuration.setText(formatTime(dur));
        float value = dur > 0 ? Math.min(SEEK_MAX, (float) (pos * (double) SEEK_MAX / dur)) : 0f;
        seekBarProgress.setValue(Math.max(0f, value));
        pbMiniProgress.setProgress((int) value);
    }

    private void renderDevice() {
        String name;
        if (!activeDeviceId.isBlank() && activeDeviceId.equals(webSdkDeviceId)) name = "Questo telefono";
        else if (!activeDeviceName.isBlank()) name = activeDeviceName;
        else name = "Connect";
        btnSelectDevice.setText(name);
        if (tvPlaybackEngine != null) {
            String m = switch (mode) {
                case LOCAL -> "audio locale";
                case WEB_SDK -> "Spotify Connect su questo telefono";
                case REMOTE -> "Spotify Connect remoto";
                default -> "in attesa";
            };
            tvPlaybackEngine.setText("Dispositivo: " + name + "\nModalità: " + m);
        }
        renderQualityInfo();
    }

    private void renderWrappedChip() {
        if (currentTrack == null || playerService == null) {
            tvWrappedBadge.setText("Wrapped: in attesa di riproduzione");
            ivWrappedIcon.setImageResource(R.drawable.ic_timer);
            ivWrappedIcon.setColorFilter(ContextCompat.getColor(this, R.color.sl_text_secondary));
            tvWrappedBadge.setTextColor(ContextCompat.getColor(this, R.color.sl_text_secondary));
            return;
        }
        if (playerService.isCurrentScrobbled()) {
            tvWrappedBadge.setText("Ascolto registrato nel tuo Wrapped");
            ivWrappedIcon.setImageResource(R.drawable.ic_wrapped);
            ivWrappedIcon.setColorFilter(ContextCompat.getColor(this, R.color.sl_accent));
            tvWrappedBadge.setTextColor(ContextCompat.getColor(this, R.color.sl_accent));
        } else {
            long remaining = Math.max(0, 30 - playerService.getListenedMs() / 1000);
            tvWrappedBadge.setText("Wrapped: ancora " + remaining + " s di ascolto");
            ivWrappedIcon.setImageResource(R.drawable.ic_timer);
            ivWrappedIcon.setColorFilter(ContextCompat.getColor(this, R.color.sl_warning));
            tvWrappedBadge.setTextColor(ContextCompat.getColor(this, R.color.sl_text_secondary));
        }
    }

    private void updateMiniPlayerVisibility() {
        boolean show = currentTrack != null && viewNowPlaying.getVisibility() != View.VISIBLE;
        miniPlayer.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void setAmbientColor(int color, boolean animate) {
        if (ambientAnimator != null) ambientAnimator.cancel();
        int from = ambientColor;
        ambientColor = color;
        if (!animate) {
            applyAmbient(color);
            return;
        }
        ambientAnimator = ValueAnimator.ofObject(new ArgbEvaluator(), from, color);
        ambientAnimator.setDuration(600);
        ambientAnimator.addUpdateListener(a -> applyAmbient((int) a.getAnimatedValue()));
        ambientAnimator.start();
    }

    private void applyAmbient(int color) {
        int top = Color.argb(170, Color.red(color), Color.green(color), Color.blue(color));
        int mid = Color.argb(60, Color.red(color), Color.green(color), Color.blue(color));
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, mid, Color.TRANSPARENT});
        ambientBackground.setBackground(g);
    }

    // =====================================================================================
    // Ricerca
    // =====================================================================================

    private void setupSearch() {
        RecyclerView rv = viewSearch.findViewById(R.id.rvSearchResults);
        rv.setLayoutManager(new LinearLayoutManager(this));
        searchAdapter = new TrackAdapter(false, (track, position) -> {
            hideKeyboard();
            setQueue(searchAdapter.getTracks(), position, "Ricerca: " + etSearchQuery.getText().toString().trim());
            playAtOrderPos(orderPos);
            bottomNav.setSelectedItemId(R.id.nav_item_player);
        });
        rv.setAdapter(searchAdapter);

        etSearchQuery.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                btnClearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                if (searchRunnable != null) searchDebounceHandler.removeCallbacks(searchRunnable);
                if (s.toString().trim().length() >= 2) {
                    String q = s.toString();
                    searchRunnable = () -> performSearch(q);
                    searchDebounceHandler.postDelayed(searchRunnable, 400);
                } else {
                    searchGeneration++;
                    searchAdapter.setTracks(new ArrayList<>());
                    pbSearch.setVisibility(View.GONE);
                    tvSearchEmpty.setText("Trova i tuoi brani preferiti.\nScrivi almeno due caratteri per iniziare.");
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                }
            }

            @Override public void afterTextChanged(Editable s) {}
        });
        etSearchQuery.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                if (searchRunnable != null) searchDebounceHandler.removeCallbacks(searchRunnable);
                performSearch(etSearchQuery.getText().toString());
                hideKeyboard();
                return true;
            }
            return false;
        });
        btnClearSearch.setOnClickListener(v -> etSearchQuery.setText(""));
    }

    private void performSearch(String query) {
        String q = query.trim();
        if (q.length() < 2) return;
        if (!apiClient.isAuthenticated()) {
            tvSearchEmpty.setText("Accedi a Spotify dalla scheda Account per cercare.");
            tvSearchEmpty.setVisibility(View.VISIBLE);
            return;
        }
        final int gen = ++searchGeneration;
        pbSearch.setVisibility(View.VISIBLE);
        tvSearchEmpty.setVisibility(View.GONE);
        apiClient.searchTracks(q, 10, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyTrack> tracks) {
                runOnUiThread(() -> {
                    if (gen != searchGeneration) return; // risposta di una ricerca superata
                    pbSearch.setVisibility(View.GONE);
                    searchAdapter.setTracks(tracks);
                    tvSearchEmpty.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
                    if (tracks.isEmpty()) tvSearchEmpty.setText("Nessun risultato per \"" + q + "\"");
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    if (gen != searchGeneration) return;
                    pbSearch.setVisibility(View.GONE);
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                    tvSearchEmpty.setText("Errore di ricerca: " + message);
                });
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && etSearchQuery != null) imm.hideSoftInputFromWindow(etSearchQuery.getWindowToken(), 0);
    }

    // =====================================================================================
    // Libreria / playlist
    // =====================================================================================

    private void setupPlaylists() {
        rvPlaylists.setLayoutManager(new LinearLayoutManager(this));
        playlistsAdapter = new PlaylistsAdapter(new PlaylistsAdapter.Listener() {
            @Override public void onOpen(AndroidSpotifyClient.SpotifyPlaylist p) { openPlaylistDetail(p, false); }
            @Override public void onPlay(AndroidSpotifyClient.SpotifyPlaylist p) { openPlaylistDetail(p, true); }
        });
        rvPlaylists.setAdapter(playlistsAdapter);

        rvPlaylistTracks.setLayoutManager(new LinearLayoutManager(this));
        playlistTracksAdapter = new TrackAdapter(true, (track, position) -> {
            setQueue(currentPlaylistTracks, position, openedPlaylist != null ? openedPlaylist.name() : "Playlist");
            playAtOrderPos(orderPos);
        });
        rvPlaylistTracks.setAdapter(playlistTracksAdapter);

        viewPlaylists.findViewById(R.id.btnBackToPlaylists).setOnClickListener(v -> closePlaylistDetail());
        viewPlaylists.findViewById(R.id.btnRefreshPlaylists).setOnClickListener(v -> loadPlaylists());
        viewPlaylists.findViewById(R.id.btnPlayAllPlaylist).setOnClickListener(v -> {
            if (currentPlaylistTracks.isEmpty()) {
                toast("Nessun brano nella playlist");
                return;
            }
            int start = isShuffle ? (int) (Math.random() * currentPlaylistTracks.size()) : 0;
            setQueue(currentPlaylistTracks, start, openedPlaylist != null ? openedPlaylist.name() : "Playlist");
            playAtOrderPos(orderPos);
            bottomNav.setSelectedItemId(R.id.nav_item_player);
        });
        chipCollaborative.setOnCheckedChangeListener((b, checked) -> loadPlaylists());
    }

    private void openPlaylistDetail(AndroidSpotifyClient.SpotifyPlaylist playlist, boolean autoPlay) {
        openedPlaylist = playlist;
        layoutPlaylistsMaster.setVisibility(View.GONE);
        layoutPlaylistDetail.setVisibility(View.VISIBLE);

        boolean liked = LIKED_ID.equals(playlist.id());
        tvDetailPlaylistTitle.setText(playlist.name());
        tvDetailPlaylistInfo.setText(playlistInfo(playlist, playlist.trackCount()));
        if (liked) ivDetailCover.setImageResource(R.drawable.bg_liked_cover);
        else imageLoader.load(playlist.imageUrl(), ivDetailCover, R.drawable.bg_cover_placeholder, dp(128));

        pbPlaylistTracks.setVisibility(View.VISIBLE);
        tvPlaylistTracksEmpty.setVisibility(View.GONE);
        currentPlaylistTracks.clear();
        playlistTracksAdapter.setTracks(new ArrayList<>());

        apiClient.fetchPlaylistTracks(playlist.id(), new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyTrack> tracks) {
                runOnUiThread(() -> {
                    if (openedPlaylist != playlist) return;
                    pbPlaylistTracks.setVisibility(View.GONE);
                    currentPlaylistTracks.clear();
                    currentPlaylistTracks.addAll(tracks);
                    playlistTracksAdapter.setTracks(new ArrayList<>(tracks));
                    playlistTracksAdapter.setCurrentUri(currentUri);
                    tvDetailPlaylistInfo.setText(playlistInfo(playlist, tracks.size()));
                    tvPlaylistTracksEmpty.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
                    if (!liked && (playlist.imageUrl() == null || playlist.imageUrl().isBlank()) && !tracks.isEmpty()) {
                        imageLoader.load(tracks.get(0).coverUrl(), ivDetailCover, R.drawable.bg_cover_placeholder, dp(128));
                    }
                    playlistsAdapter.updateTrackCount(playlist.id(), tracks.size());
                    if (autoPlay && !tracks.isEmpty()) {
                        int start = isShuffle ? (int) (Math.random() * tracks.size()) : 0;
                        setQueue(tracks, start, playlist.name());
                        playAtOrderPos(orderPos);
                        bottomNav.setSelectedItemId(R.id.nav_item_player);
                    }
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbPlaylistTracks.setVisibility(View.GONE);
                    tvPlaylistTracksEmpty.setVisibility(View.VISIBLE);
                    tvPlaylistTracksEmpty.setText("Errore nel caricamento dei brani: " + message);
                });
            }
        });
    }

    private static String playlistInfo(AndroidSpotifyClient.SpotifyPlaylist p, int count) {
        if (LIKED_ID.equals(p.id())) return count + " brani • La tua raccolta";
        String owner = p.ownerName() != null && !p.ownerName().isBlank() ? p.ownerName() : "Tu";
        return count + " brani • " + (p.isCollaborative() ? "Collaborativa" : owner);
    }

    private void closePlaylistDetail() {
        openedPlaylist = null;
        layoutPlaylistDetail.setVisibility(View.GONE);
        layoutPlaylistsMaster.setVisibility(View.VISIBLE);
    }

    private void loadPlaylists() {
        if (!apiClient.isAuthenticated()) {
            tvPlaylistsEmpty.setText("Accedi a Spotify dalla scheda Account per vedere le tue playlist.");
            tvPlaylistsEmpty.setVisibility(View.VISIBLE);
            return;
        }
        pbPlaylists.setVisibility(View.VISIBLE);
        tvPlaylistsEmpty.setVisibility(View.GONE);
        apiClient.fetchPlaylists(chipCollaborative.isChecked(), new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyPlaylist> playlists) {
                runOnUiThread(() -> {
                    pbPlaylists.setVisibility(View.GONE);
                    playlistsAdapter.setPlaylists(playlists);
                    tvPlaylistsEmpty.setVisibility(playlists.isEmpty() ? View.VISIBLE : View.GONE);
                    if (playlists.isEmpty()) tvPlaylistsEmpty.setText("Nessuna playlist trovata.");
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbPlaylists.setVisibility(View.GONE);
                    tvPlaylistsEmpty.setVisibility(View.VISIBLE);
                    tvPlaylistsEmpty.setText("Errore di caricamento: " + message);
                });
            }
        });
    }

    // =====================================================================================
    // Account / impostazioni
    // =====================================================================================

    private void setupSettings() {
        btnLoginSpotify.setOnClickListener(v -> {
            apiClient.startLocalAuthServer(new AndroidSpotifyClient.AuthListener() {
                @Override
                public void onAuthSuccess(String accessToken) {
                    runOnUiThread(MainActivity.this::onLoggedIn);
                }

                @Override
                public void onAuthError(String error) {
                    runOnUiThread(() -> {
                        toast("Errore: " + error);
                        updateAccountUi();
                    });
                }
            });
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(apiClient.buildAuthorizeUrl())));
        });

        btnManualCode.setOnClickListener(v -> showManualCodeDialog());

        btnLogoutSpotify.setOnClickListener(v -> {
            apiClient.logout();
            isWebPlayerReady = false;
            webSdkDeviceId = "";
            handler.removeCallbacks(sdkRecoveryTimeout);
            afterSdkReady = null;
            afterSdkFailed = null;
            activeDeviceId = "";
            activeDeviceName = "";
            if (mode != Mode.LOCAL) mode = Mode.NONE;
            if (playerWebView != null) playerWebView.loadUrl("about:blank");
            updateAccountUi();
            playlistsAdapter.setPlaylists(new ArrayList<>());
            toast("Disconnesso da Spotify");
        });

        btnSettingsDevices.setOnClickListener(v -> showDeviceSelectionDialog());
        setupQualityToggle();

        etClientId.setText(apiClient.getClientId());
        btnSaveClientId.setOnClickListener(v -> {
            String newId = etClientId.getText() != null ? etClientId.getText().toString().trim() : "";
            if (!newId.isBlank()) {
                apiClient.saveClientId(newId);
                toast("Client ID salvato: effettua di nuovo l'accesso");
            }
        });

        // Wrapped condiviso (SpotLite Wrapped Server)
        etWrappedUrl.setText(wrappedManager.getServerUrl());
        etWrappedToken.setText(wrappedManager.getServerToken());
        tvWrappedSyncStatus.setText(wrappedManager.syncStatus());
        btnWrappedSave.setOnClickListener(v -> {
            String url = textOf(etWrappedUrl);
            String token = textOf(etWrappedToken);
            wrappedManager.configure(url, token);
            etWrappedUrl.setText(wrappedManager.getServerUrl());
            hideKeyboard();
            tvWrappedSyncStatus.setText(wrappedManager.isSyncConfigured()
                    ? "Sincronizzazione in corso…"
                    : "Sincronizzazione disattivata: le statistiche restano su questo telefono.");
        });
        btnWrappedCheck.setOnClickListener(v -> {
            tvWrappedSyncStatus.setText("Verifica in corso…");
            hideKeyboard();
            wrappedManager.check(textOf(etWrappedUrl), textOf(etWrappedToken), r ->
                    tvWrappedSyncStatus.setText(r.ok() ? "✓ Server raggiungibile e codice corretto" : r.message()));
        });
    }

    private void updateAccountUi() {
        boolean authed = apiClient.isAuthenticated();
        String name = apiClient.getUserDisplayName();
        tvUserName.setText(authed ? (name != null && !name.isBlank() ? name : "Utente Spotify") : "Ospite");
        tvUserAccountStatus.setText(authed ? "Connesso a Spotify" : "Non connesso a Spotify");
        tvUserAccountStatus.setTextColor(ContextCompat.getColor(this, authed ? R.color.sl_accent : R.color.sl_text_secondary));
        btnLoginSpotify.setVisibility(authed ? View.GONE : View.VISIBLE);
        btnManualCode.setVisibility(authed ? View.GONE : View.VISIBLE);
        btnLogoutSpotify.setVisibility(authed ? View.VISIBLE : View.GONE);
        renderDevice();
    }

    private void showManualCodeDialog() {
        final EditText input = new EditText(this);
        input.setHint("http://127.0.0.1:5588/login?code=…");
        input.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(this)
                .setTitle("Codice di accesso")
                .setMessage("Se il browser non torna automaticamente a SpotLite, incolla qui l'URL della pagina di ritorno oppure solo il parametro \"code\".")
                .setView(box)
                .setPositiveButton("Accedi", (d, w) -> {
                    String code = AndroidSpotifyClient.extractCodeFromInput(input.getText().toString().trim());
                    if (code != null && !code.isBlank()) {
                        exchangeAuthorizationCode(code);
                    } else {
                        toast("Codice non valido");
                    }
                })
                .setNegativeButton("Annulla", null)
                .show();
    }

    // =====================================================================================
    // Wrapped
    // =====================================================================================

    private static String textOf(EditText et) {
        return et.getText() != null ? et.getText().toString().trim() : "";
    }

    private void updateWrappedUi() {
        if (wrappedManager.isSyncConfigured()) {
            int n = wrappedManager.deviceCount();
            tvWrappedSubtitle.setText("Ascolti di almeno 30 secondi da tutti i tuoi dispositivi" + (n > 1 ? " (" + n + ")" : ""));
            tvWrappedSync.setText(wrappedManager.syncStatus());
            tvWrappedSync.setVisibility(View.VISIBLE);
        } else {
            tvWrappedSubtitle.setText("Un ascolto conta dopo almeno 30 secondi");
            tvWrappedSync.setVisibility(View.GONE);
        }
        long minutes = wrappedManager.getTotalMinutes();
        tvWrappedMinutes.setText(minutes >= 120
                ? String.format(Locale.ITALIAN, "%.1f ore", minutes / 60.0)
                : minutes + " min");
        tvWrappedScrobbles.setText(String.valueOf(wrappedManager.getTotalTracks()));
        tvWrappedStreak.setText(String.valueOf(wrappedManager.getStreakDays()));
        fillRanking(llTopArtists, wrappedManager.getTopArtistEntries(5), "Ancora nessun artista: ascolta almeno 30 secondi di un brano.");
        fillRanking(llTopTracks, wrappedManager.getTopTrackEntries(5), "Ancora nessun brano registrato.");
    }

    private void fillRanking(LinearLayout container, List<WrappedManager.Entry> entries, String emptyText) {
        container.removeAllViews();
        if (entries.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(emptyText);
            tv.setTextColor(ContextCompat.getColor(this, R.color.sl_text_secondary));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setPadding(0, dp(6), 0, dp(6));
            container.addView(tv);
            return;
        }
        int rank = 1;
        for (WrappedManager.Entry e : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            TextView tvRank = new TextView(this);
            tvRank.setText(String.valueOf(rank));
            tvRank.setTextColor(ContextCompat.getColor(this, rank == 1 ? R.color.sl_accent : R.color.sl_text_tertiary));
            tvRank.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            tvRank.setTypeface(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL));
            row.addView(tvRank, new LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView tvName = new TextView(this);
            tvName.setText(e.name());
            tvName.setSingleLine(true);
            tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tvName.setTextColor(ContextCompat.getColor(this, R.color.sl_text));
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            row.addView(tvName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvCount = new TextView(this);
            tvCount.setText(e.count() + (e.count() == 1 ? " ascolto" : " ascolti"));
            tvCount.setTextColor(ContextCompat.getColor(this, R.color.sl_text_secondary));
            tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            row.addView(tvCount);

            container.addView(row);
            rank++;
        }
    }

    // =====================================================================================
    // Dispositivi Spotify Connect
    // =====================================================================================

    private void autoDiscoverDevices() {
        if (!apiClient.isAuthenticated()) return;
        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    if (devices == null) return;
                    for (AndroidSpotifyClient.SpotifyDevice d : devices) {
                        if (d.isActive()) {
                            activeDeviceId = d.id();
                            activeDeviceName = d.name();
                            break;
                        }
                    }
                    renderDevice();
                });
            }

            @Override
            public void onError(String message, int statusCode) {}
        });
    }

    private void showDeviceSelectionDialog() {
        if (!apiClient.isAuthenticated()) {
            toast("Accedi prima a Spotify");
            return;
        }
        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    List<AndroidSpotifyClient.SpotifyDevice> list = new ArrayList<>(devices != null ? devices : List.of());
                    boolean hasSdk = false;
                    for (AndroidSpotifyClient.SpotifyDevice d : list) if (d.id().equals(webSdkDeviceId)) hasSdk = true;
                    if (!hasSdk && isWebPlayerReady && !webSdkDeviceId.isBlank()) {
                        list.add(0, new AndroidSpotifyClient.SpotifyDevice(webSdkDeviceId, "SpotLite Android", "Smartphone", false, 100));
                    }
                    if (list.isEmpty()) {
                        toast("Nessun dispositivo Spotify Connect trovato");
                        return;
                    }
                    String[] names = new String[list.size()];
                    for (int i = 0; i < list.size(); i++) {
                        AndroidSpotifyClient.SpotifyDevice d = list.get(i);
                        String label = d.id().equals(webSdkDeviceId) ? "Questo telefono" : d.name();
                        boolean current = d.id().equals(activeDeviceId);
                        names[i] = (current ? "● " : "○ ") + label + "  ·  " + d.type();
                    }
                    new MaterialAlertDialogBuilder(MainActivity.this)
                            .setTitle("Riproduci su")
                            .setItems(names, (dialog, which) -> selectDevice(list.get(which)))
                            .setNegativeButton("Annulla", null)
                            .show();
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> toast("Errore dispositivi: " + message));
            }
        });
    }

    private void selectDevice(AndroidSpotifyClient.SpotifyDevice d) {
        activeDeviceId = d.id();
        activeDeviceName = d.id().equals(webSdkDeviceId) ? "Questo telefono" : d.name();
        renderDevice();
        if (mode == Mode.LOCAL || mode == Mode.NONE) {
            if (playerService != null) playerService.stopLocal();
            if (currentTrack != null) startTrackPlayback(currentTrack, currentPositionMs());
        } else {
            apiClient.transferPlayback(activeDeviceId, isPlaying, noop());
            mode = d.id().equals(webSdkDeviceId) ? Mode.WEB_SDK : Mode.REMOTE;
            lastRemotePoll = 0;
        }
        toast("Riproduzione su " + activeDeviceName);
    }

    // =====================================================================================
    // Qualita' audio
    // =====================================================================================

    private void setupQualityToggle() {
        int checked = switch (apiClient.getAudioQuality()) {
            case AndroidSpotifyClient.QUALITY_LOW -> R.id.btnQualityLow;
            case AndroidSpotifyClient.QUALITY_NORMAL -> R.id.btnQualityNormal;
            case AndroidSpotifyClient.QUALITY_HIGH -> R.id.btnQualityHigh;
            default -> R.id.btnQualityAuto;
        };
        toggleQuality.check(checked);
        toggleQuality.addOnButtonCheckedListener((group, id, isChecked) -> {
            if (!isChecked) return;
            String q;
            if (id == R.id.btnQualityLow) q = AndroidSpotifyClient.QUALITY_LOW;
            else if (id == R.id.btnQualityNormal) q = AndroidSpotifyClient.QUALITY_NORMAL;
            else if (id == R.id.btnQualityHigh) q = AndroidSpotifyClient.QUALITY_HIGH;
            else q = AndroidSpotifyClient.QUALITY_AUTO;
            if (q.equals(apiClient.getAudioQuality())) return;
            apiClient.saveAudioQuality(q);
            renderQualityInfo();
            if (mode == Mode.LOCAL && currentTrack != null) toast("La nuova qualità verrà usata dal prossimo brano");
        });
        renderQualityInfo();
    }

    /** Qualita' effettiva: in "Auto" alta su Wi-Fi o rete non a consumo, normale su rete mobile a consumo. */
    private AudioStreamResolver.Quality effectiveQuality() {
        return switch (apiClient.getAudioQuality()) {
            case AndroidSpotifyClient.QUALITY_LOW -> AudioStreamResolver.Quality.LOW;
            case AndroidSpotifyClient.QUALITY_NORMAL -> AudioStreamResolver.Quality.NORMAL;
            case AndroidSpotifyClient.QUALITY_HIGH -> AudioStreamResolver.Quality.HIGH;
            default -> isMeteredNetwork() ? AudioStreamResolver.Quality.NORMAL : AudioStreamResolver.Quality.HIGH;
        };
    }

    private boolean hasNetwork() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            return cm != null && cm.getActiveNetwork() != null;
        } catch (Exception e) {
            return true;
        }
    }

    private boolean isMeteredNetwork() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (Exception e) {
            return true;
        }
    }

    private static String qualityLabel(AudioStreamResolver.Quality q) {
        return switch (q) {
            case LOW -> "bassa (~48 kbps)";
            case HIGH -> "alta (~160 kbps)";
            default -> "normale (~128 kbps)";
        };
    }

    private void renderQualityInfo() {
        if (tvQualityInfo == null) return;
        AudioStreamResolver.Quality q = effectiveQuality();
        String text = AndroidSpotifyClient.QUALITY_AUTO.equals(apiClient.getAudioQuality())
                ? "Automatica: ora " + qualityLabel(q) + (isMeteredNetwork() ? " su rete a consumo" : " su Wi-Fi")
                : "Qualità " + qualityLabel(q);
        if (mode == Mode.LOCAL && !localQualityLabel.isBlank()) text += "\nBrano attuale: " + localQualityLabel;
        tvQualityInfo.setText(text);
    }

    // =====================================================================================
    // Testo del brano
    // =====================================================================================

    private void showLyricsSheet() {
        if (lyricsSheet == null) {
            lyricsRepo = new LyricsRepository(BuildConfig.VERSION_NAME);
            lyricsSheet = new BottomSheetDialog(this);
            View v = LayoutInflater.from(this).inflate(R.layout.sheet_lyrics, null);
            lyricsSheet.setContentView(v);
            // Con il testo visibile lo schermo resta acceso; il flag cade da solo quando il pannello si chiude
            v.setKeepScreenOn(true);
            lyricsScroll = v.findViewById(R.id.lyricsScroll);
            lyricsContainer = v.findViewById(R.id.lyricsContainer);
            tvLyricsTrack = v.findViewById(R.id.tvLyricsTrack);
            tvLyricsMessage = v.findViewById(R.id.tvLyricsMessage);
            tvLyricsSource = v.findViewById(R.id.tvLyricsSource);
            v.findViewById(R.id.btnLyricsClose).setOnClickListener(x -> lyricsSheet.dismiss());
            // Scorrimento manuale: per qualche secondo il testo non segue la riga corrente
            lyricsScroll.setOnTouchListener((view, ev) -> {
                lyricsUserScrollUntil = now() + 4000;
                return false;
            });
            lyricsSheet.setOnShowListener(d -> {
                View sheet = lyricsSheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
                if (sheet == null) return;
                sheet.setBackgroundColor(Color.TRANSPARENT);
                ViewGroup.LayoutParams lp = sheet.getLayoutParams();
                lp.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.85f);
                sheet.setLayoutParams(lp);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                // Il trascinamento verso il basso chiude il pannello solo con il testo in cima
                behavior.setDraggable(true);
            });
        }
        loadLyricsForCurrent();
        lyricsSheet.show();
    }

    private void loadLyricsForCurrent() {
        if (lyricsSheet == null) return;
        AndroidSpotifyClient.SpotifyTrack t = currentTrack;
        if (t == null || t.name() == null || t.name().isEmpty()) {
            lyricsKey = null;
            tvLyricsTrack.setText("Nessun brano in riproduzione");
            showLyricsMessage("Avvia un brano per vedere il testo", "");
            return;
        }
        String key = LyricsRepository.key(t.name(), t.artist());
        if (key.equals(lyricsKey)) return;
        lyricsKey = key;
        tvLyricsTrack.setText(t.name() + " · " + t.artist());
        if (t.uri() != null && t.uri().startsWith("spotify:episode:")) {
            showLyricsMessage("Il testo non è disponibile per gli episodi dei podcast", "");
            return;
        }
        int gen = ++lyricsGen;
        Lyrics cached = lyricsRepo.cached(t.name(), t.artist());
        if (cached != null) {
            renderLyrics(cached);
            return;
        }
        showLyricsMessage("Caricamento del testo…", "");
        lyricsRepo.fetch(t.name(), t.artist(), t.album(), t.durationMs(), (lyrics, networkError) -> {
            if (gen != lyricsGen || isFinishing()) return;
            if (networkError) {
                lyricsKey = null; // si riprova alla prossima apertura
                showLyricsMessage("Impossibile scaricare il testo: controlla la connessione", "");
                return;
            }
            renderLyrics(lyrics);
        });
    }

    private void showLyricsMessage(String msg, String source) {
        shownLyrics = Lyrics.NONE;
        lyricsActive = -1;
        lyricsContainer.removeAllViews();
        tvLyricsMessage.setText(msg);
        tvLyricsMessage.setVisibility(View.VISIBLE);
        tvLyricsSource.setText(source);
    }

    private void renderLyrics(Lyrics l) {
        if (l.isEmpty()) {
            showLyricsMessage("Testo non disponibile per questo brano", "");
            return;
        }
        if (l.instrumental() && !l.isSynced() && l.plain().isEmpty()) {
            showLyricsMessage("♪  Brano strumentale  ♪", "");
            return;
        }
        shownLyrics = l;
        lyricsActive = -1;
        lyricsUserScrollUntil = 0;
        tvLyricsMessage.setVisibility(View.GONE);
        lyricsContainer.removeAllViews();
        boolean synced = l.isSynced();
        List<String> lines = l.displayLines();
        int colorIdle = ContextCompat.getColor(this, synced ? R.color.sl_text_tertiary : R.color.sl_text);
        for (int i = 0; i < lines.size(); i++) {
            String text = lines.get(i);
            TextView tv = new TextView(this);
            tv.setText(text.isEmpty() ? (synced ? "♪" : " ") : text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, synced ? 24 : 20);
            tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
            tv.setTextColor(colorIdle);
            tv.setPadding(0, dp(synced ? 10 : 4), 0, dp(synced ? 10 : 4));
            if (synced) {
                final long time = l.lines().get(i).timeMs();
                tv.setBackgroundResource(android.R.color.transparent);
                tv.setOnClickListener(v -> {
                    lyricsUserScrollUntil = 0;
                    performUserSeek(time);
                    updateLyricsLine(time);
                });
            }
            lyricsContainer.addView(tv);
        }
        lyricsScroll.scrollTo(0, 0);
        tvLyricsSource.setText(synced ? "Tocca una riga per andare a quel punto · testo da LRCLIB" : "Testo non sincronizzato · testo da LRCLIB");
        if (synced) lyricsScroll.post(() -> updateLyricsLine(currentPositionMs()));
    }

    /** Evidenzia la riga corrente: lavoro solo quando cambia riga (ricerca binaria a ogni tick). */
    private void updateLyricsLine(long posMs) {
        int idx = shownLyrics.indexAt(posMs);
        if (idx == lyricsActive) {
            if (lyricsUserScrollUntil != 0 && now() >= lyricsUserScrollUntil) {
                lyricsUserScrollUntil = 0;
                scrollLyricsTo(idx);
            }
            return;
        }
        int past = ContextCompat.getColor(this, R.color.sl_text_secondary);
        int future = ContextCompat.getColor(this, R.color.sl_text_tertiary);
        int now = ContextCompat.getColor(this, R.color.sl_text);
        int count = lyricsContainer.getChildCount();
        int from = Math.max(0, Math.min(idx, lyricsActive)), to = Math.min(count - 1, Math.max(idx, lyricsActive));
        if (lyricsActive < 0 || idx < 0) { from = 0; to = count - 1; }
        for (int i = from; i <= to; i++) {
            ((TextView) lyricsContainer.getChildAt(i)).setTextColor(i == idx ? now : i < idx ? past : future);
        }
        lyricsActive = idx;
        if (now() >= lyricsUserScrollUntil) scrollLyricsTo(idx);
    }

    private void scrollLyricsTo(int idx) {
        if (idx < 0 || idx >= lyricsContainer.getChildCount()) return;
        View line = lyricsContainer.getChildAt(idx);
        int target = Math.max(0, line.getTop() - (int) (lyricsScroll.getHeight() * 0.32f));
        lyricsScroll.smoothScrollTo(0, target);
    }

    // =====================================================================================
    // Coda
    // =====================================================================================

    private void showQueueSheet() {
        if (queueSheet == null) {
            queueSheet = new BottomSheetDialog(this);
            View v = LayoutInflater.from(this).inflate(R.layout.sheet_queue, null);
            queueSheet.setContentView(v);
            tvQueueSource = v.findViewById(R.id.tvQueueSource);
            tvQueueEmpty = v.findViewById(R.id.tvQueueEmpty);
            tvQueueNextLabel = v.findViewById(R.id.tvQueueNextLabel);
            queueCurrentContainer = v.findViewById(R.id.queueCurrentContainer);
            v.findViewById(R.id.btnQueueClose).setOnClickListener(x -> queueSheet.dismiss());
            RecyclerView rv = v.findViewById(R.id.rvQueue);
            rv.setLayoutManager(new LinearLayoutManager(this));
            queueAdapter = new TrackAdapter(true, (track, pos) -> onQueueItemClicked(pos));
            rv.setAdapter(queueAdapter);
            queueSheet.setOnShowListener(d -> {
                View sheet = queueSheet.findViewById(com.google.android.material.R.id.design_bottom_sheet);
                if (sheet == null) return;
                sheet.setBackgroundColor(Color.TRANSPARENT);
                ViewGroup.LayoutParams lp = sheet.getLayoutParams();
                lp.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.78f);
                sheet.setLayoutParams(lp);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setSkipCollapsed(true);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            });
        }
        renderQueueSheet();
        queueSheet.show();
    }

    /** Coda interna dell'app se presente; altrimenti la coda di Spotify Connect (es. controllo di un altro dispositivo). */
    private void renderQueueSheet() {
        if (queueSheet == null) return;
        int gen = ++queueRequestGen;
        if (!playOrder.isEmpty() && orderPos >= 0 && orderPos < playOrder.size()) {
            queueFromSpotify = false;
            AndroidSpotifyClient.SpotifyTrack cur = currentTrack != null ? currentTrack : activeQueue.get(playOrder.get(orderPos));
            List<AndroidSpotifyClient.SpotifyTrack> next = new ArrayList<>();
            for (int p = orderPos + 1; p < playOrder.size(); p++) next.add(activeQueue.get(playOrder.get(p)));
            String source = playingFromLabel.isBlank() ? "SpotLite" : playingFromLabel;
            StringBuilder info = new StringBuilder("Da ").append(source);
            if (isShuffle) info.append(" · casuale");
            if (repeatMode == REPEAT_ONE) info.append(" · ripeti brano");
            else if (repeatMode == REPEAT_ALL) info.append(" · ripeti tutto");
            tvQueueSource.setText(info);
            fillQueue(cur, next, repeatMode == REPEAT_ALL
                    ? "Ultimo brano: poi la coda ricomincia dall'inizio."
                    : "Questo è l'ultimo brano della coda.");
        } else if (apiClient.isAuthenticated()) {
            queueFromSpotify = true;
            tvQueueSource.setText("Coda di Spotify Connect");
            fillQueue(currentTrack, new ArrayList<>(), "Caricamento della coda…");
            apiClient.getQueue(new AndroidSpotifyClient.ApiCallback<>() {
                @Override
                public void onSuccess(AndroidSpotifyClient.QueueSnapshot q) {
                    runOnUiThread(() -> {
                        if (gen != queueRequestGen || queueSheet == null || !queueSheet.isShowing()) return;
                        fillQueue(q.current() != null ? q.current() : currentTrack, q.upcoming(),
                                "La coda di Spotify è vuota: avvia una playlist o un brano.");
                    });
                }

                @Override
                public void onError(String message, int statusCode) {
                    runOnUiThread(() -> {
                        if (gen != queueRequestGen || queueSheet == null || !queueSheet.isShowing()) return;
                        fillQueue(currentTrack, new ArrayList<>(), "Coda non disponibile: nessun dispositivo Spotify attivo.");
                    });
                }
            });
        } else {
            queueFromSpotify = false;
            tvQueueSource.setText("Nessuna coda attiva");
            fillQueue(currentTrack, new ArrayList<>(), "Avvia una playlist o un brano dalla libreria o dalla ricerca.");
        }
    }

    private void fillQueue(AndroidSpotifyClient.SpotifyTrack current, List<AndroidSpotifyClient.SpotifyTrack> upcoming, String emptyText) {
        queueCurrentContainer.removeAllViews();
        if (current != null) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_track, queueCurrentContainer, false);
            ((TextView) row.findViewById(R.id.tvTrackIndex)).setVisibility(View.GONE);
            TextView title = row.findViewById(R.id.tvTrackTitle);
            title.setText(current.name());
            title.setTextColor(ContextCompat.getColor(this, R.color.sl_accent));
            String album = current.album() != null && !current.album().isBlank() ? " • " + current.album() : "";
            ((TextView) row.findViewById(R.id.tvTrackSubtitle)).setText(current.artist() + album);
            ((TextView) row.findViewById(R.id.tvTrackDuration)).setText(formatTime(current.durationMs()));
            row.findViewById(R.id.ivNowPlaying).setVisibility(View.VISIBLE);
            imageLoader.load(current.coverUrl(), row.findViewById(R.id.ivTrackCover), R.drawable.bg_cover_placeholder, dp(48));
            queueCurrentContainer.addView(row);
        } else {
            TextView none = new TextView(this);
            none.setText("Nessun brano in riproduzione");
            none.setTextAppearance(R.style.SL_Text_Body);
            none.setPadding(dp(20), dp(8), dp(20), dp(8));
            queueCurrentContainer.addView(none);
        }
        queueAdapter.setTracks(upcoming);
        tvQueueNextLabel.setText(upcoming.isEmpty() ? "Prossimi brani" : "Prossimi brani · " + upcoming.size());
        tvQueueEmpty.setText(emptyText);
        tvQueueEmpty.setVisibility(upcoming.isEmpty() ? View.VISIBLE : View.GONE);
    }

    /** Tocco su un brano della coda: si passa subito a quel brano mantenendo il resto della coda. */
    private void onQueueItemClicked(int pos) {
        if (!queueFromSpotify) {
            playAtOrderPos(orderPos + 1 + pos);
            return;
        }
        tvQueueEmpty.setVisibility(View.GONE);
        tvQueueSource.setText("Passaggio al brano scelto…");
        apiClient.skipForward(activeDeviceId, pos + 1, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(Boolean result) {
                runOnUiThread(() -> {
                    lastRemotePoll = 0;
                    handler.postDelayed(MainActivity.this::renderQueueSheet, 900);
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    toast("Impossibile passare al brano: " + message);
                    renderQueueSheet();
                });
            }
        });
    }

    // =====================================================================================
    // Callback del Service
    // =====================================================================================

    @Override
    public void onLocalPlaybackStateChanged(boolean playing) {
        runOnUiThread(() -> {
            if (mode != Mode.LOCAL) return;
            int pos = playerService != null ? playerService.getLocalPosition() : -1;
            applyReportedPosition(pos >= 0 ? pos : currentPositionMs(), playing);
        });
    }

    @Override
    public void onLocalTrackCompleted() {
        runOnUiThread(() -> {
            if (mode == Mode.LOCAL) advanceAfterTrackEnd();
        });
    }

    @Override
    public void onLocalPlaybackError(String message) {
        runOnUiThread(() -> {
            if (mode != Mode.LOCAL) return;
            // Formato scelto non riproducibile su questo dispositivo: si ripiega sullo stream AAC
            if (!localFallbackUrl.isBlank() && playerService != null) {
                String fallback = localFallbackUrl;
                localFallbackUrl = "";
                localQualityLabel = "~128 kbps";
                renderQualityInfo();
                toast("Formato non supportato dal dispositivo: uso la qualità normale");
                playerService.playAudioStream(fallback);
                return;
            }
            setPlaying(false);
            toast("Errore audio: " + message);
        });
    }

    @Override
    public void onRemoteCommand(String action, long seekPositionMs) {
        runOnUiThread(() -> {
            switch (action) {
                case SpotLitePlayerService.ACTION_PLAY -> { if (!isPlaying) togglePlayPause(); }
                case SpotLitePlayerService.ACTION_PAUSE -> { if (isPlaying) togglePlayPause(); }
                case SpotLitePlayerService.ACTION_NEXT -> skipNext();
                case SpotLitePlayerService.ACTION_PREVIOUS -> skipPrevious();
                case "seek" -> performUserSeek(seekPositionMs);
                default -> { }
            }
        });
    }

    @Override
    public void onWrappedScrobbleEligible() {
        runOnUiThread(() -> {
            renderWrappedChip();
            if (viewWrapped.getVisibility() == View.VISIBLE) updateWrappedUi();
        });
    }

    // =====================================================================================
    // Utilità
    // =====================================================================================

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    static String formatTime(long ms) {
        long totalSeconds = Math.max(0, ms) / 1000;
        return String.format(Locale.ROOT, "%d:%02d", totalSeconds / 60, totalSeconds % 60);
    }

    private static <T> AndroidSpotifyClient.ApiCallback<T> noop() {
        return new AndroidSpotifyClient.ApiCallback<>() {
            @Override public void onSuccess(T result) {}
            @Override public void onError(String message, int statusCode) {}
        };
    }

    // =====================================================================================
    // Adapter
    // =====================================================================================

    private class PlaylistsAdapter extends RecyclerView.Adapter<PlaylistsAdapter.VH> {
        interface Listener {
            void onOpen(AndroidSpotifyClient.SpotifyPlaylist p);
            void onPlay(AndroidSpotifyClient.SpotifyPlaylist p);
        }

        private List<AndroidSpotifyClient.SpotifyPlaylist> list = new ArrayList<>();
        private final Listener listener;

        PlaylistsAdapter(Listener l) { this.listener = l; }

        void setPlaylists(List<AndroidSpotifyClient.SpotifyPlaylist> p) {
            list = new ArrayList<>(p);
            notifyDataSetChanged();
        }

        void updateTrackCount(String id, int count) {
            for (int i = 0; i < list.size(); i++) {
                AndroidSpotifyClient.SpotifyPlaylist c = list.get(i);
                if (c.id().equals(id) && c.trackCount() != count) {
                    list.set(i, new AndroidSpotifyClient.SpotifyPlaylist(c.id(), c.uri(), c.name(), c.ownerId(),
                            c.ownerName(), count, c.isCollaborative(), c.imageUrl()));
                    notifyItemChanged(i);
                    break;
                }
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_playlist, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            AndroidSpotifyClient.SpotifyPlaylist p = list.get(position);
            h.name.setText(p.name());
            h.details.setText(playlistInfo(p, p.trackCount()));
            if (LIKED_ID.equals(p.id())) {
                h.cover.setTag(R.id.tag_image_url, null);
                h.cover.setImageResource(R.drawable.bg_liked_cover);
            } else {
                imageLoader.load(p.imageUrl(), h.cover, R.drawable.bg_cover_placeholder, dp(60));
            }
            h.itemView.setOnClickListener(v -> listener.onOpen(p));
            h.play.setOnClickListener(v -> listener.onPlay(p));
        }

        @Override
        public int getItemCount() { return list.size(); }

        class VH extends RecyclerView.ViewHolder {
            final TextView name, details;
            final ImageView cover;
            final ImageButton play;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.tvPlaylistName);
                details = v.findViewById(R.id.tvPlaylistDetails);
                cover = v.findViewById(R.id.ivPlaylistCover);
                play = v.findViewById(R.id.btnPlayPlaylist);
            }
        }
    }

    private class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.VH> {
        interface Listener { void onPlay(AndroidSpotifyClient.SpotifyTrack track, int position); }

        private List<AndroidSpotifyClient.SpotifyTrack> list = new ArrayList<>();
        private final boolean showIndex;
        private final Listener listener;
        private String playingUri = "";

        TrackAdapter(boolean showIndex, Listener l) {
            this.showIndex = showIndex;
            this.listener = l;
        }

        void setTracks(List<AndroidSpotifyClient.SpotifyTrack> t) {
            list = new ArrayList<>(t);
            notifyDataSetChanged();
        }

        List<AndroidSpotifyClient.SpotifyTrack> getTracks() { return list; }

        void setCurrentUri(String uri) {
            String u = uri != null ? uri : "";
            if (u.equals(playingUri)) return;
            playingUri = u;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_track, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            AndroidSpotifyClient.SpotifyTrack t = list.get(position);
            boolean playing = sameUri(t.uri(), playingUri);
            h.index.setVisibility(showIndex ? View.VISIBLE : View.GONE);
            h.index.setText(String.valueOf(position + 1));
            h.title.setText(t.name());
            h.title.setTextColor(ContextCompat.getColor(MainActivity.this, playing ? R.color.sl_accent : R.color.sl_text));
            String album = t.album() != null && !t.album().isBlank() ? " • " + t.album() : "";
            h.subtitle.setText(t.artist() + album);
            h.duration.setText(formatTime(t.durationMs()));
            h.eq.setVisibility(playing ? View.VISIBLE : View.GONE);
            imageLoader.load(t.coverUrl(), h.cover, R.drawable.bg_cover_placeholder, dp(48));
            h.itemView.setOnClickListener(v -> {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onPlay(list.get(pos), pos);
            });
        }

        @Override
        public int getItemCount() { return list.size(); }

        class VH extends RecyclerView.ViewHolder {
            final TextView index, title, subtitle, duration;
            final ImageView cover, eq;

            VH(View v) {
                super(v);
                index = v.findViewById(R.id.tvTrackIndex);
                title = v.findViewById(R.id.tvTrackTitle);
                subtitle = v.findViewById(R.id.tvTrackSubtitle);
                duration = v.findViewById(R.id.tvTrackDuration);
                cover = v.findViewById(R.id.ivTrackCover);
                eq = v.findViewById(R.id.ivNowPlaying);
            }
        }
    }
}
