package com.hotspot.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/** 定时推送触发：后台线程刷新数据 + 发钉钉，然后排下一次。 */
public class PushReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !PushScheduler.ACTION.equals(intent.getAction())) {
            return;
        }
        final Context app = context.getApplicationContext();
        final PendingResult pr = goAsync();
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hotspotsched:push");
                wl.acquire(120000);
            }
        } catch (Throwable ignored) {
        }
        final PowerManager.WakeLock lock = wl;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CardFetcher.pushNow(app, true);
                } catch (Throwable ignored) {
                }
                try {
                    PushScheduler.reschedule(app);
                } catch (Throwable ignored) {
                }
                try {
                    if (lock != null && lock.isHeld()) {
                        lock.release();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    pr.finish();
                } catch (Throwable ignored) {
                }
            }
        }).start();
    }
}
