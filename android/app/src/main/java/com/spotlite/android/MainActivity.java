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
import android.widget.*;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import java.util.ArrayList;
import java.util.List;

/**
 * Activity Principale di SpotLite per Android Studio e Dispositivi Mobili/Emulatori.
 * Conforme all'architettura Dark Spotify Theme e alle specifiche 2026.
 */
public class MainActivity extends AppCompatActivity implements SpotLitePlayerService.PlaybackStateListener {

    private static final String TAG = "SpotLite_Main";

    private AndroidSpotifyClient apiClient;
    private WrappedManager wrappedManager;
    private SpotLitePlayerService playerService;
    private boolean isServiceBound = false;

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

    // Playlists Views
    private SwitchCompat switchCollaborative;
    private ProgressBar pbPlaylists;
    private TextView tvPlaylistsEmpty;
    private RecyclerView rvPlaylists;
    private PlaylistsAdapter playlistsAdapter;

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
    private Button btnLogoutSpotify;
    private EditText etClientId;
    private Button btnSaveClientId;

    // State Variables
    private boolean isPlaying = false;
    private boolean isShuffle = false;
    private boolean isRepeat = false;
    private int currentProgressMs = 0;
    private int totalDurationMs = 180000;
    private String activeDeviceId = "";
    private String activeDeviceName = "SpotLite Android";

    private final Handler progressHandler = new Handler(Looper.getMainLooper());

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            SpotLitePlayerService.LocalBinder binder = (SpotLitePlayerService.LocalBinder) service;
            playerService = binder.getService();
            playerService.setListener(MainActivity.this);
            isServiceBound = true;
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

