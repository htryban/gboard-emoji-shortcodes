package com.trydent.emojishortcodes;

import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Shortcode table (assets/emoji.tsv from the module APK) plus search and usage ranking. */
final class EmojiIndex {
    static final class Entry {
        final String name, emoji;
        final String[] words;
        final int order;
        Entry(String name, String emoji, int order) {
            this.name = name; this.emoji = emoji; this.order = order;
            this.words = name.split("[_\\-]+");
        }
    }

    private static EmojiIndex instance;

    private final List<Entry> entries;
    private final Map<String, Entry> byName = new HashMap<>();
    private SharedPreferences usage;

    private EmojiIndex(List<Entry> entries) {
        this.entries = entries;
        for (Entry e : entries) byName.put(e.name, e);
    }

    static synchronized EmojiIndex get() {
        if (instance == null) instance = new EmojiIndex(load());
        return instance;
    }

    void setUsagePrefs(SharedPreferences prefs) { usage = prefs; }

    Entry exact(String name) { return byName.get(name); }

    void recordUse(Entry e) {
        if (usage == null) return;
        try {
            usage.edit().putInt(e.emoji, usage.getInt(e.emoji, 0) + 1).apply();
        } catch (Throwable t) {
            Hook.log("recordUse", t);
        }
    }

    /** Minimum letters taken from each word in a multi-word match. */
    private static final int MIN_CHUNK = 2;
    private static final int NO_MATCH = Integer.MAX_VALUE;

    /**
     * Ranking, best first: exact name, name prefix, prefix of a later word ("_sm" in
     * "heart_eyes_smile"), word-prefix chunks in order ("rolleye" = roll+eye in
     * "face_with_rolling_eyes", fewer skipped words first), then any substring. Ties go to
     * emoji you use more, then emoji-data's order (common smileys first). Each emoji appears
     * once, under its best-matching name.
     */
    List<Entry> search(String q, int limit) {
        final Map<String, Integer> score = new HashMap<>();
        final Map<String, Entry> best = new HashMap<>();
        final String compact = q.replaceAll("[_\\-]+", "");
        for (Entry e : entries) {
            int tier;
            if (e.name.equals(q)) tier = 0;
            else if (e.name.startsWith(q)) tier = 1;
            else if (e.name.contains("_" + q) || e.name.contains("-" + q)) tier = 2;
            else {
                int skips = compact.length() >= 2 * MIN_CHUNK ? chunkMatch(compact, e.words) : NO_MATCH;
                if (skips != NO_MATCH) tier = 100 + skips;       // 100.. : multi-word, in order
                else if (compact.length() >= 2 * MIN_CHUNK && anyOrderMatch(compact, 0, e.words, 0, 0))
                    tier = 500;                                   // multi-word, any order ("eyeroll")
                else if (q.length() >= 3 && e.name.contains(q)) tier = 1000;
                else continue;
            }
            Integer prev = score.get(e.emoji);
            if (prev == null || tier < prev) {
                score.put(e.emoji, tier);
                best.put(e.emoji, e);
            }
        }
        List<Entry> out = new ArrayList<>(best.values());
        Collections.sort(out, (a, b) -> {
            int c = Integer.compare(score.get(a.emoji), score.get(b.emoji));
            if (c != 0) return c;
            c = Integer.compare(uses(b), uses(a));
            if (c != 0) return c;
            return Integer.compare(a.order, b.order);
        });
        return out.size() > limit ? out.subList(0, limit) : out;
    }

    /**
     * Can q be split into chunks (each >= MIN_CHUNK letters, the whole query if it's shorter)
     * that are prefixes of words in order, skipping any words? Returns the fewest skipped
     * words, or NO_MATCH. Requires at least two chunks; single-word hits are tiers 1-2.
     */
    static int chunkMatch(String q, String[] words) {
        int n = q.length(), m = words.length;
        if (m < 2) return NO_MATCH;
        // best[i][j]: fewest skips to consume q[i..] using words[j..]; chunks[i][j]: chunks used.
        int[][] best = new int[n + 1][m + 1];
        int[][] chunks = new int[n + 1][m + 1];
        for (int j = 0; j <= m; j++) best[n][j] = 0;
        for (int i = 0; i < n; i++) best[i][m] = NO_MATCH;
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                // Skip word j (skipping words after the last chunk is free: it's a prefix match).
                int b = best[i][j + 1] == NO_MATCH ? NO_MATCH : best[i][j + 1] + 1;
                int c = b == NO_MATCH ? 0 : chunks[i][j + 1];
                String w = words[j];
                int maxK = Math.min(w.length(), n - i);
                for (int k = 1; k <= maxK && q.charAt(i + k - 1) == w.charAt(k - 1); k++) {
                    if (k < MIN_CHUNK && i + k < n) continue;
                    int rest = best[i + k][j + 1];
                    if (rest == NO_MATCH) continue;
                    if (rest < b || (rest == b && chunks[i + k][j + 1] + 1 > c)) {
                        b = rest;
                        c = chunks[i + k][j + 1] + 1;
                    }
                }
                best[i][j] = b;
                chunks[i][j] = c;
            }
        }
        return best[0][0] != NO_MATCH && chunks[0][0] >= 2 ? best[0][0] : NO_MATCH;
    }

    /**
     * Like chunkMatch but chunks may hit the words in any order, each word at most once
     * ("eyeroll" = eye+roll in "face_with_rolling_eyes"). Needs at least two chunks.
     */
    static boolean anyOrderMatch(String q, int i, String[] words, long used, int chunks) {
        if (i == q.length()) return chunks >= 2;
        for (int j = 0; j < words.length && j < 64; j++) {
            if ((used & (1L << j)) != 0) continue;
            String w = words[j];
            int maxK = Math.min(w.length(), q.length() - i);
            for (int k = 1; k <= maxK && q.charAt(i + k - 1) == w.charAt(k - 1); k++) {
                if (k < MIN_CHUNK && i + k < q.length()) continue;
                if (anyOrderMatch(q, i + k, words, used | (1L << j), chunks + 1)) return true;
            }
        }
        return false;
    }

    private int uses(Entry e) {
        try {
            return usage == null ? 0 : usage.getInt(e.emoji, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static List<Entry> load() {
        List<Entry> list = new ArrayList<>();
        if (Hook.modulePath == null) {
            Hook.log("no module path; emoji table unavailable");
            return list;
        }
        try (ZipFile zip = new ZipFile(Hook.modulePath)) {
            ZipEntry ze = zip.getEntry("assets/emoji.tsv");
            BufferedReader r = new BufferedReader(new InputStreamReader(zip.getInputStream(ze), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab > 0) list.add(new Entry(line.substring(0, tab), line.substring(tab + 1), list.size()));
            }
        } catch (Throwable t) {
            Hook.log("loading emoji table from " + Hook.modulePath, t);
        }
        Hook.log("loaded " + list.size() + " shortcodes");
        return list;
    }
}
