package com.spotlite.wrapped;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Writer;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Elenco degli ascolti Wrapped, condiviso tra i dispositivi tramite il SpotLite Wrapped Server.
 *
 * Stesso file su desktop (com.spotlite.wrapped) e Android (com.spotlite.android): cambia solo il package.
 * Solo Java standard (niente librerie JSON esterne) e HttpURLConnection.
 *
 * File nella cartella indicata:
 *   wrapped_events.jsonl  un ascolto per riga, si aggiunge sempre in coda (una modifica = nuova riga con lo stesso id)
 *   wrapped_sync.json     id del dispositivo, ascolti da inviare, posizione raggiunta sul server
 *
 * Regole di unione (identiche al server): stesso id = stesso ascolto; per lo stesso id vince la durata più alta.
 */
public final class WrappedLog {

    // =====================================================================================
    // Modello
    // =====================================================================================

    public static final class Event {
        public final String id, kind, device, deviceName, source;
        public final long startedAt;
        public final int tzOffsetMin;
        public final String trackUri, title, artist, album;
        public final long listenedSec, durationSec;
        public final Baseline baseline;

        Event(String id, String kind, String device, String deviceName, String source, long startedAt, int tzOffsetMin,
              String trackUri, String title, String artist, String album, long listenedSec, long durationSec,
              Baseline baseline) {
            this.id = id; this.kind = kind; this.device = device; this.deviceName = deviceName; this.source = source;
            this.startedAt = startedAt; this.tzOffsetMin = tzOffsetMin;
            this.trackUri = trackUri; this.title = title; this.artist = artist; this.album = album;
            this.listenedSec = listenedSec; this.durationSec = durationSec; this.baseline = baseline;
        }

        public boolean isPlay() { return "play".equals(kind); }

        Event withListened(long sec) {
            return new Event(id, kind, device, deviceName, source, startedAt, tzOffsetMin, trackUri, title, artist,
                    album, sec, durationSec, baseline);
        }

        /** Giorno (locale del dispositivo che ha registrato l'ascolto). */
        public LocalDate localDay() {
            return Instant.ofEpochMilli(startedAt + tzOffsetMin * 60_000L).atZone(ZoneOffset.UTC).toLocalDate();
        }
    }

    /** Voce di classifica o di baseline: per gli artisti {@code artist} è vuoto. */
    public record Entry(String name, String artist, long count, long seconds) {}

    /** Statistiche registrate prima della sincronizzazione: totali che non si possono scomporre in ascolti. */
    public record Baseline(long totalSeconds, long totalTracks, List<Entry> artists, List<Entry> tracks,
                           List<String> activeDays) {
        public boolean isEmpty() {
            return totalSeconds == 0 && totalTracks == 0 && artists.isEmpty() && tracks.isEmpty();
        }
    }

    public record DeviceStat(String id, String name, String source, long tracks, long seconds) {}

    public record Summary(long totalSeconds, long totalTracks, int streakDays, int activeDays,
                          List<Entry> artists, List<Entry> tracks, List<DeviceStat> devices) {}

    public record SyncResult(boolean ok, int sent, int received, String message) {}

    /** Codice di abbinamento rifiutato dal server. */
    public static final class AuthException extends IOException {
        AuthException() { super("Codice di abbinamento errato"); }
    }

    // =====================================================================================
    // Stato
    // =====================================================================================

    private final File eventsFile, stateFile;
    private final String source;
    private final LinkedHashMap<String, Event> events = new LinkedHashMap<>();
    private final LinkedHashSet<String> unpushed = new LinkedHashSet<>();
    private final Object syncLock = new Object();
    private String deviceId = "";
    private String deviceName;
    private long serverSeq = 0;
    private boolean baselineDone = false;
    private long lastSyncAt = 0;
    private String lastSyncMessage = "";
    private int fileLines = 0;

    public WrappedLog(File dir, String source, String deviceName) {
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        this.eventsFile = new File(dir, "wrapped_events.jsonl");
        this.stateFile = new File(dir, "wrapped_sync.json");
        this.source = source;
        this.deviceName = deviceName == null ? "" : deviceName;
        loadState();
        loadEvents();
    }

