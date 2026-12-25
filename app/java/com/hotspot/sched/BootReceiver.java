package com.hotspot.sched;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 覆盖安装后兜底拉起守护（Magisk 环境另有 service.d，重复调用幂等）。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            return;
        }
        final Context app = context.getApplicationContext();
        // 放到工作线程：reschedule 会跑 su 探测热点状态，不能占广播主线程
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    PushScheduler.reschedule(app);
                } catch (Throwable ignored) {
                }
                try {
                    AutoScheduler.reschedule(app);
                } catch (Throwable ignored) {
                }
                MainActivity.exec("if [ -f " + Logic.q("/data/local/hotspot_sched/ctl.sh") + " ]; then "
                        + "sh " + Logic.q("/data/local/hotspot_sched/ctl.sh") + " start; fi", 15000);
            }
        }).start();
    }
}
