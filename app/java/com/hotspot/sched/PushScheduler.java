package com.hotspot.sched;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** 钉钉推送定时调度：AlarmManager 单次闹钟，每次触发后重新排下一次。 */
final class PushScheduler {
    static final String ACTION = "com.hotspot.sched.PUSH";
    private static final int REQ = 1001;

    private PushScheduler() {
    }

    static void reschedule(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(ctx, PushReceiver.class).setAction(ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(ctx, REQ, i, flags);
            am.cancel(pi);
            SharedPreferences p = CardFetcher.prefs(ctx);
            if (!p.getBoolean("push_enabled", false)) {
                return;
            }
            int mins = p.getInt("push_interval", 60);
            if (mins < 1) {
                mins = 1;
            }
            long now = System.currentTimeMillis();
            String slots = "";
            boolean inSlot = true;
            try {
                slots = CardFetcher.slotsText(ctx);
                inSlot = slots.isEmpty() || Logic.inSlotsAt(slots, now);
            } catch (Throwable ignored) {
            }
            boolean on = "已开启".equals(CardFetcher.hotspotState(ctx));
            long trigger;
            if (on) {
                // 热点已确认开启：按间隔排下一次，触发点落在时段外则挪到下一个时段起点
                trigger = now + mins * 60000L;
                if (!slots.isEmpty() && !Logic.inSlotsAt(slots, trigger)) {
                    long next = Logic.nextSlotStart(slots, trigger);
                    if (next > 0) {
                        trigger = next;
                    }
                }
            } else if (!inSlot) {
                // 未开启且不在时段：等到下一个时段开始后 30 秒再确认热点
                long next = slots.isEmpty() ? -1 : Logic.nextSlotStart(slots, now);
                trigger = next > 0 ? next + 30000L : now + 60000L;
            } else {
                // 在时段内但热点还没确认开启：1 分钟后重查，确认开启即发出首次推送
                trigger = now + 60000L;
            }
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, trigger, pi);
            }
        } catch (Throwable ignored) {
        }
    }
}
