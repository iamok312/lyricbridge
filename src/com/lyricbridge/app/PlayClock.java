package com.lyricbridge.app;

/**
 * Works out the current playback position. Most players report a position only
 * on play, pause, seek and track change, so it has to be counted forward.
 */
final class PlayClock {

    /** When the player was last seen not playing. */
    private long idleSeenAt;

    void reset() {
        idleSeenAt = 0;
    }

    /**
     * @param reported   position in the player's last report, ms
     * @param reportedAt time of that report, same clock as now
     */
    long position(boolean playing, long reported, long reportedAt, float speed, long now) {
        long base = Math.max(0, reported);
        if (!playing) {
            idleSeenAt = now;
            return base;
        }
        long since = reportedAt > 0 && reportedAt <= now ? reportedAt : now;
        // Some players keep the pre-pause timestamp after resuming.
        if (since < idleSeenAt) {
            since = idleSeenAt;
        }
        return base + (long) ((now - since) * (speed > 0 ? speed : 1f));
    }
}
