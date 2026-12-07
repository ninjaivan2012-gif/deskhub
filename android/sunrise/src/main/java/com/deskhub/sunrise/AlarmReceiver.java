package com.deskhub.sunrise;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Runs a sync whenever the next alarm changes (or the phone restarts / app updates). */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult done = goAsync();
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                // Give Wi-Fi a moment if the phone just woke up for the alarm.
                String s = Sunrise.sync(app);
                if (s.startsWith("Couldn't")) {
                    Thread.sleep(4000);
                    Sunrise.sync(app);
                }
                Sunrise.scheduleBackupJob(app);
            } catch (Exception ignored) {
            } finally {
                done.finish();
            }
        }).start();
    }
}
