package com.lyricbridge.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * Re-binds the notification listener without the user having to switch
 * notification access off and on. No root, Shizuku or developer options.
 */
public final class Reconnect {

    private static final String TAG = "LyricBridge";
    private static final int JOB_ID = 7001;
    /** How long the system gets to bind by itself before we force it. */
    private static final long GRACE_MS = 2500;

    private Reconnect() {
    }

    private static ComponentName listener(Context c) {
        return new ComponentName(c, MediaListener.class);
    }

    /** True if the user has granted notification access. */
    public static boolean granted(Context c) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_notification_listeners");
            if (flat == null) {
                return false;
            }
            for (String entry : flat.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(entry);
                if (listener(c).equals(cn)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Drops the current binding and asks for a new one. A plain requestRebind()
     * does nothing unless the listener was unbound first.
     */
    public static void force(Context c) {
        if (!granted(c)) {
            return;
        }
        ComponentName cn = listener(c);
        Log.i(TAG, "forcing listener rebind");
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                NotificationListenerService.requestUnbind(cn);
            } else {
                PackageManager pm = c.getPackageManager();
                pm.setComponentEnabledSetting(cn,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
                pm.setComponentEnabledSetting(cn,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP);
            }
        } catch (Throwable t) {
            Log.w(TAG, "unbind", t);
        }
        // Must always run, even if the step above failed: an unbound listener
        // stays unbound until this is called.
        try {
            NotificationListenerService.requestRebind(cn);
        } catch (Throwable t) {
            Log.w(TAG, "rebind", t);
        }
    }

    /** Forces a rebind only if the listener has not connected after a short wait. */
    public static void ensure(Context c, final Runnable done) {
        final Context app = c.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(() -> {
            if (MediaListener.connected) {
                if (done != null) {
                    done.run();
                }
                return;
            }
            force(app);
            if (done != null) {
                h.postDelayed(done, GRACE_MS);
            }
        }, GRACE_MS);
    }

    /** A check every 15 minutes, in case the system killed the app. */
    public static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null || js.getPendingJob(JOB_ID) != null) {
                return;
            }
            js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(c, WatchdogJob.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build());
        } catch (Throwable t) {
            Log.w(TAG, "schedule", t);
        }
    }
}
