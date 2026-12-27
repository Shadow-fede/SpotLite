package com.spotlite.gui;

import com.spotlite.util.ScreenAwake;
import com.spotlite.api.SpotifyApiClient;
import com.spotlite.api.SpotifyApiException;
import com.spotlite.config.AppConfig;
import com.spotlite.engine.SpotifyEngine;
import com.spotlite.lyrics.Lyrics;
import com.spotlite.lyrics.LyricsService;
import com.spotlite.models.*;
import com.spotlite.wrapped.PlayedTrackEntry;
import com.spotlite.wrapped.WrappedLog;
import com.spotlite.wrapped.WrappedTracker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableCellRenderer;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Interfaccia desktop di SpotLite (riprogettata da zero).
 *
 * Struttura: barra laterale di navigazione + area contenuti con sfondo "ambientale" colorato dalla
 * copertina del brano + barra del player sempre visibile in basso.
 * Tutte le chiamate di rete vengono eseguite fuori dall'EDT (prima next/prev/seek/volume
 * bloccavano l'interfaccia).
 */
public class SpotLiteGuiApp extends JFrame implements SpotifyEngine.EngineListener {

    private static final Logger logger = LogManager.getLogger(SpotLiteGuiApp.class);
    private static final String VERSION = "1.1.0";

