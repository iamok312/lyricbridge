package com.lyricbridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.util.Log;
import android.view.KeyEvent;

import java.util.List;

/**
 * Слушает активные MediaSession любых плееров (Tidal, Spotify, локальные, стриминги)
 * и показывает текущую строку текста в уведомлении на экране блокировки.
 */
public class MediaListener extends NotificationListenerService
        implements MediaSessionManager.OnActiveSessionsChangedListener {

    private static final String TAG = "LyricBridge";
    /** true, когда служба реально подключена системой (для статуса в UI). */
    public static volatile boolean connected;
    public static volatile String snapArtist = "";
    public static volatile String snapTitle = "";
    public static volatile long snapDurSec;
    public static volatile String snapPackage = "";
    public static volatile long snapPosMs;
    public static volatile long snapWallMs;
    public static volatile boolean snapPlaying;
    public static volatile android.graphics.Bitmap snapArt;
    private static volatile MediaListener instance;
    private volatile String lastSessionLrc;

    /** Принудительно перечитать текст (после выбора в интерфейсе). */
    public static void reload() {
        MediaListener l = instance;
        if (l != null) {
            l.restartAsNewSong();
        }
    }
    /** Applies a changed timing shift to the track that is playing. */
    public static void offsetChanged() {
        MediaListener l = instance;
        if (l != null) {
            synchronized (l) {
                l.offsetMs = Store.offset(l, l.artist, l.title);
                l.lastIndex = Integer.MIN_VALUE;
                l.lastMetaSig = "";
                l.forcePush = true;
            }
        }
    }

    private static final String CHANNEL_ID = "lyrics";
    private static final int NOTIF_ID = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaSessionManager sessionManager;
    private MediaController controller;
    private final PlayClock clock = new PlayClock();
    private int ticks;
    private String albumName = "";
    private String lyricsSource = "none yet";
    private String lastButton = "none received";
    private long lastButtonAt;
    /** Lyrics timing shift for the current track, ms; positive = later. */
    private int offsetMs;

    /** Прокси-сессия: публикует наш текст в том же формате, что QQ Music (ucar.*). */
    private MediaSession proxy;
    private volatile String lrcRaw;
    private volatile String artUri = "";
    private volatile android.graphics.Bitmap artBitmap;
    private volatile String artLoadedFor = "";
    private volatile long durMs;
    private android.media.AudioTrack silentTrack;
    private volatile boolean silentRunning;
    private android.media.AudioManager audioManager;
    private boolean proxyPublished;
    private String lastMetaSig = "";
    private int lastPushState = -1;
    private long lastPushPos = -1;
    private volatile boolean forcePush;
    private long lastPushWallMs;
    private int jumpGen;
    private boolean jumpPending;
    /** Счётчик смены обложки: без него sig не менялся при новой картинке того же трека. */
    private int artSeq;
    /** Удерживаем позицию после seek, пока плеер не догонит. */
    private volatile long seekPos = -1;
    private volatile long seekUntil;

    private volatile List<Lrc.Line> lines;
    private volatile String trackKey = "";
    private volatile String title = "";
    private volatile String artist = "";
    private volatile String status = "";
    private volatile boolean posted = false;

    private int lastIndex = Integer.MIN_VALUE;
    private int publishSeq;

    /** Принудительная переопубликация: заставляет SystemUI перечитать текст. */
    private final Runnable invalidate = new Runnable() {
        @Override
        public void run() {
            lastMetaSig = "";
            forcePush = true;
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            try {
                // Every ~1.2 s look again at what is playing: the system does not
                // always report that another app started or got its metadata.
                if (++ticks % 3 == 0) {
                    pollSessions();
                }
                refresh();
            } catch (Throwable t) {
                Log.w(TAG, "ticker", t);
            }
            handler.postDelayed(this, 400);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "service onCreate, pkg=" + getPackageName());
        instance = this;
        try {
            if (ShizukuHelper.available() && ShizukuHelper.hasPermission()) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        ShizukuHelper.bindSelf(MediaListener.this);
                    }
                }, "shizuku-bind").start();
            }
        } catch (Throwable ignored) {
        }
        createChannel();
        bindSessions();
        handler.postDelayed(ticker, 300);
    }

    private void bindSessions() {
        try {
            ComponentName cn = new ComponentName(this, MediaListener.class);
            sessionManager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            sessionManager.addOnActiveSessionsChangedListener(this, cn);
            List<MediaController> list = sessionManager.getActiveSessions(cn);
            Log.i(TAG, "bindSessions ok, sessions=" + (list == null ? -1 : list.size()));
            onActiveSessionsChanged(list);
        } catch (Throwable t) {
            Log.w(TAG, "bindSessions: нет доступа к уведомлениям?", t);
        }
    }

    /**
     * Если пользователь смахнул наше уведомление, SystemUI перестаёт считать
     * сессию «медийной» и текст пропадает. Ловим это и публикуем заново.
     */
    @Override
    public void onNotificationRemoved(android.service.notification.StatusBarNotification sbn) {
        try {
            if (sbn != null && getPackageName().equals(sbn.getPackageName())
                    && sbn.getId() == NOTIF_ID) {
                posted = false;
                lastIndex = Integer.MIN_VALUE;
                lastMetaSig = "";
                Log.i(TAG, "notification removed -> will repost");
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        connected = true;
        Reconnect.schedule(this);
        bindSessions();
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        super.onListenerDisconnected();
    }

    private void pollSessions() {
        if (sessionManager == null) {
            bindSessions();
            return;
        }
        try {
            onActiveSessionsChanged(sessionManager.getActiveSessions(
                    new ComponentName(this, MediaListener.class)));
            MediaMetadata md = controller == null ? null : controller.getMetadata();
            if (md != null && (!trackKey.equals(keyOf(md))
                    || (durMs <= 0 && md.getLong(MediaMetadata.METADATA_KEY_DURATION) > 0))) {
                onTrack(md);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "no notification access", e);
        }
    }

    private static String keyOf(MediaMetadata md) {
        String a = str(md, MediaMetadata.METADATA_KEY_ARTIST);
        if (a.isEmpty()) {
            a = str(md, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        }
        return a + "\u0000" + str(md, MediaMetadata.METADATA_KEY_TITLE);
    }

    private static boolean playing(MediaController c) {
        PlaybackState s = c.getPlaybackState();
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING
                || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    /**
     * Best first: the current player if it is playing, any other playing one,
     * the current one while paused, then whatever has a track loaded.
     */
    private int rank(MediaController c) {
        boolean current = controller != null
                && c.getSessionToken().equals(controller.getSessionToken());
        boolean hasTrack = c.getMetadata() != null;
        if (hasTrack && playing(c)) {
            return current ? 5 : 4;
        }
        if (hasTrack) {
            return current ? 3 : 2;
        }
        return playing(c) ? 1 : 0;
    }

    @Override
    public void onActiveSessionsChanged(List<MediaController> controllers) {
        MediaController picked = null;
        if (controllers != null) {
            String self = getPackageName();
            java.util.Set<String> excluded = Store.excluded(this);
            int best = -1;
            for (MediaController c : controllers) {
                if (c == null || self.equals(c.getPackageName())
                        || excluded.contains(c.getPackageName())) {
                    continue;
                }
                int r = rank(c);
                if (r > best) {
                    best = r;
                    picked = c;
                }
            }
        }
        if (picked == controller) {
            return;
        }
        // Та же сессия, но новый объект контроллера — оставляем прежний,
        // чтобы не перерегистрировать колбэки на каждом опросе.
        if (picked != null && controller != null) {
            try {
                if (picked.getSessionToken().equals(controller.getSessionToken())
                        && picked.getPackageName().equals(controller.getPackageName())) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        if (controller != null) {
            try {
                controller.unregisterCallback(callback);
            } catch (Throwable ignored) {
            }
        }
        controller = picked;
        // Positions from the previous player mean nothing for the new one.
        clock.reset();
        jumpPending = false;
        seekPos = -1;
        lastPushState = -1;
        lastPushWallMs = 0;
        snapPackage = picked == null ? "" : picked.getPackageName();
        if (picked != null) {
            Store.markRecent(this, snapPackage);
        }
        if (controller != null) {
            controller.registerCallback(callback, handler);
            if (controller.getMetadata() != null) {
                onTrack(controller.getMetadata());
            } else {
                trackKey = "";
                title = "";
                artist = "";
                lines = null;
                lrcRaw = null;
            }
        } else {
            lines = null;
            title = "";
            artist = "";
            trackKey = "";
            status = "Плеер не найден";
        }
    }

    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            onTrack(metadata);
        }

        @Override
        public void onSessionDestroyed() {
            onActiveSessionsChanged(null);
        }
    };

    private void onTrack(MediaMetadata md) {
        if (md == null) {
            return;
        }
        dumpMetadata(md);
        String t = str(md, MediaMetadata.METADATA_KEY_TITLE);
        String a = str(md, MediaMetadata.METADATA_KEY_ARTIST);
        if (a.isEmpty()) {
            a = str(md, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        }
        long durLocal = md.getLong(MediaMetadata.METADATA_KEY_DURATION);

        String key = keyOf(md);
        boolean newTrack = !key.equals(trackKey);

        // Obложку обновляем на КАЖДОМ апдейте метаданных: Tidal присылает
        // картинку отдельным сообщением, где название не меняется, и ранний
        // return ниже её выбрасывал - из-за этого обложка отставала на трек.
        String uri = str(md, MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (uri.isEmpty()) {
            uri = str(md, MediaMetadata.METADATA_KEY_ART_URI);
        }
        android.graphics.Bitmap bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (bmp == null) {
            bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        }
        if (newTrack) {
            artBitmap = null;
            artLoadedFor = "";
        }
        artUri = uri;
        if (bmp != null) {
            artBitmap = bmp;
            artLoadedFor = uri;
            artSeq++;
        }

        String alb = str(md, MediaMetadata.METADATA_KEY_ALBUM);
        if (!newTrack) {
            // Some players send the length after the title. Without it the
            // lyrics of a different version can be picked, so search again.
            if (durLocal > 0 && Math.abs(durLocal - durMs) > 2000) {
                durMs = durLocal;
                albumName = alb;
                snapDurSec = durLocal / 1000L;
                fetchLyrics(artist, title, snapDurSec, lastSessionLrc);
            }
            return;
        }
        albumName = alb;
        trackKey = key;
        title = t;
        artist = a;
        offsetMs = Store.offset(this, a, t);
        // Смена трека: заставляем заново опубликовать PlaybackState,
        // иначе прогресс и строка текста остаются от предыдущего трека.
        lastPushState = -1;
        lastPushPos = -1;
        // Обнуляем время последней публикации: иначе детектор скачка позиции
        // примет смену трека за перезапуск и погасит панель текста.
        lastPushWallMs = 0;
        durMs = durLocal;
        lines = null;
        lrcRaw = null;
        lastIndex = Integer.MIN_VALUE;
        // Заглушка с названием: панель появляется сразу и не гаснет, пока
        // грузится настоящий текст. Без неё на смене трека уходит
        // «текста нет», и текст пропадает до конца загрузки.
        if (!t.isEmpty()) {
            String stub = "[00:00.00]" + t;
            List<Lrc.Line> stubLines = Lrc.parse(stub);
            if (!stubLines.isEmpty()) {
                lines = stubLines;
                lrcRaw = stub;
            }
        }

        // Синхронно пробуем кэш: если текст уже есть на диске, первая же
        // публикация содержит полный текст с названием на нуле. Тогда панель
        // на локскрине рисуется с начала песни, а не с первого куплета.
        try {
            String cached = readCache(a, t, durLocal > 0 ? durLocal / 1000L : 0L);
            if (cached != null) {
                List<Lrc.Line> parsedCache = Lrc.parse(cached);
                if (!parsedCache.isEmpty()) {
                    cached = Lrc.withIntro(cached, t);
                    parsedCache = Lrc.parse(cached);
                    lines = parsedCache;
                    lrcRaw = cached;
                    forcePush = true;
                }
            }
        } catch (Throwable ignored) {
        }
        // Если плеер сам отдаёт текст в метаданных (QQ Music, Kugou, NetEase и
        // другие через ucar.* / lyricInfo) - берём его сразу, без сети.
        String fromPlayer = sessionLyrics(md);
        lastSessionLrc = fromPlayer;
        snapArtist = a;
        snapTitle = t;
        snapDurSec = durLocal > 0 ? durLocal / 1000L : 0L;
        status = "\u0418\u0449\u0443 \u0442\u0435\u043a\u0441\u0442: " + (t.isEmpty() ? "?" : t);
        fetchLyrics(a, t, snapDurSec, fromPlayer);
        scheduleTitleLine(key, t);
    }

    /**
     * Через 500 мс после старта трека публикуем строку с названием как
     * текущую строку текста. ColorOS рисует панель по факту смены строки —
     * без этого она появляется только на первом куплете.
     */
    private void scheduleTitleLine(final String key, final String ttl) {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!key.equals(trackKey)) {
                    return;
                }
                if (lines != null && lines.size() > 1) {
                    return; // настоящий текст уже загрузился
                }
                String stub = "[00:00.50]" + ttl;
                List<Lrc.Line> parsed = Lrc.parse(stub);
                if (parsed.isEmpty()) {
                    return;
                }
                lines = parsed;
                lrcRaw = stub;
                lastIndex = Integer.MIN_VALUE;
                lastMetaSig = "";
                forcePush = true;
                Log.i(TAG, "title line published");
            }
        }, 500);
    }

    private int fetchGen;

    /** Загружает текст трека: кэш -> сеть -> публикация. */
    private void fetchLyrics(final String fa, final String ft, final long fsec, final String session) {
        final int myGen = ++fetchGen;
        final String album = albumName;
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 1) закреплённый пользователем текст, 2) текст из плеера,
                // 3) кэш, 4) провайдеры по порядку.
                String raw = Store.assigned(MediaListener.this, fa, ft);
                String source = "chosen by you";
                if (raw == null && session != null && !session.trim().isEmpty()) {
                    raw = session;
                    source = "from the player";
                }
                if (raw == null) {
                    raw = readCache(fa, ft, fsec);
                    source = "saved earlier";
                }
                if (raw == null) {
                    raw = Providers.resolve(MediaListener.this, fa, ft, album, fsec, null);
                    source = raw == null ? "not found" : "online";
                    if (raw != null) {
                        writeCache(fa, ft, fsec, raw);
                    }
                }
                if (raw != null) {
                    raw = Lrc.withIntro(raw, ft);
                }
                List<Lrc.Line> parsed = Lrc.parse(raw);
                synchronized (MediaListener.this) {
                    if (myGen != fetchGen) {
                        return;
                    }
                    lyricsSource = source;
                    if (parsed.isEmpty() && !ft.isEmpty()) {
                        // Текст не нашёлся: оставляем строку с названием,
                        // иначе панель гаснет и больше не появляется.
                        String stub = "[00:00.00]" + ft;
                        List<Lrc.Line> stubParsed = Lrc.parse(stub);
                        lines = stubParsed.isEmpty() ? null : stubParsed;
                        lrcRaw = stubParsed.isEmpty() ? null : stub;
                        status = "\u0422\u0435\u043a\u0441\u0442 \u043d\u0435 \u043d\u0430\u0439\u0434\u0435\u043d";
                    } else {
                        lines = parsed.isEmpty() ? null : parsed;
                        lrcRaw = parsed.isEmpty() ? null : raw;
                        status = parsed.isEmpty() ? "\u0422\u0435\u043a\u0441\u0442 \u043d\u0435 \u043d\u0430\u0439\u0434\u0435\u043d" : "";
                    }
                    // Publish the new text now, not at the next line change.
                    lastIndex = Integer.MIN_VALUE;
                    lastMetaSig = "";
                }
            }
        }, "lyrics-fetch").start();
    }

    /**
     * Перезапуск трека кнопкой "предыдущий": ведём себя ровно как при смене
     * песни - сбрасываем текст, заново берём его из кэша и переопубликовываем
     * метаданные с новым поколением.
     */
    private void restartAsNewSong() {
        synchronized (this) {
            lines = null;
            lrcRaw = null;
            lastIndex = Integer.MIN_VALUE;
            lastMetaSig = "";
            jumpGen++;
            forcePush = true;
        }
        fetchLyrics(artist, title, durMs > 0 ? durMs / 1000L : 0L, lastSessionLrc);
    }

    /** Диагностика: печатает все ключи метаданных в logcat - так видно протокол плеера. */
    private static void dumpMetadata(MediaMetadata md) {
        try {
            for (String k : md.keySet()) {
                Object text = md.getText(k);
                Object str = null;
                try {
                    str = md.getString(k);
                } catch (Throwable ignored) {
                }
                Log.i(TAG, "MDKEY " + k + " => text=" + String.valueOf(text)
                        + " str=" + String.valueOf(str));
            }
            Log.i(TAG, "MDDESC => " + String.valueOf(md.getDescription()));
        } catch (Throwable t) {
            Log.w(TAG, "dumpMetadata", t);
        }
    }

    /** Текст, который плеер положил в метаданные (LYRICS_WHOLE или lyricInfo). */
    private static String sessionLyrics(MediaMetadata md) {
        String whole = str(md, "ucar.media.metadata.LYRICS_WHOLE");
        if (!whole.isEmpty()) {
            return whole;
        }
        String info = str(md, "lyricInfo");
        if (!info.isEmpty()) {
            String lyr = LyricsApi.jsonString(info, "lyric");
            if (lyr != null && !lyr.trim().isEmpty()) {
                return lyr;
            }
        }
        return null;
    }

    private static String str(MediaMetadata md, String key) {        CharSequence cs = md.getText(key);
        return cs == null ? "" : cs.toString().trim();
    }

    private synchronized void refresh() {
        long posMs = 0L;
        PlaybackState st = controller == null ? null : controller.getPlaybackState();
        if (st != null) {
            posMs = clock.position(st.getState() == PlaybackState.STATE_PLAYING,
                    st.getPosition(), st.getLastPositionUpdateTime(),
                    st.getPlaybackSpeed(), SystemClock.elapsedRealtime());
            if (durMs > 0 && posMs > durMs) {
                posMs = durMs;
            }
        }

        // Пока плеер не догнал seek, показываем позицию, куда перемотали.
        long sp = seekPos;
        if (sp >= 0) {
            if (SystemClock.elapsedRealtime() < seekUntil) {
                posMs = sp;
                forcePush = true;
            } else {
                seekPos = -1;
            }
        }

        // Позиция для интерфейса обновляется каждый тик, чтобы UI рисовал
        // плавный прогресс, а не прыжок раз в секунду.
        snapPosMs = posMs;
        snapWallMs = SystemClock.elapsedRealtime();
        snapPlaying = st != null && st.getState() == PlaybackState.STATE_PLAYING;

        // Скачок позиции при неизменном треке: кнопка предыдущий начинает
        // песню заново, а также внешняя перемотка. Без этого текст и прогресс
        // оставались на старом месте.
        if (lastPushState == PlaybackState.STATE_PLAYING && lastPushWallMs > 0) {
            long elapsed = SystemClock.elapsedRealtime() - lastPushWallMs;
            long expected = lastPushPos + elapsed;
            boolean sameTrack = true;
            try {
                MediaMetadata curMd = controller == null ? null : controller.getMetadata();
                String curTitle = curMd == null
                        ? title : str(curMd, MediaMetadata.METADATA_KEY_TITLE);
                sameTrack = curTitle != null && curTitle.equals(title);
            } catch (Throwable ignored) {
            }
            if (jumpPending) {
                // Подтверждение через тик: если трек успел смениться, это
                // смена трека, а не перезапуск — текст не трогаем.
                jumpPending = false;
                if (sameTrack) {
                    restartAsNewSong();
                }
            } else if (sameTrack && Math.abs(posMs - expected) > 3000) {
                jumpPending = true;
                posMs = expected;
            }
        }

        String line = null;
        List<Lrc.Line> cur = lines;
        int idx = Lrc.indexAt(cur, posMs - offsetMs);
        if (cur != null && idx >= 0 && idx < cur.size()) {
            line = cur.get(idx).text;
        }

        if (idx != lastIndex || !posted) {
            lastIndex = idx;
            postNotification(line);
        }
        if (proxyEnabled()) {
            publishProxy(line, posMs);
        }
    }

    private boolean proxyEnabled() {
        // По умолчанию включено: без прокси-сессии ColorOS не видит наш текст.
        return getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("proxy", true);
    }

    /** Создаёт медиасессию-двойник и пробрасывает управление реальному плееру. */

    
    // ---- управление из интерфейса приложения ----

    public static boolean isPlaying() {
        MediaListener l = instance;
        if (l == null || l.controller == null) {
            return false;
        }
        try {
            android.media.session.PlaybackState ps = l.controller.getPlaybackState();
            return ps != null && ps.getState() == android.media.session.PlaybackState.STATE_PLAYING;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void togglePlay() {
        MediaListener l = instance;
        if (l != null) {
            l.fwd(isPlaying() ? 1 : 0);
        }
    }

    public static void nextTrack() {
        MediaListener l = instance;
        if (l != null) {
            l.fwd(2);
        }
    }

    public static void prevTrack() {
        MediaListener l = instance;
        if (l != null) {
            l.fwd(3);
        }
    }

    /** Открывает приложение плеера, который играет сейчас. */
    public static boolean openPlayer(android.content.Context c) {
        try {
            String pkg = snapPackage;
            if (pkg == null || pkg.isEmpty()) {
                return false;
            }
            Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                return false;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void ensureProxy() {
        if (proxy != null) {
            return;
        }
        proxy = new MediaSession(this, "LyricBridgeProxy");
        // Активность сессии задаём до активации: после setActive система её меняет.
        proxy.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        proxy.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                fwd(0);
            }

            @Override
            public void onPause() {
                fwd(1);
            }

            @Override
            public void onSkipToNext() {
                fwd(2);
            }

            @Override
            public void onSkipToPrevious() {
                fwd(3);
            }

            @Override
            public void onSeekTo(long pos) {
                note("seek: sent");
                if (controller != null) {
                    controller.getTransportControls().seekTo(pos);
                }
                // Заставляем сразу переопубликовать позицию, иначе ползунок
                // откатывается на старое место.
                forcePush = true;
                // Держим новую позицию 1.5 с: следующий тик иначе перечитает
                // ещё старое состояние Tidal и откатит текст назад.
                seekPos = pos;
                seekUntil = SystemClock.elapsedRealtime() + 1500;
                // И немедленно ставим новую позицию в свою сессию: иначе текст
                // остаётся на старой строке, пока Tidal не обновит состояние.
                try {
                    if (proxy != null) {
                        int st = lastPushState >= 0 ? lastPushState : PlaybackState.STATE_PLAYING;
                        float sp = st == PlaybackState.STATE_PLAYING ? 1f : 0f;
                        proxy.setPlaybackState(new PlaybackState.Builder()
                                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                                        | PlaybackState.ACTION_PLAY_PAUSE
                                        | PlaybackState.ACTION_SKIP_TO_NEXT
                                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                                        | PlaybackState.ACTION_SEEK_TO)
                                .setState(st, pos, sp)
                                .build());
                        lastPushPos = pos;
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onStop() {
                fwd(1);
            }
        });
        proxy.setActive(true);
    }

    private static final String[] BUTTONS = {"play", "pause", "next", "previous"};
    private static final int[] KEYS = {KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS};

    /** Sends a button to the real player; if nothing happens, tries a media key. */
    private void fwd(final int what) {
        final MediaController c = controller;
        if (c == null) {
            note(BUTTONS[what] + ": no player");
            return;
        }
        final String key = c.getMetadata() == null ? "" : keyOf(c.getMetadata());
        final long pos = positionOf(c);
        try {
            MediaController.TransportControls tc = c.getTransportControls();
            if (what == 0) {
                tc.play();
            } else if (what == 1) {
                tc.pause();
            } else if (what == 2) {
                tc.skipToNext();
            } else {
                tc.skipToPrevious();
            }
        } catch (Throwable t) {
            Log.w(TAG, "transport", t);
        }
        note(BUTTONS[what] + ": sent");
        final long wait = what < 2 ? 700 : 1500;
        handler.postDelayed(() -> {
            if (tookEffect(c, what, key, pos)) {
                note(BUTTONS[what] + ": worked");
                return;
            }
            c.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KEYS[what]));
            c.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_UP, KEYS[what]));
            handler.postDelayed(() -> note(BUTTONS[what] + (tookEffect(c, what, key, pos)
                    ? ": worked as media key" : ": ignored by the player")), wait);
        }, wait);
    }

    private static long positionOf(MediaController c) {
        PlaybackState s = c.getPlaybackState();
        return s == null ? 0 : s.getPosition();
    }

    private static boolean tookEffect(MediaController c, int what, String key, long pos) {
        if (what == 0) {
            return playing(c);
        }
        if (what == 1) {
            return !playing(c);
        }
        PlaybackState s = c.getPlaybackState();
        MediaMetadata md = c.getMetadata();
        // Any sign of a change counts, so that one press never skips twice.
        return (md != null && !keyOf(md).equals(key))
                || positionOf(c) < pos - 1000
                || (s != null && s.getState() != PlaybackState.STATE_PLAYING
                        && s.getState() != PlaybackState.STATE_PAUSED);
    }

    private void note(String what) {
        lastButton = what;
        lastButtonAt = SystemClock.elapsedRealtime();
    }

    /** Plain-text report for working out problems without a computer. */
    public static String report() {
        StringBuilder b = new StringBuilder("LyricBridge 0.6.3, Android ")
                .append(Build.VERSION.RELEASE).append('\n');
        MediaListener l = instance;
        if (l == null || !connected) {
            return b.append("service not connected").toString();
        }
        try {
            for (MediaController c : l.sessionManager.getActiveSessions(
                    new ComponentName(l, MediaListener.class))) {
                if (l.getPackageName().equals(c.getPackageName())) {
                    continue;
                }
                boolean chosen = l.controller != null
                        && c.getSessionToken().equals(l.controller.getSessionToken());
                b.append(chosen ? "* " : "- ").append(c.getPackageName());
                PlaybackState s = c.getPlaybackState();
                if (s != null) {
                    b.append(" state=").append(s.getState())
                            .append(" pos=").append(s.getPosition())
                            .append(" age=").append(SystemClock.elapsedRealtime()
                                    - s.getLastPositionUpdateTime())
                            .append(" speed=").append(s.getPlaybackSpeed())
                            .append(" actions=").append(Long.toHexString(s.getActions()));
                }
                MediaMetadata md = c.getMetadata();
                if (md != null) {
                    b.append(" len=").append(md.getLong(MediaMetadata.METADATA_KEY_DURATION));
                }
                b.append('\n');
            }
        } catch (Throwable t) {
            b.append("sessions: ").append(t).append('\n');
        }
        b.append("lyrics: ").append(l.lyricsSource)
                .append(", timing shift ").append(l.offsetMs).append(" ms\n");
        b.append("last button: ").append(l.lastButton);
        if (l.lastButtonAt > 0) {
            b.append(", ").append((SystemClock.elapsedRealtime() - l.lastButtonAt) / 1000)
                    .append(" s ago");
        }
        return b.toString();
    }

    /**
     * Публикует текст так же, как это делает QQ Music: текущая строка идёт в TITLE,
     * полный LRC - в ucar.media.metadata.LYRICS_WHOLE. Именно эти поля читает
     * оболочка ColorOS для экрана блокировки и AOD.
     */
    private void publishProxy(String line, long posMs) {
        // Снимок для интерфейса: UI читает его в любой момент.
        snapArtist = artist;
        snapTitle = title;
        snapDurSec = durMs > 0 ? durMs / 1000L : 0L;
        snapPosMs = posMs;
        snapArt = artBitmap;

        String raw = lrcRaw;
        boolean hasLyrics = raw != null && !raw.trim().isEmpty();
        if (!hasLyrics) {
            if (!title.isEmpty()) {
                // Даже без загруженного текста отдаём строку с названием:
                // публикация «текста нет» гасит панель на локскрине.
                raw = "[00:00.00]" + title;
                hasLyrics = true;
            } else {
                raw = "";
            }
        }
        // После перезапуска трека метаданные переопубликуются с невидимым
        // маркером (см. dispTitle) - SystemUI видит "новую песню" и заново
        // инициализирует слой текста.
        raw = Lrc.shift(raw, offsetMs);
        ensureProxy();
        String head = line != null && !line.isEmpty() ? line : title;

        String sig = trackKey + "\u0000" + (hasLyrics ? head : "-") + "\u0000"
                + artLoadedFor + "\u0000" + (artBitmap != null) + "\u0000" + artSeq;

        if (!sig.equals(lastMetaSig)) {
            lastMetaSig = sig;

            // Маркер только в TITLE: SystemUI сравнивает отображаемое название
            // и перезагружает текст как для новой песни. songName в lyricInfo
            // оставляем чистым, иначе парсер не находит строки.
            String dispTitle = title + zwsp(Math.min(jumpGen, 8));
            MediaMetadata.Builder mb = new MediaMetadata.Builder();
            mb.putText(MediaMetadata.METADATA_KEY_TITLE, dispTitle);
            mb.putText(MediaMetadata.METADATA_KEY_ARTIST, artist);
            mb.putText(MediaMetadata.METADATA_KEY_ALBUM, title);
            mb.putText("ucar.media.metadata.UCAR_TITLE", title);
            mb.putText("ucar.media.metadata.UCAR_ARTIST", artist);
            mb.putString(MediaMetadata.METADATA_KEY_MEDIA_ID,
                    Integer.toHexString(trackKey.hashCode() ^ (jumpGen * 7919)));

            // SystemUI (OplusMediaDataManagerExImpl.loadLyricInBg) парсит текст
            // только если songId отличается от предыдущего. При неизменном
            // songId он возвращает данные с пустым списком строк — панель
            // гаснет. Поэтому делаем songId уникальным для каждой публикации.
            publishSeq++;
            int songId = Math.abs((title + artist).hashCode() * 31 + publishSeq);
            // Ветки «текста нет» больше нет: панель на локскрине гасится
            // именно публикацией noLyric=true, поэтому всегда отправляем
            // хотя бы строку с названием.
            mb.putText("ucar.media.metadata.LYRICS_WHOLE", raw);
            mb.putString("lyricInfo", infoJson(title, artist, raw, false, songId));

            android.graphics.Bitmap artBmp = artBitmap;
            if (artBmp != null) {
                mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBmp);
                mb.putBitmap(MediaMetadata.METADATA_KEY_ART, artBmp);
            }
            if (!artUri.isEmpty()) {
                mb.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, artUri);
                if (artBmp == null && !artUri.equals(artLoadedFor)) {
                    loadArt(artUri);
                }
            }
            if (durMs > 0) {
                mb.putLong(MediaMetadata.METADATA_KEY_DURATION, durMs);
            }
            proxy.setMetadata(mb.build());
            Log.i(TAG, "PUB pos=" + posMs + " lyrics=" + hasLyrics + " head=" + head);
        }

        PlaybackState st = controller == null ? null : controller.getPlaybackState();
        int state = st != null && st.getState() == PlaybackState.STATE_PLAYING
                ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;

        // The lock screen counts on from what it was last told. Correct it when
        // the player turns out to be somewhere else.
        long since = SystemClock.elapsedRealtime() - lastPushWallMs;
        boolean drifted = state == PlaybackState.STATE_PLAYING && since > 1500
                && Math.abs(posMs - (lastPushPos + since)) > 700;
        if (state != lastPushState || forcePush || drifted) {
            lastPushState = state;
            lastPushPos = posMs;
            lastPushWallMs = SystemClock.elapsedRealtime();
            forcePush = false;
            proxy.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                    .setState(state, posMs, state == PlaybackState.STATE_PLAYING ? 1f : 0f)
                    .build());
        }
        proxyPublished = true;

        if (state == PlaybackState.STATE_PLAYING) {
            startSilentAudio();
        } else {
            stopSilentAudio();
        }
    }

    /** Невидимые маркеры: заставляют SystemUI увидеть "новую песню". */
    private static String zwsp(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append('\u200B');
        }
        return b.toString();
    }

    /** JSON для ключа lyricInfo — ровно та схема, что читает SystemUI. */
    private static String infoJson(String song, String artist, String lyric,
                                   boolean noLyric, int songId) {
        return "{\"songName\":\"" + esc(song) + "\","
                + "\"noLyric\":" + noLyric + ","
                + "\"lyricType\":0,"
                + "\"transLyric\":\"\","
                + "\"txtLyric\":\"\","
                + "\"artist\":\"" + esc(artist) + "\","
                + "\"lyric\":\"" + esc(lyric) + "\","
                + "\"id\":0,"
                + "\"songId\":" + songId + "}";
    }

    /** Скачивает обложку по URL и держит её в памяти как Bitmap. */
    private void loadArt(final String url) {
        final String want = url;
        artLoadedFor = url; // помечаем, чтобы не запускать параллельные загрузки
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.net.HttpURLConnection c =
                            (java.net.HttpURLConnection) new java.net.URL(want).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("User-Agent", "LyricBridge/1.0");
                    java.io.InputStream in = c.getInputStream();
                    android.graphics.Bitmap bm =
                            android.graphics.BitmapFactory.decodeStream(in);
                    in.close();
                    c.disconnect();
                    if (bm != null) {
                        artBitmap = bm;
                        artSeq++;
                        Log.i(TAG, "art loaded " + bm.getWidth() + "x" + bm.getHeight());
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "art load failed", t);
                }
            }
        }, "art-fetch").start();
    }

    /**
     * Тихий аудиопоток + аудиофокус.
     *
     * ColorOS рисует полноэкранный текст только для приложений, которые реально
     * играют звук: одного STATE_PLAYING в сессии ей мало. Транзиентный фокус с
     * MAY_DUCK не останавливает Tidal, а лишь слегка приглушает его.
     */
    private void startSilentAudio() {
        if (silentRunning) {
            return;
        }
        try {
            audioManager = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            android.media.AudioAttributes attrs = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            android.media.AudioFormat fmt = new android.media.AudioFormat.Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(8000)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            int min = android.media.AudioTrack.getMinBufferSize(8000,
                    android.media.AudioFormat.CHANNEL_OUT_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
            silentTrack = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(min, 8192))
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build();
            // Фокус НЕ запрашиваем: он приглушал настоящий плеер (duck).
            // Тихий поток нужен только чтобы система видела активное аудио.
            silentTrack.play();
            silentRunning = true;
            Log.i(TAG, "silent audio started");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] zeros = new byte[1024];
                    while (silentRunning) {
                        try {
                            silentTrack.write(zeros, 0, zeros.length);
                        } catch (Throwable t) {
                            break;
                        }
                    }
                }
            }, "silent-audio").start();
        } catch (Throwable t) {
            Log.w(TAG, "silent audio failed", t);
        }
    }

    private void stopSilentAudio() {
        silentRunning = false;
        try {
            if (silentTrack != null) {
                silentTrack.stop();
                silentTrack.release();
            }
        } catch (Throwable ignored) {
        }
        silentTrack = null;
        try {
            if (audioManager != null) {
                // Ничего не отпускаем: фокус мы не брали.
            }
        } catch (Throwable ignored) {
        }
    }

    /** Дисковый кэш текстов: один файл на трек. */
    private java.io.File cacheFile(String artist, String title, long durSec) {
        String key = "v6|" + (artist == null ? "" : artist) + "|" + (title == null ? "" : title)
                + "|" + durSec;
        String name = Integer.toHexString(key.hashCode()) + ".lrc";
        java.io.File dir = new java.io.File(getFilesDir(), "lyrics");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new java.io.File(dir, name);
    }

    private String readCache(String artist, String title, long durSec) {
        try {
            java.io.File f = cacheFile(artist, title, durSec);
            if (!f.exists() || f.length() == 0) {
                return null;
            }
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0;
            while (off < b.length) {
                int r = in.read(b, off, b.length - off);
                if (r < 0) {
                    break;
                }
                off += r;
            }
            in.close();
            String s = new String(b, "UTF-8");
            return s.trim().isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    private void writeCache(String artist, String title, long durSec, String raw) {
        try {
            java.io.File f = cacheFile(artist, title, durSec);
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(raw.getBytes("UTF-8"));
            out.close();
        } catch (Throwable t) {
            Log.w(TAG, "cache write failed", t);
        }
    }

    /** Экранирование строки для вставки в JSON. */
    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Текст песни", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Строка текста текущего трека");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    private void postNotification(String line) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        String head = line != null && !line.isEmpty() ? line : (status.isEmpty() ? "…" : status);
        String sub = title.isEmpty() ? "Нет активного трека" : (artist.isEmpty() ? title : artist + " — " + title);

        // Тап по карточке и по уведомлению открывает прозрачный переходник,
        // который сразу запускает настоящее приложение плеера.
        Intent open = new Intent(this, OpenPlayerActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this, 78, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(head)
                .setContentText(sub)
                .setStyle(new Notification.BigTextStyle().bigText(head).setSummaryText(sub))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT);

        try {
            Notification n = b.build();
            nm.notify(NOTIF_ID, n);
            // Держим процесс в foreground: иначе ColorOS выгружает приложение,
            // служба отваливается и текст на локскрине пропадает.
            try {
                startForeground(NOTIF_ID, n);
            } catch (Throwable ignored) {
            }
            posted = true;
        } catch (Throwable t) {
            Log.w(TAG, "notify", t);
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (sessionManager != null) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(this);
            } catch (Throwable ignored) {
            }
        }
        if (controller != null) {
            try {
                controller.unregisterCallback(callback);
            } catch (Throwable ignored) {
            }
        }
        if (proxy != null) {
            try {
                proxy.setActive(false);
                proxy.release();
            } catch (Throwable ignored) {
            }
            proxy = null;
        }
        stopSilentAudio();
        if (instance == this) {
            instance = null;
            connected = false;
            snapTitle = "";
            snapArtist = "";
            snapPackage = "";
            snapPlaying = false;
            snapArt = null;
        }
        super.onDestroy();
    }
}
