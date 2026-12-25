package com.hotspot.sched;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** 自动读取定时调度：AlarmManager 单次闹钟，每次触发后重新排下一次。 */
final class AutoScheduler {
    static final String ACTION = "com.hotspot.sched.AUTO";
    private static final int REQ = 1002;

    private AutoScheduler() {
    }

    static void reschedule(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(ctx, AutoReceiver.class).setAction(ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(ctx, REQ, i, flags);
            am.cancel(pi);
            SharedPreferences p = CardFetcher.prefs(ctx);
            if (!p.getBoolean("auto_read", false)) {
                return;
            }
            int mins = p.getInt("auto_interval", 30);
            if (mins < 1) {
                mins = 1;
            }
            long trigger = System.currentTimeMillis() + mins * 60000L;
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, trigger, pi);
            }
        } catch (Throwable ignored) {
        }
    }
}
