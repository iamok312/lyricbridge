package com.lyricbridge.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Настройки приложения: исключённые пакеты, провайдеры, закреплённые тексты. */
public final class Store {

    private static final String PREFS = "cfg";

    public static final class Provider {
        public String id;
        public String name;
        public String type;      // "lrclib" | "http"
        public String url;       // шаблон для http
        public boolean enabled;

        public Provider(String id, String name, String type, String url, boolean enabled) {
            this.id = id;
            this.name = name;
            this.type = type;
            this.url = url;
            this.enabled = enabled;
        }
    }

    private Store() {
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Язык берём из системы, без ручного переключателя. */
    public static boolean isRussian(Context c) {
        return c.getResources().getConfiguration().locale.getLanguage().startsWith("ru");
    }

    // ---- исключённые приложения ----

    public static Set<String> excluded(Context c) {
        Set<String> out = new LinkedHashSet<>();
        try {
            JSONArray a = new JSONArray(p(c).getString("excluded", "[]"));
            for (int i = 0; i < a.length(); i++) {
                out.add(a.getString(i));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void setExcluded(Context c, Set<String> set) {
        JSONArray a = new JSONArray();
        for (String s : set) {
            a.put(s);
        }
        p(c).edit().putString("excluded", a.toString()).apply();
    }

    // ---- провайдеры ----

    public static List<Provider> providers(Context c) {
        List<Provider> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p(c).getString("providers", ""));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Provider(
                        o.optString("id"),
                        o.optString("name"),
                        o.optString("type", "http"),
                        o.optString("url"),
                        o.optBoolean("enabled", true)));
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            out.add(new Provider("lrclib", "lrclib.net", "lrclib", "", true));
        }
        return out;
    }

    public static void setProviders(Context c, List<Provider> list) {
        JSONArray a = new JSONArray();
        for (Provider pr : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", pr.id);
                o.put("name", pr.name);
                o.put("type", pr.type);
                o.put("url", pr.url);
                o.put("enabled", pr.enabled);
            } catch (Throwable ignored) {
            }
            a.put(o);
        }
        p(c).edit().putString("providers", a.toString()).apply();
    }

    // ---- недавно замеченные приложения ----

    public static List<String> recent(Context c) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p(c).getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) {
                out.add(a.getString(i));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static void markRecent(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        List<String> list = recent(c);
        list.remove(pkg);
        list.add(0, pkg);
        while (list.size() > 8) {
            list.remove(list.size() - 1);
        }
        JSONArray a = new JSONArray();
        for (String s : list) {
            a.put(s);
        }
        p(c).edit().putString("recent", a.toString()).apply();
    }

    // ---- lyrics timing shift per track, ms; positive = later ----

    public static int offset(Context c, String artist, String title) {
        return p(c).getInt("off:" + trackKey(artist, title), 0);
    }

    public static void setOffset(Context c, String artist, String title, int ms) {
        String key = "off:" + trackKey(artist, title);
        if (ms == 0) {
            p(c).edit().remove(key).apply();
        } else {
            p(c).edit().putInt(key, Math.max(-15000, Math.min(15000, ms))).apply();
        }
    }

    // ---- закреплённые тексты (выбор пользователя или локальный файл) ----

    /** Ключ трека без длительности: работает в любом плеере. */
    public static String trackKey(String artist, String title) {
        return (artist == null ? "" : artist).trim().toLowerCase(Locale.ROOT)
                + "\u0000" + (title == null ? "" : title).trim().toLowerCase(Locale.ROOT);
    }

    private static java.io.File assignFile(Context c) {
        return new java.io.File(c.getFilesDir(), "assignments.json");
    }

    private static JSONObject assignAll(Context c) {
        try {
            String s = new String(java.nio.file.Files.readAllBytes(assignFile(c).toPath()), "UTF-8");
            return new JSONObject(s);
        } catch (Throwable ignored) {
        }
        return new JSONObject();
    }

    private static void assignSave(Context c, JSONObject o) {
        try {
            java.nio.file.Files.write(assignFile(c).toPath(), o.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) {
        }
    }

    public static String assigned(Context c, String artist, String title) {
        try {
            JSONObject all = assignAll(c);
            String v = all.optString(trackKey(artist, title), "");
            return v.isEmpty() ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void assign(Context c, String artist, String title, String lrc) {
        JSONObject all = assignAll(c);
        try {
            all.put(trackKey(artist, title), lrc);
        } catch (Throwable ignored) {
        }
        assignSave(c, all);
    }

    public static void unassign(Context c, String artist, String title) {
        JSONObject all = assignAll(c);
        all.remove(trackKey(artist, title));
        assignSave(c, all);
    }
}
