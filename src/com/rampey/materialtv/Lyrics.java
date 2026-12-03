package com.rampey.materialtv;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Time-synced lyrics for the playing song, from LRCLIB (lrclib.net: free, no account or key). Only the title,
 * artist, album and length of the song are sent, once per song; answers (and misses) are kept for the last 40 songs.
 */
final class Lyrics {
    /** One song's lines: times[i] in milliseconds is when lines[i] starts. Never empty. */
    static final class Synced {
        final long[] times;
        final String[] lines;

        Synced(long[] times, String[] lines) {
            this.times = times;
            this.lines = lines;
        }

        /** The line playing at this position, or -1 before the first one. */
        int indexAt(long positionMs) {
            int lo = 0, hi = times.length - 1, found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (times[mid] <= positionMs) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return found;
        }
    }

    private static final String API = "https://lrclib.net/api/";
    private static final String AGENT = "MaterialTVLauncher (https://github.com/0xRampey/material-tv-launcher)";
    /** A search match must be this close in length, so a live or extended cut doesn't get the studio timing. */
    private static final double LENGTH_SLACK_S = 3;
    private static final Pattern TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");

    private static final Synced NONE = new Synced(new long[0], new String[0]);
    private static final Map<String, Synced> cache = new LinkedHashMap<String, Synced>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Synced> eldest) {
            return size() > 40;
        }
    };

    private Lyrics() {
    }

    static String key(CharSequence title, CharSequence artist, long durationMs) {
        return title + "\u0001" + artist + "\u0001" + Math.round(durationMs / 1000.0);
    }

    /**
     * Calls back on the main thread with the song's synced lyrics, or null when LRCLIB has none (or only plain,
     * unsynced text, or the song is instrumental). A cached answer comes back at once.
     */
    static void find(CharSequence title, CharSequence artist, CharSequence album, long durationMs, Consumer<Synced> done) {
        String key = key(title, artist, durationMs);
        synchronized (cache) {
            Synced known = cache.get(key);
            if (known != null) {
                done.accept(known == NONE ? null : known);
                return;
            }
        }
        String t = title.toString(), a = artist.toString(), al = album != null ? album.toString() : "";
        double seconds = durationMs / 1000.0;
        new Thread(() -> {
            Synced found = null;
            boolean answered = false;
            try {
                found = lookup(t, a, al, seconds);
                answered = true;
            } catch (Exception offline) {
                // No network or LRCLIB down: don't remember the miss, the next play of this song asks again.
            }
            Synced result = found;
            if (answered) {
                synchronized (cache) {
                    cache.put(key, result != null ? result : NONE);
                }
            }
            new Handler(Looper.getMainLooper()).post(() -> done.accept(result));
        }, "lyrics").start();
    }

    private static Synced lookup(String title, String artist, String album, double seconds) throws Exception {
        Synced s = lookupAs(title, artist, album, seconds);
        // Spotify credits features as "KIBAKO, 9Lana"; LRCLIB usually files the song under one of them.
        if (s == null) {
            for (String one : artist.split("\\s*(?:,|&| feat\\.? | ft\\.? | x )\\s*")) {
                if (one.isEmpty() || one.equals(artist)) continue;
                s = lookupAs(title, one, album, seconds);
                if (s != null) break;
            }
        }
        return s;
    }

    private static Synced lookupAs(String title, String artist, String album, double seconds) throws Exception {
        if (seconds > 0) {
            String q = "get?track_name=" + enc(title) + "&artist_name=" + enc(artist)
                    + (album.isEmpty() ? "" : "&album_name=" + enc(album)) + "&duration=" + Math.round(seconds);
            String body = request(q);
            if (body != null) {
                Synced s = synced(new JSONObject(body));
                if (s != null) return s;
            }
        }
        // No exact entry (album named differently, a "- Remastered" title): search, nearest length wins.
        String body = request("search?track_name=" + enc(stripVersion(title)) + "&artist_name=" + enc(artist));
        if (body == null) return null;
        JSONArray hits = new JSONArray(body);
        JSONObject best = null;
        double bestGap = Double.MAX_VALUE;
        for (int i = 0; i < hits.length(); i++) {
            JSONObject hit = hits.getJSONObject(i);
            if (hit.isNull("syncedLyrics") || hit.optBoolean("instrumental")) continue;
            double gap = seconds > 0 ? Math.abs(hit.optDouble("duration", 0) - seconds) : 0;
            if (gap <= LENGTH_SLACK_S && gap < bestGap) {
                best = hit;
                bestGap = gap;
            }
        }
        return best != null ? synced(best) : null;
    }

    private static Synced synced(JSONObject song) {
        if (song.optBoolean("instrumental") || song.isNull("syncedLyrics")) return null;
        return parse(song.optString("syncedLyrics", ""));
    }

    /** Reads LRC text ("[01:02.34] words", several tags per line allowed); blank lines are kept as pauses. */
    static Synced parse(String lrc) {
        List<long[]> order = new ArrayList<>();
        List<String> words = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            Matcher m = TAG.matcher(raw);
            int end = 0;
            List<Long> stamps = new ArrayList<>();
            while (m.find() && m.start() == end) {
                long ms = Long.parseLong(m.group(1)) * 60_000 + Long.parseLong(m.group(2)) * 1000;
                String frac = m.group(3);
                if (frac != null) ms += Math.round(Long.parseLong(frac) * Math.pow(10, 3 - frac.length()));
                stamps.add(ms);
                end = m.end();
            }
            if (stamps.isEmpty()) continue;   // metadata ([ar:...]) or plain text
            String text = raw.substring(end).trim();
            for (long ms : stamps) {
                order.add(new long[]{ms, words.size()});
                words.add(text);
            }
        }
        if (order.isEmpty()) return null;
        order.sort((x, y) -> Long.compare(x[0], y[0]));
        long[] times = new long[order.size()];
        String[] lines = new String[order.size()];
        for (int i = 0; i < order.size(); i++) {
            times[i] = order.get(i)[0];
            lines[i] = words.get((int) order.get(i)[1]);
        }
        return new Synced(times, lines);
    }

    /** "Song - Remastered 2011" or "Song (Live)" -> "Song", for the search fallback only. */
    static String stripVersion(String title) {
        String t = title.replaceAll("\\s+-\\s+.*$", "");
        t = t.replaceAll("\\s*[(\\[][^)\\]]*(?i:remaster|live|version|edit|mix|mono|stereo)[^)\\]]*[)\\]]", "");
        return t.trim().isEmpty() ? title : t.trim();
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** The body, or null for a 404 (no such song). Other failures throw, so they are not cached as a miss. */
    private static String request(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API + path).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", AGENT);
        try {
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new java.io.IOException("lrclib " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
