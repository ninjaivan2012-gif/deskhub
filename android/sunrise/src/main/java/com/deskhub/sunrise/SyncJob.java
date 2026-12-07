package com.deskhub.sunrise;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Backup re-sync every few hours, in case an alarm change was missed. */
public class SyncJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            Sunrise.sync(getApplicationContext());
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