    // =====================================================================================
    // Registrazione locale
    // =====================================================================================

    /** Nuovo ascolto valido su questo dispositivo. */
    public synchronized Event addLocalPlay(String trackUri, String title, String artist, String album,
                                           long startedAtMs, long listenedSec, long durationSec) {
        int tz = TimeZone.getDefault().getOffset(startedAtMs) / 60_000;
        Event e = new Event(UUID.randomUUID().toString(), "play", deviceId, deviceName, source, startedAtMs, tz,
                nz(trackUri), nz(title), nz(artist), nz(album), Math.max(0, listenedSec), Math.max(0, durationSec), null);
        put(e);
        appendLine(e);
        unpushed.add(e.id);
        saveState();
        return e;
    }

    /** Allunga un ascolto già registrato (ad esempio quando il brano finisce). */
    public synchronized boolean extendListened(String id, long listenedSec) {
        Event cur = id == null ? null : events.get(id);
        if (cur == null || !cur.isPlay() || listenedSec <= cur.listenedSec) return false;
        Event e = cur.withListened(listenedSec);
        events.put(id, e);
        appendLine(e);
        if (deviceId.equals(e.device)) unpushed.add(id);
        saveState();
        return true;
    }

    /** Importa una sola volta le statistiche precedenti alla sincronizzazione. */
    public synchronized boolean addBaselineOnce(Baseline b) {
        if (baselineDone) return false;
        baselineDone = true;
        if (b != null && !b.isEmpty()) {
            Event e = new Event("baseline-" + deviceId, "baseline", deviceId, deviceName, source,
                    System.currentTimeMillis(), 0, "", "", "", "", 0, 0, b);
            put(e);
            appendLine(e);
            unpushed.add(e.id);
        }
        saveState();
        return b != null && !b.isEmpty();
    }

    public synchronized boolean isBaselineDone() { return baselineDone; }

    public synchronized void setDeviceName(String name) {
        if (name != null && !name.isBlank() && !name.equals(deviceName)) {
            deviceName = name;
            saveState();
        }
    }

    // =====================================================================================
    // Statistiche (stesse regole del server)
    // =====================================================================================

    public synchronized Summary summary(LocalDate today) {
        long totalSec = 0, totalTracks = 0;
        Map<String, long[]> artistNums = new HashMap<>();
        Map<String, String[]> artistNames = new HashMap<>();
        Map<String, long[]> trackNums = new HashMap<>();
        Map<String, String[]> trackNames = new HashMap<>();
        Set<String> days = new HashSet<>();
        Map<String, Object[]> devices = new LinkedHashMap<>();

        for (Event e : dedupedEvents()) {
            Object[] dev = devices.computeIfAbsent(e.device, k -> new Object[]{e.deviceName, e.source, 0L, 0L});
            if (!e.deviceName.isEmpty()) dev[0] = e.deviceName;
            if ("baseline".equals(e.kind)) {
                Baseline b = e.baseline;
                totalSec += b.totalSeconds();
                totalTracks += b.totalTracks();
                dev[2] = (Long) dev[2] + b.totalTracks();
                dev[3] = (Long) dev[3] + b.totalSeconds();
                for (Entry a : b.artists()) addTo(artistNums, artistNames, artistKey(a.name()), primaryArtist(a.name()), "", a.count(), a.seconds());
                for (Entry t : b.tracks()) addTo(trackNums, trackNames, trackKey(t.name(), t.artist()), t.name(), primaryArtist(t.artist()), t.count(), t.seconds());
                days.addAll(b.activeDays());
                continue;
            }
            totalSec += e.listenedSec;
            totalTracks++;
            dev[2] = (Long) dev[2] + 1;
            dev[3] = (Long) dev[3] + e.listenedSec;
            String pa = primaryArtist(e.artist);
            if (!pa.isEmpty()) addTo(artistNums, artistNames, artistKey(pa), pa, "", 1, e.listenedSec);
            if (!e.title.isEmpty()) addTo(trackNums, trackNames, trackKey(e.title, e.artist), e.title, pa, 1, e.listenedSec);
            days.add(e.localDay().toString());
        }

        List<DeviceStat> devs = new ArrayList<>();
        for (Map.Entry<String, Object[]> d : devices.entrySet()) {
            Object[] v = d.getValue();
            devs.add(new DeviceStat(d.getKey(), (String) v[0], (String) v[1], (Long) v[2], (Long) v[3]));
        }
        devs.sort((a, b) -> Long.compare(b.tracks(), a.tracks()));
        return new Summary(totalSec, totalTracks, streak(days, today), days.size(),
                ranking(artistNums, artistNames), ranking(trackNums, trackNames), devs);
    }

