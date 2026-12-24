package com.lyricbridge.app;

import android.content.Context;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** Цепочка источников текста: закреплённый выбор -> плеер -> провайдеры по порядку. */
public final class Providers {

    public static final class Hit {
        public String trackName = "";
        public String artistName = "";
        public String lyric = "";
        public double duration;
    }

    private Providers() {
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** Основной путь: возвращает LRC или null. */
    public static String resolve(Context c, String artist, String title, String album,
                                 long durSec, String sessionLrc) {
        String pinned = Store.assigned(c, artist, title);
        if (pinned != null && !pinned.trim().isEmpty()) {
            return pinned;
        }
        if (sessionLrc != null && !sessionLrc.trim().isEmpty()) {
            return sessionLrc;
        }
        for (Store.Provider p : Store.providers(c)) {
            if (!p.enabled) {
                continue;
            }
            if ("lrclib".equals(p.type)) {
                String lrc = LyricsApi.fetch(artist, title, album, durSec);
                if (lrc != null && !lrc.trim().isEmpty()) {
                    return lrc;
                }
            } else if ("http".equals(p.type) && p.url != null && !p.url.isEmpty()) {
                String url = p.url
                        .replace("{artist}", enc(artist))
                        .replace("{title}", enc(title))
                        .replace("{duration}", String.valueOf(durSec));
                String body = LyricsApi.get(url);
                String lrc = extractLrc(body);
                if (lrc != null && !lrc.trim().isEmpty()) {
                    return lrc;
                }
            }
        }
        return null;
    }

    /** Достаёт LRC из ответа провайдера: сырой текст или JSON с полем lyric/syncedLyrics. */
    static String extractLrc(String body) {
        if (body == null || body.trim().isEmpty()) {
            return null;
        }
        String t = body.trim();
        if (t.startsWith("{")) {
            String a = LyricsApi.jsonString(body, "syncedLyrics");
            if (a != null && !a.trim().isEmpty()) {
                return a;
            }
            String b = LyricsApi.jsonString(body, "lyric");
            if (b != null && !b.trim().isEmpty()) {
                return b;
            }
            return null;
        }
        return body;
    }

    /** Поиск вариантов текста в lrclib для ручного выбора. */
    public static List<Hit> search(String artist, String title) {
        List<Hit> out = new ArrayList<>();
        for (String obj : LyricsApi.searchObjects(artist, title)) {
            Hit h = toHit(obj);
            if (h != null) {
                out.add(h);
            }
        }
        out.sort((a, b) -> Double.compare(a.duration, b.duration));
        return out;
    }

    /** Поиск по произвольному запросу, который ввёл пользователь. */
    public static List<Hit> searchByQuery(String query) {
        List<Hit> out = new ArrayList<>();
        for (String obj : LyricsApi.searchObjectsRaw(query)) {
            Hit h = toHit(obj);
            if (h != null) {
                out.add(h);
            }
        }
        out.sort((a, b) -> Double.compare(a.duration, b.duration));
        return out;
    }

    private static Hit toHit(String obj) {
        String lyric = LyricsApi.jsonString(obj, "syncedLyrics");
        if (lyric == null || lyric.trim().isEmpty()) {
            return null;
        }
        Hit h = new Hit();
        h.lyric = lyric;
        h.trackName = nz(LyricsApi.jsonString(obj, "trackName"));
        h.artistName = nz(LyricsApi.jsonString(obj, "artistName"));
        h.duration = LyricsApi.jsonNumber(obj, "duration");
        return h;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** Совпадение по длительности в процентах (100% при разнице <= 1 c). */
    public static int matchPercent(double candidate, long targetSec) {
        if (targetSec <= 0 || candidate <= 0) {
            return 0;
        }
        double d = Math.abs(candidate - targetSec);
        if (d <= 1) {
            return 100;
        }
        int p = (int) Math.round(100 - (d / Math.max(targetSec, 1)) * 100);
        return Math.max(0, Math.min(100, p));
    }
}
