package com.lyricbridge.app;

import java.util.List;

/** Расчёт позиции и интро без Android-классов: можно проверить на ПК. */
final class Timing {

    private Timing() {
    }

    /**
     * Позиция сейчас = снимок от плеера + время, прошедшее с этого снимка.
     * Плееры (Apple Music) обновляют снимок только на play/pause/seek, поэтому
     * прошедшее время нельзя ограничивать парой секунд.
     */
    static long position(long snapshotMs, long updatedAt, long now, float speed,
                         boolean playing, long resumedAt, long durationMs) {
        if (snapshotMs < 0) {
            return 0;
        }
        long pos = snapshotMs;
        if (playing && updatedAt > 0) {
            long from = updatedAt;
            // Плеер после паузы оставил старую метку: паузу не считаем.
            if (resumedAt > 0 && updatedAt < resumedAt - 1000) {
                from = resumedAt;
            }
            pos += (long) (Math.max(0, now - from) * speed);
        }
        if (durationMs > 0 && pos > durationMs) {
            pos = durationMs;
        }
        return Math.max(0, pos);
    }

    /** Название на вступлении; строки текста остаются на своих временах. */
    static String withIntro(String raw, String title) {
        List<Lrc.Line> parsed = Lrc.parse(raw);
        if (parsed.isEmpty() || parsed.get(0).timeMs <= 0) {
            return raw;
        }
        String head = "[00:00.00]" + title + "\n";
        if (parsed.get(0).timeMs > 500) {
            head += "[00:00.50]" + title + "\n";
        }
        return head + raw;
    }
}
