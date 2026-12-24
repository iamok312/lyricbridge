package com.lyricbridge.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Клиент lrclib.net - открытая база синхронизированных текстов.
 *
 * Порядок поиска:
 *   1. /api/get  - точное совпадение (самый надёжный, есть проверка длительности)
 *   2. /api/search?track_name=&artist_name= - мягкий поиск по полям
 *   3. /api/search?q=<исполнитель> <название> - свободный поиск
 *   4. /api/search?q=<название> - только название
 *
 * Из результатов выбирается тот, у которого есть syncedLyrics и длительность
 * ближе всего к реальной - иначе можно подставить текст другого трека.
 */
public final class LyricsApi {

    private static final int TIMEOUT_MS = 8000;
    private static final String UA = "LyricBridge/1.0 (Android)";

    private LyricsApi() {
    }

    /** Tries the exact release first: versions of a song differ in timing. */
    public static String fetch(String artist, String title, String album, long durationSec) {
        if (title != null && artist != null && album != null && !album.trim().isEmpty()
                && durationSec > 0) {
            String body = get("https://lrclib.net/api/get?track_name=" + enc(title.trim())
                    + "&artist_name=" + enc(artist.trim()) + "&album_name=" + enc(album.trim())
                    + "&duration=" + durationSec);
            String synced = body == null ? null : jsonString(body, "syncedLyrics");
            if (synced != null && !synced.trim().isEmpty()) {
                return synced;
            }
        }
        return fetch(artist, title, durationSec);
    }

