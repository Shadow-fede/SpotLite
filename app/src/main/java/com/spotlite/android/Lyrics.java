package com.spotlite.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Testo di un brano: righe sincronizzate (formato LRC) e/o testo semplice.
 * La ricerca della riga corrente è una ricerca binaria: costo trascurabile anche a ogni tick.
 */
public record Lyrics(List<Line> lines, String plain, boolean instrumental, String source) {

    public record Line(long timeMs, String text) {}

    public static final Lyrics NONE = new Lyrics(List.of(), "", false, "");

    public boolean isSynced() {
        return !lines.isEmpty();
    }

    public boolean isEmpty() {
        return lines.isEmpty() && (plain == null || plain.isBlank()) && !instrumental;
    }

    /** Righe da mostrare: quelle sincronizzate oppure il testo semplice diviso per riga. */
    public List<String> displayLines() {
        List<String> out = new ArrayList<>();
        if (isSynced()) {
            for (Line l : lines) out.add(l.text());
        } else if (plain != null) {
            for (String s : plain.split("\\r?\\n", -1)) out.add(s.strip());
        }
        return out;
    }

    /** Indice della riga attiva alla posizione indicata (-1 prima della prima riga o se non sincronizzato). */
    public int indexAt(long posMs) {
        int lo = 0, hi = lines.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs() <= posMs) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);

    /**
     * Converte un testo LRC in righe ordinate per tempo. Supporta più timestamp sulla stessa riga,
     * centesimi o millesimi di secondo e il tag [offset:±ms]; ignora i metadati ([ar:], [ti:], ...).
     */
    public static List<Line> parseLrc(String lrc) {
        if (lrc == null || lrc.isBlank()) return List.of();
        long offset = 0;
        Matcher om = OFFSET_TAG.matcher(lrc);
        if (om.find()) {
            try { offset = Long.parseLong(om.group(1)); } catch (NumberFormatException ignored) {}
        }
        List<Line> out = new ArrayList<>();
        for (String raw : lrc.split("\\r?\\n")) {
            Matcher m = TIME_TAG.matcher(raw);
            List<Long> times = new ArrayList<>();
            int end = 0;
            while (m.find() && m.start() == end) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                long frac = 0;
                if (m.group(3) != null) {
                    String f = m.group(3);
                    frac = f.length() == 1 ? Long.parseLong(f) * 100 : f.length() == 2 ? Long.parseLong(f) * 10 : Long.parseLong(f);
                }
                times.add(Math.max(0, min * 60_000 + sec * 1000 + frac - offset));
                end = m.end();
            }
            if (times.isEmpty()) continue;
            String text = raw.substring(end).strip();
            for (long t : times) out.add(new Line(t, text));
        }
        out.sort((a, b) -> Long.compare(a.timeMs(), b.timeMs()));
        // Righe vuote finali (outro strumentale) mantenute: servono a "spegnere" l'ultima riga cantata
        return Collections.unmodifiableList(out);
    }

    /** Chiave normalizzata per cache e confronto di titoli/artisti. */
    public static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /**
     * Titolo "pulito" per la ricerca: senza suffissi come " - Remastered 2011", "(feat. X)", "[Live]".
     */
    public static String cleanTitle(String title) {
        if (title == null) return "";
        // Un demo può avere parole diverse dall'originale: il titolo resta intero
        if (title.matches("(?is).*\\bdemo\\b.*")) return title.strip();
        String t = title.replaceAll("\\s*[(\\[](?i:feat|ft|with|prod|remaster|live|radio edit|version|mono|stereo|bonus)[^)\\]]*[)\\]]", "");
        t = t.replaceAll("\\s+-\\s+(?i:.*(remaster|live|version|edit|mix|mono|stereo|bonus|anniversary).*)$", "");
        return t.strip().isEmpty() ? title.strip() : t.strip();
    }

    /** Primo artista di un elenco "A, B & C". */
    public static String primaryArtist(String artist) {
        if (artist == null) return "";
        String a = artist.split(",|&| feat\\.| ft\\.")[0];
        return a.strip();
    }
}
