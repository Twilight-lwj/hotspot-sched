package com.hotspot.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/** 统一任务触发：自动读取话费/流量 → 刷新卡信息 → 已配置 Webhook 则推送钉钉 → 排下一次。 */
public class TaskReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !TaskScheduler.ACTION.equals(intent.getAction())) {
            return;
        }
        final Context app = context.getApplicationContext();
        final PendingResult pr = goAsync();
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hotspotsched:task");
                wl.acquire(180000);
            }
        } catch (Throwable ignored) {
        }
        final PowerManager.WakeLock lock = wl;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // 自动读取只在息屏时执行，避免亮屏时把运营商 App 拉到前台打断用户
                    boolean interactive = true;
                    try {
                        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
                        interactive = pm == null || pm.isInteractive();
                    } catch (Throwable ignored) {
                    }
                    if (!interactive) {
                        try {
                            AutoReader.runSync(app, false);
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        CardFetcher.refreshCard(app, 0, false);
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (CardFetcher.hasWebhook(app)) {
                            CardFetcher.pushNow(app, false, false);
                        }
                    } catch (Throwable ignored) {
                    }
                } finally {
                    try {
                        TaskScheduler.reschedule(app);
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
            }
        }).start();
    }
}