    public static String fetch(String artist, String title, long durationSec) {
        if (title == null || title.trim().isEmpty()) {
            return null;
        }
        String a = artist == null ? "" : artist.trim();
        String t = title.trim();

        // 1. точное совпадение
        StringBuilder exact = new StringBuilder("https://lrclib.net/api/get?track_name=").append(enc(t));
        if (!a.isEmpty()) {
            exact.append("&artist_name=").append(enc(a));
        }
        if (durationSec > 0) {
            exact.append("&duration=").append(durationSec);
        }
        String body = get(exact.toString());
        if (body != null) {
            String synced = jsonString(body, "syncedLyrics");
            if (synced != null && !synced.trim().isEmpty()) {
                return synced;
            }
        }

        // 2. поиск по полям
        String byFields = pickBest(
                get("https://lrclib.net/api/search?track_name=" + enc(t)
                        + (a.isEmpty() ? "" : "&artist_name=" + enc(a))), t, a, durationSec);
        if (byFields != null) {
            return byFields;
        }

        // 3. свободный поиск по исполнителю и названию
        if (!a.isEmpty()) {
            String q1 = pickBest(
                    get("https://lrclib.net/api/search?q=" + enc(a + " " + t)), t, a, durationSec);
            if (q1 != null) {
                return q1;
            }
        }

        // 4. только название
        return pickBest(get("https://lrclib.net/api/search?q=" + enc(t)), t, a, durationSec);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    static String get(String spec) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(spec).openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** Сырые JSON-объекты по произвольному поисковому запросу. */
    static List<String> searchObjectsRaw(String query) {
        List<String> out = new ArrayList<>();
        String body = get("https://lrclib.net/api/search?q=" + enc(query == null ? "" : query.trim()));
        if (body != null) {
            out.addAll(splitObjects(body));
        }
        return out;
    }

    /** Сырые JSON-объекты из поиска lrclib (для ручного выбора текста). */
    static List<String> searchObjects(String artist, String title) {
        List<String> out = new ArrayList<>();
        String q = (artist == null ? "" : artist) + " " + (title == null ? "" : title);
        String body = get("https://lrclib.net/api/search?q=" + enc(q.trim()));
        if (body != null) {
            out.addAll(splitObjects(body));
        }
        if (out.isEmpty()) {
            String b2 = get("https://lrclib.net/api/search?track_name=" + enc(title == null ? "" : title)
                    + (artist == null || artist.isEmpty() ? "" : "&artist_name=" + enc(artist)));
            if (b2 != null) {
                out.addAll(splitObjects(b2));
            }
        }
        return out;
    }

    /** Разбивает JSON-массив на отдельные объекты (с учётом строк и экранирования). */
    static List<String> splitObjects(String arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        int start = -1;
        for (int i = 0; i < arr.length(); i++) {
            char c = arr.charAt(i);
            if (inStr) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(arr.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return out;
    }

    /** Приводит строку к сравнимому виду: только буквы и цифры в нижнем регистре. */
    static String norm(String s) {
        if (s == null) {
            return "";
        }
        String low = s.toLowerCase();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static boolean titleMatches(String a, String b) {
        String x = norm(a);
        String y = norm(b);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        if (x.equals(y)) {
            return true;
        }
        return x.length() >= 4 && y.length() >= 4 && (x.contains(y) || y.contains(x));
    }

    /**
     * Выбирает текст только у ТОЙ ЖЕ песни.
     *
     * Принимаем вариант, если совпало название (с точностью до пунктуации) ИЛИ
     * длительность отличается не больше чем на 3 секунды. Иначе - отказ.
     * Лучше показать "не найдено", чем слова другой песни: в базе полно
     * одноимённых треков и разных изданий.
     */
    static String pickBest(String body, String wantTitle, String wantArtist, long wantSec) {
        List<String> objs = splitObjects(body);
        String best = null;
        long bestDiff = Long.MAX_VALUE;
        for (String o : objs) {
            String synced = jsonString(o, "syncedLyrics");
            if (synced == null || synced.trim().isEmpty()) {
                continue;
            }
            String trackName = jsonString(o, "trackName");
            String artistName = jsonString(o, "artistName");
            double dur = jsonNumber(o, "duration");

            boolean sameTitle = titleMatches(trackName, wantTitle);
            boolean sameArtist = wantArtist != null && !wantArtist.isEmpty()
                    && titleMatches(artistName, wantArtist);
            boolean sameLen = wantSec > 0 && dur > 0 && Math.abs(Math.round(dur) - wantSec) <= 5;

            // Строгое совпадение по трём параметрам: название + исполнитель +
            // длительность. Если плеер не сообщил длительность, проверяем
            // только название и исполнителя - иначе текст не нашёлся бы никогда.
            boolean durationOk = wantSec <= 0 || sameLen;
            if (!sameTitle || !sameArtist || !durationOk) {
                continue;
            }
            if (wantSec > 0 && dur > 0) {
                long diff = Math.abs(Math.round(dur) - wantSec);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = synced;
                }
            } else if (best == null) {
                best = synced;
            }
        }
        return best;
    }

    static double jsonNumber(String json, String key) {
        String pat = "\"" + key + "\"";
        int k = json.indexOf(pat);
        if (k < 0) {
            return -1;
        }
        int colon = json.indexOf(':', k + pat.length());
        if (colon < 0) {
            return -1;
        }
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        int j = i;
        while (j < json.length()) {
            char c = json.charAt(j);
            if ((c >= '0' && c <= '9') || c == '.' || c == '-' || c == 'e' || c == 'E' || c == '+') {
                j++;
            } else {
                break;
            }
        }
        try {
            return Double.parseDouble(json.substring(i, j));
        } catch (Exception e) {
            return -1;
        }
    }

    /** Достаёт строковое поле из JSON без внешних зависимостей. */
    static String jsonString(String json, String key) {
        String pat = "\"" + key + "\"";
        int k = json.indexOf(pat);
        if (k < 0) {
            return null;
        }
        int colon = json.indexOf(':', k + pat.length());
        if (colon < 0) {
            return null;
        }
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        if (i >= json.length() || json.charAt(i) != '"') {
            return null;
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char ch = json.charAt(i++);
            if (ch == '"') {
                return sb.toString();
            }
            if (ch == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'u':
                        if (i + 4 <= json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                            } catch (NumberFormatException ignored) {
                                sb.append('?');
                            }
                            i += 4;
                        }
                        break;
                    default:
                        sb.append(esc);
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
