package com.lyricbridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Главный экран: вкладки «Текст», «Настройки», «О программе». */
public class MainActivity extends Activity {

    private static final int REQ_LRC = 1001;

    private LinearLayout content;
    private Button tabLyrics;
    private Button tabSettings;
    private Button tabAbout;
    private int tab = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Ui.bg(this));
        getWindow().setNavigationBarColor(Ui.bg(this));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.bg(this));
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, pad + Ui.statusBar(this), pad, 0);

        TextView title = Ui.title(this, "LyricBridge");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        root.addView(title);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, slp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6) + Ui.navBar(this) / 3);

        tabLyrics = tabButton(0, "Текст", "Lyrics");
        tabSettings = tabButton(1, "Настройки", "Settings");
        tabAbout = tabButton(2, "О программе", "About");
        bar.addView(tabLyrics, weight());
        bar.addView(tabSettings, weight());
        bar.addView(tabAbout, weight());
        root.addView(bar);

        setContentView(root);
        ShizukuHelper.init(this);
        Reconnect.schedule(this);
        showTab(0);
        checkUpdates();
        askNotifications();
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private String t(String ru, String en) {
        return Store.isRussian(this) ? ru : en;
    }

    private Button controlButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        b.setTextColor(Ui.onSurface(this));
        b.setBackground(Ui.round(this, Ui.surfaceHigh(this), 40));
        b.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        return b;
    }

    private Button tabButton(final int index, String ru, String en) {
        Button b = new Button(this);
        b.setText(t(ru, en));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setBackground(null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showTab(index);
            }
        });
        return b;
    }

    private void showTab(int index) {
        tab = index;
        tabLyrics.setTextColor(index == 0 ? Ui.accent(this) : Ui.onSurfaceVariant(this));
        tabSettings.setTextColor(index == 1 ? Ui.accent(this) : Ui.onSurfaceVariant(this));
        tabAbout.setTextColor(index == 2 ? Ui.accent(this) : Ui.onSurfaceVariant(this));
        content.removeAllViews();
        if (index == 0) {
            buildLyricsTab();
        } else if (index == 1) {
            buildSettingsTab();
        } else {
            buildAboutTab();
        }
    }

    // ================= вкладка «Текст» =================

    private TextView trackLine;

    private Button playBtn;
    private android.widget.ImageView cardArt;
    private android.widget.ImageView appIcon;
    private TextView playerChip;
    private Widgets.WaveBar wave;
    private TextView timeLine;
    private TextView artistLine;
    private Widgets.ControlIcon playIcon;
    private Object lastArt;
    private String lastIconPkg = "";
    private boolean shizukuPollArmed;
    private boolean shizukuPermAsked;
    private boolean updateChecked;
    private static final String CURRENT_VERSION = "0.6.3";
    private static final String RELEASES_API =
            "https://api.github.com/repos/ShadowBonn21/lyricbridge/releases/latest";
    private LinearLayout warnBlock;

    private void refreshPlayerUi() {
        if (trackLine == null) {
            return;
        }
        String ttl = MediaListener.snapTitle;
        String art = MediaListener.snapArtist;
        trackLine.setText(ttl == null || ttl.isEmpty()
                ? t("Плеер пока ничего не передаёт", "No track reported yet")
                : ttl);
        if (artistLine != null) {
            artistLine.setText(art == null ? "" : art);
        }
        if (playerChip != null) {
            String pkg = MediaListener.snapPackage;
            if (pkg == null || pkg.isEmpty()) {
                playerChip.setVisibility(View.GONE);
            } else {
                playerChip.setVisibility(View.VISIBLE);
                if (!pkg.equals(lastIconPkg)) {
                    lastIconPkg = pkg;
                    try {
                        android.content.pm.PackageManager pm = getPackageManager();
                        android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        playerChip.setText(pm.getApplicationLabel(ai));
                        if (appIcon != null) {
                            appIcon.setImageDrawable(pm.getApplicationIcon(ai));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (cardArt != null) {
            android.graphics.Bitmap b = MediaListener.snapArt;
            if (b != lastArt) {
                lastArt = b;
                cardArt.setImageBitmap(b);
            }
        }
        if (warnBlock != null) {
            warnBlock.setVisibility(MediaListener.connected ? View.GONE : View.VISIBLE);
        }
        updateOffsetLine();
        updateProgress();
    }

    /** Плавный прогресс: позиция дорисовывается между обновлениями службы. */
    private void updateProgress() {
        long dur = MediaListener.snapDurSec * 1000L;
        long pos = MediaListener.snapPosMs;
        if (MediaListener.snapPlaying) {
            pos += android.os.SystemClock.elapsedRealtime() - MediaListener.snapWallMs;
        }
        if (pos < 0) {
            pos = 0;
        }
        if (dur > 0 && pos > dur) {
            pos = dur;
        }
        if (wave != null) {
            wave.setProgress(dur > 0 ? (float) pos / dur : 0f);
        }
        if (timeLine != null) {
            timeLine.setText(fmt(pos) + " / " + fmt(dur));
        }
        if (playIcon != null) {
            playIcon.setShape(MediaListener.isPlaying()
                    ? Widgets.ControlIcon.PAUSE : Widgets.ControlIcon.PLAY);
        }
    }

    private String fmt(long ms) {
        if (ms <= 0) {
            return "0:00";
        }
        long sec = ms / 1000;
        return String.format(java.util.Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    /** Автопроверка обновлений при запуске. */
    private void checkUpdates() {
        if (updateChecked) {
            return;
        }
        updateChecked = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String body = LyricsApi.get(RELEASES_API);
                    if (body == null) {
                        return;
                    }
                    final String tag = LyricsApi.jsonString(body, "tag_name");
                    final String url = LyricsApi.jsonString(body, "html_url");
                    if (tag == null || url == null) {
                        return;
                    }
                    if (!isNewer(tag, CURRENT_VERSION)) {
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showUpdateDialog(tag.replaceFirst("^v", ""), url);
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        }, "update-check").start();
    }

    /** Сравнение версий вида 0.6.1 / v0.7. */
    private static boolean isNewer(String remote, String current) {
        String a = remote == null ? "" : remote.replaceFirst("^v", "").trim();
        String b = current == null ? "" : current.replaceFirst("^v", "").trim();
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int x = 0;
            int y = 0;
            try {
                x = i < pa.length ? Integer.parseInt(pa[i].replaceAll("[^0-9].*$", "")) : 0;
            } catch (Throwable ignored) {
            }
            try {
                y = i < pb.length ? Integer.parseInt(pb[i].replaceAll("[^0-9].*$", "")) : 0;
            } catch (Throwable ignored) {
            }
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    private void showUpdateDialog(String version, final String url) {
        new AlertDialog.Builder(this)
                .setTitle(t("Доступно обновление", "Update available"))
                .setMessage(t("Вышла версия " + version + ". Скачать новую сборку?",
                        "Version " + version + " is available. Download it?"))
                .setPositiveButton(t("Скачать", "Download"), (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Throwable ignored) {
                    }
                })
                .setNegativeButton(t("Позже", "Later"), null)
                .show();
    }

    private void buildLyricsTab() {
        // Вкладка пересоздаётся заново: кеши обложки и иконки недействительны.
        lastArt = null;
        lastIconPkg = "";
        warnBlock = new LinearLayout(this);
        warnBlock.setOrientation(LinearLayout.VERTICAL);
        {
            LinearLayout warn = Ui.card(this);
            TextView wt = Ui.body(this, t(
                    "Служба не запущена — текст не будет появляться.\n\n"
                            + "Что сделать:\n"
                            + "1. Откройте «Доступ к уведомлениям».\n"
                            + "2. Найдите LyricBridge в списке и включите его.\n"
                            + "3. Вернитесь сюда — статус обновится.\n"
                            + "4. Если не помогло, нажмите «Перепривязать службу» в настройках.",
                    "The service is not running — lyrics will not appear.\n\n"
                            + "What to do:\n"
                            + "1. Open Notification access.\n"
                            + "2. Find LyricBridge in the list and enable it.\n"
                            + "3. Come back — the status will update.\n"
                            + "4. If it still fails, press Rebind service in settings."));
            wt.setTextColor(Ui.onSurface(this));
            warn.addView(wt);
            warnBlock.addView(warn);
            Button go = Ui.filled(this, t("Открыть доступ к уведомлениям", "Open notification access"));
            go.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                } catch (Throwable ignored) {
                }
            });
            warnBlock.addView(go);
            Button again = Ui.tonal(this, t("Переподключить", "Reconnect now"));
            again.setOnClickListener(v -> reconnectNow());
            warnBlock.addView(again);
        }
        content.addView(warnBlock);
        warnBlock.setVisibility(MediaListener.connected ? View.GONE : View.VISIBLE);
        content.addView(Ui.section(this, t("СЕЙЧАС ИГРАЕТ", "NOW PLAYING")));
        FrameLayout card = new FrameLayout(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 212));
        clp.topMargin = Ui.dp(this, 10);
        card.setLayoutParams(clp);
        card.setBackground(Ui.round(this, Ui.surface(this), 28));
        card.setClipToOutline(true);

        cardArt = new android.widget.ImageView(this);
        cardArt.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        card.addView(cardArt, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        android.view.View scrim = new android.view.View(this);
        scrim.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x33000000, 0x9E000000, 0xEE000000}));
        card.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        int cpad = Ui.dp(this, 16);
        overlay.setPadding(cpad, cpad, cpad, Ui.dp(this, 14));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout iconWrap = new FrameLayout(this);
        iconWrap.setBackground(Ui.round(this, 0x40FFFFFF, 19));
        appIcon = new android.widget.ImageView(this);
        appIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int iconSz = Ui.dp(this, 22);
        iconWrap.addView(appIcon, new FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER));
        int wrapSz = Ui.dp(this, 38);
        top.addView(iconWrap, new LinearLayout.LayoutParams(wrapSz, wrapSz));

        top.addView(new android.view.View(this),
                new LinearLayout.LayoutParams(0, 1, 1f));

        playerChip = new TextView(this);
        playerChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        playerChip.setTextColor(0xFFFFFFFF);
        playerChip.setBackground(Ui.round(this, 0x40FFFFFF, 14));
        playerChip.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        top.addView(playerChip);
        overlay.addView(top);

        overlay.addView(new android.view.View(this),
                new LinearLayout.LayoutParams(1, 0, 1f));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.BOTTOM);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        trackLine = new TextView(this);
        trackLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        trackLine.setTypeface(Typeface.DEFAULT_BOLD);
        trackLine.setTextColor(0xFFFFFFFF);
        trackLine.setMaxLines(1);
        trackLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        artistLine = new TextView(this);
        artistLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        artistLine.setTextColor(0xCCFFFFFF);
        artistLine.setMaxLines(1);
        artistLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(trackLine);
        titles.addView(artistLine);
        mid.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout playWrap = new FrameLayout(this);
        playWrap.setBackground(Ui.round(this, Ui.accent(this), 26));
        playIcon = new Widgets.ControlIcon(this);
        playIcon.setColor(Ui.onAccent(this));
        playIcon.setScale(0.18f);
        playWrap.addView(playIcon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        playWrap.setOnClickListener(v -> {
            MediaListener.togglePlay();
            ui.postDelayed(this::refreshPlayerUi, 300);
        });
        LinearLayout.LayoutParams pwp = new LinearLayout.LayoutParams(
                Ui.dp(this, 52), Ui.dp(this, 52));
        pwp.leftMargin = Ui.dp(this, 12);
        mid.addView(playWrap, pwp);
        overlay.addView(mid);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 10);

        Widgets.ControlIcon prev = new Widgets.ControlIcon(this);
        prev.setShape(Widgets.ControlIcon.PREV);
        prev.setColor(0xFFFFFFFF);
        prev.setScale(0.38f);
        prev.setOnClickListener(v -> MediaListener.prevTrack());
        bottom.addView(prev, new LinearLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20)));

        wave = new Widgets.WaveBar(this);
        wave.setBarColors(0x59FFFFFF, 0xFFFFFFFF);
        wave.setBarHeightDp(4f);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0, Ui.dp(this, 22), 1f);
        wlp.leftMargin = Ui.dp(this, 10);
        wlp.rightMargin = Ui.dp(this, 10);
        bottom.addView(wave, wlp);

        Widgets.ControlIcon next = new Widgets.ControlIcon(this);
        next.setShape(Widgets.ControlIcon.NEXT);
        next.setColor(0xFFFFFFFF);
        next.setScale(0.38f);
        next.setOnClickListener(v -> MediaListener.nextTrack());
        bottom.addView(next, new LinearLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20)));

        timeLine = new TextView(this);
        timeLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        timeLine.setTextColor(0xCCFFFFFF);
        timeLine.setPadding(Ui.dp(this, 10), 0, 0, 0);
        bottom.addView(timeLine);

        overlay.addView(bottom, blp);

        card.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card.setOnClickListener(v -> {
            if (!MediaListener.openPlayer(this)) {
                toast(t("Не удалось открыть плеер", "Cannot open the player"));
            }
        });
        content.addView(card);
        refreshPlayerUi();
        buildTimingCard();

        Button file = Ui.filled(this, t("Загрузить .lrc файл", "Load .lrc file"));
        file.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickLrc();
            }
        });
        content.addView(file);

        Button search = Ui.tonal(this, t("Найти в lrclib", "Search lrclib"));
        search.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchLyrics();
            }
        });
        content.addView(search);

        Button clear = Ui.tonal(this, t("Сбросить закреплённый текст", "Clear pinned lyrics"));
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Store.unassign(MainActivity.this, MediaListener.snapArtist, MediaListener.snapTitle);
                MediaListener.reload();
                toast(t("Закрепление снято", "Unpinned"));
            }
        });
        content.addView(clear);

        LinearLayout tip = Ui.card(this);
        tip.addView(Ui.body(this, t(
                "\u0415\u0441\u043b\u0438 \u0442\u0435\u043a\u0441\u0442 \u043d\u0435 \u043d\u0430\u0448\u0451\u043b\u0441\u044f \u0430\u0432\u0442\u043e\u043c\u0430\u0442\u0438\u0447\u0435\u0441\u043a\u0438 \u2014 \u0432\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u0430\u0439\u043b .lrc \u0438\u043b\u0438 \u043d\u0430\u0439\u0434\u0438\u0442\u0435 \u0432\u0430\u0440\u0438\u0430\u043d\u0442 \u0432 \u0431\u0430\u0437\u0435. "
                        + "\u0412\u044b\u0431\u043e\u0440 \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u0441\u044f \u043d\u0430\u0432\u0441\u0435\u0433\u0434\u0430 \u0434\u043b\u044f \u044d\u0442\u043e\u0433\u043e \u0442\u0440\u0435\u043a\u0430 \u0432 \u043b\u044e\u0431\u043e\u043c \u043f\u043b\u0435\u0435\u0440\u0435.",
                "If lyrics are not found automatically, pick a .lrc file or choose a variant from the database. "
                        + "Your choice is stored permanently for this track in any player.")));
        content.addView(tip);
    }

    private TextView offsetLine;
    private String shownOffset = "";

    private void buildTimingCard() {
        LinearLayout box = Ui.card(this);
        offsetLine = Ui.body(this, "");
        shownOffset = "";
        box.addView(offsetLine);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels = {t("Раньше 0,5 с", "Earlier 0.5 s"), t("Сброс", "Reset"),
                t("Позже 0,5 с", "Later 0.5 s")};
        int[] steps = {-500, 0, 500};
        for (int i = 0; i < steps.length; i++) {
            final int step = steps[i];
            Button b = Ui.tonal(this, labels[i]);
            b.setOnClickListener(v -> changeOffset(step));
            LinearLayout.LayoutParams lp = weight();
            lp.leftMargin = Ui.dp(this, 3);
            lp.rightMargin = Ui.dp(this, 3);
            row.addView(b, lp);
        }
        box.addView(row);
        content.addView(box);
        updateOffsetLine();
    }

    private void changeOffset(int step) {
        String a = MediaListener.snapArtist;
        String s = MediaListener.snapTitle;
        if (s == null || s.isEmpty()) {
            toast(t("Сначала включите трек в плеере", "Play a track first"));
            return;
        }
        Store.setOffset(this, a, s, step == 0 ? 0 : Store.offset(this, a, s) + step);
        MediaListener.offsetChanged();
        updateOffsetLine();
    }

    private void updateOffsetLine() {
        if (offsetLine == null) {
            return;
        }
        int ms = Store.offset(this, MediaListener.snapArtist, MediaListener.snapTitle);
        String value = ms == 0 ? "0" : String.format(java.util.Locale.US, "%+.1f", ms / 1000f);
        String text = t("Сдвиг текста для этого трека: " + value + " с",
                "Lyrics timing for this track: " + value + " s");
        if (!text.equals(shownOffset)) {
            shownOffset = text;
            offsetLine.setText(text);
        }
    }

    private void reconnectNow() {
        if (!Reconnect.granted(this)) {
            openIntent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            return;
        }
        Reconnect.force(this);
        ui.postDelayed(() -> {
            toast(MediaListener.connected ? t("Служба подключена", "Service connected")
                    : t("Не подключилась. Проверьте автозапуск приложения",
                    "Still not connected. Check that auto launch is allowed"));
            showTab(tab);
        }, 2000);
    }

    private String trackText() {
        String a = MediaListener.snapArtist;
        String s = MediaListener.snapTitle;
        if (s == null || s.isEmpty()) {
            return t("Плеер пока ничего не передаёт", "No track reported yet");
        }
        return s + (a == null || a.isEmpty() ? "" : "\n" + a);
    }

    private void pickLrc() {
        if (MediaListener.snapTitle == null || MediaListener.snapTitle.isEmpty()) {
            toast(t("Сначала включите трек в плеере", "Play a track first"));
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_LRC);
        } catch (Throwable th) {
            toast(t("Не удалось открыть выбор файла", "Cannot open file picker"));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LRC && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                in.close();
                String lrc = new String(bos.toByteArray(), "UTF-8");
                Store.assign(this, MediaListener.snapArtist, MediaListener.snapTitle, lrc);
                MediaListener.reload();
                toast(t("Текст сохранён для этого трека", "Lyrics saved for this track"));
            } catch (Throwable ex) {
                toast(t("Не удалось прочитать файл", "Cannot read the file"));
            }
        }
    }

    private void searchLyrics() {
        final String artist = MediaListener.snapArtist == null ? "" : MediaListener.snapArtist;
        final String title = MediaListener.snapTitle == null ? "" : MediaListener.snapTitle;
        if (title.isEmpty()) {
            toast(t("Сначала включите трек в плеере", "Play a track first"));
            return;
        }
        toast(t("Ищу варианты…", "Searching…"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Providers.Hit> hits = Providers.search(artist, title);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showHits(hits, artist, title);
                    }
                });
            }
        }, "search").start();
    }

    private void showHits(final List<Providers.Hit> hits, final String artist, final String title) {
        if (hits.isEmpty()) {
            toast(t("Ничего не найдено", "Nothing found"));
            return;
        }
        long target = MediaListener.snapDurSec;

        ListView lv = new ListView(this);
        lv.setBackgroundColor(Ui.bg(this));
        final List<String> lines = new ArrayList<>();
        for (Providers.Hit h : hits) {
            String time = String.format(java.util.Locale.US, "%d:%02d",
                    (int) (h.duration / 60), (int) (h.duration % 60));
            String match = target > 0
                    ? t("совпадение ", "match ") + Providers.matchPercent(h.duration, target) + "%"
                    : t("длительность ", "duration ") + time;
            lines.add(h.trackName + "\n" + h.artistName + " · " + time
                    + (target > 0 ? " · " + match : ""));
        }

        lv.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return hits.size();
            }

            @Override
            public Object getItem(int position) {
                return hits.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = new TextView(MainActivity.this);
                tv.setText(lines.get(position));
                tv.setTextColor(Ui.onSurface(MainActivity.this));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                tv.setPadding(Ui.dp(MainActivity.this, 16), Ui.dp(MainActivity.this, 12),
                        Ui.dp(MainActivity.this, 16), Ui.dp(MainActivity.this, 12));
                return tv;
            }
        });

        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(t("Выберите текст", "Choose lyrics"))
                .setView(lv)
                .setNeutralButton(t("Поиск вручную", "Search manually"),
                        (dlg, w) -> promptSearch(artist, title))
                .setNegativeButton(t("Отмена", "Cancel"), null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Ui.accent(this)));
        lv.setOnItemClickListener((parent, view, position, id) -> {
            Store.assign(MainActivity.this, artist, title, hits.get(position).lyric);
            MediaListener.reload();
            toast(t("Текст закреплён", "Lyrics pinned"));
            d.dismiss();
        });
        d.show();
    }

    // ================= вкладка «Настройки» =================

    /** Ручной поиск: пользователь сам вводит запрос к базе. */
    private void promptSearch(final String artist, final String title) {
        EditText input = new EditText(this);
        input.setHint(t("Исполнитель — название", "Artist — title"));
        input.setTextColor(Ui.onSurface(this));
        input.setHintTextColor(Ui.onSurfaceVariant(this));
        input.setText((artist == null ? "" : artist + " ") + (title == null ? "" : title));
        int pad = Ui.dp(this, 16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
                .setTitle(t("Поиск текста", "Search lyrics"))
                .setView(input)
                .setPositiveButton(t("Найти", "Search"), (d, w) -> {
                    final String q = input.getText().toString().trim();
                    if (q.isEmpty()) {
                        return;
                    }
                    toast(t("Ищу…", "Searching…"));
                    new Thread(() -> {
                        final List<Providers.Hit> hits = Providers.searchByQuery(q);
                        runOnUiThread(() -> showHits(hits, artist, title));
                    }, "search2").start();
                })
                .setNegativeButton(t("Отмена", "Cancel"), null)
                .show();
    }

    private boolean listenerEnabled() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            return flat != null && flat.contains(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean notifGranted() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean batteryOk() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private View permRow(String label, boolean done, Runnable action) {
        TextView tv = new TextView(this);
        tv.setText((done ? "\u2713  " : "\u2022  ") + label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTextColor(done ? Ui.accent(this) : Ui.onSurface(this));
        tv.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        tv.setOnClickListener(v -> action.run());
        return tv;
    }

    private void openIntent(String action) {
        try {
            startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(action));
            } catch (Throwable ignored) {
            }
        }
    }

    private void buildSettingsTab() {
        // Если процесс запустился раньше Shizuku, binder приходит только по
        // запросу — дёргаем его и перерисовываем вкладку, когда он появится.
        if (!ShizukuHelper.available()) {
            ShizukuHelper.requestBinder(this);
            if (!shizukuPermAsked) {
                shizukuPermAsked = true;
                try {
                    requestPermissions(
                            new String[]{"moe.shizuku.manager.permission.API_V23"}, 4242);
                } catch (Throwable ignored) {
                }
            }
            if (!shizukuPollArmed) {
                shizukuPollArmed = true;
                ui.postDelayed(() -> {
                    shizukuPollArmed = false;
                    if (tab == 1) {
                        showTab(1);
                    }
                }, 1500);
            }
        }
        content.addView(Ui.section(this, t("РАЗРЕШЕНИЯ", "PERMISSIONS")));
        LinearLayout perm = Ui.card(this);
        perm.addView(Ui.body(this, t("Без доступа к уведомлениям приложение не видит плеер.",
                "Without notification access the app cannot see the player.")));
        perm.addView(permRow(t("Доступ к уведомлениям", "Notification access"),
                listenerEnabled(),
                () -> openIntent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        perm.addView(permRow(t("Разрешение на уведомления", "Notification permission"),
                notifGranted(),
                this::askNotifications));
        perm.addView(permRow(t("Без оптимизации батареи", "Battery optimization off"),
                batteryOk(),
                () -> openIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)));
        perm.addView(permRow(t("Автозапуск (страница приложения)", "Autostart (app details)"),
                true,
                () -> openIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)));
        content.addView(perm);

        LinearLayout lockTip = Ui.card(this);
        lockTip.addView(Ui.body(this, t(
                "На экране блокировки разверните в полный экран именно медиаплеер LyricBridge — "
                        + "текст песни показывается только в нём. Если сейчас открыта карточка другого "
                        + "плеера, переключитесь на нашу свайпом по карточке.",
                "On the lockscreen expand the LyricBridge media player itself — "
                        + "song lyrics are shown only there. If a different player's card is open, "
                        + "swipe the card to switch to ours.")));
        content.addView(lockTip);

        content.addView(Ui.section(this, t("СЛУЖБА", "SERVICE")));
        LinearLayout card = Ui.card(this);
        TextView svc = new TextView(this);
        svc.setText((MediaListener.connected ? "\u2713  " : "\u2022  ")
                + (MediaListener.connected
                ? t("Служба подключена", "Service connected")
                : t("Служба НЕ подключена — нажмите «Перепривязать»",
                        "Service NOT connected — press Rebind")));
        svc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        svc.setTextColor(MediaListener.connected ? Ui.accent(this) : Ui.onSurfaceVariant(this));
        card.addView(svc);
        content.addView(card);

        Button rebind = Ui.filled(this, t("Перепривязать службу", "Rebind service"));
        rebind.setOnClickListener(v -> reconnectNow());
        content.addView(rebind);

        Button report = Ui.tonal(this, t("Скопировать сведения о плеере", "Copy player info"));
        report.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("LyricBridge",
                    MediaListener.report()));
            toast(t("Скопировано", "Copied"));
        });
        content.addView(report);

        content.addView(Ui.section(this, "SHIZUKU"));
        LinearLayout shCard = Ui.card(this);
        String shState;
        if (!ShizukuHelper.available()) {
            shState = t("Shizuku не запущен. Он не обязателен: приложение переподключается "
                    + "само, отладка и режим разработчика не нужны.", "Shizuku is not running. It is "
                    + "optional: the app reconnects by itself, with no USB debugging or developer "
                    + "options.");
        } else if (ShizukuHelper.hasPermission()) {
            shState = t("Shizuku подключён, разрешение выдано.", "Shizuku connected, permission granted.");
        } else {
            shState = t("Shizuku запущен, нужно разрешение.", "Shizuku running, permission required.");
        }
        TextView shTv = new TextView(this);
        boolean shOk = ShizukuHelper.available() && ShizukuHelper.hasPermission();
        shTv.setText((shOk ? "\u2713  " : "\u2022  ") + shState);
        shTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        shTv.setTextColor(shOk ? Ui.accent(this) : Ui.onSurfaceVariant(this));
        shCard.addView(shTv);
        content.addView(shCard);

        Button sh = Ui.tonal(this, t("Подключить Shizuku", "Connect Shizuku"));
        sh.setOnClickListener(v -> {
            if (!ShizukuHelper.available()) {
                ShizukuHelper.requestBinder(this);
                toast(t("Запрашиваю Shizuku — повторите через секунду",
                        "Requesting Shizuku — try again in a second"));
                ui.postDelayed(() -> showTab(1), 1200);
                return;
            }
            if (ShizukuHelper.hasPermission()) {
                boolean ok = ShizukuHelper.bindSelf(this);
                toast(ok ? t("Служба привязана через Shizuku", "Service bound via Shizuku")
                        : t("Не удалось привязать", "Failed to bind"));
                showTab(1);
            } else {
                ShizukuHelper.requestPermission();
            }
        });
        content.addView(sh);

        content.addView(Ui.section(this, t("ИСКЛЮЧЕНИЯ", "EXCLUDED APPS")));
        LinearLayout exCard = Ui.card(this);
        exCard.addView(Ui.body(this, t("Метаданные этих приложений приложение игнорирует.",
                "Metadata from these apps is ignored.")));
        content.addView(exCard);

        Button ex = Ui.tonal(this, t("Исключённые приложения", "Excluded apps"));
        ex.setOnClickListener(v -> showExcludedDialog());
        content.addView(ex);

        content.addView(Ui.section(this, t("ИСТОЧНИКИ ТЕКСТА", "LYRICS PROVIDERS")));
        LinearLayout pCard = Ui.card(this);
        List<Store.Provider> list = Store.providers(this);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            sb.append(i + 1).append(". ").append(list.get(i).name)
                    .append(list.get(i).enabled ? "" : t(" (выкл)", " (off)")).append("\n");
        }
        pCard.addView(Ui.body(this, sb.toString().trim()));
        content.addView(pCard);

        Button prov = Ui.tonal(this, t("Настроить провайдеров", "Configure providers"));
        prov.setOnClickListener(v -> showProvidersDialog());
        content.addView(prov);
    }

    // ---- исключения ----

    private void showExcludedDialog() {
        final List<String> pkgs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final List<android.graphics.drawable.Drawable> icons = new ArrayList<>();
        final java.util.List<String> recent = Store.recent(this);
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            java.util.List<android.content.pm.ApplicationInfo> all =
                    pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA);
            java.util.List<android.content.pm.ApplicationInfo> sorted = new ArrayList<>(all);
            sorted.removeIf(ai -> "com.netease.cloudmusic".equals(ai.packageName));
            sorted.sort((a, b) -> {
                int ra = recent.indexOf(a.packageName);
                int rb = recent.indexOf(b.packageName);
                if (ra >= 0 || rb >= 0) {
                    if (ra < 0) {
                        return 1;
                    }
                    if (rb < 0) {
                        return -1;
                    }
                    return Integer.compare(ra, rb);
                }
                return String.valueOf(a.loadLabel(pm))
                        .compareToIgnoreCase(String.valueOf(b.loadLabel(pm)));
            });
            int sz = Ui.dp(this, 40);
            for (android.content.pm.ApplicationInfo ai : sorted) {
                String p = ai.packageName;
                pkgs.add(p);
                labels.add((recent.contains(p) ? "★ " : "") + ai.loadLabel(pm) + "\n" + p);
                try {
                    android.graphics.drawable.Drawable d = ai.loadIcon(pm);
                    d.setBounds(0, 0, sz, sz);
                    icons.add(d);
                } catch (Throwable t) {
                    icons.add(null);
                }
            }
        } catch (Throwable ignored) {
        }
        final java.util.Set<String> excluded = Store.excluded(this);
        final boolean[] checked = new boolean[pkgs.size()];
        for (int i = 0; i < pkgs.size(); i++) {
            checked[i] = excluded.contains(pkgs.get(i));
        }

        ListView lv = new ListView(this);
        lv.setBackgroundColor(Ui.bg(this));
        lv.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return pkgs.size();
            }

            @Override
            public Object getItem(int position) {
                return pkgs.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(final int position, View convertView, ViewGroup parent) {
                CheckBox cb = new CheckBox(MainActivity.this);
                cb.setText(labels.get(position));
                cb.setTextColor(Ui.onSurface(MainActivity.this));
                cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                cb.setChecked(checked[position]);
                cb.setPadding(Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 8),
                        Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 8));
                cb.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.accent(MainActivity.this)));
                if (position < icons.size() && icons.get(position) != null) {
                    cb.setCompoundDrawables(icons.get(position), null, null, null);
                    cb.setCompoundDrawablePadding(Ui.dp(MainActivity.this, 12));
                }
                cb.setOnCheckedChangeListener((b, v) -> checked[position] = v);
                return cb;
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(t("Исключить приложения", "Exclude apps"))
                .setView(lv)
                .setPositiveButton(t("Сохранить", "Save"), (d, w) -> {
                    java.util.Set<String> set = new java.util.LinkedHashSet<>();
                    for (int i = 0; i < pkgs.size(); i++) {
                        if (checked[i]) {
                            set.add(pkgs.get(i));
                        }
                    }
                    Store.setExcluded(this, set);
                    MediaListener.reload();
                    toast(t("Сохранено", "Saved"));
                })
                .setNegativeButton(t("Отмена", "Cancel"), null)
                .show();
    }

    // ---- провайдеры ----

    private void showProvidersDialog() {
        final List<Store.Provider> list = Store.providers(this);
        String[] items = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Store.Provider p = list.get(i);
            items[i] = (i + 1) + ". " + p.name + (p.enabled ? "" : t(" (выкл)", " (off)"));
        }
        new AlertDialog.Builder(this)
                .setTitle(t("Провайдеры текста", "Lyrics providers"))
                .setItems(items, (d, which) -> showProviderActions(list, which))
                .setPositiveButton(t("Добавить", "Add"), (d, w) -> editProvider(list, -1))
                .setNegativeButton(t("Готово", "Done"), (d, w) -> {
                    Store.setProviders(this, list);
                    MediaListener.reload();
                    showTab(1);
                })
                .show();
    }

    private void showProviderActions(final List<Store.Provider> list, final int index) {
        final Store.Provider p = list.get(index);
        String[] actions = {
                t("Включить/выключить", "Toggle on/off"),
                t("Поднять выше", "Move up"),
                t("Опустить ниже", "Move down"),
                t("Изменить", "Edit"),
                t("Удалить", "Delete")
        };
        new AlertDialog.Builder(this)
                .setTitle(p.name)
                .setItems(actions, (d, w) -> {
                    if (w == 0) {
                        p.enabled = !p.enabled;
                    } else if (w == 1 && index > 0) {
                        Store.Provider prev = list.get(index - 1);
                        list.set(index - 1, p);
                        list.set(index, prev);
                    } else if (w == 2 && index < list.size() - 1) {
                        Store.Provider next = list.get(index + 1);
                        list.set(index + 1, p);
                        list.set(index, next);
                    } else if (w == 3) {
                        editProvider(list, index);
                        return;
                    } else if (w == 4) {
                        list.remove(index);
                    }
                    Store.setProviders(this, list);
                    MediaListener.reload();
                    showProvidersDialog();
                })
                .show();
    }

    private void editProvider(final List<Store.Provider> list, final int index) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 16);
        box.setPadding(pad, pad, pad, pad);

        EditText name = new EditText(this);
        name.setHint(t("Название", "Name"));
        name.setTextColor(Ui.onSurface(this));
        name.setHintTextColor(Ui.onSurfaceVariant(this));
        box.addView(name);

        EditText url = new EditText(this);
        url.setHint("https://example.com/lyrics?artist={artist}&title={title}");
        url.setTextColor(Ui.onSurface(this));
        url.setHintTextColor(Ui.onSurfaceVariant(this));
        url.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(url);

        box.addView(Ui.body(this, t("Плейсхолдеры: {artist}, {title}, {duration}. "
                        + "Ответ — LRC или JSON с полем lyric/syncedLyrics.",
                "Placeholders: {artist}, {title}, {duration}. "
                        + "Response: LRC text or JSON with lyric/syncedLyrics.")));

        if (index >= 0) {
            name.setText(list.get(index).name);
            url.setText(list.get(index).url);
        }

        new AlertDialog.Builder(this)
                .setTitle(index >= 0 ? t("Изменить провайдера", "Edit provider")
                        : t("Новый провайдер", "New provider"))
                .setView(box)
                .setPositiveButton(t("Сохранить", "Save"), (d, w) -> {
                    String n = name.getText().toString().trim();
                    String u = url.getText().toString().trim();
                    if (n.isEmpty() || u.isEmpty()) {
                        toast(t("Заполните оба поля", "Fill both fields"));
                        return;
                    }
                    if (index >= 0) {
                        Store.Provider p = list.get(index);
                        p.name = n;
                        p.url = u;
                    } else {
                        list.add(new Store.Provider("http" + System.currentTimeMillis(), n, "http", u, true));
                    }
                    Store.setProviders(this, list);
                    MediaListener.reload();
                    showProvidersDialog();
                })
                .setNegativeButton(t("Отмена", "Cancel"), null)
                .show();
    }

    // ================= вкладка «О программе» =================

    private void buildAboutTab() {
        content.addView(Ui.section(this, t("О ПРОГРАММЕ", "ABOUT")));
        LinearLayout card = Ui.card(this);
        TextView name = Ui.body(this, "LyricBridge v0.6.3 Beta");
        name.setTextColor(Ui.onSurface(this));
        name.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(name);
        card.addView(Ui.body(this, t(
                "Показывает синхронизированный текст песни на экране блокировки устройств "
                        + "с ColorOS 16/17 для любого плеера. Без root.",
                "Shows synced song lyrics on the lockscreen of devices running ColorOS 16/17 "
                        + "for any player. No root required.")));
        content.addView(card);

        content.addView(Ui.section(this, t("КАК РАБОТАЕТ", "HOW IT WORKS")));
        LinearLayout how = Ui.card(this);
        how.addView(Ui.body(this, t(
                "1. Приложение слушает активную MediaSession через доступ к уведомлениям.\n"
                        + "2. Текст берётся из закреплённого выбора, локального .lrc, метаданных самого плеера, "
                        + "кэша или провайдеров по порядку.\n"
                        + "3. Текст публикуется в собственной медиасессии в формате, который читает ColorOS "
                        + "(ключ lyricInfo), и оболочка рисует его поверх обложки.\n"
                        + "4. Управление play/pause/next/prev/seek пробрасывается в настоящий плеер.",
                "1. The app listens to the active MediaSession via notification access.\n"
                        + "2. Lyrics come from your pinned choice, a local .lrc file, the player's own metadata, "
                        + "the cache, or providers in order.\n"
                        + "3. Lyrics are published in the app's own media session in the format ColorOS reads "
                        + "(the lyricInfo key), and the shell renders them over the artwork.\n"
                        + "4. Play/pause/next/prev/seek are forwarded to the real player.")));
        content.addView(how);

        content.addView(Ui.section(this, t("АВТОР", "AUTHOR")));
        LinearLayout author = Ui.card(this);
        author.addView(Ui.body(this, "@shadow1_bonnie"));
        Button tg = Ui.tonal(this, "Telegram — @shadow1_bonnie");
        tg.setOnClickListener(v -> openUrl("https://t.me/shadow1_bonnie"));
        author.addView(tg);
        Button gh = Ui.tonal(this, "GitHub — ShadowBonn21");
        gh.setOnClickListener(v -> openUrl("https://github.com/ShadowBonn21"));
        author.addView(gh);
        content.addView(author);

        content.addView(Ui.section(this, t("ПОДДЕРЖАТЬ РАЗРАБОТЧИКА", "SUPPORT THE DEVELOPER")));
        final String gram = "UQDPv3G20fb-BJ7eS6w_TRO1QKqEoxFS7XOyVq0PvyGp5AzI";
        LinearLayout donate = Ui.card(this);
        donate.addView(Ui.body(this, t(
                "Пожертвования очень помогают мне поддерживать и развивать проект. "
                        + "Я благодарен каждому за любую сумму! \uD83D\uDE0A",
                "Donations really help me maintain and grow the project. "
                        + "I am grateful to everyone for any amount! \uD83D\uDE0A")));
        TextView grantLabel = Ui.body(this, t("GRAM (TON-кошелёк):", "GRAM (TON wallet):"));
        grantLabel.setPadding(0, Ui.dp(this, 10), 0, 0);
        donate.addView(grantLabel);
        TextView addr = new TextView(this);
        addr.setText(gram);
        addr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        addr.setTypeface(Typeface.MONOSPACE);
        addr.setTextColor(Ui.onSurface(this));
        addr.setTextIsSelectable(true);
        addr.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        donate.addView(addr);
        Button copy = Ui.tonal(this, t("Скопировать адрес", "Copy address"));
        copy.setOnClickListener(v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("GRAM", gram));
                toast(t("Адрес скопирован", "Address copied"));
            } catch (Throwable ex) {
                toast(gram);
            }
        });
        donate.addView(copy);
        content.addView(donate);

        content.addView(Ui.section(this, t("ЛИЦЕНЗИЯ", "LICENSE")));
        LinearLayout lic = Ui.card(this);
        lic.addView(Ui.body(this, t(
                "Проект распространяется по лицензии MIT. Используйте на своём устройстве. "
                        + "Приложение не модифицирует плееры и не обходит их защиту.",
                "Licensed under the MIT License. Use it on your own device. "
                        + "The app does not modify players and does not bypass their protection.")));
        content.addView(lic);
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast(url);
        }
    }

    // ================= служебное =================

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable fastTick = new Runnable() {
        @Override
        public void run() {
            if (tab == 0) {
                updateProgress();
                ui.postDelayed(this, 16);
            }
        }
    };

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            if (tab == 0) {
                refreshPlayerUi();
            }
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(refresher);
        ui.post(fastTick);
        Reconnect.ensure(this, null);
        if (ShizukuHelper.available() && ShizukuHelper.hasPermission()) {
            new Thread(() -> ShizukuHelper.bindSelf(this), "shizuku-bind").start();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refresher);
        ui.removeCallbacks(fastTick);
    }
}