    /** Finestra entro cui due dispositivi che registrano lo stesso brano stanno contando lo stesso ascolto. */
    public static final long DUPLICATE_WINDOW_MS = 120_000;

    /**
     * Ascolti da conteggiare: se due dispositivi diversi hanno registrato lo stesso brano con inizio a meno di
     * due minuti di distanza (ad esempio PC e telefono che seguono la stessa riproduzione Spotify Connect),
     * è un solo ascolto: resta il primo, con la durata più alta tra i due. Stessa regola del server.
     */
    private List<Event> dedupedEvents() {
        List<Event> plays = new ArrayList<>();
        List<Event> out = new ArrayList<>();
        for (Event e : events.values()) {
            if (e.isPlay()) plays.add(e);
            else out.add(e);
        }
        plays.sort((a, b) -> a.startedAt != b.startedAt ? Long.compare(a.startedAt, b.startedAt) : a.id.compareTo(b.id));
        Map<String, List<Event[]>> kept = new HashMap<>();
        for (Event e : plays) {
            String key = !e.trackUri.isEmpty() ? e.trackUri : trackKey(e.title, e.artist);
            List<Event[]> same = kept.computeIfAbsent(key, k -> new ArrayList<>());
            Event[] dup = null;
            for (Event[] k : same) {
                if (!k[0].device.equals(e.device) && Math.abs(e.startedAt - k[0].startedAt) <= DUPLICATE_WINDOW_MS) {
                    dup = k;
                    break;
                }
            }
            if (dup == null) {
                same.add(new Event[]{e});
            } else if (e.listenedSec > dup[0].listenedSec) {
                dup[0] = dup[0].withListened(e.listenedSec);
            }
        }
        for (List<Event[]> l : kept.values()) for (Event[] k : l) out.add(k[0]);
        return out;
    }

    private static void addTo(Map<String, long[]> nums, Map<String, String[]> names, String key, String name,
                              String artist, long count, long seconds) {
        if (key.isEmpty() || key.equals("|")) return;
        long[] n = nums.computeIfAbsent(key, k -> new long[2]);
        n[0] += count;
        n[1] += seconds;
        names.putIfAbsent(key, new String[]{name, artist});
    }

    private static List<Entry> ranking(Map<String, long[]> nums, Map<String, String[]> names) {
        List<Entry> list = new ArrayList<>(nums.size());
        for (Map.Entry<String, long[]> e : nums.entrySet()) {
            String[] n = names.get(e.getKey());
            list.add(new Entry(n[0], n[1], e.getValue()[0], e.getValue()[1]));
        }
        list.sort((a, b) -> a.count() != b.count() ? Long.compare(b.count(), a.count()) : Long.compare(b.seconds(), a.seconds()));
        return list;
    }

    /** Giorni consecutivi con ascolti fino a oggi (o fino a ieri, se oggi non c'è ancora nulla). */
    public static int streak(Set<String> days, LocalDate today) {
        LocalDate d = days.contains(today.toString()) ? today : today.minusDays(1);
        int n = 0;
        while (days.contains(d.toString())) {
            n++;
            d = d.minusDays(1);
        }
        return n;
    }

    public static String primaryArtist(String artist) {
        if (artist == null) return "";
        int i = artist.indexOf(',');
        return (i >= 0 ? artist.substring(0, i) : artist).trim();
    }

    static String norm(String s) {
        if (s == null) return "";
        return String.join(" ", s.toLowerCase(Locale.ROOT).trim().split("\\s+"));
    }