        // Avvio Foreground Service
        Intent serviceIntent = new Intent(this, SpotLitePlayerService.class);
        startForegroundService(serviceIntent);
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE);

        // Controllo Intent per eventuale deep-link OAuth
        handleIncomingIntent(getIntent());

        updateUiState();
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
        if (code != null && !code.isBlank()) {
            Toast.makeText(this, "Codice OAuth ricevuto. Autenticazione in corso...", Toast.LENGTH_SHORT).show();
            apiClient.exchangeCodeForToken(code, new AndroidSpotifyClient.ApiCallback<>() {
                @Override
                public void onSuccess(String token) {
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this, "Accesso a Spotify completato con successo!", Toast.LENGTH_SHORT).show();
                        updateUiState();
                        loadPlaylists();
                    });
                }

                @Override
                public void onError(String message, int statusCode) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Errore: " + message, Toast.LENGTH_LONG).show());
                }
            });
        }
    }

    private void initViews() {
        tvHeaderStatus = findViewById(R.id.tvHeaderStatus);
        tvHeaderDevice = findViewById(R.id.tvHeaderDevice);

        viewNowPlaying = findViewById(R.id.viewNowPlaying);
        viewPlaylists = findViewById(R.id.viewPlaylists);
        viewSearch = findViewById(R.id.viewSearch);
        viewWrapped = findViewById(R.id.viewWrapped);
        viewSettings = findViewById(R.id.viewSettings);
        bottomNav = findViewById(R.id.bottomNav);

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

        // Playlists
        switchCollaborative = viewPlaylists.findViewById(R.id.switchCollaborative);
        pbPlaylists = viewPlaylists.findViewById(R.id.pbPlaylists);
        tvPlaylistsEmpty = viewPlaylists.findViewById(R.id.tvPlaylistsEmpty);
        rvPlaylists = viewPlaylists.findViewById(R.id.rvPlaylists);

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
        btnLogoutSpotify = viewSettings.findViewById(R.id.btnLogoutSpotify);
        etClientId = viewSettings.findViewById(R.id.etClientId);
        btnSaveClientId = viewSettings.findViewById(R.id.btnSaveClientId);
    }

    private void setupNavigation() {
        bottomNav.setOnItemSelectedListener(item -> {
            int itemId = item.getItemId();
            viewNowPlaying.setVisibility(itemId == R.id.nav_item_player ? View.VISIBLE : View.GONE);
            viewPlaylists.setVisibility(itemId == R.id.nav_item_playlists ? View.VISIBLE : View.GONE);
            viewSearch.setVisibility(itemId == R.id.nav_item_search ? View.VISIBLE : View.GONE);
            viewWrapped.setVisibility(itemId == R.id.nav_item_wrapped ? View.VISIBLE : View.GONE);
            viewSettings.setVisibility(itemId == R.id.nav_item_settings ? View.VISIBLE : View.GONE);

            if (itemId == R.id.nav_item_playlists) loadPlaylists();
            else if (itemId == R.id.nav_item_wrapped) updateWrappedUi();
            return true;
        });
    }

    private void setupPlayerControls() {
        btnPlayPause.setOnClickListener(v -> togglePlayPause());
        btnPrevious.setOnClickListener(v -> {
            if (apiClient.isAuthenticated()) apiClient.previousTrack(activeDeviceId, dummyCallback());
        });
        btnNext.setOnClickListener(v -> {
            if (apiClient.isAuthenticated()) apiClient.nextTrack(activeDeviceId, dummyCallback());
        });
        btnShuffle.setOnClickListener(v -> {
            isShuffle = !isShuffle;
            btnShuffle.setColorFilter(isShuffle ? getColor(R.color.spotify_green) : getColor(R.color.text_gray));
        });
        btnRepeat.setOnClickListener(v -> {
            isRepeat = !isRepeat;
            btnRepeat.setColorFilter(isRepeat ? getColor(R.color.spotify_green) : getColor(R.color.text_gray));
        });

        seekBarProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    currentProgressMs = (int) ((progress / 1000.0) * totalDurationMs);
                    tvCurrentTime.setText(formatTime(currentProgressMs));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (apiClient.isAuthenticated()) {
                    apiClient.seek(currentProgressMs, activeDeviceId, dummyCallback());
                }
            }
        });

        int savedVolume = getSharedPreferences("spotlite_prefs", MODE_PRIVATE).getInt("last_volume", 60);
        seekBarVolume.setProgress(savedVolume);

        seekBarVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    getSharedPreferences("spotlite_prefs", MODE_PRIVATE).edit().putInt("last_volume", progress).apply();
                    if (apiClient.isAuthenticated()) {
                        apiClient.setVolume(progress, activeDeviceId, dummyCallback());
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        View.OnClickListener devListener = v -> showDeviceSelectorDialog();
        btnSelectDevice.setOnClickListener(devListener);
        tvHeaderDevice.setOnClickListener(devListener);
    }

    private void togglePlayPause() {
        if (!apiClient.isAuthenticated()) {
            Toast.makeText(this, "Effettua prima l'accesso a Spotify in Impostazioni", Toast.LENGTH_SHORT).show();
            bottomNav.setSelectedItemId(R.id.nav_item_settings);
            return;
        }

        if (isPlaying) {
            apiClient.pause(activeDeviceId, new AndroidSpotifyClient.ApiCallback<>() {
                @Override public void onSuccess(Boolean res) { runOnUiThread(() -> setPlayingState(false)); }
                @Override public void onError(String msg, int code) { runOnUiThread(() -> setPlayingState(false)); }
            });
        } else {
            apiClient.play(activeDeviceId, null, null, new AndroidSpotifyClient.ApiCallback<>() {
                @Override public void onSuccess(Boolean res) { runOnUiThread(() -> setPlayingState(true)); }
                @Override public void onError(String msg, int code) { runOnUiThread(() -> setPlayingState(true)); }
            });
        }
    }

    private void setPlayingState(boolean playing) {
        this.isPlaying = playing;
        btnPlayPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        if (playerService != null) playerService.setPlaying(playing);
    }

    private void setupSearch() {
        rvSearchResults.setLayoutManager(new LinearLayoutManager(this));
        searchAdapter = new SearchAdapter(track -> {
            if (apiClient.isAuthenticated()) {
                apiClient.play(activeDeviceId, null, List.of(track.uri()), new AndroidSpotifyClient.ApiCallback<>() {
                    @Override
                    public void onSuccess(Boolean res) {
                        runOnUiThread(() -> {
                            updateNowPlayingTrack(track.name(), track.artist(), track.album(), track.durationMs());
                            setPlayingState(true);
                            bottomNav.setSelectedItemId(R.id.nav_item_player);
                        });
                    }
                    @Override
                    public void onError(String msg, int code) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Play fallito: " + msg, Toast.LENGTH_SHORT).show());
                    }
                });
            }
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
                    searchDebounceHandler.postDelayed(searchRunnable, 400); // 400ms debounce
                } else {
                    searchAdapter.setTracks(new ArrayList<>());
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        btnClearSearch.setOnClickListener(v -> etSearchQuery.setText(""));
    }

    private void performSearch(String query) {
        pbSearch.setVisibility(View.VISIBLE);
        tvSearchEmpty.setVisibility(View.GONE);
        apiClient.searchTracks(query, 10, new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyTrack> results) {
                runOnUiThread(() -> {
                    pbSearch.setVisibility(View.GONE);
                    searchAdapter.setTracks(results);
                    tvSearchEmpty.setVisibility(results.isEmpty() ? View.VISIBLE : View.GONE);
                    if (results.isEmpty()) tvSearchEmpty.setText("Nessun brano trovato per: " + query);
                });
            }

            @Override
            public void onError(String message, int statusCode) {
                runOnUiThread(() -> {
                    pbSearch.setVisibility(View.GONE);
                    tvSearchEmpty.setVisibility(View.VISIBLE);
                    tvSearchEmpty.setText("Errore ricerca (" + statusCode + "): " + message);
                });
            }
        });
    }

    private void setupPlaylists() {
        rvPlaylists.setLayoutManager(new LinearLayoutManager(this));
        playlistsAdapter = new PlaylistsAdapter(playlist -> {
            if (apiClient.isAuthenticated()) {
                apiClient.play(activeDeviceId, playlist.uri(), null, new AndroidSpotifyClient.ApiCallback<>() {
                    @Override
                    public void onSuccess(Boolean res) {
                        runOnUiThread(() -> {
                            updateNowPlayingTrack(playlist.name(), "Playlist • " + playlist.ownerName(), playlist.name(), 180000);
                            setPlayingState(true);
                            bottomNav.setSelectedItemId(R.id.nav_item_player);
                        });
                    }
                    @Override
                    public void onError(String msg, int code) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Errore avvio playlist: " + msg, Toast.LENGTH_SHORT).show());
                    }
                });
            }
        });
        rvPlaylists.setAdapter(playlistsAdapter);

        switchCollaborative.setOnCheckedChangeListener((buttonView, isChecked) -> loadPlaylists());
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
            String url = apiClient.buildAuthorizeUrl();
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        });

        btnLogoutSpotify.setOnClickListener(v -> {
            apiClient.logout();
            updateUiState();
            Toast.makeText(this, "Sessione chiusa", Toast.LENGTH_SHORT).show();
        });

        btnSaveClientId.setOnClickListener(v -> {
            String cid = etClientId.getText().toString();
            apiClient.setCustomClientId(cid);
            Toast.makeText(this, "Client ID salvato per bypass quota 429", Toast.LENGTH_SHORT).show();
        });
    }

    private void updateUiState() {
        boolean auth = apiClient.isAuthenticated();
        tvHeaderStatus.setText(auth ? "Spotify Connesso" : "In attesa login");
        tvHeaderStatus.setTextColor(getColor(auth ? R.color.spotify_green : R.color.warning_yellow));

        if (auth) {
            tvUserAccountStatus.setText("Connesso come: " + apiClient.getUserDisplayName() + " (" + apiClient.getCurrentUserId() + ")");
            btnLoginSpotify.setVisibility(View.GONE);
            btnLogoutSpotify.setVisibility(View.VISIBLE);
        } else {
            tvUserAccountStatus.setText("Stato: Non Autenticato. Clicca per accedere.");
            btnLoginSpotify.setVisibility(View.VISIBLE);
            btnLogoutSpotify.setVisibility(View.GONE);
        }

        etClientId.setText(apiClient.getEffectiveClientId());
    }

    private void updateWrappedUi() {
        tvWrappedMinutes.setText(String.valueOf(wrappedManager.getTotalMinutes()));
        tvWrappedScrobbles.setText(String.valueOf(wrappedManager.getTotalTracks()));
        tvWrappedStreak.setText(wrappedManager.getStreakDays() + "🔥");

        List<String> artists = wrappedManager.getTopArtists(5);
        tvTopArtists.setText(artists.isEmpty() ? "1. In ascolto per raccogliere dati...\n2. -\n3. -\n4. -\n5. -" : String.join("\n", artists));

        List<String> tracks = wrappedManager.getTopTracks(5);
        tvTopTracks.setText(tracks.isEmpty() ? "1. In ascolto per raccogliere dati...\n2. -\n3. -\n4. -\n5. -" : String.join("\n", tracks));
    }

    private void updateNowPlayingTrack(String title, String artist, String album, long durationMs) {
        tvTrackTitle.setText(title);
        tvTrackArtist.setText(artist + (album.isBlank() ? "" : " • " + album));
        this.totalDurationMs = (int) Math.max(1000, durationMs);
        this.currentProgressMs = 0;
        tvTotalDuration.setText(formatTime(totalDurationMs));
        tvCurrentTime.setText("0:00");
        seekBarProgress.setProgress(0);

        tvWrappedBadge.setText("⏳ ASCOLTO IN CORSO (Soglia Wrapped: 30s)");
        tvWrappedBadge.setTextColor(getColor(R.color.warning_yellow));

        if (playerService != null) {
            playerService.updateTrack(title, artist, album, durationMs);
        }
    }

    private void setupProgressTicker() {
        progressHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isPlaying) {
                    currentProgressMs += 1000;
                    if (currentProgressMs >= totalDurationMs) {
                        currentProgressMs = totalDurationMs;
                    }
                    tvCurrentTime.setText(formatTime(currentProgressMs));
                    int progress = (int) ((currentProgressMs / (double) totalDurationMs) * 1000);
                    seekBarProgress.setProgress(progress);

                    if (currentProgressMs >= 30000) {
                        tvWrappedBadge.setText("✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO SUI SERVER (≥30s)");
                        tvWrappedBadge.setTextColor(getColor(R.color.spotify_green));
                        if (playerService != null) {
                            playerService.checkAndRegisterWrappedScrobble();
                        }
                    }
                }
                progressHandler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    private void showDeviceSelectorDialog() {
        if (!apiClient.isAuthenticated()) {
            Toast.makeText(this, "Autenticazione richiesta per visualizzare i dispositivi", Toast.LENGTH_SHORT).show();
            return;
        }

        apiClient.fetchConnectDevices(new AndroidSpotifyClient.ApiCallback<>() {
            @Override
            public void onSuccess(List<AndroidSpotifyClient.SpotifyDevice> devices) {
                runOnUiThread(() -> {
                    if (devices.isEmpty()) {
                        Toast.makeText(MainActivity.this, "Nessun dispositivo Spotify Connect attivo.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String[] names = new String[devices.size()];
                    for (int i = 0; i < devices.size(); i++) {
                        AndroidSpotifyClient.SpotifyDevice d = devices.get(i);
                        names[i] = (d.isActive() ? "▶ " : "") + d.name() + " (" + d.type() + ")";
                    }
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Seleziona Dispositivo Spotify Connect")
                            .setItems(names, (dialog, which) -> {
                                AndroidSpotifyClient.SpotifyDevice sel = devices.get(which);
                                activeDeviceId = sel.id();
                                activeDeviceName = sel.name();
                                tvHeaderDevice.setText("🎧 " + activeDeviceName);
                                apiClient.transferPlayback(activeDeviceId, isPlaying, dummyCallback());
                                Toast.makeText(MainActivity.this, "Riproduzione trasferita su: " + activeDeviceName, Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton("Annulla", null)
                            .show();
                });
            }

            @Override
            public void onError(String msg, int code) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Errore ricerca dispositivi: " + msg, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private String formatTime(long ms) {
        long s = ms / 1000;
        long m = s / 60;
        long rem = s % 60;
        return m + ":" + (rem < 10 ? "0" : "") + rem;
    }

    private <T> AndroidSpotifyClient.ApiCallback<T> dummyCallback() {
        return new AndroidSpotifyClient.ApiCallback<>() {
            @Override public void onSuccess(T result) {}
            @Override public void onError(String message, int statusCode) {
                Log.w(TAG, "API Error (" + statusCode + "): " + message);
            }
        };
    }

    // --- Service Callbacks ---

    @Override
    public void onTrackChanged(String title, String artist, String album, long durationMs) {
        runOnUiThread(() -> updateNowPlayingTrack(title, artist, album, durationMs));
    }

    @Override
    public void onPlaybackStateChanged(boolean isPlaying) {
        runOnUiThread(() -> setPlayingState(isPlaying));
    }

    @Override
    public void onProgress(int currentMs, int totalMs) {}

    @Override
    public void onWrappedScrobbleEligible() {
        runOnUiThread(() -> {
            tvWrappedBadge.setText("✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO SUI SERVER (≥30s)");
            tvWrappedBadge.setTextColor(getColor(R.color.spotify_green));
            updateWrappedUi();
        });
    }

    @Override
    protected void onDestroy() {
        if (isServiceBound) {
            unbindService(serviceConnection);
            isServiceBound = false;
        }
        super.onDestroy();
    }

    // --- Adapters ---

    private static class PlaylistsAdapter extends RecyclerView.Adapter<PlaylistsAdapter.ViewHolder> {
        interface OnPlaylistClickListener { void onPlay(AndroidSpotifyClient.SpotifyPlaylist playlist); }
        private List<AndroidSpotifyClient.SpotifyPlaylist> list = new ArrayList<>();
        private final OnPlaylistClickListener listener;
        PlaylistsAdapter(OnPlaylistClickListener l) { this.listener = l; }
        void setPlaylists(List<AndroidSpotifyClient.SpotifyPlaylist> p) { this.list = p; notifyDataSetChanged(); }

        @NonNull @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_playlist, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            AndroidSpotifyClient.SpotifyPlaylist p = list.get(position);
            holder.tvName.setText(p.name());
            holder.tvDetails.setText(p.trackCount() + " brani • " + (p.isCollaborative() ? "Collaborativa" : "Personale"));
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

    private static class SearchAdapter extends RecyclerView.Adapter<SearchAdapter.ViewHolder> {
        interface OnTrackClickListener { void onPlay(AndroidSpotifyClient.SpotifyTrack track); }
        private List<AndroidSpotifyClient.SpotifyTrack> list = new ArrayList<>();
        private final OnTrackClickListener listener;
        SearchAdapter(OnTrackClickListener l) { this.listener = l; }
        void setTracks(List<AndroidSpotifyClient.SpotifyTrack> t) { this.list = t; notifyDataSetChanged(); }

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
