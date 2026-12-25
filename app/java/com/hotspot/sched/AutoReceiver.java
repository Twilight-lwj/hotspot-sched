package com.hotspot.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/** 定时自动读取运营商 App 余量：后台线程执行并排下一次。 */
public class AutoReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !AutoScheduler.ACTION.equals(intent.getAction())) {
            return;
        }
        final Context app = context.getApplicationContext();
        final PendingResult pr = goAsync();
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hotspotsched:auto");
                wl.acquire(90000);
            }
        } catch (Throwable ignored) {
        }
        final PowerManager.WakeLock lock = wl;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    AutoReader.runSync(app, false);
                } catch (Throwable ignored) {
                }
                try {
                    AutoScheduler.reschedule(app);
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