    static String artistKey(String artist) { return norm(primaryArtist(artist)); }

    static String trackKey(String title, String artist) { return norm(primaryArtist(artist)) + "|" + norm(title); }

    /** Giorni consecutivi che terminano in {@code lastDay}, per convertire la vecchia serie in giorni attivi. */
    public static List<String> streakDays(String lastDay, int streak) {
        List<String> out = new ArrayList<>();
        try {
            LocalDate d = LocalDate.parse(lastDay);
            for (int i = 0; i < Math.min(Math.max(streak, 1), 3650); i++) out.add(d.minusDays(i).toString());
        } catch (Exception ignored) {}
        return out;
    }

    // =====================================================================================
    // Sincronizzazione
    // =====================================================================================

    /**
     * Invia gli ascolti di questo dispositivo e scarica quelli degli altri. Bloccante: chiamarla fuori dal
     * thread dell'interfaccia. Non lancia eccezioni: l'esito è nel risultato.
     */
    public SyncResult sync(String serverUrl, String token) {
        String base = normalizeUrl(serverUrl);
        if (base.isEmpty() || token == null || token.isBlank()) {
            return new SyncResult(false, 0, 0, "Server non configurato");
        }
        synchronized (syncLock) {
            int sent = 0, received = 0;
            SyncResult result;
            try {
                sent += push(base, token.trim());
                boolean resetDone = false;
                while (true) {
                    long since;
                    synchronized (this) { since = serverSeq; }
                    Map<String, Object> r = asMap(Json.parse(http("GET", base + "/v1/events?since=" + since + "&limit=1000", token.trim(), null)));
                    if (Boolean.TRUE.equals(r.get("reset")) && !resetDone) {
                        // Archivio del server ricreato: si riparte da zero e si reinvia tutto ciò che è di questo dispositivo
                        resetDone = true;
                        resetServerState();
                        sent += push(base, token.trim());
                        continue;
                    }
                    List<Event> remote = new ArrayList<>();
                    for (Object o : asList(r.get("events"))) {
                        Event e = fromMap(asMap(o));
                        if (e != null) remote.add(e);
                    }
                    received += mergeRemote(remote, lng(r, "last_seq", since));
                    if (!Boolean.TRUE.equals(r.get("more"))) break;
                }
                result = new SyncResult(true, sent, received, "Sincronizzato");
            } catch (AuthException e) {
                result = new SyncResult(false, sent, received, e.getMessage());
            } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException e) {
                result = new SyncResult(false, sent, received, "Server non raggiungibile (Tailscale è attivo?)");
            } catch (Exception e) {
                result = new SyncResult(false, sent, received, "Errore: " + e.getMessage());
            }
            synchronized (this) {
                if (result.ok()) lastSyncAt = System.currentTimeMillis();
                lastSyncMessage = result.message();
                saveState();
            }
            return result;
        }
    }

    private int push(String base, String token) throws IOException {
        int sent = 0;
        while (true) {
            List<Event> batch;
            synchronized (this) {
                batch = new ArrayList<>();
                for (String id : unpushed) {
                    Event e = events.get(id);
                    if (e != null) batch.add(e);
                    if (batch.size() >= 500) break;
                }
                if (batch.isEmpty()) {
                    unpushed.clear();
                    saveState();
                    return sent;
                }
            }
            List<Object> arr = new ArrayList<>();
            for (Event e : batch) arr.add(toMap(e));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("events", arr);
            http("POST", base + "/v1/events", token, Json.write(body));
            synchronized (this) {
                for (Event e : batch) {
                    Event cur = events.get(e.id);
                    // Se nel frattempo l'ascolto è stato allungato resta da inviare
                    if (cur == null || cur.listenedSec == e.listenedSec) unpushed.remove(e.id);
                }
                saveState();
            }
            sent += batch.size();
        }
    }

    private synchronized int mergeRemote(List<Event> remote, long newSeq) {
        int changed = 0;
        for (Event e : remote) {
            if (put(e)) {
                appendLine(e);
                changed++;
            }
        }
        serverSeq = Math.max(0, newSeq);
        saveState();
        return changed;
    }

    private synchronized void resetServerState() {
        serverSeq = 0;
        for (Event e : events.values()) if (deviceId.equals(e.device)) unpushed.add(e.id);
        saveState();
    }

    public synchronized long getLastSyncAt() { return lastSyncAt; }
    public synchronized String getLastSyncMessage() { return lastSyncMessage; }
    public synchronized int pendingCount() { return unpushed.size(); }
    public synchronized int size() { return events.size(); }
    public synchronized String getDeviceId() { return deviceId; }

    public static String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        return u;
    }

    /** Verifica indirizzo e codice senza inviare dati. */
    public static SyncResult check(String serverUrl, String token) {
        String base = normalizeUrl(serverUrl);
        if (base.isEmpty()) return new SyncResult(false, 0, 0, "Indirizzo mancante");
        try {
            http("GET", base + "/v1/events?since=0&limit=1", token == null ? "" : token.trim(), null);
            return new SyncResult(true, 0, 0, "Collegato");
        } catch (AuthException e) {
            return new SyncResult(false, 0, 0, e.getMessage());
        } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException e) {
            return new SyncResult(false, 0, 0, "Server non raggiungibile (Tailscale è attivo?)");
        } catch (Exception e) {
            return new SyncResult(false, 0, 0, "Errore: " + e.getMessage());
        }
    }

    private static String http(String method, String url, String token, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(30_000);
            c.setUseCaches(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(bytes);
                }
            }
            int status = c.getResponseCode();
            if (status == 401) throw new AuthException();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : readAll(in);
            if (status != 200) {
                String msg = "HTTP " + status;
                try {
                    Object err = asMap(Json.parse(text)).get("error");
                    if (err != null) msg += ": " + err;
                } catch (Exception ignored) {}
                throw new IOException(msg);
            }
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16_384];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    // =====================================================================================
    // Archivio su file
    // =====================================================================================

    /** Unisce un ascolto: true se è nuovo o più lungo di quello già presente. */
    private boolean put(Event e) {
        Event cur = events.get(e.id);
        if (cur == null) {
            events.put(e.id, e);
            return true;
        }
        if (e.isPlay() && cur.isPlay() && e.listenedSec > cur.listenedSec) {
            events.put(e.id, e);
            return true;
        }
        return false;
    }

    private void loadEvents() {
        if (!eventsFile.exists()) return;
        int lines = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(eventsFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) continue;
                lines++;
                try {
                    Event e = fromMap(asMap(Json.parse(line)));
                    if (e != null) put(e);
                } catch (Exception ignored) {
                    // riga incompleta (chiusura improvvisa durante la scrittura): si ignora
                }
            }
        } catch (IOException ignored) {}
        fileLines = lines;
        if (fileLines > events.size() * 3 / 2 + 200) compact();
    }

    private void appendLine(Event e) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(eventsFile, true), StandardCharsets.UTF_8)) {
            w.write(Json.write(toMap(e)));
            w.write('\n');
            fileLines++;
        } catch (IOException ignored) {}
        if (fileLines > events.size() * 3 / 2 + 200) compact();
    }

    /** Riscrive il file con una sola riga per ascolto. */
    private void compact() {
        File tmp = new File(eventsFile.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Event e : events.values()) {
                w.write(Json.write(toMap(e)));
                w.write('\n');
            }
        } catch (IOException ex) {
            return;
        }
        try {
            Files.move(tmp.toPath(), eventsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            fileLines = events.size();
        } catch (IOException ignored) {}
    }

    private void loadState() {
        if (stateFile.exists()) {
            try (InputStream in = new FileInputStream(stateFile)) {
                Map<String, Object> s = asMap(Json.parse(readAll(in)));
                deviceId = str(s, "device_id");
                serverSeq = lng(s, "server_seq", 0);
                baselineDone = Boolean.TRUE.equals(s.get("baseline_done"));
                lastSyncAt = lng(s, "last_sync_at", 0);
                lastSyncMessage = str(s, "last_sync_message");
                String name = str(s, "device_name");
                if (deviceName.isEmpty()) deviceName = name;
                for (Object o : asList(s.get("unpushed"))) if (o instanceof String id) unpushed.add(id);
            } catch (Exception ignored) {}
        }
        if (deviceId.isEmpty()) {
            deviceId = source + "-" + UUID.randomUUID().toString().substring(0, 13);
            saveState();
        }
    }

    private void saveState() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("device_id", deviceId);
        s.put("device_name", deviceName);
        s.put("server_seq", serverSeq);
        s.put("baseline_done", baselineDone);
        s.put("last_sync_at", lastSyncAt);
        s.put("last_sync_message", lastSyncMessage);
        s.put("unpushed", new ArrayList<>(unpushed));
        File tmp = new File(stateFile.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write(Json.write(s));
        } catch (IOException e) {
            return;
        }
        try {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {}
    }

    // =====================================================================================
    // Conversione da/verso JSON (stesso formato del server)
    // =====================================================================================

    static Map<String, Object> toMap(Event e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id);
        m.put("kind", e.kind);
        m.put("device", e.device);
        m.put("device_name", e.deviceName);
        m.put("source", e.source);
        m.put("started_at", e.startedAt);
        m.put("tz_offset_min", e.tzOffsetMin);
        if (e.isPlay()) {
            m.put("track_uri", e.trackUri);
            m.put("title", e.title);
            m.put("artist", e.artist);
            m.put("album", e.album);
            m.put("listened_sec", e.listenedSec);
            m.put("duration_sec", e.durationSec);
        } else if (e.baseline != null) {
            Baseline b = e.baseline;
            Map<String, Object> bm = new LinkedHashMap<>();
            bm.put("total_seconds", b.totalSeconds());
            bm.put("total_tracks", b.totalTracks());
            List<Object> as = new ArrayList<>();
            for (Entry a : b.artists()) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("name", a.name());
                am.put("count", a.count());
                am.put("seconds", a.seconds());
                as.add(am);
            }
            bm.put("artists", as);
            List<Object> ts = new ArrayList<>();
            for (Entry t : b.tracks()) {
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("title", t.name());
                tm.put("artist", t.artist());
                tm.put("count", t.count());
                tm.put("seconds", t.seconds());
                ts.add(tm);
            }
            bm.put("tracks", ts);
            bm.put("active_days", new ArrayList<Object>(b.activeDays()));
            m.put("baseline", bm);
        }
        return m;
    }

    static Event fromMap(Map<String, Object> m) {
        String id = str(m, "id");
        String kind = str(m, "kind");
        if (id.isEmpty() || !("play".equals(kind) || "baseline".equals(kind))) return null;
        Baseline b = null;
        if ("baseline".equals(kind)) {
            Map<String, Object> bm = asMap(m.get("baseline"));
            List<Entry> as = new ArrayList<>();
            for (Object o : asList(bm.get("artists"))) {
                Map<String, Object> a = asMap(o);
                as.add(new Entry(str(a, "name"), "", lng(a, "count", 0), lng(a, "seconds", 0)));
            }
            List<Entry> ts = new ArrayList<>();
            for (Object o : asList(bm.get("tracks"))) {
                Map<String, Object> t = asMap(o);
                ts.add(new Entry(str(t, "title"), str(t, "artist"), lng(t, "count", 0), lng(t, "seconds", 0)));
            }
            List<String> days = new ArrayList<>();
            for (Object o : asList(bm.get("active_days"))) if (o instanceof String d) days.add(d);
            b = new Baseline(lng(bm, "total_seconds", 0), lng(bm, "total_tracks", 0), as, ts, days);
        } else if (str(m, "title").isEmpty()) {
            return null;
        }
        return new Event(id, kind, str(m, "device"), str(m, "device_name"), str(m, "source"),
                lng(m, "started_at", 0), (int) lng(m, "tz_offset_min", 0), str(m, "track_uri"), str(m, "title"),
                str(m, "artist"), str(m, "album"), lng(m, "listened_sec", 0), lng(m, "duration_sec", 0), b);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof String s ? s : "";
    }

    private static long lng(Map<String, Object> m, String k, long def) {
        Object v = m.get(k);
        return v instanceof Number n ? n.longValue() : def;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        return o instanceof List ? (List<Object>) o : Collections.emptyList();
    }

    // =====================================================================================
    // JSON minimo (oggetti, array, stringhe, numeri, booleani, null)
    // =====================================================================================

    static final class Json {
        private final String s;
        private int i;

        private Json(String s) { this.s = s; }

        static String write(Object v) {
            StringBuilder sb = new StringBuilder();
            write(sb, v);
            return sb.toString();
        }

        private static void write(StringBuilder sb, Object v) {
            if (v == null) {
                sb.append("null");
            } else if (v instanceof String str) {
                quote(sb, str);
            } else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) {
                sb.append(v);
            } else if (v instanceof Number n) {
                double d = n.doubleValue();
                sb.append(Double.isFinite(d) ? String.valueOf(d) : "0");
            } else if (v instanceof Map<?, ?> m) {
                sb.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (!first) sb.append(',');
                    first = false;
                    quote(sb, String.valueOf(e.getKey()));
                    sb.append(':');
                    write(sb, e.getValue());
                }
                sb.append('}');
            } else if (v instanceof Collection<?> c) {
                sb.append('[');
                boolean first = true;
                for (Object o : c) {
                    if (!first) sb.append(',');
                    first = false;
                    write(sb, o);
                }
                sb.append(']');
            } else {
                quote(sb, v.toString());
            }
        }

        private static void quote(StringBuilder sb, String str) {
            sb.append('"');
            for (int k = 0; k < str.length(); k++) {
                char c = str.charAt(k);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    default:
                        if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        else sb.append(c);
                }
            }
            sb.append('"');
        }

        static Object parse(String text) {
            Json p = new Json(text);
            p.ws();
            Object v = p.value();
            p.ws();
            if (p.i != p.s.length()) throw new IllegalArgumentException("JSON non valido");
            return v;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private char peek() {
            if (i >= s.length()) throw new IllegalArgumentException("JSON incompleto");
            return s.charAt(i);
        }

        private Object value() {
            char c = peek();
            switch (c) {
                case '{': return object();
                case '[': return array();
                case '"': return string();
                case 't': literal("true"); return Boolean.TRUE;
                case 'f': literal("false"); return Boolean.FALSE;
                case 'n': literal("null"); return null;
                default: return number();
            }
        }

        private void literal(String word) {
            if (!s.startsWith(word, i)) throw new IllegalArgumentException("JSON non valido");
            i += word.length();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            ws();
            if (peek() == '}') { i++; return m; }
            while (true) {
                ws();
                if (peek() != '"') throw new IllegalArgumentException("JSON non valido");
                String k = string();
                ws();
                if (peek() != ':') throw new IllegalArgumentException("JSON non valido");
                i++;
                ws();
                m.put(k, value());
                ws();
                char c = peek();
                i++;
                if (c == '}') return m;
                if (c != ',') throw new IllegalArgumentException("JSON non valido");
            }
        }

        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++;
            ws();
            if (peek() == ']') { i++; return l; }
            while (true) {
                ws();
                l.add(value());
                ws();
                char c = peek();
                i++;
                if (c == ']') return l;
                if (c != ',') throw new IllegalArgumentException("JSON non valido");
            }
        }

        private String string() {
            StringBuilder sb = new StringBuilder();
            i++;
            while (true) {
                char c = peek();
                i++;
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                char e = peek();
                i++;
                switch (e) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new IllegalArgumentException("JSON incompleto");
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw new IllegalArgumentException("JSON non valido");
                }
            }
        }

        private Number number() {
            int start = i;
            boolean dec = false;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9' || c == '-' || c == '+') { i++; continue; }
                if (c == '.' || c == 'e' || c == 'E') { dec = true; i++; continue; }
                break;
            }
            String n = s.substring(start, i);
            if (n.isEmpty()) throw new IllegalArgumentException("JSON non valido");
            if (!dec) {
                try { return Long.parseLong(n); } catch (NumberFormatException ignored) {}
            }
            return Double.parseDouble(n);
        }
    }
}
