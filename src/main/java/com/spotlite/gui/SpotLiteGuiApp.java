package com.spotlite.gui;

import com.spotlite.api.SpotifyApiClient;
import com.spotlite.api.SpotifyApiException;
import com.spotlite.config.AppConfig;
import com.spotlite.engine.SpotifyEngine;
import com.spotlite.models.*;
import com.spotlite.wrapped.PlayedTrackEntry;
import com.spotlite.wrapped.WrappedTracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class SpotLiteGuiApp extends JFrame implements SpotifyEngine.EngineListener {

    private static final Logger logger = LogManager.getLogger(SpotLiteGuiApp.class);

    private final SpotifyEngine engine;
    private final CardLayout cardLayout = new CardLayout();
    private final JPanel centerCards = new JPanel(cardLayout);

    // Header components
    private JLabel statusBadge;
    private JLabel ramLabel;
    private JLabel cpuLabel;
    private JButton btnTabNowPlaying;
    private JButton btnTabPlaylists;
    private JButton btnTabSearch;
    private JButton btnTabWrapped;
    private JButton btnTabDevices;
    private JButton btnTabSettings;

    // Bottom persistent player components
    private JLabel bottomTitleLabel;
    private JLabel bottomArtistLabel;
    private JButton bottomPlayBtn;
    private JButton bottomPrevBtn;
    private JButton bottomNextBtn;
    private JButton bottomShuffleBtn;
    private JButton bottomRepeatBtn;
    private JProgressBar bottomProgressBar;
    private JLabel bottomTimeLabel;
    private JSlider bottomVolumeSlider;
    private JButton deviceSelectorBtn;

    // Toast notification banner
    private JPanel toastBanner;
    private JLabel toastLabel;

    // Tab 1: Now Playing components
    private JLabel npTitleLabel;
    private JLabel npArtistLabel;
    private JLabel npAlbumLabel;
    private JSlider npSeekSlider;
    private JLabel npTimeLabel;
    private JButton npPlayBtn;
    private JButton npShuffleBtn;
    private JButton npRepeatBtn;
    private JPanel npWrappedBadge;
    private JLabel npWrappedText;
    private JLabel statCompletedLabel;
    private JLabel statListeningTimeLabel;
    private JLabel statDeviceLabel;
    private JLabel visualizerLabel;

    // Tab 2: Playlists components (PROBLEMA 1)
    private final DefaultListModel<UserPlaylist> playlistListModel = new DefaultListModel<>();
    private JList<UserPlaylist> playlistJList;
    private JTextField playlistFilterField;
    private JLabel playlistHeaderLabel;
    private JLabel playlistCounterLabel;
    private DefaultTableModel playlistTracksModel;
    private JTable playlistTracksTable;
    private List<SearchResultItem> currentPlaylistTracks = List.of();
    private UserPlaylist selectedPlaylist = null;
    private JPanel playlistStatusPanel;
    private JLabel playlistStatusMessage;

    // Tab 3: Search components (PROBLEMA 2: debounce, limit=10, paginazione)
    private JTextField searchInputField;
    private JLabel searchStatusLabel;
    private DefaultTableModel searchResultsModel;
    private JTable searchResultsTable;
    private List<SearchResultItem> currentSearchResults = List.of();
    private Timer searchDebounceTimer;
    private int currentSearchOffset = 0;
    private int totalSearchResults = 0;
    private String lastExecutedSearchQuery = "";
    private JButton searchPrevBtn;
    private JButton searchNextBtn;
    private JLabel searchPageLabel;

    // Tab 4: Wrapped components
    private JLabel wrappedMinutesCard;
    private JLabel wrappedCompletedCard;
    private JLabel wrappedStreakCard;
    private DefaultTableModel topArtistsModel;
    private DefaultTableModel topTracksModel;
    private DefaultTableModel recentHistoryModel;

    // Tab 5: Devices & Connect Diagnostics components (PROBLEMA 3)
    private DefaultTableModel devicesTableModel;
    private JTable devicesTable;
    private DefaultTableModel logsTableModel;
    private JTable logsTable;
    private JLabel activeDeviceLabel;
    private JLabel nativeStatusLabel;

    // Tab 6: Settings components
    private JLabel settingsAccountStatus;
    private JLabel settingsUserIdLabel;
    private JButton settingsLoginBtn;
    private JButton settingsDisconnectBtn;
    private JTextField settingsClientIdField;
    private JTextField settingsDeviceNameField;
    private JComboBox<String> settingsBitrateCombo;
    private JCheckBox settingsCollabCheckbox;
    private JLabel settingsSavedNotice;

    // State tracking
    private boolean isUserSeeking = false;
    private JDialog oauthDialog = null;

    public SpotLiteGuiApp(SpotifyEngine engine) {
        super("SpotLite — Standalone Spotify Client (Java)");
        this.engine = engine;
        engine.addListener(this);

        initUi();
        updateFromEngine();
    }

    private void initUi() {
        Theme.applyGlobal();
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1100, 760);
        setMinimumSize(new Dimension(740, 540));
        setLocationRelativeTo(null);
        getContentPane().setBackground(Theme.BG_DARK);
        setLayout(new BorderLayout());

        // Header Panel
        add(createHeaderPanel(), BorderLayout.NORTH);

        // Center Content Cards
        centerCards.setBackground(Theme.BG_DARK);
        centerCards.add(createNowPlayingPanel(), "NOW_PLAYING");
        centerCards.add(createPlaylistsPanel(), "PLAYLISTS");
        centerCards.add(createSearchPanel(), "SEARCH");
        centerCards.add(createWrappedPanel(), "WRAPPED");
        centerCards.add(createDevicesAndDiagnosticsPanel(), "DEVICES");
        centerCards.add(createSettingsPanel(), "SETTINGS");
        add(centerCards, BorderLayout.CENTER);

        // Bottom Persistent Player + Toast Banner
        JPanel southContainer = new JPanel(new BorderLayout());
        southContainer.setBackground(Theme.BG_DARK);
        southContainer.add(createToastBanner(), BorderLayout.NORTH);
        southContainer.add(createBottomPlayerPanel(), BorderLayout.SOUTH);
        add(southContainer, BorderLayout.SOUTH);
    }

    private JPanel createToastBanner() {
        toastBanner = new JPanel(new BorderLayout());
        toastBanner.setBackground(Theme.BG_CARD_ACTIVE);
        toastBanner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER_COLOR),
                new EmptyBorder(8, 18, 8, 18)
        ));

        toastLabel = new JLabel("");
        toastLabel.setFont(Theme.FONT_BOLD);
        toastLabel.setForeground(Theme.SPOTIFY_GREEN);

        JButton closeBtn = Theme.createIconButton("✕", 24, 24);
        closeBtn.addActionListener(e -> toastBanner.setVisible(false));

        toastBanner.add(toastLabel, BorderLayout.CENTER);
        toastBanner.add(closeBtn, BorderLayout.EAST);
        toastBanner.setVisible(false);
        return toastBanner;
    }

    public void showToast(String message, Color bg, Color fg, int seconds) {
        SwingUtilities.invokeLater(() -> {
            toastBanner.setBackground(bg);
            toastLabel.setText(message);
            toastLabel.setForeground(fg);
            toastBanner.setVisible(true);

            Timer t = new Timer(seconds * 1000, e -> toastBanner.setVisible(false));
            t.setRepeats(false);
            t.start();
        });
    }

    // --- Header & Navigation ---

    private JPanel createHeaderPanel() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(Theme.BG_DARK);
        header.setBorder(new EmptyBorder(12, 18, 8, 18));

        // Top Row: Title, System Monitor, Connection Badge
        JPanel topRow = new JPanel(new BorderLayout());
        topRow.setBackground(Theme.BG_DARK);

        JPanel leftTitle = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        leftTitle.setBackground(Theme.BG_DARK);
        JLabel title = new JLabel("SpotLite");
        title.setFont(Theme.FONT_TITLE);
        title.setForeground(Theme.SPOTIFY_GREEN);
        JLabel sub = new JLabel("Client Java");
        sub.setFont(Theme.FONT_SUBHEADING);
        sub.setForeground(Theme.TEXT_SECONDARY);
        leftTitle.add(title);
        leftTitle.add(sub);

        JPanel rightInfo = new JPanel(new FlowLayout(FlowLayout.RIGHT, 14, 0));
        rightInfo.setBackground(Theme.BG_DARK);
        ramLabel = new JLabel("RAM: 0.0 MB");
        ramLabel.setFont(Theme.FONT_SMALL);
        ramLabel.setForeground(new Color(180, 255, 140));
        cpuLabel = new JLabel("CPU: 0.0%");
        cpuLabel.setFont(Theme.FONT_SMALL);
        cpuLabel.setForeground(new Color(140, 200, 255));

        statusBadge = new JLabel("◌ Avvio in corso...");
        statusBadge.setFont(Theme.FONT_BOLD);
        statusBadge.setOpaque(true);
        statusBadge.setBackground(new Color(36, 36, 36));
        statusBadge.setForeground(Theme.TEXT_PRIMARY);
        statusBadge.setBorder(new EmptyBorder(4, 10, 4, 10));

        rightInfo.add(ramLabel);
        rightInfo.add(cpuLabel);
        rightInfo.add(statusBadge);

        topRow.add(leftTitle, BorderLayout.WEST);
        topRow.add(rightInfo, BorderLayout.EAST);

        // Bottom Row: Navigation Tabs
        JPanel navRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        navRow.setBackground(Theme.BG_DARK);

        btnTabNowPlaying = createNavButton("In Riproduzione", "NOW_PLAYING", true);
        btnTabPlaylists = createNavButton("Le Mie Playlist", "PLAYLISTS", false);
        btnTabSearch = createNavButton("Cerca", "SEARCH", false);
        btnTabWrapped = createNavButton("Spotify Wrapped", "WRAPPED", false);
        btnTabDevices = createNavButton("Dispositivi Connect", "DEVICES", false);
        btnTabSettings = createNavButton("Impostazioni", "SETTINGS", false);

        navRow.add(btnTabNowPlaying);
        navRow.add(btnTabPlaylists);
        navRow.add(btnTabSearch);
        navRow.add(btnTabWrapped);
        navRow.add(btnTabDevices);
        navRow.add(btnTabSettings);

        header.add(topRow, BorderLayout.NORTH);
        header.add(navRow, BorderLayout.SOUTH);
        return header;
    }

    private JButton createNavButton(String label, String cardName, boolean active) {
        JButton btn = new JButton(label);
        btn.setFont(Theme.FONT_BOLD);
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setNavButtonActive(btn, active);

        btn.addActionListener(e -> {
            cardLayout.show(centerCards, cardName);
            setNavButtonActive(btnTabNowPlaying, btn == btnTabNowPlaying);
            setNavButtonActive(btnTabPlaylists, btn == btnTabPlaylists);
            setNavButtonActive(btnTabSearch, btn == btnTabSearch);
            setNavButtonActive(btnTabWrapped, btn == btnTabWrapped);
            setNavButtonActive(btnTabDevices, btn == btnTabDevices);
            setNavButtonActive(btnTabSettings, btn == btnTabSettings);

            if (cardName.equals("PLAYLISTS") && playlistListModel.isEmpty()) {
                reloadPlaylists();
            } else if (cardName.equals("WRAPPED")) {
                refreshWrappedTab();
            } else if (cardName.equals("DEVICES")) {
                refreshDevicesTab();
            }
        });
        return btn;
    }

    private void setNavButtonActive(JButton btn, boolean active) {
        if (active) {
            btn.setBackground(Theme.BG_CARD_ACTIVE);
            btn.setForeground(Theme.SPOTIFY_GREEN);
            btn.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(Theme.SPOTIFY_GREEN, 1, true),
                    new EmptyBorder(6, 14, 6, 14)
            ));
        } else {
            btn.setBackground(Theme.BG_DARK);
            btn.setForeground(Theme.TEXT_SECONDARY);
            btn.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(Theme.BORDER_COLOR, 1, true),
                    new EmptyBorder(6, 14, 6, 14)
            ));
        }
    }

    // --- Bottom Persistent Player Panel ---

    private JPanel createBottomPlayerPanel() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBackground(Theme.BG_CARD);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER_COLOR),
                new EmptyBorder(8, 16, 8, 16)
        ));

        // Left: Song Info with Album Art Badge
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        left.setBackground(Theme.BG_CARD);
        left.setPreferredSize(new Dimension(280, 48));

        JPanel artThumb = new JPanel(new GridBagLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Theme.BG_ELEVATED);
                g2.fill(new java.awt.geom.RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 10, 10));
                g2.setColor(Theme.BORDER_COLOR);
                g2.draw(new java.awt.geom.RoundRectangle2D.Float(0, 0, getWidth() - 1, getHeight() - 1, 10, 10));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        artThumb.setPreferredSize(new Dimension(46, 46));
        artThumb.setOpaque(false);
        JLabel artIcon = new JLabel("🎵");
        artIcon.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 22));
        artThumb.add(artIcon);

        JPanel songDetails = new JPanel(new GridLayout(2, 1, 0, 2));
        songDetails.setBackground(Theme.BG_CARD);
        bottomTitleLabel = new JLabel("In attesa di riproduzione...");
        bottomTitleLabel.setFont(Theme.FONT_BOLD);
        bottomTitleLabel.setForeground(Theme.TEXT_PRIMARY);
        bottomTitleLabel.setPreferredSize(new Dimension(210, 20));

        bottomArtistLabel = new JLabel("SpotLite Standalone");
        bottomArtistLabel.setFont(Theme.FONT_SMALL);
        bottomArtistLabel.setForeground(Theme.TEXT_SECONDARY);

        songDetails.add(bottomTitleLabel);
        songDetails.add(bottomArtistLabel);

        left.add(artThumb);
        left.add(songDetails);

        // Center: Controls + Progress
        JPanel center = new JPanel(new BorderLayout());
        center.setBackground(Theme.BG_CARD);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        controls.setBackground(Theme.BG_CARD);

        bottomShuffleBtn = Theme.createIconButton("🔀", 32, 32);
        bottomShuffleBtn.setForeground(Theme.TEXT_MUTED);
        bottomShuffleBtn.addActionListener(e -> engine.setShuffle(!engine.isShuffle()));

        bottomPrevBtn = Theme.createIconButton("⏮", 34, 34);
        bottomPrevBtn.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 16));
        bottomPrevBtn.addActionListener(e -> engine.prev());

        bottomPlayBtn = new JButton("▶") {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(getBackground());
                g2.fillOval(0, 0, getWidth(), getHeight());
                g2.dispose();
                super.paintComponent(g);
            }
        };
        bottomPlayBtn.setFont(new Font("Segoe UI Emoji", Font.BOLD, 17));
        bottomPlayBtn.setForeground(Color.BLACK);
        bottomPlayBtn.setBackground(Theme.SPOTIFY_GREEN);
        bottomPlayBtn.setPreferredSize(new Dimension(42, 42));
        bottomPlayBtn.setFocusPainted(false);
        bottomPlayBtn.setContentAreaFilled(false);
        bottomPlayBtn.setBorder(new EmptyBorder(0, 0, 0, 0));
        bottomPlayBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        bottomPlayBtn.addActionListener(e -> {
            CompletableFuture.runAsync(() -> {
                PlayResult res = engine.playPause();
                SwingUtilities.invokeLater(() -> {
                    if (!res.success()) {
                        if (res.noDevice()) {
                            showToast("⚠ " + res.message(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 6);
                        } else {
                            showToast("❌ " + res.message(), new Color(60, 20, 20), Theme.ACCENT_RED, 5);
                        }
                    }
                });
            });
        });

        bottomNextBtn = Theme.createIconButton("⏭", 34, 34);
        bottomNextBtn.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 16));
        bottomNextBtn.addActionListener(e -> engine.next());

        bottomRepeatBtn = Theme.createIconButton("🔁", 32, 32);
        bottomRepeatBtn.setForeground(Theme.TEXT_MUTED);
        bottomRepeatBtn.addActionListener(e -> engine.setRepeat(!engine.isRepeat()));

        controls.add(bottomShuffleBtn);
        controls.add(bottomPrevBtn);
        controls.add(bottomPlayBtn);
        controls.add(bottomNextBtn);
        controls.add(bottomRepeatBtn);

        JPanel progressRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 2));
        progressRow.setBackground(Theme.BG_CARD);
        bottomTimeLabel = new JLabel("00:00 / 00:00");
        bottomTimeLabel.setFont(Theme.FONT_SMALL);
        bottomTimeLabel.setForeground(Theme.TEXT_SECONDARY);
        bottomProgressBar = new JProgressBar(0, 100);
        bottomProgressBar.setPreferredSize(new Dimension(320, 6));
        bottomProgressBar.setForeground(Theme.SPOTIFY_GREEN);
        bottomProgressBar.setBackground(new Color(50, 50, 50));
        bottomProgressBar.setBorderPainted(false);
        progressRow.add(bottomProgressBar);
        progressRow.add(bottomTimeLabel);

        center.add(controls, BorderLayout.NORTH);
        center.add(progressRow, BorderLayout.SOUTH);

        // Right: Device Selector Button + Volume Slider
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        right.setBackground(Theme.BG_CARD);
        right.setPreferredSize(new Dimension(310, 48));

        deviceSelectorBtn = Theme.createSecondaryButton("🎧 Connect ▾");
        deviceSelectorBtn.setFont(Theme.FONT_SMALL);
        deviceSelectorBtn.addActionListener(e -> showDeviceSelectionPopup(deviceSelectorBtn));

        JLabel volIcon = new JLabel("🔊");
        volIcon.setForeground(Theme.TEXT_SECONDARY);
        int initialVol = (int) Math.round((engine.getVolume() / 65535.0) * 100.0);
        bottomVolumeSlider = new JSlider(0, 100, Math.max(0, Math.min(100, initialVol)));
        bottomVolumeSlider.setPreferredSize(new Dimension(90, 20));
        bottomVolumeSlider.setBackground(Theme.BG_CARD);
        bottomVolumeSlider.setForeground(Theme.SPOTIFY_GREEN);
        bottomVolumeSlider.addChangeListener(e -> {
            if (!bottomVolumeSlider.getValueIsAdjusting()) {
                int val = bottomVolumeSlider.getValue();
                engine.setVolume((int) ((val / 100.0) * 65535.0));
            }
        });

        right.add(deviceSelectorBtn);
        right.add(volIcon);
        right.add(bottomVolumeSlider);

        bar.add(left, BorderLayout.WEST);
        bar.add(center, BorderLayout.CENTER);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private void showDeviceSelectionPopup(Component invoker) {
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(Theme.BG_CARD);
        menu.setBorder(BorderFactory.createLineBorder(Theme.BORDER_LIGHT, 1));

        JLabel titleItem = new JLabel("  DISPOSITIVI SPOTIFY CONNECT");
        titleItem.setFont(Theme.FONT_BOLD);
        titleItem.setForeground(Theme.TEXT_MUTED);
        titleItem.setBorder(new EmptyBorder(6, 8, 4, 8));
        menu.add(titleItem);
        menu.addSeparator();

        List<SpotifyDevice> devs = engine.getAvailableDevices();
        String currentDevId = engine.getActiveDeviceId();

        if (devs.isEmpty()) {
            JMenuItem emptyItem = new JMenuItem("Nessun dispositivo rilevato (apri Web Player o Spotify)");
            emptyItem.setEnabled(false);
            emptyItem.setForeground(Theme.TEXT_MUTED);
            emptyItem.setBackground(Theme.BG_CARD);
            menu.add(emptyItem);
        } else {
            for (SpotifyDevice d : devs) {
                boolean isCurrent = (currentDevId != null && currentDevId.equalsIgnoreCase(d.id())) || d.isActive();
                boolean isNative = d.name().toLowerCase().contains("native") || d.name().toLowerCase().contains("spotlite");
                String prefix = isCurrent ? "● [ATTIVO] " : "○ ";
                String tag = isNative ? " 🟢 [NATIVO AUDIO LOCALE]" : "";
                String icon = isNative ? "🔊 " : (d.type().equalsIgnoreCase("Computer") ? "💻 " : (d.type().equalsIgnoreCase("Smartphone") ? "📱 " : "🔊 "));
                JMenuItem item = new JMenuItem(prefix + icon + d.name() + " (" + d.type() + ")" + tag);
                item.setFont(isCurrent ? Theme.FONT_BOLD : Theme.FONT_BODY);
                item.setForeground(isCurrent ? Theme.SPOTIFY_GREEN : (isNative ? new Color(130, 240, 160) : Theme.TEXT_PRIMARY));
                item.setBackground(Theme.BG_CARD);
                item.addActionListener(ev -> {
                    showToast("Trasferimento riproduzione su " + d.name() + "...", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2);
                    CompletableFuture.runAsync(() -> {
                        boolean ok = engine.transferPlayback(d.id());
                        SwingUtilities.invokeLater(() -> {
                            if (ok) {
                                showToast("✔ Riproduzione trasferita su " + d.name(), Theme.BG_CARD_ACTIVE, Theme.SPOTIFY_GREEN, 3);
                            } else {
                                showToast("⚠ Trasferimento fallito a " + d.name(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 4);
                            }
                        });
                    });
                });
                menu.add(item);
            }
        }

        menu.addSeparator();

        JMenuItem webPlayerItem = new JMenuItem("🌐 Apri Web Connect Player (Browser)");
        webPlayerItem.setFont(Theme.FONT_BODY);
        webPlayerItem.setForeground(Theme.TEXT_PRIMARY);
        webPlayerItem.setBackground(Theme.BG_CARD);
        webPlayerItem.addActionListener(ev -> engine.openWebConnectPlayer());
        menu.add(webPlayerItem);

        JMenuItem spotifyDesktopItem = new JMenuItem("📱 Avvia Spotify Desktop Ufficiale");
        spotifyDesktopItem.setFont(Theme.FONT_BODY);
        spotifyDesktopItem.setForeground(Theme.TEXT_PRIMARY);
        spotifyDesktopItem.setBackground(Theme.BG_CARD);
        spotifyDesktopItem.addActionListener(ev -> engine.openSpotifyDesktop());
        menu.add(spotifyDesktopItem);

        JMenuItem refreshItem = new JMenuItem("🔄 Aggiorna Dispositivi");
        refreshItem.setFont(Theme.FONT_BODY);
        refreshItem.setForeground(Theme.TEXT_SECONDARY);
        refreshItem.setBackground(Theme.BG_CARD);
        refreshItem.addActionListener(ev -> {
            String token = engine.getAccessToken();
            if (token != null) {
                CompletableFuture.runAsync(() -> {
                    engine.ensureActiveDeviceId(token);
                    SwingUtilities.invokeLater(() -> showToast("Elenco dispositivi aggiornato", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2));
                });
            }
        });
        menu.add(refreshItem);

        menu.show(invoker, 0, -menu.getPreferredSize().height);
    }

    // --- Tab 1: Now Playing Panel ---

    private JPanel createNowPlayingPanel() {
        JPanel outer = new JPanel(new BorderLayout());
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel card = Theme.createCardPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));

        JPanel topInfo = new JPanel(new FlowLayout(FlowLayout.LEFT, 20, 0));
        topInfo.setBackground(Theme.BG_CARD);

        JPanel artBox = new JPanel(new GridBagLayout());
        artBox.setPreferredSize(new Dimension(140, 140));
        artBox.setBackground(new Color(32, 32, 32));
        artBox.setBorder(BorderFactory.createLineBorder(Theme.BORDER_COLOR, 1));
        JLabel artIcon = new JLabel("♫");
        artIcon.setFont(new Font("Segoe UI", Font.BOLD, 54));
        artIcon.setForeground(Theme.SPOTIFY_GREEN);
        artBox.add(artIcon);

        JPanel textStack = new JPanel(new GridLayout(4, 1, 0, 4));
        textStack.setBackground(Theme.BG_CARD);
        JLabel tag = new JLabel("BRANO IN RIPRODUZIONE");
        tag.setFont(Theme.FONT_SMALL);
        tag.setForeground(Theme.SPOTIFY_GREEN);
        npTitleLabel = new JLabel("Nessun brano in streaming");
        npTitleLabel.setFont(new Font("Segoe UI", Font.BOLD, 22));
        npTitleLabel.setForeground(Theme.TEXT_PRIMARY);
        npArtistLabel = new JLabel("Connettiti tramite Spotify Connect o effettua il Login");
        npArtistLabel.setFont(Theme.FONT_HEADING);
        npArtistLabel.setForeground(Theme.TEXT_SECONDARY);
        npAlbumLabel = new JLabel("SpotLite Audio Engine");
        npAlbumLabel.setFont(Theme.FONT_BODY);
        npAlbumLabel.setForeground(Theme.TEXT_MUTED);

        textStack.add(tag);
        textStack.add(npTitleLabel);
        textStack.add(npArtistLabel);
        textStack.add(npAlbumLabel);

        topInfo.add(artBox);
        topInfo.add(textStack);

        JPanel seekRow = new JPanel(new BorderLayout(8, 0));
        seekRow.setBackground(Theme.BG_CARD);
        seekRow.setBorder(new EmptyBorder(14, 0, 6, 0));

        npTimeLabel = new JLabel("00:00 / 00:00");
        npTimeLabel.setFont(Theme.FONT_BODY);
        npTimeLabel.setForeground(Theme.TEXT_SECONDARY);

        npSeekSlider = new JSlider(0, 1000, 0);
        npSeekSlider.setBackground(Theme.BG_CARD);
        npSeekSlider.setForeground(Theme.SPOTIFY_GREEN);
        npSeekSlider.addChangeListener(e -> {
            if (npSeekSlider.getValueIsAdjusting()) {
                isUserSeeking = true;
            } else if (isUserSeeking) {
                isUserSeeking = false;
                long durMs = engine.getCurrentTrack().getDurationMs();
                if (durMs > 0) {
                    long targetMs = (long) ((npSeekSlider.getValue() / 1000.0) * durMs);
                    engine.seek(targetMs);
                }
            }
        });
        seekRow.add(npSeekSlider, BorderLayout.CENTER);
        seekRow.add(npTimeLabel, BorderLayout.EAST);

        JPanel bigControls = new JPanel(new FlowLayout(FlowLayout.CENTER, 14, 8));
        bigControls.setBackground(Theme.BG_CARD);

        npShuffleBtn = Theme.createSecondaryButton("🔀 Casuale");
        npShuffleBtn.addActionListener(e -> engine.setShuffle(!engine.isShuffle()));

        JButton prevBtn = Theme.createSecondaryButton("⏮ Precedente");
        prevBtn.addActionListener(e -> engine.prev());

        npPlayBtn = Theme.createPrimaryButton(" ▶ Riproduci ");
        npPlayBtn.setFont(new Font("Segoe UI", Font.BOLD, 15));
        npPlayBtn.addActionListener(e -> {
            CompletableFuture.runAsync(() -> {
                PlayResult res = engine.playPause();
                SwingUtilities.invokeLater(() -> {
                    if (!res.success()) {
                        if (res.noDevice()) {
                            showToast("⚠ " + res.message(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 6);
                        } else {
                            showToast("❌ " + res.message(), new Color(60, 20, 20), Theme.ACCENT_RED, 5);
                        }
                    }
                });
            });
        });

        JButton nextBtn = Theme.createSecondaryButton("Successivo ⏭");
        nextBtn.addActionListener(e -> engine.next());

        npRepeatBtn = Theme.createSecondaryButton("🔁 Ripeti");
        npRepeatBtn.addActionListener(e -> engine.setRepeat(!engine.isRepeat()));

        bigControls.add(npShuffleBtn);
        bigControls.add(prevBtn);
        bigControls.add(npPlayBtn);
        bigControls.add(nextBtn);
        bigControls.add(npRepeatBtn);

        npWrappedBadge = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 8));
        npWrappedBadge.setBackground(new Color(28, 44, 32));
        npWrappedBadge.setBorder(BorderFactory.createLineBorder(Theme.SPOTIFY_GREEN, 1, true));
        npWrappedText = new JLabel("✨ SPOTIFY WRAPPED: In attesa di riproduzione...");
        npWrappedText.setFont(Theme.FONT_BOLD);
        npWrappedText.setForeground(Theme.SPOTIFY_GREEN);
        npWrappedBadge.add(npWrappedText);

        JPanel statCards = new JPanel(new GridLayout(1, 3, 14, 0));
        statCards.setBackground(Theme.BG_CARD);
        statCards.setBorder(new EmptyBorder(14, 0, 8, 0));

        statCompletedLabel = new JLabel("0");
        statCompletedLabel.setFont(Theme.FONT_TITLE);
        statCompletedLabel.setForeground(Theme.SPOTIFY_GREEN);
        statCards.add(createMiniStatBox("Brani Completati", statCompletedLabel, "Sessione attiva"));

        statListeningTimeLabel = new JLabel("0 min");
        statListeningTimeLabel.setFont(Theme.FONT_TITLE);
        statListeningTimeLabel.setForeground(Theme.SPOTIFY_GREEN);
        statCards.add(createMiniStatBox("Tempo di Ascolto", statListeningTimeLabel, "In tempo reale"));

        statDeviceLabel = new JLabel(engine.getConfig().getDeviceName());
        statDeviceLabel.setFont(Theme.FONT_SUBHEADING);
        statDeviceLabel.setForeground(Theme.TEXT_PRIMARY);
        statCards.add(createMiniStatBox("Dispositivo Connect", statDeviceLabel, engine.getConfig().getBitrate() + " kbps Vorbis"));

        visualizerLabel = new JLabel("░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░", SwingConstants.CENTER);
        visualizerLabel.setFont(new Font("Monospaced", Font.BOLD, 15));
        visualizerLabel.setForeground(Theme.TEXT_MUTED);
        visualizerLabel.setBorder(new EmptyBorder(10, 0, 4, 0));

        card.add(topInfo);
        card.add(seekRow);
        card.add(bigControls);
        card.add(Box.createVerticalStrut(10));
        card.add(npWrappedBadge);
        card.add(statCards);
        card.add(visualizerLabel);

        outer.add(new JScrollPane(card), BorderLayout.CENTER);
        return outer;
    }

    private JPanel createMiniStatBox(String title, JLabel valueLabel, String subtitle) {
        JPanel p = new JPanel(new GridLayout(3, 1, 0, 2));
        p.setBackground(new Color(30, 30, 30));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER_COLOR, 1, true),
                new EmptyBorder(8, 12, 8, 12)
        ));
        JLabel t = new JLabel(title);
        t.setFont(Theme.FONT_SMALL);
        t.setForeground(Theme.TEXT_SECONDARY);
        JLabel s = new JLabel(subtitle);
        s.setFont(new Font("Segoe UI", Font.PLAIN, 10));
        s.setForeground(Theme.TEXT_MUTED);

        p.add(t);
        p.add(valueLabel);
        p.add(s);
        return p;
    }

    // --- Tab 2: Playlists Panel (PROBLEMA 1 RISOLTO) ---

    private JPanel createPlaylistsPanel() {
        JPanel outer = new JPanel(new BorderLayout(14, 0));
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(14, 18, 14, 18));

        // Left Sidebar: Playlists List
        JPanel left = new JPanel(new BorderLayout(0, 8));
        left.setBackground(Theme.BG_DARK);
        left.setPreferredSize(new Dimension(300, 0));

        JPanel leftHeader = new JPanel(new BorderLayout());
        leftHeader.setBackground(Theme.BG_DARK);
        JLabel plTitle = new JLabel("Le Mie Playlist Create");
        plTitle.setFont(Theme.FONT_HEADING);
        JButton refreshBtn = Theme.createSecondaryButton("↻ Ricarica");
        refreshBtn.addActionListener(e -> reloadPlaylists());
        leftHeader.add(plTitle, BorderLayout.WEST);
        leftHeader.add(refreshBtn, BorderLayout.EAST);

        playlistFilterField = new JTextField();
        playlistFilterField.putClientProperty("JTextField.placeholderText", "Filtra tra le tue playlist...");
        playlistFilterField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { filterLocalPlaylists(); }
            public void removeUpdate(DocumentEvent e) { filterLocalPlaylists(); }
            public void changedUpdate(DocumentEvent e) { filterLocalPlaylists(); }
        });

        playlistCounterLabel = new JLabel("0 playlist");
        playlistCounterLabel.setFont(Theme.FONT_SMALL);
        playlistCounterLabel.setForeground(Theme.TEXT_SECONDARY);

        playlistJList = new JList<>(playlistListModel);
        playlistJList.setBackground(Theme.BG_CARD);
        playlistJList.setForeground(Theme.TEXT_PRIMARY);
        playlistJList.setSelectionBackground(Theme.BG_CARD_ACTIVE);
        playlistJList.setCellRenderer((list, value, index, isSelected, cellHasFocus) -> {
            JPanel p = new JPanel(new GridLayout(2, 1, 0, 2));
            p.setBackground(isSelected ? Theme.BG_CARD_ACTIVE : Theme.BG_CARD);
            p.setBorder(new EmptyBorder(6, 10, 6, 10));

            String titlePrefix = value.isCollaborative() ? "👥 " : "🎵 ";
            JLabel name = new JLabel(titlePrefix + value.name());
            name.setFont(Theme.FONT_BOLD);
            name.setForeground(isSelected ? Theme.SPOTIFY_GREEN : Theme.TEXT_PRIMARY);

            String info = value.totalTracks() + " brani";
            if (value.isCollaborative()) info += " • Collaborativa";
            JLabel tracks = new JLabel(info);
            tracks.setFont(Theme.FONT_SMALL);
            tracks.setForeground(Theme.TEXT_SECONDARY);

            p.add(name);
            p.add(tracks);
            return p;
        });

        playlistJList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                UserPlaylist pl = playlistJList.getSelectedValue();
                if (pl != null) {
                    loadPlaylistTracks(pl);
                }
            }
        });

        left.add(leftHeader, BorderLayout.NORTH);
        JPanel listWrap = new JPanel(new BorderLayout(0, 6));
        listWrap.setBackground(Theme.BG_DARK);
        listWrap.add(playlistFilterField, BorderLayout.NORTH);
        listWrap.add(new JScrollPane(playlistJList), BorderLayout.CENTER);
        listWrap.add(playlistCounterLabel, BorderLayout.SOUTH);
        left.add(listWrap, BorderLayout.CENTER);

        // Right Table: Tracks of selected playlist
        JPanel right = new JPanel(new BorderLayout(0, 10));
        right.setBackground(Theme.BG_DARK);

        JPanel rightHeader = new JPanel(new BorderLayout());
        rightHeader.setBackground(Theme.BG_DARK);
        playlistHeaderLabel = new JLabel("Seleziona una playlist dall'elenco a sinistra");
        playlistHeaderLabel.setFont(Theme.FONT_HEADING);
        JButton playAllBtn = Theme.createPrimaryButton("▶ Riproduci Playlist");
        playAllBtn.addActionListener(e -> {
            if (selectedPlaylist != null) {
                showToast("▶ Avvio riproduzione playlist: " + selectedPlaylist.name() + "...", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2);
                CompletableFuture.runAsync(() -> {
                    PlayResult res = engine.playPlaylist(selectedPlaylist.uri(), currentPlaylistTracks);
                    SwingUtilities.invokeLater(() -> {
                        if (res.success()) {
                            showToast("▶ " + res.message(), Theme.BG_CARD_ACTIVE, Theme.SPOTIFY_GREEN, 4);
                        } else if (res.noDevice()) {
                            showToast("⚠ " + res.message(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 6);
                        } else {
                            showToast("❌ " + res.message(), new Color(60, 20, 20), Theme.ACCENT_RED, 6);
                        }
                    });
                });
            }
        });
        rightHeader.add(playlistHeaderLabel, BorderLayout.WEST);
        rightHeader.add(playAllBtn, BorderLayout.EAST);

        String[] cols = {"#", "Titolo", "Artista", "Album", "Durata", "Azione"};
        playlistTracksModel = new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int row, int col) { return col == 5; }
        };
        playlistTracksTable = new JTable(playlistTracksModel);
        playlistTracksTable.setRowHeight(34);
        setupTableStyles(playlistTracksTable);

        playlistTracksTable.getColumn("Azione").setCellRenderer((table, value, isSelected, hasFocus, row, column) -> {
            String playingUri = engine.getCurrentTrack().getUri();
            boolean isThisRowPlaying = false;
            if (row >= 0 && row < currentPlaylistTracks.size() && playingUri != null && !playingUri.isBlank()) {
                isThisRowPlaying = playingUri.equalsIgnoreCase(currentPlaylistTracks.get(row).uri()) &&
                        engine.getPlaybackState() == PlaybackState.PLAYING;
            }

            if (isThisRowPlaying) {
                return Theme.createPillBadge("🔊 IN ONDA", new Color(25, 75, 40), Theme.SPOTIFY_GREEN);
            } else {
                JButton btn = Theme.createPrimaryButton("▶ Riproduci");
                btn.setPreferredSize(new Dimension(86, 26));
                btn.setFont(Theme.FONT_SMALL);
                return btn;
            }
        });

        playlistTracksTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                int row = playlistTracksTable.getSelectedRow();
                int col = playlistTracksTable.getSelectedColumn();
                if (row >= 0 && row < currentPlaylistTracks.size() && (e.getClickCount() >= 2 || col == 5)) {
                    SearchResultItem item = currentPlaylistTracks.get(row);
                    showToast("▶ Avvio riproduzione: " + item.title() + "...", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2);
                    CompletableFuture.runAsync(() -> {
                        String plUri = (selectedPlaylist != null) ? selectedPlaylist.uri() : null;
                        PlayResult res = engine.playTrackInPlaylist(item, plUri, row, currentPlaylistTracks);
                        SwingUtilities.invokeLater(() -> {
                            if (res.success()) {
                                showToast("▶ " + res.message(), Theme.BG_CARD_ACTIVE, Theme.SPOTIFY_GREEN, 4);
                            } else if (res.noDevice()) {
                                showToast("⚠ " + res.message(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 6);
                            } else {
                                showToast("❌ " + res.message(), new Color(60, 20, 20), Theme.ACCENT_RED, 6);
                            }
                        });
                    });
                }
            }
        });

        playlistStatusPanel = new JPanel(new FlowLayout(FlowLayout.CENTER));
        playlistStatusPanel.setBackground(Theme.BG_CARD);
        playlistStatusMessage = new JLabel("");
        playlistStatusMessage.setFont(Theme.FONT_BODY);
        playlistStatusPanel.add(playlistStatusMessage);
        playlistStatusPanel.setVisible(false);

        right.add(rightHeader, BorderLayout.NORTH);
        JPanel rightCenter = new JPanel(new BorderLayout());
        rightCenter.setBackground(Theme.BG_DARK);
        rightCenter.add(playlistStatusPanel, BorderLayout.NORTH);
        rightCenter.add(new JScrollPane(playlistTracksTable), BorderLayout.CENTER);
        right.add(rightCenter, BorderLayout.CENTER);

        outer.add(left, BorderLayout.WEST);
        outer.add(right, BorderLayout.CENTER);
        return outer;
    }

    private List<UserPlaylist> allFetchedPlaylists = List.of();

    private void filterLocalPlaylists() {
        String filter = playlistFilterField.getText().trim().toLowerCase();
        playlistListModel.clear();
        int count = 0;
        for (UserPlaylist p : allFetchedPlaylists) {
            if (filter.isEmpty() || p.name().toLowerCase().contains(filter)) {
                playlistListModel.addElement(p);
                count++;
            }
        }
        playlistCounterLabel.setText(count + " playlist mostrate (su " + allFetchedPlaylists.size() + " totali create da te)");
    }

    private void reloadPlaylists() {
        String token = engine.getAccessToken();
        if (token == null) {
            JOptionPane.showMessageDialog(this, "Effettua prima l'accesso con Spotify nella scheda Impostazioni.", "Accesso Richiesto", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        playlistHeaderLabel.setText("Caricamento playlist create da te in corso...");
        playlistCounterLabel.setText("Caricamento...");
        playlistStatusMessage.setText("Lettura playlist e filtraggio per owner.id in corso...");
        playlistStatusMessage.setForeground(Theme.TEXT_SECONDARY);
        playlistStatusPanel.setVisible(true);

        CompletableFuture.runAsync(() -> {
            try {
                // REQUISITO 1: Assicurati di avere l'id utente
                String userId = engine.getCurrentUserId();
                if (userId == null || userId.isBlank()) {
                    SpotifyApiClient.UserProfile prof = engine.getApiClient().fetchUserProfile(token);
                    if (prof != null) userId = prof.id();
                }

                if (userId == null || userId.isBlank()) {
                    throw new IOException("Impossibile recuperare l'ID utente da /v1/me.");
                }

                // REQUISITO 2 & 3 & 4: Paginazione completa e filtro playlist.owner.id === currentUserId
                boolean includeCollab = engine.getConfig().isIncludeCollaborativePlaylists();
                List<UserPlaylist> playlists = engine.getApiClient().fetchUserPlaylists(token, userId, includeCollab);
                this.allFetchedPlaylists = playlists;

                SwingUtilities.invokeLater(() -> {
                    playlistListModel.clear();
                    for (UserPlaylist p : playlists) playlistListModel.addElement(p);

                    // REQUISITO 5: Ricalcolo indici e contatore basato sul filtrato effettivo
                    playlistCounterLabel.setText(playlists.size() + " playlist create da te trovate");
                    playlistHeaderLabel.setText("Le tue Playlist (" + playlists.size() + " create da te)");

                    // REQUISITO 8: Gestione stato vuoto
                    if (playlists.isEmpty()) {
                        playlistStatusMessage.setText("Nessuna playlist creata da te trovata nella libreria.");
                        playlistStatusMessage.setForeground(Color.YELLOW);
                        playlistStatusPanel.setVisible(true);
                    } else {
                        playlistStatusPanel.setVisible(false);
                    }
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> {
                    playlistStatusMessage.setText("Errore API (" + ex.getStatusCode() + "): " + ex.getMessage());
                    playlistStatusMessage.setForeground(Color.RED);
                    playlistStatusPanel.setVisible(true);
                    playlistCounterLabel.setText("Errore di caricamento");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    playlistStatusMessage.setText("Errore di rete: " + ex.getMessage());
                    playlistStatusMessage.setForeground(Color.RED);
                    playlistStatusPanel.setVisible(true);
                    playlistCounterLabel.setText("Errore");
                });
            }
        });
    }

    private void loadPlaylistTracks(UserPlaylist pl) {
        this.selectedPlaylist = pl;
        playlistHeaderLabel.setText(pl.name() + " (" + pl.totalTracks() + " brani) — Caricamento contenuti...");
        playlistTracksModel.setRowCount(0);
        playlistStatusMessage.setText("Caricamento brani con GET /v1/playlists/" + pl.id() + "/items...");
        playlistStatusMessage.setForeground(Theme.TEXT_SECONDARY);
        playlistStatusPanel.setVisible(true);

        String token = engine.getAccessToken();
        if (token == null) return;

        CompletableFuture.runAsync(() -> {
            try {
                // REQUISITO 6: Usa /items endpoint moderno
                List<SearchResultItem> tracks = engine.getApiClient().fetchPlaylistTracks(token, pl.id());
                this.currentPlaylistTracks = tracks;
                SwingUtilities.invokeLater(() -> {
                    playlistTracksModel.setRowCount(0);
                    int idx = 1;
                    for (SearchResultItem t : tracks) {
                        playlistTracksModel.addRow(new Object[]{
                                idx++,
                                t.title(),
                                t.artist(),
                                t.album(),
                                Theme.formatDuration(t.durationMs() / 1000),
                                "▶ Riproduci"
                        });
                    }
                    playlistHeaderLabel.setText(pl.name() + " (" + tracks.size() + " brani)");
                    if (tracks.isEmpty()) {
                        playlistStatusMessage.setText("Questa playlist non contiene brani visualizzabili.");
                        playlistStatusMessage.setForeground(Color.YELLOW);
                        playlistStatusPanel.setVisible(true);
                    } else {
                        playlistStatusPanel.setVisible(false);
                    }
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> {
                    playlistStatusMessage.setText("Errore brani (" + ex.getStatusCode() + "): " + ex.getMessage());
                    playlistStatusMessage.setForeground(Color.RED);
                    playlistStatusPanel.setVisible(true);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    playlistStatusMessage.setText("Errore caricamento: " + ex.getMessage());
                    playlistStatusMessage.setForeground(Color.RED);
                    playlistStatusPanel.setVisible(true);
                });
            }
        });
    }

    // --- Tab 3: Search Panel (PROBLEMA 2: HTTP 400 RISOLTO, limit <= 10, paginazione, debounce, cache) ---

    private JPanel createSearchPanel() {
        JPanel outer = new JPanel(new BorderLayout(0, 12));
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel top = new JPanel(new BorderLayout(10, 0));
        top.setBackground(Theme.BG_DARK);

        searchInputField = new JTextField();
        searchInputField.setFont(Theme.FONT_HEADING);
        searchInputField.putClientProperty("JTextField.placeholderText", "Cerca titolo brano, artista, album...");

        // REQUISITO 2.c: Debounce sull'input di ricerca (380ms)
        searchDebounceTimer = new Timer(380, e -> performSearch(0));
        searchDebounceTimer.setRepeats(false);

        searchInputField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { triggerDebouncedSearch(); }
            public void removeUpdate(DocumentEvent e) { triggerDebouncedSearch(); }
            public void changedUpdate(DocumentEvent e) { triggerDebouncedSearch(); }
        });
        searchInputField.addActionListener(e -> {
            searchDebounceTimer.stop();
            performSearch(0);
        });

        JButton searchBtn = Theme.createPrimaryButton(" Cerca ");
        searchBtn.addActionListener(e -> {
            searchDebounceTimer.stop();
            performSearch(0);
        });

        top.add(searchInputField, BorderLayout.CENTER);
        top.add(searchBtn, BorderLayout.EAST);

        searchStatusLabel = new JLabel("Digita un termine per cercare (max 10 risultati per pagina conforme alle specifiche 2026).");
        searchStatusLabel.setFont(Theme.FONT_SMALL);
        searchStatusLabel.setForeground(Theme.TEXT_SECONDARY);

        JPanel headerWrap = new JPanel(new BorderLayout(0, 6));
        headerWrap.setBackground(Theme.BG_DARK);
        headerWrap.add(top, BorderLayout.NORTH);
        headerWrap.add(searchStatusLabel, BorderLayout.SOUTH);

        // Search Results Table
        String[] cols = {"#", "Titolo", "Artista", "Album", "Durata", "Azione"};
        searchResultsModel = new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int row, int col) { return col == 5; }
        };
        searchResultsTable = new JTable(searchResultsModel);
        searchResultsTable.setRowHeight(34);
        setupTableStyles(searchResultsTable);

        searchResultsTable.getColumn("Azione").setCellRenderer((table, value, isSelected, hasFocus, row, column) -> {
            String playingUri = engine.getCurrentTrack().getUri();
            boolean isThisRowPlaying = false;
            if (row >= 0 && row < currentSearchResults.size() && playingUri != null && !playingUri.isBlank()) {
                isThisRowPlaying = playingUri.equalsIgnoreCase(currentSearchResults.get(row).uri()) &&
                        engine.getPlaybackState() == PlaybackState.PLAYING;
            }

            if (isThisRowPlaying) {
                return Theme.createPillBadge("🔊 IN ONDA", new Color(25, 75, 40), Theme.SPOTIFY_GREEN);
            } else {
                JButton btn = Theme.createPrimaryButton("▶ Riproduci");
                btn.setPreferredSize(new Dimension(86, 26));
                btn.setFont(Theme.FONT_SMALL);
                return btn;
            }
        });

        searchResultsTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                int row = searchResultsTable.getSelectedRow();
                int col = searchResultsTable.getSelectedColumn();
                if (row >= 0 && row < currentSearchResults.size() && (e.getClickCount() >= 2 || col == 5)) {
                    SearchResultItem item = currentSearchResults.get(row);
                    showToast("▶ Avvio riproduzione: " + item.title() + "...", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2);
                    CompletableFuture.runAsync(() -> {
                        PlayResult res = engine.playTrack(item);
                        SwingUtilities.invokeLater(() -> {
                            if (res.success()) {
                                showToast("▶ " + res.message(), Theme.BG_CARD_ACTIVE, Theme.SPOTIFY_GREEN, 4);
                            } else if (res.noDevice()) {
                                showToast("⚠ " + res.message(), Theme.BG_ELEVATED, Theme.ACCENT_AMBER, 6);
                            } else {
                                showToast("❌ " + res.message(), new Color(60, 20, 20), Theme.ACCENT_RED, 6);
                            }
                        });
                    });
                }
            }
        });

        // Controlli di paginazione (Next/Prev 10 brani)
        JPanel paginationBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 6));
        paginationBar.setBackground(Theme.BG_DARK);

        searchPrevBtn = Theme.createSecondaryButton("◀ Pagina Precedente");
        searchPrevBtn.setEnabled(false);
        searchPrevBtn.addActionListener(e -> {
            if (currentSearchOffset >= 10) {
                performSearch(currentSearchOffset - 10);
            }
        });

        searchPageLabel = new JLabel("Pagina 1");
        searchPageLabel.setFont(Theme.FONT_BOLD);
        searchPageLabel.setForeground(Theme.TEXT_SECONDARY);

        searchNextBtn = Theme.createSecondaryButton("Pagina Successiva ▶");
        searchNextBtn.setEnabled(false);
        searchNextBtn.addActionListener(e -> {
            if (currentSearchOffset + 10 < totalSearchResults) {
                performSearch(currentSearchOffset + 10);
            }
        });

        paginationBar.add(searchPrevBtn);
        paginationBar.add(searchPageLabel);
        paginationBar.add(searchNextBtn);

        outer.add(headerWrap, BorderLayout.NORTH);
        outer.add(new JScrollPane(searchResultsTable), BorderLayout.CENTER);
        outer.add(paginationBar, BorderLayout.SOUTH);
        return outer;
    }

    private void triggerDebouncedSearch() {
        String text = searchInputField.getText().trim();
        if (text.isBlank()) {
            searchResultsModel.setRowCount(0);
            searchStatusLabel.setText("Digita per cercare.");
            searchPrevBtn.setEnabled(false);
            searchNextBtn.setEnabled(false);
            return;
        }
        searchDebounceTimer.restart();
    }

    private void performSearch(int offset) {
        String query = searchInputField.getText().trim();
        if (query.isBlank()) return;

        String token = engine.getAccessToken();
        if (token == null) {
            searchStatusLabel.setText("Accesso Spotify mancante. Effettua il login in Impostazioni.");
            searchStatusLabel.setForeground(Color.RED);
            return;
        }

        this.lastExecutedSearchQuery = query;
        this.currentSearchOffset = Math.max(0, offset);

        searchStatusLabel.setText("Ricerca di \"" + query + "\" (offset=" + currentSearchOffset + ", limit=10)...");
        searchStatusLabel.setForeground(Theme.TEXT_SECONDARY);

        CompletableFuture.runAsync(() -> {
            try {
                // REQUISITI 2.a & 2.b: limit <= 10 e offset sicuro
                SpotifyApiClient.SearchResultPage page = engine.getApiClient().search(token, query, currentSearchOffset, 10);
                this.currentSearchResults = page.items();
                this.totalSearchResults = page.total();

                SwingUtilities.invokeLater(() -> {
                    searchResultsModel.setRowCount(0);
                    int idx = currentSearchOffset + 1;
                    for (SearchResultItem item : page.items()) {
                        searchResultsModel.addRow(new Object[]{
                                idx++,
                                item.title(),
                                item.artist(),
                                item.album(),
                                Theme.formatDuration(item.durationMs() / 1000),
                                "▶ Riproduci"
                        });
                    }

                    int currentPage = (currentSearchOffset / 10) + 1;
                    int maxPage = (int) Math.ceil((double) totalSearchResults / 10.0);
                    if (maxPage == 0) maxPage = 1;

                    searchPageLabel.setText("Pagina " + currentPage + " di " + maxPage + " (Totale: " + totalSearchResults + " brani)");
                    searchPrevBtn.setEnabled(currentSearchOffset >= 10);
                    searchNextBtn.setEnabled(currentSearchOffset + 10 < totalSearchResults);

                    if (page.items().isEmpty()) {
                        searchStatusLabel.setText("Nessun brano trovato per \"" + query + "\".");
                        searchStatusLabel.setForeground(Color.YELLOW);
                    } else {
                        searchStatusLabel.setText("Trovati " + totalSearchResults + " brani per \"" + query + "\". Visualizzazione 10 risultati.");
                        searchStatusLabel.setForeground(Theme.SPOTIFY_GREEN);
                    }
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> {
                    // REQUISITO 3: Gestione centralizzata e messaggio chiaro
                    searchStatusLabel.setText("Errore (" + ex.getStatusCode() + "): " + ex.getMessage());
                    searchStatusLabel.setForeground(Color.RED);
                    searchPrevBtn.setEnabled(false);
                    searchNextBtn.setEnabled(false);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    searchStatusLabel.setText("Errore di rete: " + ex.getMessage());
                    searchStatusLabel.setForeground(Color.RED);
                });
            }
        });
    }

    // --- Tab 4: Spotify Wrapped Panel ---

    private JPanel createWrappedPanel() {
        JPanel outer = new JPanel(new BorderLayout(0, 14));
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel metrics = new JPanel(new GridLayout(1, 3, 14, 0));
        metrics.setBackground(Theme.BG_DARK);

        wrappedMinutesCard = new JLabel("0 min");
        wrappedMinutesCard.setFont(Theme.FONT_TITLE);
        wrappedMinutesCard.setForeground(Theme.SPOTIFY_GREEN);
        metrics.add(createMiniStatBox("Minuti di Ascolto", wrappedMinutesCard, "Totale registrato su disco"));

        wrappedCompletedCard = new JLabel("0");
        wrappedCompletedCard.setFont(Theme.FONT_TITLE);
        wrappedCompletedCard.setForeground(Color.CYAN);
        metrics.add(createMiniStatBox("Brani Convalidati Wrapped", wrappedCompletedCard, "Ascolti >= 30 secondi"));

        wrappedStreakCard = new JLabel("0 giorni");
        wrappedStreakCard.setFont(Theme.FONT_TITLE);
        wrappedStreakCard.setForeground(Color.YELLOW);
        metrics.add(createMiniStatBox("Streak Giornaliero", wrappedStreakCard, "Attività consecutiva"));

        JPanel split = new JPanel(new GridLayout(1, 2, 14, 0));
        split.setBackground(Theme.BG_DARK);
        split.setPreferredSize(new Dimension(0, 200));

        topArtistsModel = new DefaultTableModel(new String[]{"#", "Artista", "Ascolti", "Minuti"}, 0);
        JTable topArtistsTable = new JTable(topArtistsModel);
        setupTableStyles(topArtistsTable);
        JPanel artistsPanel = new JPanel(new BorderLayout(0, 6));
        artistsPanel.setBackground(Theme.BG_CARD);
        artistsPanel.setBorder(new EmptyBorder(8, 8, 8, 8));
        JLabel artTitle = new JLabel("Top 5 Artisti (Previsione Wrapped)");
        artTitle.setFont(Theme.FONT_BOLD);
        artTitle.setForeground(Theme.SPOTIFY_GREEN);
        artistsPanel.add(artTitle, BorderLayout.NORTH);
        artistsPanel.add(new JScrollPane(topArtistsTable), BorderLayout.CENTER);

        topTracksModel = new DefaultTableModel(new String[]{"#", "Brano", "Ascolti", "Minuti"}, 0);
        JTable topTracksTable = new JTable(topTracksModel);
        setupTableStyles(topTracksTable);
        JPanel tracksPanel = new JPanel(new BorderLayout(0, 6));
        tracksPanel.setBackground(Theme.BG_CARD);
        tracksPanel.setBorder(new EmptyBorder(8, 8, 8, 8));
        JLabel trkTitle = new JLabel("Top 5 Brani (Previsione Wrapped)");
        trkTitle.setFont(Theme.FONT_BOLD);
        trkTitle.setForeground(Color.CYAN);
        tracksPanel.add(trkTitle, BorderLayout.NORTH);
        tracksPanel.add(new JScrollPane(topTracksTable), BorderLayout.CENTER);

        split.add(artistsPanel);
        split.add(tracksPanel);

        recentHistoryModel = new DefaultTableModel(new String[]{"Orario", "Brano", "Artista", "Ascolto", "Stato Spotify Wrapped"}, 0);
        JTable recentHistoryTable = new JTable(recentHistoryModel);
        setupTableStyles(recentHistoryTable);

        JPanel historyPanel = new JPanel(new BorderLayout(0, 6));
        historyPanel.setBackground(Theme.BG_CARD);
        historyPanel.setBorder(new EmptyBorder(8, 8, 8, 8));
        JLabel histTitle = new JLabel("Cronologia Recente & Audit Sincronizzazione Wrapped");
        histTitle.setFont(Theme.FONT_BOLD);
        historyPanel.add(histTitle, BorderLayout.NORTH);
        historyPanel.add(new JScrollPane(recentHistoryTable), BorderLayout.CENTER);

        JPanel centerWrap = new JPanel(new BorderLayout(0, 12));
        centerWrap.setBackground(Theme.BG_DARK);
        centerWrap.add(split, BorderLayout.NORTH);
        centerWrap.add(historyPanel, BorderLayout.CENTER);

        outer.add(metrics, BorderLayout.NORTH);
        outer.add(centerWrap, BorderLayout.CENTER);
        return outer;
    }

    private void refreshWrappedTab() {
        WrappedTracker tr = engine.getTracker();
        long mins = tr.getStats().totalListeningSeconds / 60;
        wrappedMinutesCard.setText(mins + " min (" + String.format("%.1f", mins / 60.0) + " ore)");
        wrappedCompletedCard.setText(tr.getStats().totalTracksCompleted + " brani");
        wrappedStreakCard.setText(tr.getStats().streakDays + " giorni");

        topArtistsModel.setRowCount(0);
        List<WrappedTracker.LeaderEntry> artists = tr.topArtists(5);
        int r = 1;
        for (WrappedTracker.LeaderEntry a : artists) {
            topArtistsModel.addRow(new Object[]{r++, a.name(), a.count() + " plays", (a.durationSecs() / 60) + "m"});
        }

        topTracksModel.setRowCount(0);
        List<WrappedTracker.LeaderEntry> tracks = tr.topTracks(5);
        r = 1;
        for (WrappedTracker.LeaderEntry t : tracks) {
            topTracksModel.addRow(new Object[]{r++, t.name(), t.count() + " plays", (t.durationSecs() / 60) + "m"});
        }

        recentHistoryModel.setRowCount(0);
        for (PlayedTrackEntry entry : tr.getStats().recentHistory) {
            String dur = Theme.formatDuration(entry.playedSeconds()) + " / " + Theme.formatDuration(entry.totalSeconds());
            String qual = entry.qualifiedForWrapped() ? "✓ CONTEGGIATO WRAPPED" : "✗ SCARTATO (<30s)";
            recentHistoryModel.addRow(new Object[]{entry.timestamp(), entry.title(), entry.artist(), dur, qual});
        }
    }

    // --- Tab 5: Devices & Connect Diagnostics Panel (PROBLEMA 3 RISOLTO) ---

    private JPanel createDevicesAndDiagnosticsPanel() {
        JPanel outer = new JPanel(new BorderLayout(0, 14));
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(16, 20, 16, 20));

        // Top Section: Explanation & Action Cards
        JPanel topBox = Theme.createCardPanel();
        topBox.setLayout(new BoxLayout(topBox, BoxLayout.Y_AXIS));

        JLabel title = new JLabel("Diagnostica Spotify Connect & Player Nativo librespot-java");
        title.setFont(Theme.FONT_HEADING);
        title.setForeground(Theme.SPOTIFY_GREEN);

        JLabel info = new JLabel("<html><b>Player Audio Nativo Integrato:</b> SpotLite esegue il backend <b>librespot-java</b> in background: decodifica audio OGG Vorbis a 320 kbps (Shannon cipher) direttamente tramite Java Sound senza bisogno del browser o di Spotify Desktop. È inoltre disponibile il bridge Web Playback SDK come fallback.</html>");
        info.setFont(Theme.FONT_BODY);

        // Native Engine Card
        JPanel nativeCard = Theme.createCardPanel();
        nativeCard.setLayout(new BorderLayout(10, 8));
        nativeCard.setBackground(new Color(24, 32, 26));
        nativeCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(36, 110, 58), 1, true),
                new EmptyBorder(10, 12, 10, 12)
        ));

        JPanel nativeHeader = new JPanel(new BorderLayout(6, 4));
        nativeHeader.setOpaque(false);
        JLabel nativeHeaderTitle = new JLabel("🔊 Engine Nativo di Riproduzione: librespot-java (OGG Vorbis 320 kbps)");
        nativeHeaderTitle.setFont(Theme.FONT_BOLD);
        nativeHeaderTitle.setForeground(Theme.SPOTIFY_GREEN);
        JLabel nativeSub = new JLabel("<html>Ricevitore Spotify Connect Zeroconf attivo in locale. Decodifica Shannon/Vorbis ed emette su altoparlanti locali via Java Sound (<code>SourceDataLine</code>). Compatibile al 100% con il pattern per porting Android (<code>android.media.AudioTrack</code>).</html>");
        nativeSub.setFont(Theme.FONT_SMALL);
        nativeSub.setForeground(Theme.TEXT_SECONDARY);
        nativeHeader.add(nativeHeaderTitle, BorderLayout.NORTH);
        nativeHeader.add(nativeSub, BorderLayout.SOUTH);

        JPanel nativeActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        nativeActions.setOpaque(false);

        var le = engine.getLibrespotEngine();
        boolean running = le != null && le.isRunning();
        nativeStatusLabel = new JLabel(running ? "🟢 ATTIVO (" + le.getDeviceName() + ")" : "⚪ Inizializzazione...");
        nativeStatusLabel.setFont(Theme.FONT_BOLD);
        nativeStatusLabel.setForeground(running ? Theme.SPOTIFY_GREEN : Theme.ACCENT_AMBER);

        JButton restartNativeBtn = Theme.createSecondaryButton("🔄 Riavvia Engine Nativo");
        restartNativeBtn.addActionListener(e -> {
            if (le != null) {
                showToast("Riavvio engine nativo librespot in corso...", Theme.BG_ELEVATED, Theme.TEXT_PRIMARY, 2);
                CompletableFuture.runAsync(() -> {
                    le.restart();
                    SwingUtilities.invokeLater(() -> {
                        showToast("✔ Engine nativo riavviato!", Theme.BG_CARD_ACTIVE, Theme.SPOTIFY_GREEN, 3);
                        refreshDevicesTab();
                    });
                });
            }
        });

        JButton viewNativeLogsBtn = Theme.createSecondaryButton("📋 Log Ricevitore");
        viewNativeLogsBtn.addActionListener(e -> showNativeLogsDialog());

        nativeActions.add(nativeStatusLabel);
        nativeActions.add(restartNativeBtn);
        nativeActions.add(viewNativeLogsBtn);

        nativeCard.add(nativeHeader, BorderLayout.CENTER);
        nativeCard.add(nativeActions, BorderLayout.SOUTH);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        btnRow.setBackground(Theme.BG_CARD);

        JButton refreshDevsBtn = Theme.createPrimaryButton("↻ Aggiorna Dispositivi");
        refreshDevsBtn.addActionListener(e -> refreshDevicesTab());

        JButton launchWebPlayerBtn = Theme.createSecondaryButton("🌐 Fallback Web Connect Player");
        launchWebPlayerBtn.addActionListener(e -> {
            try {
                Desktop.getDesktop().browse(URI.create("http://127.0.0.1:5588/player"));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "Impossibile aprire il browser: " + ex.getMessage());
            }
        });

        activeDeviceLabel = new JLabel("Dispositivo Attivo: Nessuno");
        activeDeviceLabel.setFont(Theme.FONT_BOLD);
        activeDeviceLabel.setForeground(Theme.SPOTIFY_GREEN);

        btnRow.add(refreshDevsBtn);
        btnRow.add(launchWebPlayerBtn);
        btnRow.add(activeDeviceLabel);

        topBox.add(title);
        topBox.add(Box.createVerticalStrut(6));
        topBox.add(info);
        topBox.add(Box.createVerticalStrut(10));
        topBox.add(nativeCard);
        topBox.add(Box.createVerticalStrut(10));
        topBox.add(btnRow);

        // Center Split: Devices List + Diagnostic Logs
        JPanel split = new JPanel(new GridLayout(2, 1, 0, 12));
        split.setBackground(Theme.BG_DARK);

        // Devices Table
        String[] devCols = {"Nome Dispositivo", "ID Dispositivo", "Tipo", "Stato", "Volume", "Azione"};
        devicesTableModel = new DefaultTableModel(devCols, 0) {
            @Override public boolean isCellEditable(int row, int col) { return col == 5; }
        };
        devicesTable = new JTable(devicesTableModel);
        devicesTable.setRowHeight(32);
        setupTableStyles(devicesTable);

        devicesTable.getColumn("Azione").setCellRenderer((table, value, isSelected, hasFocus, row, column) -> {
            JButton b = Theme.createPrimaryButton("Trasferisci qui");
            b.setPreferredSize(new Dimension(110, 24));
            return b;
        });

        devicesTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                int row = devicesTable.getSelectedRow();
                List<SpotifyDevice> devs = engine.getAvailableDevices();
                if (row >= 0 && row < devs.size()) {
                    SpotifyDevice dev = devs.get(row);
                    boolean ok = engine.transferPlayback(dev.id());
                    if (ok) {
                        JOptionPane.showMessageDialog(SpotLiteGuiApp.this, "Riproduzione trasferita con successo su " + dev.name() + "!");
                        refreshDevicesTab();
                    }
                }
            }
        });

        JPanel devWrap = new JPanel(new BorderLayout(0, 6));
        devWrap.setBackground(Theme.BG_CARD);
        devWrap.setBorder(new EmptyBorder(8, 8, 8, 8));
        JLabel devTitle = new JLabel("Dispositivi Spotify Connect Rilevati (GET /v1/me/player/devices)");
        devTitle.setFont(Theme.FONT_BOLD);
        devWrap.add(devTitle, BorderLayout.NORTH);
        devWrap.add(new JScrollPane(devicesTable), BorderLayout.CENTER);

        // Diagnostic Logs Table
        String[] logCols = {"Orario", "Metodo", "Endpoint / URL", "Stato HTTP", "Dettaglio / Esito"};
        logsTableModel = new DefaultTableModel(logCols, 0);
        logsTable = new JTable(logsTableModel);
        logsTable.setRowHeight(26);
        setupTableStyles(logsTable);

        JPanel logWrap = new JPanel(new BorderLayout(0, 6));
        logWrap.setBackground(Theme.BG_CARD);
        logWrap.setBorder(new EmptyBorder(8, 8, 8, 8));
        JLabel logTitle = new JLabel("Log Diagnostico Chiamate Spotify API in Tempo Reale");
        logTitle.setFont(Theme.FONT_BOLD);
        logWrap.add(logTitle, BorderLayout.NORTH);
        logWrap.add(new JScrollPane(logsTable), BorderLayout.CENTER);

        JPanel logFooter = new JPanel(new BorderLayout(8, 0));
        logFooter.setBackground(Theme.BG_CARD);
        String logFilePath = System.getProperty("spotlite.log.dir", "logs") + File.separator + "spotlite-requests.log";
        JLabel logPathLabel = new JLabel("Log4j Requests File: " + logFilePath);
        logPathLabel.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        logPathLabel.setForeground(Theme.TEXT_MUTED);
        JButton openLogDirBtn = Theme.createSecondaryButton("Apri Cartella Log");
        openLogDirBtn.addActionListener(e -> {
            try {
                Desktop.getDesktop().open(new File(System.getProperty("spotlite.log.dir", "logs")));
            } catch (Exception ex) {
                showToast("Impossibile aprire cartella log: " + ex.getMessage(), new Color(60, 20, 20), Theme.ACCENT_RED, 4);
            }
        });
        logFooter.add(logPathLabel, BorderLayout.CENTER);
        logFooter.add(openLogDirBtn, BorderLayout.EAST);
        logWrap.add(logFooter, BorderLayout.SOUTH);

        split.add(devWrap);
        split.add(logWrap);

        outer.add(topBox, BorderLayout.NORTH);
        outer.add(split, BorderLayout.CENTER);
        return outer;
    }

    private void refreshDevicesTab() {
        List<SpotifyDevice> devs = engine.getAvailableDevices();
        devicesTableModel.setRowCount(0);
        String active = "Nessuno";
        for (SpotifyDevice d : devs) {
            String st = d.isActive() ? "● ATTIVO" : "Inattivo";
            devicesTableModel.addRow(new Object[]{
                    d.name(),
                    d.id(),
                    d.type(),
                    st,
                    d.volumePercent() + "%",
                    "Trasferisci qui"
            });
            if (d.isActive()) active = d.name() + " (" + d.id() + ")";
        }
        activeDeviceLabel.setText("Dispositivo Attivo: " + active);

        // Update native librespot status label
        var le = engine.getLibrespotEngine();
        if (nativeStatusLabel != null && le != null) {
            if (le.isRunning()) {
                String portInfo = le.getZeroconfPort() > 0 ? " [Porta Zeroconf: " + le.getZeroconfPort() + "]" : "";
                nativeStatusLabel.setText("🟢 ATTIVO (" + le.getDeviceName() + ")" + portInfo);
                nativeStatusLabel.setForeground(Theme.SPOTIFY_GREEN);
            } else {
                nativeStatusLabel.setText("🔴 ARRESTATO / Non in esecuzione");
                nativeStatusLabel.setForeground(Theme.ACCENT_AMBER);
            }
        }

        // Update logs table
        logsTableModel.setRowCount(0);
        List<SpotifyApiClient.ApiLogEntry> logs = engine.getApiClient().getDiagnosticLogs();
        for (SpotifyApiClient.ApiLogEntry l : logs) {
            String time = l.timestamp().toString().substring(11, 19);
            logsTableModel.addRow(new Object[]{time, l.method(), l.url(), l.statusCode(), l.details()});
        }
    }

    private void showNativeLogsDialog() {
        JDialog dlg = new JDialog(this, "Log Ricevitore Nativo librespot-java", true);
        dlg.setSize(750, 420);
        dlg.setLocationRelativeTo(this);
        JPanel p = new JPanel(new BorderLayout(8, 8));
        p.setBackground(Theme.BG_DARK);
        p.setBorder(new EmptyBorder(12, 12, 12, 12));

        JTextArea ta = new JTextArea();
        ta.setBackground(Theme.BG_CARD);
        ta.setForeground(Theme.TEXT_PRIMARY);
        ta.setFont(new Font("Consolas", Font.PLAIN, 12));
        ta.setEditable(false);

        var le = engine.getLibrespotEngine();
        if (le != null) {
            StringBuilder sb = new StringBuilder();
            List<String> logs = le.getRecentLogs();
            for (String l : logs) {
                sb.append(l).append("\n");
            }
            ta.setText(sb.toString().isBlank() ? "(Nessun log recente registrato)" : sb.toString());
        }

        JButton closeBtn = Theme.createPrimaryButton("Chiudi");
        closeBtn.addActionListener(e -> dlg.dispose());

        JLabel header = new JLabel("Output streaming e handshaking librespot-java in tempo reale:");
        header.setFont(Theme.FONT_BOLD);
        header.setForeground(Theme.SPOTIFY_GREEN);

        p.add(header, BorderLayout.NORTH);
        p.add(new JScrollPane(ta), BorderLayout.CENTER);
        p.add(closeBtn, BorderLayout.SOUTH);
        dlg.setContentPane(p);
        dlg.setVisible(true);
    }

    // --- Tab 6: Settings Panel ---

    private JPanel createSettingsPanel() {
        JPanel outer = new JPanel(new BorderLayout());
        outer.setBackground(Theme.BG_DARK);
        outer.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel form = Theme.createCardPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));

        JLabel accTitle = new JLabel("Account Spotify");
        accTitle.setFont(Theme.FONT_HEADING);
        accTitle.setForeground(Theme.TEXT_PRIMARY);

        settingsAccountStatus = new JLabel("Stato: In attesa di login...");
        settingsAccountStatus.setFont(Theme.FONT_BODY);

        settingsUserIdLabel = new JLabel("User ID Spotify: Sconosciuto");
        settingsUserIdLabel.setFont(Theme.FONT_SMALL);
        settingsUserIdLabel.setForeground(Theme.TEXT_MUTED);

        JPanel accBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        accBtns.setBackground(Theme.BG_CARD);
        settingsLoginBtn = Theme.createPrimaryButton("Accedi con Spotify (OAuth Browser)");
        settingsLoginBtn.addActionListener(e -> engine.startOAuthLogin());

        settingsDisconnectBtn = Theme.createSecondaryButton("Disconnetti");
        settingsDisconnectBtn.setForeground(new Color(255, 120, 120));
        settingsDisconnectBtn.addActionListener(e -> engine.disconnect());

        accBtns.add(settingsLoginBtn);
        accBtns.add(settingsDisconnectBtn);

        // Developer Client ID (Risoluzione 429)
        JLabel devTitle = new JLabel("Client ID Sviluppatore Spotify (Risoluzione 429 Too Many Requests)");
        devTitle.setFont(Theme.FONT_HEADING);
        JLabel devDesc = new JLabel("<html>Se Spotify restituisce l'errore 429 (limite di quota condivisa raggiunto), inserisci il tuo Client ID creato su <b>developer.spotify.com</b> con Redirect URI <code>http://127.0.0.1:5588/login</code>:</html>");
        devDesc.setFont(Theme.FONT_SMALL);
        devDesc.setForeground(Theme.TEXT_SECONDARY);

        settingsClientIdField = new JTextField(engine.getConfig().getClientId() != null ? engine.getConfig().getClientId() : "");
        settingsClientIdField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));

        // Opzioni Playlist (PROBLEMA 1, Requisito 4)
        JLabel plConfigTitle = new JLabel("Opzioni Libreria & Playlist:");
        plConfigTitle.setFont(Theme.FONT_BOLD);
        settingsCollabCheckbox = new JCheckBox("Includi playlist collaborative create da altri utenti (default: escluse)");
        settingsCollabCheckbox.setFont(Theme.FONT_BODY);
        settingsCollabCheckbox.setForeground(Theme.TEXT_PRIMARY);
        settingsCollabCheckbox.setBackground(Theme.BG_CARD);
        settingsCollabCheckbox.setSelected(engine.getConfig().isIncludeCollaborativePlaylists());

        // Device Name & Bitrate
        JLabel devNameTitle = new JLabel("Nome Dispositivo Spotify Connect:");
        devNameTitle.setFont(Theme.FONT_BOLD);
        settingsDeviceNameField = new JTextField(engine.getConfig().getDeviceName());
        settingsDeviceNameField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));

        JLabel bitrateTitle = new JLabel("Qualità Audio (kbps Vorbis):");
        bitrateTitle.setFont(Theme.FONT_BOLD);
        settingsBitrateCombo = new JComboBox<>(new String[]{"96", "160", "320"});
        settingsBitrateCombo.setSelectedItem(engine.getConfig().getBitrate());
        settingsBitrateCombo.setMaximumSize(new Dimension(200, 32));

        // Info Architettura Audio Nativo & Porting Android
        JLabel nativeAudioTitle = new JLabel("Architettura di Riproduzione Audio & Android:");
        nativeAudioTitle.setFont(Theme.FONT_BOLD);
        JLabel nativeAudioDesc = new JLabel("<html>SpotLite integra <b>librespot-java</b> con decodifica audio OGG Vorbis a 320 kbps (PCM via Shannon cipher su Java Sound).<br/>"
                + "<b>Porting su Android:</b> Questa architettura è pronta al 100% per Android: la logica di ricezione Spotify Connect e autenticazione Zeroconf rimane invariata, mentre l'uscita audio locale viene reindirizzata da <code>javax.sound.sampled.SourceDataLine</code> ad <code>android.media.AudioTrack</code> all'interno di un <i>Android Foreground Service</i>.</html>");
        nativeAudioDesc.setFont(Theme.FONT_SMALL);
        nativeAudioDesc.setForeground(Theme.TEXT_SECONDARY);

        JButton saveBtn = Theme.createPrimaryButton("Salva Impostazioni");
        saveBtn.addActionListener(e -> {
            AppConfig c = engine.getConfig().copy();
            String cid = settingsClientIdField.getText().trim();
            c.setClientId(cid.isBlank() ? null : cid);
            c.setDeviceName(settingsDeviceNameField.getText().trim());
            c.setBitrate((String) settingsBitrateCombo.getSelectedItem());
            c.setIncludeCollaborativePlaylists(settingsCollabCheckbox.isSelected());
            engine.updateConfig(c);
            settingsSavedNotice.setText("✓ Impostazioni salvate con successo!");
            reloadPlaylists();
        });

        settingsSavedNotice = new JLabel("");
        settingsSavedNotice.setFont(Theme.FONT_BOLD);
        settingsSavedNotice.setForeground(Theme.SPOTIFY_GREEN);

        form.add(accTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(settingsAccountStatus);
        form.add(settingsUserIdLabel);
        form.add(accBtns);
        form.add(Box.createVerticalStrut(16));
        form.add(plConfigTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(settingsCollabCheckbox);
        form.add(Box.createVerticalStrut(16));
        form.add(devTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(devDesc);
        form.add(Box.createVerticalStrut(8));
        form.add(settingsClientIdField);
        form.add(Box.createVerticalStrut(14));
        form.add(devNameTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(settingsDeviceNameField);
        form.add(Box.createVerticalStrut(14));
        form.add(bitrateTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(settingsBitrateCombo);
        form.add(Box.createVerticalStrut(16));
        form.add(nativeAudioTitle);
        form.add(Box.createVerticalStrut(4));
        form.add(nativeAudioDesc);
        form.add(Box.createVerticalStrut(18));
        form.add(saveBtn);
        form.add(Box.createVerticalStrut(6));
        form.add(settingsSavedNotice);

        outer.add(new JScrollPane(form), BorderLayout.CENTER);
        return outer;
    }

    private void setupTableStyles(JTable table) {
        table.setBackground(Theme.BG_CARD);
        table.setForeground(Theme.TEXT_PRIMARY);
        table.setGridColor(new Color(32, 32, 32));
        table.setSelectionBackground(Theme.BG_CARD_ACTIVE);
        table.setSelectionForeground(Theme.TEXT_PRIMARY);
        table.setShowHorizontalLines(true);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));

        table.getTableHeader().setBackground(new Color(24, 24, 24));
        table.getTableHeader().setForeground(Theme.TEXT_SECONDARY);
        table.getTableHeader().setFont(Theme.FONT_BOLD);
        table.getTableHeader().setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER_COLOR));
        table.setFont(Theme.FONT_BODY);

        DefaultTableCellRenderer defaultRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                if (isSelected) {
                    c.setBackground(Theme.BG_CARD_ACTIVE);
                    c.setForeground(Theme.TEXT_PRIMARY);
                } else {
                    c.setBackground(row % 2 == 0 ? Theme.BG_CARD : new Color(28, 28, 28));
                    c.setForeground(Theme.TEXT_PRIMARY);
                }
                setBorder(new EmptyBorder(0, 8, 0, 8));
                return c;
            }
        };
        table.setDefaultRenderer(Object.class, defaultRenderer);

        DefaultTableCellRenderer centerRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(tbl, value, isSelected, hasFocus, row, column);
                setHorizontalAlignment(JLabel.CENTER);
                if (isSelected) {
                    c.setBackground(Theme.BG_CARD_ACTIVE);
                    c.setForeground(Theme.TEXT_PRIMARY);
                } else {
                    c.setBackground(row % 2 == 0 ? Theme.BG_CARD : new Color(28, 28, 28));
                    c.setForeground(Theme.TEXT_MUTED);
                }
                return c;
            }
        };

        if (table.getColumnModel().getColumnCount() > 0) {
            table.getColumnModel().getColumn(0).setCellRenderer(centerRenderer);
            table.getColumnModel().getColumn(0).setMaxWidth(48);
            table.getColumnModel().getColumn(0).setPreferredWidth(48);
        }
    }

    // --- Aggiornamenti UI da Engine ---

    @Override
    public void onStateUpdated() {
        SwingUtilities.invokeLater(this::updateFromEngine);
    }

    private void updateFromEngine() {
        ramLabel.setText(String.format("RAM: %.1f MB", engine.getMonitor().getRamMb()));
        cpuLabel.setText(String.format("CPU: %.1f%%", engine.getMonitor().getCpuPct()));

        ConnectionStatus st = engine.getConnectionStatus();
        statusBadge.setText(st.displayText());
        if (st instanceof ConnectionStatus.Connected) {
            statusBadge.setBackground(new Color(20, 80, 40));
            statusBadge.setForeground(new Color(100, 255, 140));
            settingsAccountStatus.setText("● Connesso come: " + ((ConnectionStatus.Connected) st).user());
            settingsAccountStatus.setForeground(Theme.SPOTIFY_GREEN);
            settingsUserIdLabel.setText("User ID Spotify: " + engine.getCurrentUserId());
            settingsLoginBtn.setEnabled(false);
            settingsDisconnectBtn.setEnabled(true);
        } else if (st instanceof ConnectionStatus.Connecting) {
            statusBadge.setBackground(new Color(80, 70, 20));
            statusBadge.setForeground(new Color(255, 230, 120));
            settingsAccountStatus.setText("◌ " + st.displayText());
            settingsAccountStatus.setForeground(Color.YELLOW);
        } else if (st instanceof ConnectionStatus.Error) {
            statusBadge.setBackground(new Color(80, 20, 20));
            statusBadge.setForeground(new Color(255, 140, 140));
            settingsAccountStatus.setText("⚠ " + st.displayText());
            settingsAccountStatus.setForeground(Color.RED);
            settingsLoginBtn.setEnabled(true);
            settingsDisconnectBtn.setEnabled(false);
        } else {
            statusBadge.setBackground(new Color(40, 40, 40));
            statusBadge.setForeground(Theme.TEXT_SECONDARY);
            settingsAccountStatus.setText("○ Disconnesso");
            settingsAccountStatus.setForeground(Theme.TEXT_SECONDARY);
            settingsUserIdLabel.setText("User ID Spotify: Sconosciuto");
            settingsLoginBtn.setEnabled(true);
            settingsDisconnectBtn.setEnabled(false);
        }

        TrackInfo track = engine.getCurrentTrack();
        boolean isPlaying = engine.getPlaybackState() == PlaybackState.PLAYING;
        String playSymbol = isPlaying ? "⏸" : "▶";
        bottomPlayBtn.setText(playSymbol);
        npPlayBtn.setText(isPlaying ? " ⏸ Pausa " : " ▶ Riproduci ");

        bottomShuffleBtn.setForeground(engine.isShuffle() ? Theme.SPOTIFY_GREEN : Theme.TEXT_MUTED);
        npShuffleBtn.setForeground(engine.isShuffle() ? Theme.SPOTIFY_GREEN : Theme.TEXT_PRIMARY);
        bottomRepeatBtn.setForeground(engine.isRepeat() ? Theme.SPOTIFY_GREEN : Theme.TEXT_MUTED);
        npRepeatBtn.setForeground(engine.isRepeat() ? Theme.SPOTIFY_GREEN : Theme.TEXT_PRIMARY);

        bottomTitleLabel.setText(track.getTitle().isBlank() ? "Nessun brano" : track.getTitle());
        bottomArtistLabel.setText(track.getArtist());
        npTitleLabel.setText(track.getTitle().isBlank() ? "Nessun brano in streaming" : track.getTitle());
        npArtistLabel.setText(track.getArtist());
        npAlbumLabel.setText(track.getAlbum().isBlank() ? "" : "Album: " + track.getAlbum());

        long posSecs = track.getPositionMs() / 1000;
        long durSecs = track.getDurationMs() / 1000;
        String timeStr = Theme.formatDuration(posSecs) + " / " + Theme.formatDuration(durSecs);
        bottomTimeLabel.setText(timeStr);
        npTimeLabel.setText(timeStr);

        if (durSecs > 0) {
            int pct = (int) Math.max(0, Math.min(100, ((double) posSecs / durSecs) * 100.0));
            bottomProgressBar.setValue(pct);
            if (!isUserSeeking) {
                int sliderVal = (int) Math.max(0, Math.min(1000, ((double) posSecs / durSecs) * 1000.0));
                npSeekSlider.setValue(sliderVal);
            }
        } else {
            bottomProgressBar.setValue(0);
            if (!isUserSeeking) npSeekSlider.setValue(0);
        }

        if (track.isWrappedEligible()) {
            npWrappedBadge.setBackground(new Color(20, 80, 40));
            npWrappedBadge.setBorder(BorderFactory.createLineBorder(Theme.SPOTIFY_GREEN, 1, true));
            npWrappedText.setText("✨ SPOTIFY WRAPPED: ASCOLTO REGISTRATO SUI SERVER (≥30s)");
            npWrappedText.setForeground(new Color(100, 255, 140));
        } else if (isPlaying) {
            long remaining = Math.max(0, 30 - posSecs);
            npWrappedBadge.setBackground(new Color(60, 50, 15));
            npWrappedBadge.setBorder(BorderFactory.createLineBorder(Color.YELLOW, 1, true));
            npWrappedText.setText("⏳ SPOTIFY WRAPPED: In ascolto... (" + remaining + "s rimanenti per convalidare lo stream)");
            npWrappedText.setForeground(Color.YELLOW);
        } else {
            npWrappedBadge.setBackground(new Color(30, 30, 30));
            npWrappedBadge.setBorder(BorderFactory.createLineBorder(Theme.BORDER_COLOR, 1, true));
            npWrappedText.setText("⚪ SPOTIFY WRAPPED: In attesa di avvio riproduzione");
            npWrappedText.setForeground(Theme.TEXT_MUTED);
        }

        statCompletedLabel.setText(String.valueOf(engine.getTracker().getSessionTracksCompleted()));
        statListeningTimeLabel.setText((engine.getTracker().getSessionListeningSeconds() / 60) + " min");

        if (isPlaying) {
            String[] vizPresets = {
                    "  ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂  ",
                    "▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄",
                    "▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇",
                    "▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃",
                    "█ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █ ▇ ▆ ▅ ▄ ▃ ▂   ▂ ▃ ▄ ▅ ▆ ▇ █"
            };
            int frame = (int) (posSecs % vizPresets.length);
            visualizerLabel.setText(vizPresets[frame]);
            visualizerLabel.setForeground(Theme.SPOTIFY_GREEN);
        } else {
            visualizerLabel.setText("░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░ ░");
            visualizerLabel.setForeground(Theme.TEXT_MUTED);
        }

        if (deviceSelectorBtn != null) {
            String devName = engine.getActiveDeviceNameOrId();
            String devId = engine.getActiveDeviceId();
            if (devId != null && !devId.isBlank()) {
                deviceSelectorBtn.setText("🎧 " + devName + " ▾");
                deviceSelectorBtn.setForeground(Theme.SPOTIFY_GREEN);
            } else {
                deviceSelectorBtn.setText("⚠ Dispositivi ▾");
                deviceSelectorBtn.setForeground(Theme.ACCENT_AMBER);
            }
        }

        if (playlistTracksTable != null) playlistTracksTable.repaint();
        if (searchResultsTable != null) searchResultsTable.repaint();

        String authUrl = engine.getPendingAuthUrl();
        if (authUrl != null && oauthDialog == null) {
            showOAuthDialog(authUrl);
        } else if (authUrl == null && oauthDialog != null) {
            oauthDialog.dispose();
            oauthDialog = null;
        }
    }

    private void showOAuthDialog(String authUrl) {
        oauthDialog = new JDialog(this, "Autorizzazione Spotify OAuth 2.0", true);
        oauthDialog.setSize(480, 260);
        oauthDialog.setLocationRelativeTo(this);
        oauthDialog.getContentPane().setBackground(Theme.BG_CARD);

        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBackground(Theme.BG_CARD);
        p.setBorder(new EmptyBorder(16, 20, 16, 20));

        JLabel title = new JLabel("Accesso Spotify via Browser Ufficiale");
        title.setFont(Theme.FONT_HEADING);
        title.setForeground(Theme.SPOTIFY_GREEN);

        JLabel info = new JLabel("<html>SpotLite aprirà la pagina ufficiale di Spotify nel tuo browser predefinito per autorizzare l'accesso in 1 click:</html>");
        info.setFont(Theme.FONT_BODY);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 10));
        btnRow.setBackground(Theme.BG_CARD);
        JButton openBrowser = Theme.createPrimaryButton("Apri nel Browser");
        openBrowser.addActionListener(e -> {
            try {
                Desktop.getDesktop().browse(URI.create(authUrl));
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(oauthDialog, "Impossibile aprire il browser: " + ex.getMessage());
            }
        });
        JButton copyLink = Theme.createSecondaryButton("Copia Link");
        copyLink.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(authUrl), null);
            JOptionPane.showMessageDialog(oauthDialog, "Link copiato negli appunti!");
        });
        btnRow.add(openBrowser);
        btnRow.add(copyLink);

        JPanel manualRow = new JPanel(new BorderLayout(8, 0));
        manualRow.setBackground(Theme.BG_CARD);
        JTextField codeField = new JTextField();
        codeField.putClientProperty("JTextField.placeholderText", "Incolla URL di ritorno o codice se necessario...");
        JButton confirmBtn = Theme.createPrimaryButton("Conferma");
        confirmBtn.addActionListener(e -> {
            String txt = codeField.getText().trim();
            if (!txt.isBlank()) {
                engine.submitOAuthCode(txt);
            }
        });
        manualRow.add(codeField, BorderLayout.CENTER);
        manualRow.add(confirmBtn, BorderLayout.EAST);

        JButton cancelBtn = Theme.createSecondaryButton("Annulla Accesso");
        cancelBtn.setForeground(new Color(255, 120, 120));
        cancelBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        cancelBtn.addActionListener(e -> engine.cancelOAuth());

        p.add(title);
        p.add(Box.createVerticalStrut(8));
        p.add(info);
        p.add(Box.createVerticalStrut(10));
        p.add(btnRow);
        p.add(Box.createVerticalStrut(8));
        p.add(manualRow);
        p.add(Box.createVerticalStrut(10));
        p.add(cancelBtn);

        oauthDialog.add(p);
        oauthDialog.setVisible(true);
    }
}