    private final SpotifyEngine engine;
    private final ExecutorService actions = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotlite-gui-actions");
        t.setDaemon(true);
        return t;
    });

    // Struttura
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = new JPanel(cards);
    private AmbientPanel ambient;
    private final List<Ui.NavItem> navItems = new ArrayList<>();
    private final List<String> navIds = new ArrayList<>();
    private String currentPage = "NOW";
    private ToastLayer toastLayer;

    // Sidebar
    private JLabel cpuValue, ramValue, procValue;
    private JLabel sidebarUserName;
    private Ui.StatusPill sidebarStatus;

    // Barra player
    private Ui.CoverView barCover;
    private JLabel barTitle, barArtist;
    private Ui.PlayButton barPlay;
    private Ui.IconButton barShuffle, barPrev, barNext, barRepeat, barVolumeIcon, barDevices;
    private Ui.SeekBar barSeek, barVolume;
    private JLabel barTime, barDuration, barDeviceLabel;
    private int volumeBeforeMute = 50;
    private JLabel barVolumePct;
    private Ui.IconButton barQueue;
    private Ui.IconButton barLyrics;

    // Testo del brano: scaricato solo quando la pagina "Testo" è visibile
    private final LyricsService lyricsService = new LyricsService(VERSION);
    private LyricsView lyricsView;
    private final ScreenAwake screenAwake = new ScreenAwake();
    private JLabel lyricsTrack, lyricsStatus;
    private String lyricsShownKey = null;
    private int lyricsGeneration = 0;
    private Timer volumeSendTimer;
    /** Volume scelto nell'interfaccia e non ancora inviato al motore (-1 = nessuno). */
    private volatile int pendingVolumeUiPct = -1;
    private volatile int volumeSeq = 0;

    // Coda
    private final TrackTableModel queueModel = new TrackTableModel();
    private JTable queueTable;
    private Ui.CoverView queueCurrentCover;
    private JLabel queueCurrentTitle, queueCurrentArtist, queueStatus;
    private int queueGeneration = 0;
    private long lastQueueRefresh = 0;
    private Timer queueRefreshTimer;

    // In riproduzione
    private Ui.CoverView npCover;
    private JLabel npContext, npTitle, npArtist, npAlbum;
    private Ui.StatusPill npWrapped;
    private Ui.StatCard npStatTracks, npStatMinutes, npStatDevice;
    private String lastTrackUri = null;

    // Libreria
    private final DefaultListModel<UserPlaylist> playlistModel = new DefaultListModel<>();
    private JList<UserPlaylist> playlistList;
    private List<UserPlaylist> allPlaylists = List.of();
    private Ui.TextInput playlistFilter;
    private JLabel playlistCount;
    private Ui.CoverView plCover;
    private JLabel plName, plInfo, plStatus;
    private Ui.PillButton plPlayAll;
    private final TrackTableModel plTracksModel = new TrackTableModel();
    private JTable plTracksTable;
    private UserPlaylist selectedPlaylist;

    // Cerca
    private Ui.TextInput searchField;
    private JLabel searchStatus, searchPage;
    private final TrackTableModel searchModel = new TrackTableModel();
    private JTable searchTable;
    private Timer searchDebounce;
    private int searchOffset = 0;
    private int searchTotal = 0;
    private int searchGeneration = 0;
    private Ui.PillButton searchPrevBtn, searchNextBtn;

    // Wrapped
    private Ui.StatCard wrMinutes, wrTracks, wrStreak;
    private JLabel wrBannerSub, wrSyncStatus;
    private Ui.TextInput settingsWrappedUrl, settingsWrappedToken;
    private JLabel settingsWrappedStatus;
    private JPanel wrArtists, wrTopTracks;
    private final SimpleTableModel historyModel = new SimpleTableModel("Orario", "Brano", "Artista", "Ascolto", "Wrapped");

    // Dispositivi
    private JPanel devicesList;
    private Ui.StatusPill nativeStatus;
    private JLabel nativeDetail;
    private final SimpleTableModel logsModel = new SimpleTableModel("Ora", "Metodo", "Endpoint", "HTTP", "Dettaglio");

    // Impostazioni
    private AvatarView settingsAvatar;
    private JLabel settingsName, settingsUserId;
    private Ui.StatusPill settingsStatus;
    private Ui.PillButton settingsLogin, settingsLogout;
    private Ui.TextInput settingsClientId, settingsDeviceName;
    private Ui.Segmented settingsBitrate;
    private Ui.ToggleSwitch settingsCollab;
    private JLabel settingsSaved;

    private JDialog oauthDialog;

    public SpotLiteGuiApp(SpotifyEngine engine) {
        super("SpotLite");
        this.engine = engine;
        Theme.applyGlobal();
        buildUi();
        engine.addListener(this);
        updateFromEngine();
        new Timer(250, e -> tickProgress()).start();
        new Timer(1000, e -> tickMonitor()).start();
    }

    // =====================================================================================
    // Struttura principale
    // =====================================================================================

    private void buildUi() {
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(1240, 800);
        setMinimumSize(new Dimension(960, 620));
        setLocationRelativeTo(null);
        setIconImages(List.of(appIcon(16), appIcon(32), appIcon(64), appIcon(128)));

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        setContentPane(root);

        root.add(buildSidebar(), BorderLayout.WEST);

        pages.setOpaque(false);
        pages.add(buildNowPlayingPage(), "NOW");
        pages.add(buildQueuePage(), "QUEUE");
        pages.add(buildLyricsPage(), "LYRICS");
        pages.add(buildLibraryPage(), "LIBRARY");
        pages.add(buildSearchPage(), "SEARCH");
        pages.add(buildWrappedPage(), "WRAPPED");
        pages.add(buildDevicesPage(), "DEVICES");
        pages.add(buildSettingsPage(), "SETTINGS");

        ambient = new AmbientPanel();
        ambient.setLayout(new BorderLayout());
        ambient.add(pages, BorderLayout.CENTER);

        toastLayer = new ToastLayer(ambient);
        root.add(toastLayer, BorderLayout.CENTER);
        root.add(buildPlayerBar(), BorderLayout.SOUTH);

        installShortcuts(root);
        addWindowStateListener(e -> updateScreenAwake());
        showPage("NOW");

        // Statistiche Wrapped aggiornate (ascolto registrato o sincronizzazione completata)
        engine.getTracker().addChangeListener(() -> SwingUtilities.invokeLater(() -> {
            if ("WRAPPED".equals(currentPage)) refreshWrapped();
            if (settingsWrappedStatus != null) settingsWrappedStatus.setText(engine.getTracker().syncStatus());
        }));
    }

    private static Image appIcon(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        Theme.hq(g);
        g.scale(size / 24.0, size / 24.0);
        g.setColor(Theme.ACCENT);
        Icons.paint(g, Icons.Type.LOGO, Theme.ACCENT);
        g.dispose();
        return img;
    }

    private void installShortcuts(JComponent root) {
        InputMap im = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = root.getActionMap();
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "toggle");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, InputEvent.CTRL_DOWN_MASK), "next");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.CTRL_DOWN_MASK), "prev");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_DOWN_MASK), "search");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.CTRL_DOWN_MASK), "volUp");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.CTRL_DOWN_MASK), "volDown");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_L, InputEvent.CTRL_DOWN_MASK), "lyrics");
        am.put("lyrics", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { showPage("LYRICS".equals(currentPage) ? "NOW" : "LYRICS"); }
        });
        am.put("volUp", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { applyVolume(currentUiVolume() + 5); }
        });
        am.put("volDown", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { applyVolume(currentUiVolume() - 5); }
        });
        am.put("toggle", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                Component f = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                if (f instanceof JTextComponent || f instanceof JComboBox) return;
                togglePlay();
            }
        });
        am.put("next", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { run(engine::next); }
        });
        am.put("prev", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { run(engine::prev); }
        });
        am.put("search", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                showPage("SEARCH");
                searchField.requestFocusInWindow();
                searchField.selectAll();
            }
        });
    }

    private void showPage(String id) {
        currentPage = id;
        cards.show(pages, id);
        for (int i = 0; i < navItems.size(); i++) navItems.get(i).setSelected(navIds.get(i).equals(id));
        if (barQueue != null) barQueue.setActive("QUEUE".equals(id));
        if (barLyrics != null) barLyrics.setActive("LYRICS".equals(id));
        ambient.setStrength("NOW".equals(id) ? 1f : 0.45f);
        switch (id) {
            case "LIBRARY" -> { if (playlistModel.isEmpty() && engine.getAccessToken() != null) reloadPlaylists(); }
            case "WRAPPED" -> {
                refreshWrapped();
                engine.getTracker().syncNow();
            }
            case "DEVICES" -> {
                // L'elenco si aggiorna da solo solo ogni minuto: aprendo la pagina lo si chiede subito
                refreshDevices();
                if (engine.getAccessToken() != null && !engine.getApiClient().isRateLimited()) refreshDeviceList(false);
            }
            case "QUEUE" -> refreshQueue(true);
            case "LYRICS" -> loadLyricsForCurrent();
            default -> { }
        }
        updateScreenAwake();
    }

    /** Come su Android: con il testo visibile lo schermo resta acceso (non a finestra ridotta a icona). */
    private void updateScreenAwake() {
        boolean minimized = (getExtendedState() & Frame.ICONIFIED) != 0;
        screenAwake.set("LYRICS".equals(currentPage) && !minimized);
    }

    private void run(Runnable r) {
        actions.submit(() -> {
            try {
                r.run();
            } catch (Exception ex) {
                logger.warn("Azione fallita: {}", ex.getMessage());
                toast("Operazione non riuscita: " + ex.getMessage(), Theme.ERROR);
            }
        });
    }

    private void runPlay(Supplier<PlayResult> action) {
        actions.submit(() -> {
            PlayResult res;
            try {
                res = action.get();
            } catch (Exception ex) {
                res = PlayResult.error(ex.getMessage(), 500);
            }
            PlayResult r = res;
            if (r.success()) toast(r.message(), Theme.ACCENT);
            else if (r.noDevice()) toast(r.message(), Theme.WARNING);
            else toast(r.message(), Theme.ERROR);
        });
    }

    private void togglePlay() {
        actions.submit(() -> {
            PlayResult res = engine.playPause();
            if (!res.success()) toast(res.message(), res.noDevice() ? Theme.WARNING : Theme.ERROR);
        });
    }

    private void toast(String msg, Color color) {
        SwingUtilities.invokeLater(() -> toastLayer.show(msg, color));
    }

    // =====================================================================================
    // Barra laterale
    // =====================================================================================

    private JComponent buildSidebar() {
        JPanel side = new JPanel();
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBackground(Theme.SIDEBAR);
        side.setBorder(new EmptyBorder(20, 14, 16, 14));
        side.setPreferredSize(new Dimension(236, 0));

        JPanel logo = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 10, 0));
        logo.setAlignmentX(Component.LEFT_ALIGNMENT);
        logo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        logo.add(new JLabel(Icons.of(Icons.Type.LOGO, 30, Theme.ACCENT)));
        JPanel logoText = Ui.transparent(new GridLayout(2, 1));
        logoText.add(Ui.label("SpotLite", Theme.font(Font.BOLD, 19), Theme.TEXT));
        logoText.add(Ui.label("Desktop " + VERSION, Theme.SMALL, Theme.TEXT_3));
        logo.add(logoText);
        side.add(logo);
        side.add(Box.createVerticalStrut(26));

        JLabel menu = Ui.overline("Menu");
        menu.setAlignmentX(Component.LEFT_ALIGNMENT);
        menu.setBorder(new EmptyBorder(0, 14, 8, 0));
        side.add(menu);

        addNav(side, Icons.Type.NOW_PLAYING, "In ascolto", "NOW");
        addNav(side, Icons.Type.QUEUE, "Coda", "QUEUE");
        addNav(side, Icons.Type.LYRICS, "Testo", "LYRICS");
        addNav(side, Icons.Type.LIBRARY, "Libreria", "LIBRARY");
        addNav(side, Icons.Type.SEARCH, "Cerca", "SEARCH");
        addNav(side, Icons.Type.WRAPPED, "Wrapped", "WRAPPED");
        side.add(Box.createVerticalStrut(18));
        JLabel sys = Ui.overline("Sistema");
        sys.setAlignmentX(Component.LEFT_ALIGNMENT);
        sys.setBorder(new EmptyBorder(0, 14, 8, 0));
        side.add(sys);
        addNav(side, Icons.Type.DEVICES, "Dispositivi", "DEVICES");
        addNav(side, Icons.Type.SETTINGS, "Impostazioni", "SETTINGS");

        side.add(Box.createVerticalGlue());

        // Monitor risorse
        Ui.RoundedPanel monitor = new Ui.RoundedPanel(new GridLayout(3, 1, 0, 6), Theme.SURFACE, 14);
        monitor.setBorderColor(Theme.OUTLINE);
        monitor.setBorder(new EmptyBorder(12, 12, 12, 12));
        monitor.setAlignmentX(Component.LEFT_ALIGNMENT);
        monitor.setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));
        cpuValue = Ui.label("0.0 %", Theme.SMALL_BOLD, Theme.TEXT);
        ramValue = Ui.label("0 MB", Theme.SMALL_BOLD, Theme.TEXT);
        procValue = Ui.label("1", Theme.SMALL_BOLD, Theme.TEXT);
        monitor.add(monitorRow(Icons.Type.CPU, "CPU", cpuValue, Theme.INFO));
        monitor.add(monitorRow(Icons.Type.MEMORY, "RAM (JVM)", ramValue, Theme.ACCENT));
        monitor.add(monitorRow(Icons.Type.LOG, "Processi", procValue, Theme.WARNING));
        monitor.setToolTipText("<html>CPU dell'intero albero di processi SpotLite<br>(interfaccia + motore librespot + Web Player),<br>in % della capacità totale del PC, come nel Task Manager.</html>");
        side.add(monitor);
        side.add(Box.createVerticalStrut(10));

        // Utente
        Ui.RoundedPanel user = new Ui.RoundedPanel(new BorderLayout(10, 0), Theme.SURFACE, 14);
        user.setBorderColor(Theme.OUTLINE);
        user.setBorder(new EmptyBorder(10, 12, 10, 12));
        user.setAlignmentX(Component.LEFT_ALIGNMENT);
        user.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        user.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        user.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { showPage("SETTINGS"); }
        });
        user.add(new JLabel(Icons.of(Icons.Type.USER, 22, Theme.TEXT_2)), BorderLayout.WEST);
        JPanel userText = Ui.transparent(new GridLayout(2, 1, 0, 2));
        sidebarUserName = Ui.label("Ospite", Theme.SMALL_BOLD, Theme.TEXT);
        sidebarStatus = new Ui.StatusPill();
        sidebarStatus.setFont(Theme.CAPTION);
        sidebarStatus.set("Avvio…", Theme.TEXT_2);
        userText.add(sidebarUserName);
        JPanel pillWrap = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        pillWrap.add(sidebarStatus);
        userText.add(pillWrap);
        user.add(userText, BorderLayout.CENTER);
        side.add(user);

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBackground(Theme.SIDEBAR);
        wrap.add(side, BorderLayout.CENTER);
        wrap.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.OUTLINE));
        return wrap;
    }

    private void addNav(JPanel side, Icons.Type icon, String label, String page) {
        Ui.NavItem item = new Ui.NavItem(icon, label, () -> showPage(page));
        navItems.add(item);
        navIds.add(page);
        side.add(item);
        side.add(Box.createVerticalStrut(2));
    }

    private JPanel monitorRow(Icons.Type icon, String name, JLabel value, Color color) {
        JPanel row = Ui.transparent(new BorderLayout(8, 0));
        JLabel l = Ui.label(name, Theme.SMALL, Theme.TEXT_2);
        l.setIcon(Icons.of(icon, 16, color));
        l.setIconTextGap(8);
        row.add(l, BorderLayout.WEST);
        row.add(value, BorderLayout.EAST);
        return row;
    }

    // =====================================================================================
    // Barra del player
    // =====================================================================================

    private JComponent buildPlayerBar() {
        JPanel bar = new JPanel(new BorderLayout(18, 0));
        bar.setBackground(new Color(0x0F0F15));
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.OUTLINE),
                new EmptyBorder(12, 16, 12, 18)));
        bar.setPreferredSize(new Dimension(0, 92));

        // Sinistra: copertina + titolo
        JPanel left = Ui.transparent(new BorderLayout(12, 0));
        left.setPreferredSize(new Dimension(300, 64));
        barCover = new Ui.CoverView(60, 8);
        barCover.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        barCover.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { showPage("NOW"); }
        });
        left.add(barCover, BorderLayout.WEST);
        JPanel titles = Ui.transparent(new GridBagLayout());
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0; gc.anchor = GridBagConstraints.WEST; gc.fill = GridBagConstraints.HORIZONTAL; gc.weightx = 1;
        barTitle = Ui.label("Nessun brano", Theme.BODY_BOLD, Theme.TEXT);
        barArtist = Ui.label("Scegli qualcosa da ascoltare", Theme.SMALL, Theme.TEXT_2);
        Ui.shrinkable(barTitle);
        Ui.shrinkable(barArtist);
        titles.add(barTitle, gc);
        gc.gridy = 1; gc.insets = new Insets(3, 0, 0, 0);
        titles.add(barArtist, gc);
        left.add(titles, BorderLayout.CENTER);

        // Centro: controlli + barra
        JPanel center = Ui.transparent(new BorderLayout(0, 4));
        JPanel controls = Ui.transparent(new FlowLayout(FlowLayout.CENTER, 10, 0));
        barShuffle = new Ui.IconButton(Icons.Type.SHUFFLE, 34, 18, "Riproduzione casuale");
        barShuffle.addActionListener(e -> {
            boolean s = !engine.isShuffle();
            barShuffle.setActive(s);
            run(() -> engine.setShuffle(s));
        });
        barPrev = new Ui.IconButton(Icons.Type.PREV, 34, 20, "Precedente (Ctrl+←)");
        barPrev.addActionListener(e -> run(engine::prev));
        barPlay = new Ui.PlayButton(40, false);
        barPlay.addActionListener(e -> togglePlay());
        barNext = new Ui.IconButton(Icons.Type.NEXT, 34, 20, "Successivo (Ctrl+→)");
        barNext.addActionListener(e -> run(engine::next));
        barRepeat = new Ui.IconButton(Icons.Type.REPEAT, 34, 18, "Ripeti");
        barRepeat.addActionListener(e -> run(engine::cycleRepeat));
        for (Ui.IconButton b : new Ui.IconButton[]{barPrev, barNext}) b.setNormalColor(Theme.TEXT);
        controls.add(barShuffle);
        controls.add(barPrev);
        controls.add(barPlay);
        controls.add(barNext);
        controls.add(barRepeat);

        JPanel seekRow = Ui.transparent(new BorderLayout(8, 0));
        barTime = Ui.label("0:00", Theme.SMALL, Theme.TEXT_2);
        barTime.setHorizontalAlignment(SwingConstants.RIGHT);
        barTime.setPreferredSize(new Dimension(44, 16));
        barDuration = Ui.label("0:00", Theme.SMALL, Theme.TEXT_2);
        barDuration.setPreferredSize(new Dimension(44, 16));
        barSeek = new Ui.SeekBar(4);
        barSeek.setOnDrag(f -> barTime.setText(Theme.formatDuration((long) (f * engine.getCurrentTrack().getDurationMs()) / 1000)));
        barSeek.setOnCommit(f -> {
            long dur = engine.getCurrentTrack().getDurationMs();
            if (dur <= 0) return;
            long target = (long) (f * dur);
            barTime.setText(Theme.formatDuration(target / 1000));
            run(() -> engine.seek(target));
        });
        seekRow.add(barTime, BorderLayout.WEST);
        seekRow.add(barSeek, BorderLayout.CENTER);
        seekRow.add(barDuration, BorderLayout.EAST);
        JPanel seekWrap = Ui.transparent(new BorderLayout());
        seekWrap.setBorder(new EmptyBorder(0, 0, 0, 0));
        seekWrap.add(seekRow, BorderLayout.CENTER);
        seekWrap.setMaximumSize(new Dimension(640, 20));

        center.add(controls, BorderLayout.CENTER);
        center.add(seekWrap, BorderLayout.SOUTH);

        // Destra: coda, dispositivi e volume (riga superiore) + dispositivo attivo (riga inferiore).
        // Larghezze fisse: il cursore del volume resta sempre visibile anche con nomi di dispositivo lunghi.
        JPanel right = Ui.transparent(new GridBagLayout());
        right.setPreferredSize(new Dimension(360, 64));
        barLyrics = new Ui.IconButton(Icons.Type.LYRICS, 34, 18, "Testo del brano (Ctrl+L)");
        barLyrics.setShowDot(false);
        barLyrics.addActionListener(e -> showPage("LYRICS".equals(currentPage) ? "NOW" : "LYRICS"));
        barQueue = new Ui.IconButton(Icons.Type.QUEUE, 34, 18, "Coda di riproduzione");
        barQueue.setShowDot(false);
        barQueue.addActionListener(e -> showPage("QUEUE".equals(currentPage) ? "NOW" : "QUEUE"));
        barDevices = new Ui.IconButton(Icons.Type.DEVICES, 34, 18, "Dispositivi Spotify Connect");
        barDevices.setShowDot(false);
        barDevices.addActionListener(e -> showDevicePopup(barDevices));
        barVolumeIcon = new Ui.IconButton(Icons.Type.VOLUME, 34, 18, "Disattiva/attiva audio");
        barVolumeIcon.addActionListener(e -> {
            int cur = currentUiVolume();
            if (cur > 0) {
                volumeBeforeMute = cur;
                applyVolume(0);
            } else {
                applyVolume(Math.max(10, volumeBeforeMute));
            }
        });
        barVolume = new Ui.SeekBar(4);
        Dimension volSize = new Dimension(120, 18);
        barVolume.setPreferredSize(volSize);
        barVolume.setMinimumSize(volSize);
        barVolume.setToolTipText("Volume: trascina, usa la rotella del mouse o Ctrl+↑ / Ctrl+↓");
        barVolume.setOnDrag(f -> {
            int pct = (int) Math.round(f * 100);
            updateVolumeIcon(pct);
            barVolumePct.setText(pct + "%");
        });
        barVolume.setOnCommit(f -> applyVolume((int) Math.round(f * 100)));
        barVolumePct = Ui.label("50%", Theme.SMALL, Theme.TEXT_2);
        Dimension pctSize = new Dimension(38, 16);
        barVolumePct.setPreferredSize(pctSize);
        barVolumePct.setMinimumSize(pctSize);
        barDeviceLabel = Ui.shrinkable(Ui.label("", Theme.CAPTION, Theme.ACCENT));
        barDeviceLabel.setHorizontalAlignment(SwingConstants.RIGHT);

        JPanel volumeRow = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        volumeRow.add(barLyrics);
        volumeRow.add(barQueue);
        volumeRow.add(barDevices);
        volumeRow.add(barVolumeIcon);
        volumeRow.add(barVolume);
        volumeRow.add(barVolumePct);
        GridBagConstraints rc = new GridBagConstraints();
        rc.gridx = 0; rc.weightx = 1; rc.fill = GridBagConstraints.HORIZONTAL; rc.anchor = GridBagConstraints.EAST;
        rc.gridy = 0; right.add(volumeRow, rc);
        rc.gridy = 1; rc.insets = new Insets(2, 0, 0, 42); right.add(barDeviceLabel, rc);

        bar.add(left, BorderLayout.WEST);
        bar.add(center, BorderLayout.CENTER);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private void updateVolumeIcon(int pct) {
        barVolumeIcon.setAltType(pct <= 0 ? Icons.Type.VOLUME_MUTE : null);
    }

    private int currentUiVolume() {
        return (int) Math.round(barVolume.getValue() * 100);
    }

    /**
     * Aggiorna subito cursore, percentuale e icona, poi invia il volume al motore con un breve ritardo:
     * rotella e tasti generano molti eventi ravvicinati, ma a Spotify arriva solo l'ultimo valore.
     */
    private void applyVolume(int pct) {
        int p = Math.max(0, Math.min(100, pct));
        barVolume.setValue(p / 100.0);
        barVolumePct.setText(p + "%");
        updateVolumeIcon(p);
        pendingVolumeUiPct = p;
        int seq = ++volumeSeq;
        if (volumeSendTimer == null) {
            volumeSendTimer = new Timer(200, null);
            volumeSendTimer.setRepeats(false);
        }
        for (var l : volumeSendTimer.getActionListeners()) volumeSendTimer.removeActionListener(l);
        volumeSendTimer.addActionListener(e -> actions.submit(() -> {
            PlayResult r = engine.setVolume((int) Math.round(p / 100.0 * 65535));
            if (seq == volumeSeq) pendingVolumeUiPct = -1;
            if (!r.success()) toast(r.message(), r.noDevice() ? Theme.WARNING : Theme.ERROR);
        }));
        volumeSendTimer.restart();
    }

    private void showDevicePopup(Component invoker) {
        JPopupMenu menu = new JPopupMenu();
        menu.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.OUTLINE), new EmptyBorder(6, 0, 6, 0)));
        JLabel title = Ui.overline("Riproduci su");
        title.setBorder(new EmptyBorder(4, 14, 6, 14));
        menu.add(title);

        List<SpotifyDevice> devs = engine.getAvailableDevices();
        String currentId = engine.getActiveDeviceId();
        if (devs.isEmpty()) {
            JMenuItem empty = new JMenuItem("Nessun dispositivo: apri il Web Player o Spotify");
            empty.setEnabled(false);
            menu.add(empty);
        }
        for (SpotifyDevice d : devs) {
            boolean current = d.id().equalsIgnoreCase(currentId) || d.isActive();
            JMenuItem item = new JMenuItem(d.name() + "   ·   " + d.type());
            item.setIcon(Icons.of(deviceIcon(d.type()), 18, current ? Theme.ACCENT : Theme.TEXT_2));
            item.setForeground(current ? Theme.ACCENT : Theme.TEXT);
            item.setFont(current ? Theme.BODY_BOLD : Theme.BODY);
            item.setBorder(new EmptyBorder(8, 12, 8, 18));
            item.addActionListener(ev -> transferTo(d));
            menu.add(item);
        }
        menu.addSeparator();
        JMenuItem web = new JMenuItem("Avvia Web Player in background");
        web.setIcon(Icons.of(Icons.Type.EXTERNAL, 16, Theme.TEXT_2));
        web.setBorder(new EmptyBorder(7, 12, 7, 18));
        web.addActionListener(ev -> run(engine::openWebConnectPlayer));
        menu.add(web);
        JMenuItem desktop = new JMenuItem("Apri Spotify Desktop");
        desktop.setIcon(Icons.of(Icons.Type.COMPUTER, 16, Theme.TEXT_2));
        desktop.setBorder(new EmptyBorder(7, 12, 7, 18));
        desktop.addActionListener(ev -> engine.openSpotifyDesktop());
        menu.add(desktop);
        JMenuItem refresh = new JMenuItem("Aggiorna elenco");
        refresh.setIcon(Icons.of(Icons.Type.REFRESH, 16, Theme.TEXT_2));
        refresh.setBorder(new EmptyBorder(7, 12, 7, 18));
        refresh.addActionListener(ev -> refreshDeviceList(true));
        menu.add(refresh);
        menu.show(invoker, invoker.getWidth() - menu.getPreferredSize().width, -menu.getPreferredSize().height - 6);
    }

    private static Icons.Type deviceIcon(String type) {
        if (type == null) return Icons.Type.SPEAKER;
        String t = type.toLowerCase(Locale.ROOT);
        if (t.contains("computer")) return Icons.Type.COMPUTER;
        if (t.contains("smartphone") || t.contains("tablet")) return Icons.Type.PHONE;
        return Icons.Type.SPEAKER;
    }

    private void transferTo(SpotifyDevice d) {
        toast("Trasferimento su " + d.name() + "…", Theme.TEXT_2);
        actions.submit(() -> {
            boolean ok = engine.transferPlayback(d.id());
            toast(ok ? "Riproduzione su " + d.name() : "Trasferimento non riuscito su " + d.name(), ok ? Theme.ACCENT : Theme.WARNING);
            SwingUtilities.invokeLater(this::refreshDevices);
        });
    }

    private void refreshDeviceList(boolean notify) {
        String token = engine.getAccessToken();
        if (token == null) {
            toast("Accedi a Spotify per vedere i dispositivi", Theme.WARNING);
            return;
        }
        actions.submit(() -> {
            engine.ensureActiveDeviceId(token);
            SwingUtilities.invokeLater(() -> {
                refreshDevices();
                if (notify) toastLayer.show("Elenco dispositivi aggiornato", Theme.TEXT_2);
            });
        });
    }

    // =====================================================================================
    // Pagina: In riproduzione
    // =====================================================================================

    private JComponent buildNowPlayingPage() {
        JPanel page = Ui.transparent(new GridBagLayout());
        page.setBorder(new EmptyBorder(36, 44, 30, 44));

        npCover = new Ui.CoverView(380, 18);
        npCover.setMinimumSize(new Dimension(200, 200));
        npCover.setShadow(true);
        npCover.setOnLoaded(() -> ambient.setTarget(ImageCache.dominantColor(npCover.getImage(), Theme.SURFACE_HIGH)));

        JPanel info = Ui.transparent(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.anchor = GridBagConstraints.WEST; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;

        npContext = Ui.overline("In riproduzione");
        npTitle = Ui.label("Nessun brano in riproduzione", Theme.font(Font.BOLD, 40), Theme.TEXT);
        npArtist = Ui.label("Avvia un brano dalla Libreria o dalla Ricerca", Theme.font(Font.PLAIN, 19), Theme.TEXT_2);
        npAlbum = Ui.label("", Theme.BODY, Theme.TEXT_2);
        npAlbum.setIcon(Icons.of(Icons.Type.MUSIC, 16, Theme.TEXT_3));
        npAlbum.setIconTextGap(8);
        npWrapped = new Ui.StatusPill();
        npWrapped.set("Wrapped: in attesa di riproduzione", Theme.TEXT_2);
        for (JLabel l : new JLabel[]{npContext, npTitle, npArtist, npAlbum}) Ui.shrinkable(l);

        c.gridy = 0; info.add(npContext, c);
        c.gridy = 1; c.insets = new Insets(8, 0, 0, 0); info.add(npTitle, c);
        c.gridy = 2; c.insets = new Insets(6, 0, 0, 0); info.add(npArtist, c);
        c.gridy = 3; c.insets = new Insets(14, 0, 0, 0); info.add(npAlbum, c);
        JPanel pillRow = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        pillRow.add(npWrapped);
        c.gridy = 4; c.insets = new Insets(18, 0, 0, 0); info.add(pillRow, c);

        JPanel stats = Ui.transparent(new GridLayout(1, 3, 12, 0));
        npStatTracks = new Ui.StatCard(Icons.Type.CHECK, Theme.ACCENT, "Brani convalidati", "0", "In questa sessione");
        npStatMinutes = new Ui.StatCard(Icons.Type.WRAPPED, Theme.INFO, "Tempo di ascolto", "0 min", "In questa sessione");
        npStatDevice = new Ui.StatCard(Icons.Type.DEVICES, Theme.WARNING, "Dispositivo", "—", "Spotify Connect");
        stats.add(npStatTracks);
        stats.add(npStatMinutes);
        stats.add(npStatDevice);
        c.gridy = 5; c.insets = new Insets(28, 0, 0, 0); info.add(stats, c);

        JPanel actionsRow = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        Ui.PillButton pick = new Ui.PillButton("Scegli dispositivo", Icons.Type.DEVICES, Ui.PillStyle.SECONDARY);
        pick.addActionListener(e -> showDevicePopup(pick));
        Ui.PillButton lib = new Ui.PillButton("Apri la libreria", Icons.Type.LIBRARY, Ui.PillStyle.GHOST);
        lib.addActionListener(e -> showPage("LIBRARY"));
        actionsRow.add(pick);
        actionsRow.add(Box.createHorizontalStrut(8));
        actionsRow.add(lib);
        c.gridy = 6; c.insets = new Insets(20, 0, 0, 0); info.add(actionsRow, c);

        GridBagConstraints p = new GridBagConstraints();
        p.gridx = 0; p.gridy = 0; p.anchor = GridBagConstraints.CENTER; p.insets = new Insets(0, 0, 0, 40);
        page.add(npCover, p);
        p.gridx = 1; p.weightx = 1; p.fill = GridBagConstraints.HORIZONTAL; p.insets = new Insets(0, 0, 0, 0);
        page.add(info, p);

        // Adatta la copertina alla finestra
        page.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                int size = Math.max(220, Math.min(420, Math.min(page.getHeight() - 70, (int) (page.getWidth() * 0.38))));
                Dimension d = new Dimension(size, size);
                if (!d.equals(npCover.getPreferredSize())) {
                    npCover.setPreferredSize(d);
                    npCover.setMinimumSize(d);
                    page.revalidate();
                }
                int titleSize = page.getWidth() > 1100 ? 40 : 32;
                npTitle.setFont(Theme.font(Font.BOLD, titleSize));
            }
        });
        return page;
    }

    // =====================================================================================
    // Pagina: Testo
    // =====================================================================================

    private JComponent buildLyricsPage() {
        JPanel page = Ui.transparent(new BorderLayout(0, 18));
        page.setBorder(new EmptyBorder(28, 44, 20, 44));

        JPanel head = Ui.transparent(new GridLayout(3, 1, 0, 4));
        head.add(Ui.label("Testo", Theme.H1, Theme.TEXT));
        lyricsTrack = Ui.shrinkable(Ui.label("Nessun brano in riproduzione", Theme.BODY_BOLD, Theme.TEXT_2));
        head.add(lyricsTrack);
        lyricsStatus = Ui.shrinkable(Ui.label("", Theme.SMALL, Theme.TEXT_3));
        head.add(lyricsStatus);

        lyricsView = new LyricsView();
        lyricsView.setOnSeek(ms -> {
            lyricsView.setPosition(ms);
            run(() -> engine.seek(ms));
        });
        lyricsView.showMessage("Avvia un brano per vedere il testo");

        page.add(head, BorderLayout.NORTH);
        page.add(lyricsView, BorderLayout.CENTER);
        return page;
    }

    /** Carica il testo del brano corrente (dalla cache se possibile); non fa nulla se è già mostrato. */
    private void loadLyricsForCurrent() {
        if (lyricsView == null) return;
        TrackInfo t = engine.getCurrentTrack();
        String uri = t.getUri();
        if (uri == null || uri.isBlank() || t.getTitle() == null || t.getTitle().isBlank()) {
            lyricsShownKey = null;
            lyricsTrack.setText("Nessun brano in riproduzione");
            lyricsStatus.setText("");
            lyricsView.showMessage("Avvia un brano per vedere il testo");
            return;
        }
        String key = LyricsService.key(t.getTitle(), t.getArtist());
        if (key.equals(lyricsShownKey)) return;
        lyricsShownKey = key;
        lyricsTrack.setText(t.getTitle() + " · " + t.getArtist());
        if (uri.startsWith("spotify:episode:")) {
            lyricsStatus.setText("");
            lyricsView.showMessage("Il testo non è disponibile per gli episodi dei podcast");
            return;
        }
        int gen = ++lyricsGeneration;
        Lyrics cached = lyricsService.cached(t.getTitle(), t.getArtist());
        if (cached != null) {
            showLyrics(cached);
            return;
        }
        lyricsStatus.setText("Ricerca del testo…");
        lyricsView.showMessage("Caricamento del testo…");
        lyricsService.fetch(t.getTitle(), t.getArtist(), t.getAlbum(), t.getDurationMs())
                .thenAccept(l -> SwingUtilities.invokeLater(() -> {
                    if (gen != lyricsGeneration) return;
                    if (l == Lyrics.NONE && lyricsService.cached(t.getTitle(), t.getArtist()) == null) {
                        lyricsShownKey = null; // errore di rete: si riprova alla prossima apertura
                        lyricsStatus.setText("");
                        lyricsView.showMessage("Impossibile scaricare il testo: controlla la connessione");
                        return;
                    }
                    showLyrics(l);
                }));
    }

    private void showLyrics(Lyrics l) {
        if (l.instrumental() && !l.isSynced() && (l.plain() == null || l.plain().isBlank())) {
            lyricsStatus.setText("");
            lyricsView.showMessage("♪  Brano strumentale  ♪");
        } else if (l.isEmpty()) {
            lyricsStatus.setText("");
            lyricsView.showMessage("Testo non disponibile per questo brano");
        } else {
            lyricsView.setLyrics(l);
            lyricsView.setPosition(engine.getInterpolatedPositionMs());
            lyricsStatus.setText(l.isSynced()
                    ? "Sincronizzato · fai clic su una riga per andare a quel punto · testo da LRCLIB"
                    : "Testo non sincronizzato · testo da LRCLIB");
        }
    }

    // =====================================================================================
    // Pagina: Coda
    // =====================================================================================

    private JComponent buildQueuePage() {
        JPanel page = Ui.transparent(new BorderLayout(0, 14));
        page.setBorder(new EmptyBorder(28, 32, 16, 32));

        JPanel head = Ui.transparent(new BorderLayout(12, 0));
        JPanel titles = Ui.transparent(new GridLayout(2, 1, 0, 4));
        titles.add(Ui.label("Coda", Theme.H1, Theme.TEXT));
        queueStatus = Ui.shrinkable(Ui.label("", Theme.SMALL, Theme.TEXT_2));
        titles.add(queueStatus);
        head.add(titles, BorderLayout.CENTER);
        Ui.IconButton refresh = new Ui.IconButton(Icons.Type.REFRESH, 34, 18, "Aggiorna la coda");
        refresh.addActionListener(e -> refreshQueue(true));
        JPanel refreshWrap = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 6));
        refreshWrap.add(refresh);
        head.add(refreshWrap, BorderLayout.EAST);

        Ui.RoundedPanel nowCard = new Ui.RoundedPanel(new BorderLayout(16, 0), Theme.SURFACE, 16);
        nowCard.setBorderColor(Theme.OUTLINE);
        nowCard.setBorder(new EmptyBorder(14, 14, 14, 18));
        queueCurrentCover = new Ui.CoverView(64, 8);
        nowCard.add(queueCurrentCover, BorderLayout.WEST);
        JPanel nowText = Ui.transparent(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.anchor = GridBagConstraints.WEST; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        c.gridy = 0; nowText.add(Ui.overline("In riproduzione"), c);
        queueCurrentTitle = Ui.shrinkable(Ui.label("Nessun brano in riproduzione", Theme.font(Font.BOLD, 18), Theme.ACCENT));
        c.gridy = 1; c.insets = new Insets(4, 0, 0, 0); nowText.add(queueCurrentTitle, c);
        queueCurrentArtist = Ui.shrinkable(Ui.label("", Theme.BODY, Theme.TEXT_2));
        c.gridy = 2; c.insets = new Insets(2, 0, 0, 0); nowText.add(queueCurrentArtist, c);
        nowCard.add(nowText, BorderLayout.CENTER);

        JLabel nextLabel = Ui.overline("Prossimi brani");
        nextLabel.setBorder(new EmptyBorder(8, 2, 0, 0));
        JPanel top = Ui.transparent(new BorderLayout(0, 16));
        top.add(head, BorderLayout.NORTH);
        top.add(nowCard, BorderLayout.CENTER);
        top.add(nextLabel, BorderLayout.SOUTH);

        // Doppio clic: salta in avanti fino al brano scelto mantenendo il resto della coda
        queueTable = createTrackTable(queueModel, row -> {
            if (row < 0 || row >= queueModel.getRowCount()) return;
            int skip = row + 1;
            queueStatus.setText("Passaggio al brano scelto…");
            runPlay(() -> engine.skipForward(skip));
        }, true);

        page.add(top, BorderLayout.NORTH);
        page.add(Theme.scroll(queueTable), BorderLayout.CENTER);
        return page;
    }

    private void showQueueCurrent(SearchResultItem item) {
        if (item == null) {
            queueCurrentCover.setUrl(null);
            queueCurrentTitle.setText("Nessun brano in riproduzione");
            queueCurrentArtist.setText("");
        } else {
            queueCurrentCover.setUrl(item.imageUrl());
            queueCurrentTitle.setText(item.title());
            queueCurrentArtist.setText(item.artist() + (item.album() == null || item.album().isBlank() ? "" : " · " + item.album()));
        }
    }

    /** Aggiorna la coda dopo un breve ritardo (Spotify aggiorna la coda qualche istante dopo il cambio brano). */
    private void scheduleQueueRefresh(int delayMs) {
        if (queueRefreshTimer == null) {
            queueRefreshTimer = new Timer(delayMs, e -> { if ("QUEUE".equals(currentPage)) refreshQueue(false); });
            queueRefreshTimer.setRepeats(false);
        }
        queueRefreshTimer.setInitialDelay(delayMs);
        queueRefreshTimer.restart();
    }

    private void refreshQueue(boolean manual) {
        if (queueStatus == null) return;
        String token = engine.getAccessToken();
        lastQueueRefresh = System.currentTimeMillis();
        if (token == null) {
            queueGeneration++;
            queueModel.setTracks(List.of());
            showQueueCurrent(null);
            queueStatus.setText("Accedi a Spotify dalla pagina Impostazioni per vedere la coda.");
            return;
        }
        int gen = ++queueGeneration;
        if (manual || queueModel.getRowCount() == 0) queueStatus.setText("Aggiornamento della coda…");
        actions.submit(() -> {
            try {
                SpotifyApiClient.QueueSnapshot q = engine.getApiClient().fetchQueue(token);
                SwingUtilities.invokeLater(() -> {
                    if (gen != queueGeneration) return;
                    showQueueCurrent(q.current());
                    queueModel.setTracks(q.upcoming());
                    if (q.current() == null && q.upcoming().isEmpty()) {
                        queueStatus.setText("La coda è vuota: avvia una playlist, un album o un brano.");
                    } else {
                        long totalMs = q.upcoming().stream().mapToLong(SearchResultItem::durationMs).sum();
                        queueStatus.setText(q.upcoming().size() + " brani in coda · " + humanDuration(totalMs)
                                + " · doppio clic su un brano per passarci subito");
                    }
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> {
                    if (gen != queueGeneration) return;
                    queueStatus.setText(ex.getStatusCode() == 404 || ex.getStatusCode() == 204
                            ? "Nessun dispositivo attivo: avvia la riproduzione per vedere la coda."
                            : "Errore " + ex.getStatusCode() + ": " + ex.getMessage());
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (gen != queueGeneration) return;
                    queueStatus.setText("Errore di rete: " + ex.getMessage());
                });
            }
        });
    }

    // =====================================================================================
    // Pagina: Libreria
    // =====================================================================================

    private JComponent buildLibraryPage() {
        JPanel page = Ui.transparent(new BorderLayout(20, 0));
        page.setBorder(new EmptyBorder(28, 28, 16, 28));

        // Colonna playlist
        JPanel left = Ui.transparent(new BorderLayout(0, 12));
        left.setPreferredSize(new Dimension(300, 0));
        JPanel head = Ui.transparent(new BorderLayout());
        head.add(Ui.label("La tua libreria", Theme.H2, Theme.TEXT), BorderLayout.WEST);
        Ui.IconButton refresh = new Ui.IconButton(Icons.Type.REFRESH, 32, 18, "Ricarica playlist");
        refresh.addActionListener(e -> reloadPlaylists());
        head.add(refresh, BorderLayout.EAST);

        playlistFilter = new Ui.TextInput("Filtra playlist", Icons.Type.SEARCH, true);
        playlistFilter.getDocument().addDocumentListener(docListener(this::filterPlaylists));
        JPanel top = Ui.transparent(new BorderLayout(0, 12));
        top.add(head, BorderLayout.NORTH);
        top.add(playlistFilter, BorderLayout.SOUTH);

        playlistList = new JList<>(playlistModel);
        playlistList.setOpaque(false);
        playlistList.setBackground(new Color(0, 0, 0, 0));
        playlistList.setFixedCellHeight(64);
        playlistList.setCellRenderer(new PlaylistCellRenderer());
        playlistList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && playlistList.getSelectedValue() != null) {
                loadPlaylistTracks(playlistList.getSelectedValue());
            }
        });
        playlistList.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int idx = playlistList.locationToIndex(e.getPoint());
                if (idx != hoverPlaylist) {
                    hoverPlaylist = idx;
                    playlistList.repaint();
                }
            }
        });
        playlistList.addMouseListener(new MouseAdapter() {
            @Override public void mouseExited(MouseEvent e) { hoverPlaylist = -1; playlistList.repaint(); }
        });
        playlistCount = Ui.label("", Theme.SMALL, Theme.TEXT_3);

        left.add(top, BorderLayout.NORTH);
        left.add(Theme.scroll(playlistList), BorderLayout.CENTER);
        left.add(playlistCount, BorderLayout.SOUTH);

        // Dettaglio playlist
        JPanel right = Ui.transparent(new BorderLayout(0, 16));
        JPanel header = Ui.transparent(new BorderLayout(22, 0));
        plCover = new Ui.CoverView(150, 12);
        header.add(plCover, BorderLayout.WEST);
        JPanel headerText = Ui.transparent(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.anchor = GridBagConstraints.SOUTHWEST; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        c.gridy = 0; c.weighty = 1; headerText.add(Box.createGlue(), c);
        c.weighty = 0;
        c.gridy = 1; headerText.add(Ui.overline("Playlist"), c);
        plName = Ui.shrinkable(Ui.label("Seleziona una playlist", Theme.font(Font.BOLD, 30), Theme.TEXT));
        c.gridy = 2; c.insets = new Insets(4, 0, 0, 0); headerText.add(plName, c);
        plInfo = Ui.shrinkable(Ui.label("Le tue playlist compaiono a sinistra", Theme.BODY, Theme.TEXT_2));
        c.gridy = 3; headerText.add(plInfo, c);
        plPlayAll = new Ui.PillButton("Riproduci", Icons.Type.PLAY, Ui.PillStyle.PRIMARY);
        plPlayAll.setEnabled(false);
        plPlayAll.addActionListener(e -> {
            if (selectedPlaylist == null) return;
            UserPlaylist pl = selectedPlaylist;
            List<SearchResultItem> tracks = plTracksModel.getTracks();
            runPlay(() -> engine.playPlaylist(pl.uri(), tracks));
        });
        JPanel btnRow = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        btnRow.add(plPlayAll);
        c.gridy = 4; c.insets = new Insets(14, 0, 0, 0); headerText.add(btnRow, c);
        header.add(headerText, BorderLayout.CENTER);

        plStatus = Ui.label("", Theme.SMALL, Theme.TEXT_2);
        plTracksTable = createTrackTable(plTracksModel, row -> {
            List<SearchResultItem> tracks = plTracksModel.getTracks();
            if (row < 0 || row >= tracks.size()) return;
            SearchResultItem item = tracks.get(row);
            String uri = selectedPlaylist != null ? selectedPlaylist.uri() : null;
            runPlay(() -> engine.playTrackInPlaylist(item, uri, row, tracks));
        }, true);

        JPanel body = Ui.transparent(new BorderLayout(0, 6));
        body.add(plStatus, BorderLayout.NORTH);
        body.add(Theme.scroll(plTracksTable), BorderLayout.CENTER);

        right.add(header, BorderLayout.NORTH);
        right.add(body, BorderLayout.CENTER);

        page.add(left, BorderLayout.WEST);
        page.add(right, BorderLayout.CENTER);
        return page;
    }

    private int hoverPlaylist = -1;

    private class PlaylistCellRenderer extends JComponent implements ListCellRenderer<UserPlaylist> {
        private UserPlaylist value;
        private boolean selected, hover;

        @Override
        public Component getListCellRendererComponent(JList<? extends UserPlaylist> list, UserPlaylist value, int index, boolean isSelected, boolean cellHasFocus) {
            this.value = value;
            this.selected = isSelected;
            this.hover = index == hoverPlaylist;
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int w = getWidth(), h = getHeight();
            if (selected || hover) {
                g2.setColor(selected ? Theme.SURFACE_HIGH : Theme.ROW_HOVER);
                g2.fill(new RoundRectangle2D.Float(0, 2, w - 4, h - 4, 12, 12));
            }
            boolean liked = SpotifyApiClient.isLikedTracks(value.id());
            if (liked) paintLikedCover(g2, 8, 8, h - 16, 6);
            else paintCover(g2, value.imageUrl(), 8, 8, h - 16, 6, playlistList);
            int tx = h + 4;
            g2.setFont(Theme.BODY_BOLD);
            g2.setColor(selected ? Theme.ACCENT : Theme.TEXT);
            drawClipped(g2, value.name(), tx, h / 2 - 3, w - tx - 10);
            g2.setFont(Theme.SMALL);
            g2.setColor(Theme.TEXT_2);
            String info = value.totalTracks() + " brani · " + (liked ? "La tua raccolta"
                    : value.isCollaborative() ? "Collaborativa" : value.ownerName());
            drawClipped(g2, info, tx, h / 2 + 15, w - tx - 10);
            g2.dispose();
        }
    }

    private void filterPlaylists() {
        String f = playlistFilter.getText().trim().toLowerCase(Locale.ROOT);
        playlistModel.clear();
        for (UserPlaylist p : allPlaylists) {
            if (f.isEmpty() || p.name().toLowerCase(Locale.ROOT).contains(f)) playlistModel.addElement(p);
        }
        playlistCount.setText(playlistModel.size() + " di " + allPlaylists.size() + " playlist");
    }

    private void reloadPlaylists() {
        String token = engine.getAccessToken();
        if (token == null) {
            plName.setText("Accedi a Spotify");
            plInfo.setText("Effettua l'accesso dalla pagina Impostazioni per vedere le tue playlist.");
            return;
        }
        playlistCount.setText("Caricamento…");
        actions.submit(() -> {
            try {
                String userId = engine.getCurrentUserId();
                if (userId == null || userId.isBlank()) {
                    SpotifyApiClient.UserProfile prof = engine.getApiClient().fetchUserProfile(token);
                    if (prof != null) userId = prof.id();
                }
                if (userId == null || userId.isBlank()) throw new IllegalStateException("ID utente non disponibile");
                List<UserPlaylist> list = engine.getApiClient().fetchUserPlaylists(token, userId,
                        engine.getConfig().isIncludeCollaborativePlaylists());
                SwingUtilities.invokeLater(() -> {
                    allPlaylists = list;
                    filterPlaylists();
                    if (list.isEmpty()) playlistCount.setText("Nessuna playlist creata da te");
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> playlistCount.setText("Errore API " + ex.getStatusCode() + ": " + ex.getMessage()));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> playlistCount.setText("Errore: " + ex.getMessage()));
            }
        });
    }

    private void loadPlaylistTracks(UserPlaylist pl) {
        selectedPlaylist = pl;
        boolean liked = SpotifyApiClient.isLikedTracks(pl.id());
        if (liked) plCover.setLiked(true); else plCover.setUrl(pl.imageUrl());
        plName.setText(pl.name());
        String owner = liked ? "La tua raccolta · " : pl.isCollaborative() ? "Collaborativa · " : "Di " + pl.ownerName() + " · ";
        plInfo.setText(owner + pl.totalTracks() + " brani");
        plStatus.setText("Caricamento dei brani…");
        plTracksModel.setTracks(List.of());
        plPlayAll.setEnabled(false);
        String token = engine.getAccessToken();
        if (token == null) return;
        actions.submit(() -> {
            try {
                List<SearchResultItem> tracks = engine.getApiClient().fetchPlaylistTracks(token, pl.id());
                SwingUtilities.invokeLater(() -> {
                    if (selectedPlaylist != pl) return;
                    plTracksModel.setTracks(tracks);
                    long totalMs = tracks.stream().mapToLong(SearchResultItem::durationMs).sum();
                    int shown = Math.max(tracks.size(), Math.min(pl.totalTracks(), SpotifyApiClient.MAX_PLAYLIST_TRACKS));
                    plInfo.setText(owner + (tracks.size() < shown ? tracks.size() + " di " + pl.totalTracks() : String.valueOf(tracks.size()))
                            + " brani · " + humanDuration(totalMs));
                    plStatus.setText(tracks.isEmpty()
                            ? (liked ? "Non hai ancora brani tra i preferiti." : "Questa playlist non contiene brani riproducibili.")
                            : (tracks.size() >= SpotifyApiClient.MAX_PLAYLIST_TRACKS && pl.totalTracks() > tracks.size()
                                ? "Mostrati i primi " + tracks.size() + " brani." : ""));
                    plPlayAll.setEnabled(!tracks.isEmpty());
                    if (!liked && (pl.imageUrl() == null || pl.imageUrl().isBlank()) && !tracks.isEmpty()) plCover.setUrl(tracks.get(0).imageUrl());
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> plStatus.setText("Errore " + ex.getStatusCode() + ": " + ex.getMessage()));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> plStatus.setText("Errore di caricamento: " + ex.getMessage()));
            }
        });
    }

    private static String humanDuration(long ms) {
        long min = ms / 60000;
        return min >= 60 ? (min / 60) + " h " + (min % 60) + " min" : min + " min";
    }

    // =====================================================================================
    // Pagina: Cerca
    // =====================================================================================

    private JComponent buildSearchPage() {
        JPanel page = Ui.transparent(new BorderLayout(0, 16));
        page.setBorder(new EmptyBorder(28, 32, 16, 32));

        JPanel head = Ui.transparent(new BorderLayout(0, 14));
        head.add(Ui.label("Cerca", Theme.H1, Theme.TEXT), BorderLayout.NORTH);
        searchField = new Ui.TextInput("Brani, artisti o album  (Ctrl+F)", Icons.Type.SEARCH, true);
        searchField.setFont(Theme.font(Font.PLAIN, 15));
        searchField.setBorder(new EmptyBorder(12, 42, 12, 16));
        searchField.setPreferredSize(new Dimension(520, 46));
        searchDebounce = new Timer(380, e -> performSearch(0));
        searchDebounce.setRepeats(false);
        searchField.getDocument().addDocumentListener(docListener(() -> {
            if (searchField.getText().trim().isEmpty()) {
                searchDebounce.stop();
                searchGeneration++;
                searchModel.setTracks(List.of());
                searchStatus.setText("Scrivi qualcosa per iniziare.");
                searchPrevBtn.setEnabled(false);
                searchNextBtn.setEnabled(false);
                searchPage.setText("");
            } else {
                searchDebounce.restart();
            }
        }));
        searchField.addActionListener(e -> {
            searchDebounce.stop();
            performSearch(0);
        });
        JPanel fieldRow = Ui.transparent(new BorderLayout());
        fieldRow.add(searchField, BorderLayout.WEST);
        head.add(fieldRow, BorderLayout.CENTER);
        searchStatus = Ui.label("Scrivi qualcosa per iniziare.", Theme.SMALL, Theme.TEXT_2);
        head.add(searchStatus, BorderLayout.SOUTH);

        searchTable = createTrackTable(searchModel, row -> {
            List<SearchResultItem> list = searchModel.getTracks();
            if (row < 0 || row >= list.size()) return;
            SearchResultItem item = list.get(row);
            runPlay(() -> engine.playTrack(item));
        }, true);

        JPanel pager = Ui.transparent(new FlowLayout(FlowLayout.CENTER, 10, 4));
        searchPrevBtn = new Ui.PillButton("Precedenti", Icons.Type.CHEVRON_LEFT, Ui.PillStyle.SECONDARY);
        searchPrevBtn.setEnabled(false);
        searchPrevBtn.addActionListener(e -> { if (searchOffset >= 10) performSearch(searchOffset - 10); });
        searchPage = Ui.label("", Theme.SMALL_BOLD, Theme.TEXT_2);
        searchNextBtn = new Ui.PillButton("Successivi", Icons.Type.CHEVRON_RIGHT, Ui.PillStyle.SECONDARY);
        searchNextBtn.setEnabled(false);
        searchNextBtn.addActionListener(e -> { if (searchOffset + 10 < searchTotal) performSearch(searchOffset + 10); });
        pager.add(searchPrevBtn);
        pager.add(searchPage);
        pager.add(searchNextBtn);

        page.add(head, BorderLayout.NORTH);
        page.add(Theme.scroll(searchTable), BorderLayout.CENTER);
        page.add(pager, BorderLayout.SOUTH);
        return page;
    }

    private void performSearch(int offset) {
        String query = searchField.getText().trim();
        if (query.isEmpty()) return;
        String token = engine.getAccessToken();
        if (token == null) {
            searchStatus.setText("Accedi a Spotify dalla pagina Impostazioni per cercare.");
            searchStatus.setForeground(Theme.WARNING);
            return;
        }
        int gen = ++searchGeneration;
        int off = Math.max(0, offset);
        searchStatus.setText("Ricerca di \"" + query + "\"…");
        searchStatus.setForeground(Theme.TEXT_2);
        actions.submit(() -> {
            try {
                SpotifyApiClient.SearchResultPage page = engine.getApiClient().search(token, query, off, 10);
                SwingUtilities.invokeLater(() -> {
                    if (gen != searchGeneration) return; // risposta di una ricerca superata
                    searchOffset = off;
                    searchTotal = page.total();
                    searchModel.setTracks(page.items());
                    searchModel.setIndexOffset(off);
                    int cur = off / 10 + 1;
                    int max = Math.max(1, (int) Math.ceil(searchTotal / 10.0));
                    searchPage.setText("Pagina " + cur + " di " + max);
                    searchPrevBtn.setEnabled(off >= 10);
                    searchNextBtn.setEnabled(off + 10 < searchTotal);
                    if (page.items().isEmpty()) {
                        searchStatus.setText("Nessun risultato per \"" + query + "\".");
                        searchStatus.setForeground(Theme.WARNING);
                    } else {
                        searchStatus.setText(String.format(Locale.ITALIAN, "%,d risultati per \"%s\"", searchTotal, query));
                        searchStatus.setForeground(Theme.TEXT_2);
                    }
                });
            } catch (SpotifyApiException ex) {
                SwingUtilities.invokeLater(() -> {
                    if (gen != searchGeneration) return;
                    searchStatus.setText("Errore " + ex.getStatusCode() + ": " + ex.getMessage());
                    searchStatus.setForeground(Theme.ERROR);
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    if (gen != searchGeneration) return;
                    searchStatus.setText("Errore di rete: " + ex.getMessage());
                    searchStatus.setForeground(Theme.ERROR);
                });
            }
        });
    }

    // =====================================================================================
    // Pagina: Wrapped
    // =====================================================================================

    private JComponent buildWrappedPage() {
        JPanel content = new Ui.VerticalScrollPanel(new GridBagLayout());
        content.setBorder(new EmptyBorder(28, 32, 24, 32));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1; c.anchor = GridBagConstraints.NORTHWEST;

        JPanel banner = new GradientBanner();
        banner.setLayout(new BorderLayout(0, 4));
        banner.setBorder(new EmptyBorder(26, 28, 26, 28));
        banner.add(Ui.label("Il tuo Wrapped", Theme.font(Font.BOLD, 30), Color.WHITE), BorderLayout.NORTH);
        wrBannerSub = Ui.label("Gli ascolti di almeno 30 secondi registrati da SpotLite, salvati sul tuo PC.", Theme.BODY, new Color(255, 255, 255, 210));
        banner.add(wrBannerSub, BorderLayout.CENTER);
        wrSyncStatus = Ui.label(" ", Theme.SMALL, new Color(255, 255, 255, 170));
        banner.add(wrSyncStatus, BorderLayout.SOUTH);
        c.gridy = 0; content.add(banner, c);

        JPanel metrics = Ui.transparent(new GridLayout(1, 3, 14, 0));
        wrMinutes = new Ui.StatCard(Icons.Type.WRAPPED, Theme.ACCENT, "Tempo di ascolto", "0 min", "Totale registrato");
        wrTracks = new Ui.StatCard(Icons.Type.CHECK, Theme.INFO, "Ascolti validi", "0", "Brani ≥ 30 secondi");
        wrStreak = new Ui.StatCard(Icons.Type.HEART, Theme.WARNING, "Serie di giorni", "0", "Giorni consecutivi");
        metrics.add(wrMinutes);
        metrics.add(wrTracks);
        metrics.add(wrStreak);
        c.gridy = 1; c.insets = new Insets(18, 0, 0, 0); content.add(metrics, c);

        JPanel tops = Ui.transparent(new GridLayout(1, 2, 14, 0));
        wrArtists = rankingCard(tops, "Artisti più ascoltati");
        wrTopTracks = rankingCard(tops, "Brani più ascoltati");
        c.gridy = 2; content.add(tops, c);

        Ui.RoundedPanel history = new Ui.RoundedPanel(new BorderLayout(0, 10), Theme.SURFACE, 18);
        history.setBorderColor(Theme.OUTLINE);
        history.setBorder(new EmptyBorder(16, 18, 12, 18));
        history.add(Ui.label("Cronologia recente", Theme.H3, Theme.TEXT), BorderLayout.NORTH);
        JTable historyTable = createSimpleTable(historyModel, new int[]{90, 260, 200, 110, 140});
        historyTable.getColumnModel().getColumn(4).setCellRenderer(new TextCell() {
            @Override protected Color colorFor(Object value) {
                return String.valueOf(value).startsWith("✓") ? Theme.ACCENT : Theme.TEXT_3;
            }
        });
        JScrollPane hs = Theme.scroll(historyTable);
        hs.setPreferredSize(new Dimension(0, 280));
        history.add(hs, BorderLayout.CENTER);
        c.gridy = 3; content.add(history, c);

        c.gridy = 4; c.weighty = 1; content.add(Box.createGlue(), c);
        return Theme.scroll(content);
    }

    private JPanel rankingCard(JPanel parent, String title) {
        Ui.RoundedPanel card = new Ui.RoundedPanel(new BorderLayout(0, 10), Theme.SURFACE, 18);
        card.setBorderColor(Theme.OUTLINE);
        card.setBorder(new EmptyBorder(16, 18, 14, 18));
        card.add(Ui.label(title, Theme.H3, Theme.TEXT), BorderLayout.NORTH);
        JPanel list = Ui.transparent(null);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        card.add(list, BorderLayout.CENTER);
        parent.add(card);
        return list;
    }

    private void fillRanking(JPanel list, List<WrappedTracker.LeaderEntry> entries, String empty) {
        list.removeAll();
        if (entries.isEmpty()) {
            list.add(Ui.label(empty, Theme.SMALL, Theme.TEXT_3));
        }
        int rank = 1;
        long max = entries.isEmpty() ? 1 : Math.max(1, entries.get(0).count());
        for (WrappedTracker.LeaderEntry e : entries) {
            JPanel row = Ui.transparent(new BorderLayout(12, 0));
            row.setBorder(new EmptyBorder(7, 0, 7, 0));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            JLabel r = Ui.label(String.valueOf(rank), Theme.font(Font.BOLD, 20), rank == 1 ? Theme.ACCENT : Theme.TEXT_3);
            r.setPreferredSize(new Dimension(26, 30));
            row.add(r, BorderLayout.WEST);
            JPanel mid = Ui.transparent(new BorderLayout(0, 4));
            mid.add(Ui.label(e.name(), Theme.BODY_BOLD, Theme.TEXT), BorderLayout.NORTH);
            mid.add(new MiniBar(e.count() / (double) max, rank == 1 ? Theme.ACCENT : Theme.TEXT_3), BorderLayout.SOUTH);
            row.add(mid, BorderLayout.CENTER);
            row.add(Ui.label(e.count() + (e.count() == 1 ? " ascolto" : " ascolti") + " · " + (e.durationSecs() / 60) + " min",
                    Theme.SMALL, Theme.TEXT_2), BorderLayout.EAST);
            list.add(row);
            rank++;
        }
        list.revalidate();
        list.repaint();
    }

    private void refreshWrapped() {
        WrappedTracker tr = engine.getTracker();
        if (tr.isSyncConfigured()) {
            int n = tr.devices().size();
            wrBannerSub.setText("Gli ascolti di almeno 30 secondi di tutti i tuoi dispositivi SpotLite"
                    + (n > 1 ? " (" + n + " dispositivi)." : "."));
        } else {
            wrBannerSub.setText("Gli ascolti di almeno 30 secondi registrati da SpotLite, salvati sul tuo PC.");
        }
        wrSyncStatus.setText(tr.isSyncConfigured() ? tr.syncStatus() : " ");
        long mins = tr.getStats().totalListeningSeconds / 60;
        wrMinutes.setValue(mins >= 120 ? String.format(Locale.ITALIAN, "%.1f ore", mins / 60.0) : mins + " min");
        wrTracks.setValue(String.valueOf(tr.getStats().totalTracksCompleted));
        wrStreak.setValue(tr.getStats().streakDays + (tr.getStats().streakDays == 1 ? " giorno" : " giorni"));
        fillRanking(wrArtists, tr.topArtists(5), "Ancora nessun artista registrato.");
        fillRanking(wrTopTracks, tr.topTracks(5), "Ancora nessun brano registrato.");

        List<Object[]> rows = new ArrayList<>();
        for (PlayedTrackEntry en : tr.getStats().recentHistory) {
            rows.add(new Object[]{
                    en.timestamp(), en.title(), en.artist(),
                    Theme.formatDuration(en.playedSeconds()) + " / " + Theme.formatDuration(en.totalSeconds()),
                    en.qualifiedForWrapped() ? "✓ Conteggiato" : "Scartato (< 30 s)"
            });
        }
        historyModel.setRows(rows);
    }

    // =====================================================================================
    // Pagina: Dispositivi
    // =====================================================================================

    private JComponent buildDevicesPage() {
        JPanel content = new Ui.VerticalScrollPanel(new GridBagLayout());
        content.setBorder(new EmptyBorder(28, 32, 24, 32));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1; c.anchor = GridBagConstraints.NORTHWEST;

        JPanel head = Ui.transparent(new BorderLayout());
        head.add(Ui.label("Dispositivi", Theme.H1, Theme.TEXT), BorderLayout.WEST);
        JPanel headBtns = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        Ui.PillButton refresh = new Ui.PillButton("Aggiorna", Icons.Type.REFRESH, Ui.PillStyle.SECONDARY);
        refresh.addActionListener(e -> refreshDeviceList(true));
        Ui.PillButton web = new Ui.PillButton("Web Player", Icons.Type.EXTERNAL, Ui.PillStyle.SECONDARY);
        web.setToolTipText("Avvia il Web Playback SDK in una finestra del browser in background");
        web.addActionListener(e -> run(engine::openWebConnectPlayer));
        headBtns.add(refresh);
        headBtns.add(web);
        head.add(headBtns, BorderLayout.EAST);
        c.gridy = 0; content.add(head, c);

        // Motore nativo
        Ui.RoundedPanel nativeCard = new Ui.RoundedPanel(new BorderLayout(16, 0), Theme.SURFACE, 18);
        nativeCard.setBorderColor(Theme.OUTLINE);
        nativeCard.setBorder(new EmptyBorder(18, 20, 18, 20));
        nativeCard.add(new JLabel(Icons.of(Icons.Type.SPEAKER, 34, Theme.ACCENT)), BorderLayout.WEST);
        JPanel nt = Ui.transparent(new GridLayout(3, 1, 0, 4));
        nt.add(Ui.label("Motore audio nativo (librespot-java)", Theme.H3, Theme.TEXT));
        nativeDetail = Ui.label("Ricevitore Spotify Connect locale: audio OGG Vorbis decodificato via Java Sound.", Theme.SMALL, Theme.TEXT_2);
        nt.add(nativeDetail);
        JPanel pillRow = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        nativeStatus = new Ui.StatusPill();
        nativeStatus.set("Inizializzazione…", Theme.WARNING);
        pillRow.add(nativeStatus);
        nt.add(pillRow);
        nativeCard.add(nt, BorderLayout.CENTER);
        JPanel nb = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 8, 12));
        Ui.PillButton restart = new Ui.PillButton("Riavvia", Icons.Type.REFRESH, Ui.PillStyle.SECONDARY);
        restart.addActionListener(e -> {
            var le = engine.getLibrespotEngine();
            if (le == null) return;
            toast("Riavvio del motore nativo…", Theme.TEXT_2);
            actions.submit(() -> {
                le.restart();
                toast("Motore nativo riavviato", Theme.ACCENT);
                SwingUtilities.invokeLater(this::refreshDevices);
            });
        });
        Ui.PillButton logs = new Ui.PillButton("Log", Icons.Type.LOG, Ui.PillStyle.GHOST);
        logs.addActionListener(e -> showNativeLogs());
        nb.add(restart);
        nb.add(logs);
        nativeCard.add(nb, BorderLayout.EAST);
        c.gridy = 1; c.insets = new Insets(20, 0, 0, 0); content.add(nativeCard, c);

        c.gridy = 2; c.insets = new Insets(24, 0, 8, 0); content.add(Ui.overline("Dispositivi Spotify Connect"), c);
        devicesList = Ui.transparent(null);
        devicesList.setLayout(new BoxLayout(devicesList, BoxLayout.Y_AXIS));
        c.gridy = 3; c.insets = new Insets(0, 0, 0, 0); content.add(devicesList, c);

        Ui.RoundedPanel logCard = new Ui.RoundedPanel(new BorderLayout(0, 10), Theme.SURFACE, 18);
        logCard.setBorderColor(Theme.OUTLINE);
        logCard.setBorder(new EmptyBorder(16, 18, 12, 18));
        JPanel lh = Ui.transparent(new BorderLayout());
        lh.add(Ui.label("Diagnostica chiamate Web API", Theme.H3, Theme.TEXT), BorderLayout.WEST);
        Ui.PillButton openLogs = new Ui.PillButton("Cartella log", Icons.Type.EXTERNAL, Ui.PillStyle.GHOST);
        openLogs.addActionListener(e -> {
            try {
                Desktop.getDesktop().open(new File(System.getProperty("spotlite.log.dir", "logs")));
            } catch (Exception ex) {
                toast("Impossibile aprire la cartella dei log: " + ex.getMessage(), Theme.ERROR);
            }
        });
        lh.add(openLogs, BorderLayout.EAST);
        logCard.add(lh, BorderLayout.NORTH);
        JTable logsTable = createSimpleTable(logsModel, new int[]{70, 60, 420, 50, 260});
        logsTable.getColumnModel().getColumn(3).setCellRenderer(new TextCell() {
            @Override protected Color colorFor(Object value) {
                try {
                    int code = Integer.parseInt(String.valueOf(value));
                    return code >= 400 ? Theme.ERROR : code >= 300 ? Theme.WARNING : Theme.ACCENT;
                } catch (Exception e) {
                    return Theme.TEXT_2;
                }
            }
        });
        JScrollPane ls = Theme.scroll(logsTable);
        ls.setPreferredSize(new Dimension(0, 260));
        logCard.add(ls, BorderLayout.CENTER);
        c.gridy = 4; c.insets = new Insets(24, 0, 0, 0); content.add(logCard, c);

        c.gridy = 5; c.weighty = 1; content.add(Box.createGlue(), c);
        return Theme.scroll(content);
    }

    private void refreshDevices() {
        devicesList.removeAll();
        List<SpotifyDevice> devs = engine.getAvailableDevices();
        String activeId = engine.getActiveDeviceId();
        if (devs.isEmpty()) {
            JTextArea empty = Ui.paragraph("Nessun dispositivo rilevato. Avvia il Web Player, apri Spotify su un altro dispositivo oppure attendi che il motore nativo si registri.", Theme.BODY, Theme.TEXT_2);
            empty.setAlignmentX(Component.LEFT_ALIGNMENT);
            empty.setBorder(new EmptyBorder(8, 4, 8, 4));
            devicesList.add(empty);
        }
        for (SpotifyDevice d : devs) {
            boolean active = d.isActive() || d.id().equalsIgnoreCase(activeId);
            Ui.RoundedPanel row = new Ui.RoundedPanel(new BorderLayout(14, 0), active ? Theme.alpha(Theme.ACCENT, 20) : Theme.SURFACE, 14);
            row.setBorderColor(active ? Theme.alpha(Theme.ACCENT, 90) : Theme.OUTLINE);
            row.setBorder(new EmptyBorder(12, 16, 12, 14));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.add(new JLabel(Icons.of(deviceIcon(d.type()), 24, active ? Theme.ACCENT : Theme.TEXT_2)), BorderLayout.WEST);
            JPanel t = Ui.transparent(new GridLayout(2, 1, 0, 2));
            t.add(Ui.label(d.name(), Theme.BODY_BOLD, active ? Theme.ACCENT : Theme.TEXT));
            t.add(Ui.label(d.type() + " · volume " + d.volumePercent() + "%" + (d.isRestricted() ? " · controllo limitato" : ""), Theme.SMALL, Theme.TEXT_2));
            row.add(t, BorderLayout.CENTER);
            if (active) {
                Ui.StatusPill p = new Ui.StatusPill();
                p.set("In uso", Theme.ACCENT);
                JPanel pw = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 6));
                pw.add(p);
                row.add(pw, BorderLayout.EAST);
            } else {
                Ui.PillButton b = new Ui.PillButton("Riproduci qui", null, Ui.PillStyle.SECONDARY);
                b.setEnabled(!d.isRestricted());
                b.addActionListener(e -> transferTo(d));
                row.add(b, BorderLayout.EAST);
            }
            devicesList.add(row);
            devicesList.add(Box.createVerticalStrut(8));
        }
        devicesList.revalidate();
        devicesList.repaint();

        var le = engine.getLibrespotEngine();
        if (le != null) {
            if (le.isRunning()) {
                String port = le.getZeroconfPort() > 0 ? " · porta Zeroconf " + le.getZeroconfPort() : "";
                nativeStatus.set("Attivo come \"" + le.getDeviceName() + "\"" + port, Theme.ACCENT);
            } else if (!le.isJarAvailable()) {
                nativeStatus.set("Motore non disponibile (librespot-player.jar mancante)", Theme.ERROR);
            } else {
                nativeStatus.set("Non in esecuzione", Theme.WARNING);
            }
        }

        List<Object[]> rows = new ArrayList<>();
        List<SpotifyApiClient.ApiLogEntry> logs = new ArrayList<>(engine.getApiClient().getDiagnosticLogs());
        for (int i = logs.size() - 1; i >= 0; i--) {
            SpotifyApiClient.ApiLogEntry l = logs.get(i);
            String time = l.timestamp().toString();
            time = time.length() >= 19 ? time.substring(11, 19) : time;
            rows.add(new Object[]{time, l.method(), l.url(), l.statusCode(), l.details()});
        }
        logsModel.setRows(rows);
    }

    private void showNativeLogs() {
        JDialog dlg = new JDialog(this, "Log del motore nativo", false);
        dlg.setSize(820, 460);
        dlg.setLocationRelativeTo(this);
        JPanel p = new JPanel(new BorderLayout(0, 12));
        p.setBackground(Theme.SURFACE);
        p.setBorder(new EmptyBorder(16, 16, 16, 16));
        JTextArea ta = new JTextArea();
        ta.setBackground(Theme.BG);
        ta.setForeground(Theme.TEXT);
        ta.setCaretColor(Theme.ACCENT);
        ta.setFont(Theme.MONO);
        ta.setEditable(false);
        ta.setBorder(new EmptyBorder(10, 12, 10, 12));
        var le = engine.getLibrespotEngine();
        String text = le == null ? "" : String.join("\n", le.getRecentLogs());
        ta.setText(text.isBlank() ? "(Nessun log recente)" : text);
        p.add(Ui.label("Output di librespot-java", Theme.H3, Theme.TEXT), BorderLayout.NORTH);
        p.add(Theme.scroll(ta), BorderLayout.CENTER);
        JPanel btns = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        Ui.PillButton copy = new Ui.PillButton("Copia", null, Ui.PillStyle.SECONDARY);
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(ta.getText()), null));
        Ui.PillButton close = new Ui.PillButton("Chiudi", null, Ui.PillStyle.PRIMARY);
        close.addActionListener(e -> dlg.dispose());
        btns.add(copy);
        btns.add(close);
        p.add(btns, BorderLayout.SOUTH);
        dlg.setContentPane(p);
        dlg.setVisible(true);
    }

    // =====================================================================================
    // Pagina: Impostazioni
    // =====================================================================================

    private JComponent buildSettingsPage() {
        JPanel content = new Ui.VerticalScrollPanel(new GridBagLayout());
        content.setBorder(new EmptyBorder(28, 32, 24, 32));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1; c.anchor = GridBagConstraints.NORTHWEST;

        c.gridy = 0; content.add(Ui.label("Impostazioni", Theme.H1, Theme.TEXT), c);

        // Account
        Ui.RoundedPanel account = new Ui.RoundedPanel(new BorderLayout(18, 0), Theme.SURFACE, 18);
        account.setBorderColor(Theme.OUTLINE);
        account.setBorder(new EmptyBorder(20, 20, 20, 20));
        settingsAvatar = new AvatarView();
        account.add(settingsAvatar, BorderLayout.WEST);
        JPanel at = Ui.transparent(new GridLayout(3, 1, 0, 4));
        settingsName = Ui.label("Ospite", Theme.H2, Theme.TEXT);
        JPanel pr = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        settingsStatus = new Ui.StatusPill();
        settingsStatus.set("Non connesso", Theme.TEXT_2);
        pr.add(settingsStatus);
        settingsUserId = Ui.label("", Theme.SMALL, Theme.TEXT_3);
        at.add(settingsName);
        at.add(pr);
        at.add(settingsUserId);
        account.add(at, BorderLayout.CENTER);
        JPanel ab = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 8, 18));
        settingsLogin = new Ui.PillButton("Accedi con Spotify", Icons.Type.USER, Ui.PillStyle.PRIMARY);
        settingsLogin.addActionListener(e -> engine.startOAuthLogin());
        settingsLogout = new Ui.PillButton("Esci", Icons.Type.LOGOUT, Ui.PillStyle.DANGER);
        settingsLogout.addActionListener(e -> {
            int ok = JOptionPane.showConfirmDialog(this, "Vuoi disconnettere l'account Spotify da SpotLite?", "Disconnetti", JOptionPane.YES_NO_OPTION);
            if (ok == JOptionPane.YES_OPTION) run(engine::disconnect);
        });
        ab.add(settingsLogin);
        ab.add(settingsLogout);
        account.add(ab, BorderLayout.EAST);
        c.gridy = 1; c.insets = new Insets(20, 0, 0, 0); content.add(account, c);

        // Preferenze
        Ui.RoundedPanel prefs = new Ui.RoundedPanel(new GridBagLayout(), Theme.SURFACE, 18);
        prefs.setBorderColor(Theme.OUTLINE);
        prefs.setBorder(new EmptyBorder(20, 22, 20, 22));
        GridBagConstraints f = new GridBagConstraints();
        f.gridx = 0; f.fill = GridBagConstraints.HORIZONTAL; f.weightx = 1; f.anchor = GridBagConstraints.WEST;
        AppConfig cfg = engine.getConfig();

        f.gridy = 0; prefs.add(Ui.label("Preferenze", Theme.H3, Theme.TEXT), f);

        f.gridy = 1; f.insets = new Insets(16, 0, 6, 0); prefs.add(Ui.overline("Nome del dispositivo Spotify Connect"), f);
        settingsDeviceName = new Ui.TextInput("SpotLite", null, false);
        settingsDeviceName.setText(cfg.getDeviceName());
        f.gridy = 2; f.insets = new Insets(0, 0, 0, 0); prefs.add(settingsDeviceName, f);

        f.gridy = 3; f.insets = new Insets(16, 0, 6, 0); prefs.add(Ui.overline("Qualità audio (kbps)"), f);
        settingsBitrate = new Ui.Segmented(new String[]{"96", "160", "320"}, 2);
        settingsBitrate.setSelected(cfg.getBitrate());
        JPanel br = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        br.add(settingsBitrate);
        f.gridy = 4; f.insets = new Insets(0, 0, 0, 0); prefs.add(br, f);

        settingsCollab = new Ui.ToggleSwitch(cfg.isIncludeCollaborativePlaylists());
        JPanel collabRow = Ui.transparent(new BorderLayout(12, 0));
        collabRow.add(settingsCollab, BorderLayout.WEST);
        collabRow.add(Ui.label("Mostra anche le playlist collaborative create da altri utenti", Theme.BODY, Theme.TEXT), BorderLayout.CENTER);
        f.gridy = 5; f.insets = new Insets(18, 0, 0, 0); prefs.add(collabRow, f);

        f.gridy = 6; f.insets = new Insets(20, 0, 6, 0); prefs.add(Ui.overline("Client ID sviluppatore Spotify (opzionale)"), f);
        JTextArea cidHelp = Ui.paragraph("Usa un Client ID creato su developer.spotify.com (Redirect URI http://127.0.0.1:5588/login) se ricevi l'errore 429 per quota condivisa esaurita. Cambiarlo richiede un nuovo accesso.", Theme.SMALL, Theme.TEXT_2);
        f.gridy = 7; f.insets = new Insets(0, 0, 8, 0); prefs.add(cidHelp, f);
        settingsClientId = new Ui.TextInput("Client ID predefinito", Icons.Type.SETTINGS, false);
        settingsClientId.setText(cfg.getClientId() != null ? cfg.getClientId() : "");
        f.gridy = 8; f.insets = new Insets(0, 0, 0, 0); prefs.add(settingsClientId, f);

        JPanel save = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        Ui.PillButton saveBtn = new Ui.PillButton("Salva", Icons.Type.CHECK, Ui.PillStyle.PRIMARY);
        settingsSaved = Ui.label("", Theme.SMALL_BOLD, Theme.ACCENT);
        settingsSaved.setBorder(new EmptyBorder(0, 14, 0, 0));
        saveBtn.addActionListener(e -> saveSettings());
        save.add(saveBtn);
        save.add(settingsSaved);
        f.gridy = 9; f.insets = new Insets(22, 0, 0, 0); prefs.add(save, f);
        c.gridy = 2; c.insets = new Insets(16, 0, 0, 0); content.add(prefs, c);

        // Informazioni
        Ui.RoundedPanel about = new Ui.RoundedPanel(new BorderLayout(14, 0), Theme.SURFACE, 18);
        about.setBorderColor(Theme.OUTLINE);
        about.setBorder(new EmptyBorder(18, 20, 18, 20));
        about.add(new JLabel(Icons.of(Icons.Type.LOGO, 36, Theme.ACCENT)), BorderLayout.WEST);
        JPanel abt = Ui.transparent(new GridLayout(2, 1, 0, 2));
        abt.add(Ui.label("SpotLite Desktop " + VERSION, Theme.BODY_BOLD, Theme.TEXT));
        abt.add(Ui.label("Java " + System.getProperty("java.version") + " · dati in " + AppConfig.getAppDir(), Theme.SMALL, Theme.TEXT_3));
        about.add(abt, BorderLayout.CENTER);
        Ui.PillButton folder = new Ui.PillButton("Apri cartella dati", Icons.Type.EXTERNAL, Ui.PillStyle.GHOST);
        folder.addActionListener(e -> {
            try {
                Desktop.getDesktop().open(AppConfig.getAppDir().toFile());
            } catch (Exception ex) {
                toast("Impossibile aprire la cartella: " + ex.getMessage(), Theme.ERROR);
            }
        });
        about.add(folder, BorderLayout.EAST);
        c.gridy = 4; content.add(about, c);

        c.gridy = 3; content.add(buildWrappedSyncCard(), c);

        c.gridy = 5; c.weighty = 1; content.add(Box.createGlue(), c);
        return Theme.scroll(content);
    }

    /** Collegamento al SpotLite Wrapped Server: statistiche Wrapped comuni a PC e telefono. */
    private JComponent buildWrappedSyncCard() {
        Ui.RoundedPanel card = new Ui.RoundedPanel(new GridBagLayout(), Theme.SURFACE, 18);
        card.setBorderColor(Theme.OUTLINE);
        card.setBorder(new EmptyBorder(20, 22, 20, 22));
        GridBagConstraints f = new GridBagConstraints();
        f.gridx = 0; f.fill = GridBagConstraints.HORIZONTAL; f.weightx = 1; f.anchor = GridBagConstraints.WEST;
        AppConfig cfg = engine.getConfig();

        f.gridy = 0; card.add(Ui.label("Wrapped condiviso", Theme.H3, Theme.TEXT), f);
        JTextArea help = Ui.paragraph("Collega SpotLite al tuo SpotLite Wrapped Server (raggiungibile con Tailscale) per avere "
                + "le stesse statistiche su PC e telefono. Indirizzo e codice di abbinamento si ottengono dal server.", Theme.SMALL, Theme.TEXT_2);
        f.gridy = 1; f.insets = new Insets(8, 0, 0, 0); card.add(help, f);

        f.gridy = 2; f.insets = new Insets(16, 0, 6, 0); card.add(Ui.overline("Indirizzo del server"), f);
        settingsWrappedUrl = new Ui.TextInput("https://nome-server.nome-rete.ts.net", null, false);
        settingsWrappedUrl.setText(cfg.getWrappedServerUrl());
        f.gridy = 3; f.insets = new Insets(0, 0, 0, 0); card.add(settingsWrappedUrl, f);

        f.gridy = 4; f.insets = new Insets(16, 0, 6, 0); card.add(Ui.overline("Codice di abbinamento"), f);
        settingsWrappedToken = new Ui.TextInput("Codice mostrato dal server", null, false);
        settingsWrappedToken.setText(cfg.getWrappedServerToken());
        f.gridy = 5; f.insets = new Insets(0, 0, 0, 0); card.add(settingsWrappedToken, f);

        JPanel btns = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        Ui.PillButton saveBtn = new Ui.PillButton("Salva e sincronizza", Icons.Type.CHECK, Ui.PillStyle.PRIMARY);
        saveBtn.addActionListener(e -> saveWrappedSync());
        Ui.PillButton checkBtn = new Ui.PillButton("Verifica collegamento", Icons.Type.REFRESH, Ui.PillStyle.SECONDARY);
        checkBtn.addActionListener(e -> checkWrappedSync());
        btns.add(saveBtn);
        btns.add(Box.createHorizontalStrut(8));
        btns.add(checkBtn);
        f.gridy = 6; f.insets = new Insets(20, 0, 0, 0); card.add(btns, f);

        settingsWrappedStatus = Ui.label(engine.getTracker().syncStatus(), Theme.SMALL, Theme.TEXT_2);
        f.gridy = 7; f.insets = new Insets(12, 0, 0, 0); card.add(settingsWrappedStatus, f);
        return card;
    }

    private void saveWrappedSync() {
        String url = WrappedLog.normalizeUrl(settingsWrappedUrl.getText());
        String token = settingsWrappedToken.getText().trim();
        settingsWrappedUrl.setText(url);
        AppConfig c = engine.getConfig().copy();
        c.setWrappedServerUrl(url);
        c.setWrappedServerToken(token);
        settingsWrappedStatus.setText(url.isEmpty() || token.isEmpty()
                ? "Sincronizzazione disattivata: le statistiche restano su questo PC."
                : "Sincronizzazione in corso…");
        run(() -> {
            engine.updateConfig(c);
            engine.getTracker().syncNow();
        });
    }

    private void checkWrappedSync() {
        String url = settingsWrappedUrl.getText();
        String token = settingsWrappedToken.getText();
        settingsWrappedStatus.setText("Verifica in corso…");
        run(() -> {
            WrappedLog.SyncResult r = WrappedTracker.checkServer(url, token);
            SwingUtilities.invokeLater(() -> settingsWrappedStatus.setText(
                    r.ok() ? "✓ Server raggiungibile e codice corretto" : r.message()));
        });
    }

    private void saveSettings() {
        AppConfig c = engine.getConfig().copy();
        String cid = settingsClientId.getText().trim();
        c.setClientId(cid.isBlank() ? null : cid);
        String name = settingsDeviceName.getText().trim();
        c.setDeviceName(name.isBlank() ? engine.getConfig().getDeviceName() : name);
        c.setBitrate(settingsBitrate.getSelected());
        boolean collabChanged = c.isIncludeCollaborativePlaylists() != settingsCollab.isSelected();
        c.setIncludeCollaborativePlaylists(settingsCollab.isSelected());
        run(() -> engine.updateConfig(c));
        settingsSaved.setText("Impostazioni salvate");
        Timer t = new Timer(3000, e -> settingsSaved.setText(""));
        t.setRepeats(false);
        t.start();
        if (collabChanged) {
            allPlaylists = List.of();
            playlistModel.clear();
        }
    }

    // =====================================================================================
    // Tabelle
    // =====================================================================================

    private interface RowAction { void run(int row); }

    /** Tabella brani: #, Titolo (copertina + artista), Album, Durata. */
    private JTable createTrackTable(TrackTableModel model, RowAction onPlay, boolean showAlbum) {
        JTable t = new JTable(model) {
            @Override public boolean getScrollableTracksViewportWidth() { return true; }
        };
        styleTable(t, 58);
        t.getColumnModel().getColumn(0).setMaxWidth(52);
        t.getColumnModel().getColumn(0).setPreferredWidth(52);
        t.getColumnModel().getColumn(1).setPreferredWidth(420);
        t.getColumnModel().getColumn(2).setPreferredWidth(260);
        t.getColumnModel().getColumn(3).setMaxWidth(80);
        t.getColumnModel().getColumn(3).setPreferredWidth(80);
        t.getColumnModel().getColumn(0).setCellRenderer(new IndexCell(model));
        t.getColumnModel().getColumn(1).setCellRenderer(new TitleCell(model));
        t.getColumnModel().getColumn(2).setCellRenderer(new TextCell());
        TextCell dur = new TextCell();
        dur.alignRight = true;
        t.getColumnModel().getColumn(3).setCellRenderer(dur);
        if (!showAlbum) t.removeColumn(t.getColumnModel().getColumn(2));
        t.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int row = t.rowAtPoint(e.getPoint());
                int col = t.columnAtPoint(e.getPoint());
                if (row >= 0 && (e.getClickCount() >= 2 || col == 0)) onPlay.run(t.convertRowIndexToModel(row));
            }
        });
        t.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "play");
        t.getActionMap().put("play", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) {
                int row = t.getSelectedRow();
                if (row >= 0) onPlay.run(t.convertRowIndexToModel(row));
            }
        });
        return t;
    }

    private JTable createSimpleTable(SimpleTableModel model, int[] widths) {
        JTable t = new JTable(model) {
            @Override public boolean getScrollableTracksViewportWidth() { return true; }
        };
        styleTable(t, 34);
        TextCell cell = new TextCell();
        for (int i = 0; i < widths.length && i < t.getColumnCount(); i++) {
            t.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            t.getColumnModel().getColumn(i).setCellRenderer(cell);
        }
        return t;
    }

    private void styleTable(JTable t, int rowHeight) {
        t.setOpaque(false);
        t.setRowHeight(rowHeight);
        t.setShowGrid(false);
        t.setIntercellSpacing(new Dimension(0, 0));
        t.setFillsViewportHeight(true);
        t.setBackground(new Color(0, 0, 0, 0));
        t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        t.setFocusable(true);
        t.putClientProperty("hoverRow", -1);
        t.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int r = t.rowAtPoint(e.getPoint());
                if (!Integer.valueOf(r).equals(t.getClientProperty("hoverRow"))) {
                    t.putClientProperty("hoverRow", r);
                    t.repaint();
                }
            }
        });
        t.addMouseListener(new MouseAdapter() {
            @Override public void mouseExited(MouseEvent e) {
                t.putClientProperty("hoverRow", -1);
                t.repaint();
            }
        });
        JTableHeader h = t.getTableHeader();
        h.setReorderingAllowed(false);
        h.setOpaque(false);
        h.setDefaultRenderer((table, value, isSelected, hasFocus, row, column) -> {
            JLabel l = Ui.label(String.valueOf(value).toUpperCase(Locale.ROOT), Theme.CAPTION, Theme.TEXT_3);
            l.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.OUTLINE), new EmptyBorder(8, 12, 8, 12)));
            if (column == table.getColumnCount() - 1 && table.getModel() instanceof TrackTableModel) l.setHorizontalAlignment(SwingConstants.RIGHT);
            return l;
        });
    }

    private static final class TrackTableModel extends AbstractTableModel {
        private List<SearchResultItem> tracks = List.of();
        private int indexOffset = 0;

        void setTracks(List<SearchResultItem> t) {
            tracks = List.copyOf(t);
            indexOffset = 0;
            fireTableDataChanged();
        }

        void setIndexOffset(int off) { indexOffset = off; fireTableDataChanged(); }

        List<SearchResultItem> getTracks() { return tracks; }

        SearchResultItem get(int row) { return row >= 0 && row < tracks.size() ? tracks.get(row) : null; }

        @Override public int getRowCount() { return tracks.size(); }
        @Override public int getColumnCount() { return 4; }

        @Override
        public String getColumnName(int c) {
            return switch (c) { case 0 -> "#"; case 1 -> "Titolo"; case 2 -> "Album"; default -> "Durata"; };
        }

        @Override
        public Object getValueAt(int r, int c) {
            SearchResultItem t = tracks.get(r);
            return switch (c) {
                case 0 -> r + 1 + indexOffset;
                case 1 -> t.title();
                case 2 -> t.album();
                default -> Theme.formatDuration(t.durationMs() / 1000);
            };
        }
    }

    private static final class SimpleTableModel extends AbstractTableModel {
        private final String[] cols;
        private List<Object[]> rows = List.of();

        SimpleTableModel(String... cols) { this.cols = cols; }

        void setRows(List<Object[]> r) { rows = r; fireTableDataChanged(); }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    /** Base dei renderer: disegna sfondo hover/selezione. */
    private abstract static class RowCell extends JComponent implements TableCellRenderer {
        protected JTable table;
        protected Object value;
        protected int row;
        protected boolean selected, hover;

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            this.table = table;
            this.value = value;
            this.row = row;
            this.selected = isSelected;
            Object h = table.getClientProperty("hoverRow");
            this.hover = h instanceof Integer i && i == row;
            return this;
        }

        @Override
        protected final void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            if (selected || hover) {
                g2.setColor(selected ? Theme.ROW_SELECTED : Theme.ROW_HOVER);
                g2.fillRect(0, 0, getWidth(), getHeight());
            }
            paintCell(g2);
            g2.dispose();
        }

        protected abstract void paintCell(Graphics2D g2);
    }

    private static class TextCell extends RowCell {
        boolean alignRight = false;

        protected Color colorFor(Object value) { return Theme.TEXT_2; }

        @Override
        protected void paintCell(Graphics2D g2) {
            g2.setFont(Theme.BODY);
            g2.setColor(colorFor(value));
            String s = value == null ? "" : String.valueOf(value);
            FontMetrics fm = g2.getFontMetrics();
            int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            if (alignRight) {
                g2.drawString(s, getWidth() - 14 - fm.stringWidth(s), y);
            } else {
                drawClipped(g2, s, 12, y, getWidth() - 24);
            }
        }
    }

    private boolean isPlayingUri(String uri) {
        String cur = engine.getCurrentTrack().getUri();
        return uri != null && cur != null && !cur.isBlank() && cur.equalsIgnoreCase(uri);
    }

    private class IndexCell extends RowCell {
        private final TrackTableModel model;

        IndexCell(TrackTableModel m) { this.model = m; }

        @Override
        protected void paintCell(Graphics2D g2) {
            SearchResultItem t = model.get(table.convertRowIndexToModel(row));
            boolean current = t != null && isPlayingUri(t.uri());
            int s = 16;
            if (hover) {
                Graphics2D gi = (Graphics2D) g2.create();
                gi.translate((getWidth() - s) / 2.0, (getHeight() - s) / 2.0);
                gi.scale(s / 24.0, s / 24.0);
                gi.setColor(Theme.TEXT);
                Icons.paint(gi, current && engine.getPlaybackState() == PlaybackState.PLAYING ? Icons.Type.PAUSE : Icons.Type.PLAY, Theme.TEXT);
                gi.dispose();
            } else if (current) {
                Graphics2D gi = (Graphics2D) g2.create();
                gi.translate((getWidth() - s) / 2.0, (getHeight() - s) / 2.0);
                gi.scale(s / 24.0, s / 24.0);
                gi.setColor(Theme.ACCENT);
                Icons.paint(gi, Icons.Type.WRAPPED, Theme.ACCENT);
                gi.dispose();
            } else {
                g2.setFont(Theme.BODY);
                g2.setColor(Theme.TEXT_3);
                String s2 = String.valueOf(value);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(s2, (getWidth() - fm.stringWidth(s2)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            }
        }
    }

    private class TitleCell extends RowCell {
        private final TrackTableModel model;

        TitleCell(TrackTableModel m) { this.model = m; }

        @Override
        protected void paintCell(Graphics2D g2) {
            SearchResultItem t = model.get(table.convertRowIndexToModel(row));
            if (t == null) return;
            int h = getHeight();
            int cs = h - 16;
            paintCover(g2, t.imageUrl(), 8, 8, cs, 6, table);
            int tx = cs + 22;
            boolean current = isPlayingUri(t.uri());
            g2.setFont(Theme.BODY_BOLD);
            g2.setColor(current ? Theme.ACCENT : Theme.TEXT);
            drawClipped(g2, t.title(), tx, h / 2 - 3, getWidth() - tx - 10);
            g2.setFont(Theme.SMALL);
            g2.setColor(Theme.TEXT_2);
            drawClipped(g2, t.artist(), tx, h / 2 + 15, getWidth() - tx - 10);
        }
    }

    /** Copertina della raccolta "Brani preferiti": gradiente viola→verde con cuore bianco. */
    private static void paintLikedCover(Graphics2D g2, int x, int y, int size, int radius) {
        Shape oldClip = g2.getClip();
        RoundRectangle2D shape = new RoundRectangle2D.Float(x, y, size, size, radius * 2, radius * 2);
        g2.clip(shape);
        g2.setPaint(new GradientPaint(x, y, new Color(0x4B2BD6), x + size, y + size, new Color(0x1ED760)));
        g2.fill(shape);
        int is = (int) (size * 0.42);
        Graphics2D gi = (Graphics2D) g2.create();
        gi.translate(x + (size - is) / 2.0, y + (size - is) / 2.0);
        gi.scale(is / 24.0, is / 24.0);
        gi.setColor(Color.WHITE);
        Icons.paint(gi, Icons.Type.HEART, Color.WHITE);
        gi.dispose();
        g2.setClip(oldClip);
    }

    /** Disegna una copertina dalla cache (caricandola in background se necessario). */
    private static void paintCover(Graphics2D g2, String url, int x, int y, int size, int radius, JComponent repaintTarget) {
        BufferedImage img = ImageCache.get().peek(url);
        Shape oldClip = g2.getClip();
        RoundRectangle2D shape = new RoundRectangle2D.Float(x, y, size, size, radius * 2, radius * 2);
        g2.clip(shape);
        if (img != null) {
            g2.drawImage(img, x, y, size, size, null);
        } else {
            g2.setPaint(new GradientPaint(x, y, Theme.SURFACE_HIGHEST, x + size, y + size, Theme.SURFACE_HIGH));
            g2.fill(shape);
            int is = (int) (size * 0.45);
            Graphics2D gi = (Graphics2D) g2.create();
            gi.translate(x + (size - is) / 2.0, y + (size - is) / 2.0);
            gi.scale(is / 24.0, is / 24.0);
            gi.setColor(Theme.TEXT_3);
            Icons.paint(gi, Icons.Type.MUSIC, Theme.TEXT_3);
            gi.dispose();
            if (url != null && !url.isBlank()) ImageCache.get().load(url, loaded -> { if (loaded != null) repaintTarget.repaint(); });
        }
        g2.setClip(oldClip);
    }

    private static void drawClipped(Graphics2D g2, String text, int x, int baseline, int maxWidth) {
        if (text == null) return;
        Font base = g2.getFont();
        g2.setFont(Theme.fontFor(text, base));
        FontMetrics fm = g2.getFontMetrics();
        if (fm.stringWidth(text) <= maxWidth) {
            g2.drawString(text, x, baseline);
            g2.setFont(base);
            return;
        }
        String ell = "…";
        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (fm.stringWidth(text.substring(0, mid) + ell) <= maxWidth) lo = mid; else hi = mid - 1;
        }
        g2.drawString(text.substring(0, lo) + ell, x, baseline);
        g2.setFont(base);
    }

    private static DocumentListener docListener(Runnable r) {
        return new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { r.run(); }
            @Override public void removeUpdate(DocumentEvent e) { r.run(); }
            @Override public void changedUpdate(DocumentEvent e) { r.run(); }
        };
    }

    // =====================================================================================
    // Aggiornamenti dal motore
    // =====================================================================================

    @Override
    public void onStateUpdated() {
        SwingUtilities.invokeLater(this::updateFromEngine);
    }

    /** Aggiornamento fluido della posizione (interpolata) 4 volte al secondo. */
    private void tickProgress() {
        TrackInfo track = engine.getCurrentTrack();
        long dur = track.getDurationMs();
        long pos = engine.getInterpolatedPositionMs();
        if (!barSeek.isDragging()) {
            barSeek.setValue(dur > 0 ? pos / (double) dur : 0);
            barTime.setText(Theme.formatDuration(pos / 1000));
        }
        barDuration.setText(Theme.formatDuration(dur / 1000));
        updateWrappedPill(track, pos);
        if ("LYRICS".equals(currentPage)) lyricsView.setPosition(pos);
    }

    private void tickMonitor() {
        var m = engine.getMonitor();
        m.update();
        float cpu = m.getCpuPct();
        cpuValue.setText(String.format(Locale.ROOT, "%.1f %%", cpu));
        cpuValue.setForeground(cpu > 50 ? Theme.ERROR : cpu > 20 ? Theme.WARNING : Theme.TEXT);
        ramValue.setText(String.format(Locale.ROOT, "%.0f MB", m.getRamMb()));
        procValue.setText(String.valueOf(m.getProcessCount()));
        npStatTracks.setValue(String.valueOf(engine.getTracker().getSessionTracksCompleted()));
        npStatMinutes.setValue((engine.getTracker().getSessionListeningSeconds() / 60) + " min");
        if ("QUEUE".equals(currentPage) && System.currentTimeMillis() - lastQueueRefresh > 20_000) refreshQueue(false);
    }

    private void updateWrappedPill(TrackInfo track, long posMs) {
        boolean playing = engine.getPlaybackState() == PlaybackState.PLAYING;
        long threshold = track.wrappedThresholdMs();
        if (track.getUri() == null || track.getUri().isBlank()) {
            npWrapped.set("Wrapped: in attesa di riproduzione", Theme.TEXT_2);
        } else if (track.isPreview()) {
            npWrapped.set("Anteprima: non conta per il Wrapped", Theme.TEXT_2);
        } else if (track.isScrobbled() || track.isWrappedEligible()) {
            npWrapped.set("Ascolto valido per il tuo Wrapped", Theme.ACCENT);
        } else if (playing) {
            long remaining = Math.max(0, (threshold - track.getListenedMs() + 999) / 1000);
            npWrapped.set("Wrapped: ancora " + remaining + " s di ascolto", Theme.WARNING);
        } else {
            npWrapped.set("Wrapped: in pausa", Theme.TEXT_2);
        }
    }

    private void updateFromEngine() {
        ConnectionStatus st = engine.getConnectionStatus();
        boolean connected = st instanceof ConnectionStatus.Connected;
        String user = engine.getCurrentUserDisplayName();
        if (connected) {
            String name = user != null && !user.isBlank() ? user : ((ConnectionStatus.Connected) st).user();
            sidebarUserName.setText(name);
            sidebarStatus.set("Connesso", Theme.ACCENT);
            settingsName.setText(name);
            settingsAvatar.setName(name);
            settingsStatus.set("Connesso a Spotify", Theme.ACCENT);
            settingsUserId.setText("ID utente: " + engine.getCurrentUserId());
        } else if (st instanceof ConnectionStatus.Connecting) {
            sidebarStatus.set("Connessione…", Theme.WARNING);
            settingsStatus.set(st.displayText(), Theme.WARNING);
        } else if (st instanceof ConnectionStatus.Error) {
            sidebarStatus.set("Errore", Theme.ERROR);
            settingsStatus.set(st.displayText(), Theme.ERROR);
        } else {
            sidebarUserName.setText("Ospite");
            sidebarStatus.set("Non connesso", Theme.TEXT_2);
            settingsName.setText("Ospite");
            settingsAvatar.setName("");
            settingsStatus.set("Non connesso", Theme.TEXT_2);
            settingsUserId.setText("Accedi per usare libreria, ricerca e Spotify Connect");
        }
        settingsLogin.setVisible(!connected);
        settingsLogout.setVisible(connected);

        // Brano
        TrackInfo track = engine.getCurrentTrack();
        boolean hasTrack = track.getUri() != null && !track.getUri().isBlank();
        boolean playing = engine.getPlaybackState() == PlaybackState.PLAYING;
        barPlay.setPlaying(playing);
        barShuffle.setActive(engine.isShuffle());
        String repeatMode = engine.getRepeatMode();
        barRepeat.setActive(!"off".equals(repeatMode));
        barRepeat.setAltType("track".equals(repeatMode) ? Icons.Type.REPEAT_ONE : null);

        if (hasTrack) {
            barTitle.setText(track.getTitle());
            barArtist.setText(track.getArtist());
            npTitle.setText(track.getTitle());
            npArtist.setText(track.getArtist());
            npAlbum.setText(track.getAlbum());
            npAlbum.setVisible(track.getAlbum() != null && !track.getAlbum().isBlank());
        } else {
            barTitle.setText("Nessun brano");
            barArtist.setText("Scegli qualcosa da ascoltare");
            npTitle.setText("Nessun brano in riproduzione");
            npArtist.setText("Avvia un brano dalla Libreria o dalla Ricerca");
            npAlbum.setVisible(false);
        }
        String img = track.getImageUrl();
        barCover.setUrl(img);
        npCover.setUrl(img);
        if (!java.util.Objects.equals(lastTrackUri, track.getUri())) {
            lastTrackUri = track.getUri();
            if (img == null || img.isBlank()) ambient.setTarget(Theme.SURFACE_HIGH);
            if (plTracksTable != null) plTracksTable.repaint();
            if (searchTable != null) searchTable.repaint();
            if (queueTable != null) queueTable.repaint();
            if ("QUEUE".equals(currentPage)) scheduleQueueRefresh(900);
            if ("LYRICS".equals(currentPage)) loadLyricsForCurrent();
        }

        // Dispositivo
        String devId = engine.getActiveDeviceId();
        String devName = engine.getActiveDeviceNameOrId();
        boolean hasDevice = devId != null && !devId.isBlank();
        barDeviceLabel.setText(hasDevice ? "In ascolto su " + devName : "Nessun dispositivo attivo");
        barDeviceLabel.setForeground(hasDevice ? Theme.ACCENT : Theme.TEXT_3);
        barDevices.setActive(hasDevice);
        npStatDevice.setValue(hasDevice ? shorten(devName, 16) : "—");
        npStatDevice.setCaption(hasDevice ? "Spotify Connect" : "Nessun dispositivo attivo");
        npContext.setText(((playing ? "In riproduzione" : hasTrack ? "In pausa" : "Pronto") + (hasDevice ? " su " + devName : "")).toUpperCase(Locale.ROOT));

        if (!barVolume.isDragging() && pendingVolumeUiPct < 0) {
            int pct = (int) Math.round(engine.getVolume() / 65535.0 * 100);
            barVolume.setValue(pct / 100.0);
            barVolumePct.setText(pct + "%");
            updateVolumeIcon(pct);
        }

        if ("DEVICES".equals(currentPage)) refreshDevices();

        // OAuth
        String authUrl = engine.getPendingAuthUrl();
        if (authUrl != null && oauthDialog == null) {
            showOAuthDialog(authUrl);
        } else if (authUrl == null && oauthDialog != null) {
            oauthDialog.dispose();
            oauthDialog = null;
            if (connected) toast("Accesso effettuato", Theme.ACCENT);
        }
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    // =====================================================================================
    // Login OAuth
    // =====================================================================================

    private void showOAuthDialog(String authUrl) {
        oauthDialog = new JDialog(this, "Accedi a Spotify", false);
        oauthDialog.setSize(520, 330);
        oauthDialog.setResizable(false);
        oauthDialog.setLocationRelativeTo(this);
        oauthDialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        oauthDialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { engine.cancelOAuth(); }
        });

        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(Theme.SURFACE);
        p.setBorder(new EmptyBorder(24, 28, 22, 28));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1; c.anchor = GridBagConstraints.WEST;

        JLabel title = Ui.label("Accedi con Spotify", Theme.H2, Theme.TEXT);
        title.setIcon(Icons.of(Icons.Type.LOGO, 28, Theme.ACCENT));
        title.setIconTextGap(12);
        c.gridy = 0; p.add(title, c);
        c.gridy = 1; c.insets = new Insets(10, 0, 0, 0);
        p.add(Ui.paragraph("Autorizza SpotLite nel browser: al termine questa finestra si chiuderà da sola.", Theme.BODY, Theme.TEXT_2), c);

        JPanel btns = Ui.transparent(new FlowLayout(FlowLayout.LEFT, 0, 0));
        Ui.PillButton open = new Ui.PillButton("Apri nel browser", Icons.Type.EXTERNAL, Ui.PillStyle.PRIMARY);
        open.addActionListener(e -> {
            try {
                Desktop.getDesktop().browse(URI.create(authUrl));
            } catch (Exception ex) {
                toast("Impossibile aprire il browser: " + ex.getMessage(), Theme.ERROR);
            }
        });
        Ui.PillButton copy = new Ui.PillButton("Copia link", null, Ui.PillStyle.GHOST);
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(authUrl), null);
            toast("Link copiato negli appunti", Theme.TEXT_2);
        });
        btns.add(open);
        btns.add(Box.createHorizontalStrut(8));
        btns.add(copy);
        c.gridy = 2; c.insets = new Insets(18, 0, 0, 0); p.add(btns, c);

        c.gridy = 3; c.insets = new Insets(22, 0, 6, 0); p.add(Ui.overline("Il browser non torna all'app?"), c);
        JPanel manual = Ui.transparent(new BorderLayout(8, 0));
        Ui.TextInput code = new Ui.TextInput("Incolla l'URL di ritorno o il codice", null, false);
        Ui.PillButton confirm = new Ui.PillButton("Conferma", null, Ui.PillStyle.SECONDARY);
        confirm.addActionListener(e -> {
            String txt = code.getText().trim();
            if (!txt.isBlank()) engine.submitOAuthCode(txt);
        });
        code.addActionListener(e -> confirm.doClick());
        manual.add(code, BorderLayout.CENTER);
        manual.add(confirm, BorderLayout.EAST);
        c.gridy = 4; c.insets = new Insets(0, 0, 0, 0); p.add(manual, c);

        JPanel cancelRow = Ui.transparent(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        Ui.PillButton cancel = new Ui.PillButton("Annulla", null, Ui.PillStyle.GHOST);
        cancel.addActionListener(e -> engine.cancelOAuth());
        cancelRow.add(cancel);
        c.gridy = 5; c.insets = new Insets(16, 0, 0, 0); p.add(cancelRow, c);

        oauthDialog.setContentPane(p);
        oauthDialog.setVisible(true);
        try {
            Desktop.getDesktop().browse(URI.create(authUrl));
        } catch (Exception ignored) {}
    }

    // =====================================================================================
    // Componenti locali
    // =====================================================================================

    /** Sfondo con gradiente colorato dalla copertina corrente (transizione animata). */
    private static final class AmbientPanel extends JPanel {
        private Color current = Theme.SURFACE_HIGH;
        private Color target = Theme.SURFACE_HIGH;
        private float strength = 1f, strengthTarget = 1f;
        private final Timer anim;

        AmbientPanel() {
            setBackground(Theme.BG);
            anim = new Timer(16, e -> step());
        }

        void setTarget(Color c) {
            target = c == null ? Theme.SURFACE_HIGH : c;
            if (!anim.isRunning()) anim.start();
        }

        void setStrength(float s) {
            strengthTarget = s;
            if (!anim.isRunning()) anim.start();
        }

        private void step() {
            current = Theme.mix(current, target, 0.08);
            strength += (strengthTarget - strength) * 0.12f;
            boolean done = Math.abs(current.getRed() - target.getRed()) < 2 && Math.abs(current.getGreen() - target.getGreen()) < 2
                    && Math.abs(current.getBlue() - target.getBlue()) < 2 && Math.abs(strength - strengthTarget) < 0.01f;
            if (done) {
                current = target;
                strength = strengthTarget;
                anim.stop();
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            int h = Math.min(getHeight(), 560);
            int a = (int) (150 * strength);
            g2.setPaint(new LinearGradientPaint(0, 0, 0, h, new float[]{0f, 0.55f, 1f},
                    new Color[]{Theme.alpha(current, a), Theme.alpha(current, a / 3), Theme.alpha(current, 0)}));
            g2.fillRect(0, 0, getWidth(), h);
            g2.dispose();
        }
    }

    /** Livello con notifiche "toast" sovrapposte al contenuto. */
    private static final class ToastLayer extends JLayeredPane {
        private final JComponent content;
        private final ToastView toast = new ToastView();
        private Timer hideTimer;

        ToastLayer(JComponent content) {
            this.content = content;
            add(content, JLayeredPane.DEFAULT_LAYER);
            add(toast, JLayeredPane.POPUP_LAYER);
            toast.setVisible(false);
        }

        void show(String msg, Color color) {
            if (msg == null || msg.isBlank()) return;
            toast.set(msg, color);
            toast.setVisible(true);
            doLayout();
            repaint();
            if (hideTimer != null) hideTimer.stop();
            hideTimer = new Timer(Math.min(7000, 2600 + msg.length() * 30), e -> toast.setVisible(false));
            hideTimer.setRepeats(false);
            hideTimer.start();
        }

        @Override
        public void doLayout() {
            content.setBounds(0, 0, getWidth(), getHeight());
            Dimension d = toast.getPreferredSize();
            int w = Math.min(d.width, getWidth() - 40);
            toast.setBounds((getWidth() - w) / 2, getHeight() - d.height - 20, w, d.height);
        }

        @Override
        public Dimension getPreferredSize() { return content.getPreferredSize(); }
    }

    private static final class ToastView extends JComponent {
        private String text = "";
        private Color color = Theme.ACCENT;

        ToastView() {
            setFont(Theme.BODY_BOLD);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { setVisible(false); }
            });
        }

        void set(String t, Color c) { text = t; color = c; }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            return new Dimension(fm.stringWidth(text) + 60, 42);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int w = getWidth(), h = getHeight();
            g2.setColor(new Color(0, 0, 0, 90));
            g2.fill(new RoundRectangle2D.Float(2, 4, w - 4, h - 4, h, h));
            g2.setColor(Theme.SURFACE_HIGHEST);
            g2.fill(new RoundRectangle2D.Float(0, 0, w, h - 4, h - 4, h - 4));
            g2.setColor(color);
            g2.fill(new Ellipse2D.Float(16, (h - 4) / 2f - 4, 8, 8));
            g2.setColor(Theme.TEXT);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            drawClipped(g2, text, 34, (h - 4 - fm.getHeight()) / 2 + fm.getAscent(), w - 50);
            g2.dispose();
        }
    }

    private static final class GradientBanner extends JPanel {
        GradientBanner() { setOpaque(false); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            g2.setPaint(new LinearGradientPaint(0, 0, getWidth(), getHeight(), new float[]{0f, 0.55f, 1f},
                    new Color[]{new Color(0x4B2BD6), new Color(0x8E2DE2), new Color(0x1ED760)}));
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 22, 22));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    private static final class MiniBar extends JComponent {
        private final double fraction;
        private final Color color;

        MiniBar(double fraction, Color color) {
            this.fraction = fraction;
            this.color = color;
            setPreferredSize(new Dimension(100, 4));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            g2.setColor(new Color(255, 255, 255, 20));
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), 4, 4, 4));
            g2.setColor(color);
            g2.fill(new RoundRectangle2D.Float(0, 0, (float) (getWidth() * fraction), 4, 4, 4));
            g2.dispose();
        }
    }

    private static final class AvatarView extends JComponent {
        private String name = "";

        AvatarView() { setPreferredSize(new Dimension(64, 64)); }

        @Override
        public void setName(String n) {
            name = n == null ? "" : n;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int d = Math.min(getWidth(), getHeight());
            g2.setPaint(new GradientPaint(0, 0, new Color(0x1ED760), d, d, new Color(0x0B6E36)));
            g2.fill(new Ellipse2D.Float(0, (getHeight() - d) / 2f, d, d));
            if (name.isBlank()) {
                Graphics2D gi = (Graphics2D) g2.create();
                int is = d / 2;
                gi.translate((d - is) / 2.0, (getHeight() - is) / 2.0);
                gi.scale(is / 24.0, is / 24.0);
                gi.setColor(Theme.ON_ACCENT);
                Icons.paint(gi, Icons.Type.USER, Theme.ON_ACCENT);
                gi.dispose();
            } else {
                String initial = name.substring(0, 1).toUpperCase(Locale.ROOT);
                g2.setFont(Theme.font(Font.BOLD, d * 0.42f));
                g2.setColor(Theme.ON_ACCENT);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(initial, (d - fm.stringWidth(initial)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }
    }
}
