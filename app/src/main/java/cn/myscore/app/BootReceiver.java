package cn.myscore.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restores subscription finish-window and audit jobs after reboot or in-place APK update. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
            && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        Context app = context.getApplicationContext();
        Context target = app == null ? context : app;
        PendingResult pending = goAsync();
        if (pending == null) {
            Http.init(target);
            CalendarJob.schedule(target);
            return;
        }
        CalendarJob.scheduleAsync(target, pending::finish);
    }
}
