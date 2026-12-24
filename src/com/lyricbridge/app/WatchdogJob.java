package com.lyricbridge.app;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Periodic check that the listener is still connected. */
public class WatchdogJob extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        if (MediaListener.connected) {
            return false;
        }
        Reconnect.ensure(this, () -> jobFinished(params, false));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
