package com.lyricbridge.app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Разбор LRC: "[00:12.34] текст" -> список строк с временем в миллисекундах. */
public final class Lrc {

    public static final class Line {
        public final long timeMs;
        public final String text;

        public Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    // [mm:ss], [mm:ss.xx], [mm:ss.xxx], [mm:ss:xx]
    private static final Pattern TIME =
            Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");

    private Lrc() {
    }

    public static List<Line> parse(String raw) {
        List<Line> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String row : raw.split("\n")) {
            Matcher m = TIME.matcher(row);
            List<Long> times = new ArrayList<>();
            int tail = 0;
            while (m.find()) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String frac = m.group(3);
                long ms = 0;
                if (frac != null) {
                    if (frac.length() == 1) {
                        ms = Long.parseLong(frac) * 100;
                    } else if (frac.length() == 2) {
                        ms = Long.parseLong(frac) * 10;
                    } else {
                        ms = Long.parseLong(frac.substring(0, 3));
                    }
                }
                times.add(min * 60000L + sec * 1000L + ms);
                tail = m.end();
            }
            if (times.isEmpty()) {
                continue;
            }
            String text = row.substring(Math.min(tail, row.length())).trim();
            if (text.isEmpty()) {
                continue;
            }
            for (long t : times) {
                out.add(new Line(t, text));
            }
        }
        out.sort(Comparator.comparingLong(a -> a.timeMs));
        return out;
    }

    /** Индекс последней строки, начавшейся до posMs. -1 если ещё рано. */
    /** Обратное форматирование: миллисекунды -> [mm:ss.xx]. */
    public static String timeTag(long ms) {
        long total = Math.max(0, ms);
        long min = total / 60000;
        long sec = (total / 1000) % 60;
        long cs = (total % 1000) / 10;
        return String.format(java.util.Locale.US, "[%02d:%02d.%02d]", min, sec, cs);
    }

    /** Moves every timestamp by deltaMs. Tags at 0 (the title line) stay put. */
    public static String shift(String raw, long deltaMs) {
        if (raw == null || deltaMs == 0) {
            return raw;
        }
        Matcher m = TIME.matcher(raw);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            long ms = parse(m.group() + "x").get(0).timeMs;
            m.appendReplacement(out,
                    Matcher.quoteReplacement(timeTag(ms == 0 ? 0 : ms + deltaMs)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * The lock screen needs a line from the very start. Adds the title (and a
     * note mark during a long intro) without moving any real line.
     */
    public static String withIntro(String raw, String title) {
        List<Line> lines = parse(raw);
        if (lines.isEmpty() || lines.get(0).timeMs <= 0) {
            return raw;
        }
        String head = "[00:00.00]" + title + "\n";
        if (lines.get(0).timeMs > 1500) {
            head += "[00:00.50]\u266a\n";
        }
        return head + raw;
    }

    public static int indexAt(List<Line> lines, long posMs) {
        if (lines == null || lines.isEmpty()) {
            return -1;
        }
        int lo = 0;
        int hi = lines.size() - 1;
        int ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= posMs) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }
}
