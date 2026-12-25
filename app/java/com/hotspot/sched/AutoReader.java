package com.hotspot.sched;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 自动读取运营商 App 余量页（类似 UniSIM 的自动化）：
 * root 启动运营商 App → 无障碍服务等待页面并解析 → 回桌面并按原状态熄屏/返回本 App。
 * 优先尝试不亮屏的静默路径；失败且允许时再点亮屏幕、解锁（无密码时）读取。
 */
final class AutoReader {
    private static final long SILENT_WAIT_MS = 4800;
    private static final long WAKE_WAIT_MS = 7200;

    private AutoReader() {
    }

    static synchronized JSONObject runSync(Context ctx, boolean manual) {
        JSONObject res = new JSONObject();
        long start = System.currentTimeMillis();
        boolean wasInteractive = true;
        boolean triedWake = false;
        try {
            SharedPreferences p = CardFetcher.prefs(ctx);
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            wasInteractive = pm == null || pm.isInteractive();

            // 定时任务只在息屏时执行，避免打断用户；手动点「立即读取」不受限制
            if (!manual && wasInteractive) {
                return fail(ctx, res, "屏幕亮着，跳过自动读取（息屏后自动执行）", false);
            }
            String pkg = carrierPackage(ctx, p);
            if (pkg.isEmpty()) {
                return fail(ctx, res, "未识别到运营商或运营商 App 未安装", false);
            }
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null || launch.getComponent() == null) {
                return fail(ctx, res, "未安装" + CarrierPageParser.carrierForPackage(pkg) + " App", false);
            }
            if (!p.getBoolean("a11y_connected", false)) {
                return fail(ctx, res, "读取服务未连接（打开 App 后在设置里点「重试读取服务」）", false);
            }
            String comp = launch.getComponent().flattenToShortString();
            long base = p.getLong("card_ts", 0);

            // 标记自动读取窗口：无障碍服务在此窗口内会尝试点击「余量查询」等入口，并等待页面加载
            p.edit().putLong("auto_start_ts", start).putLong("auto_run_ts", start)
                    .putString("auto_last", CardFetcher.fmtTime(start) + " 正在读取…")
                    .apply();

            // 1) 静默路径：直接启动运营商 App（不点亮屏幕）
            MainActivity.exec("am start -n " + Logic.q(comp) + " >/dev/null 2>&1", 6000);
            boolean ok = waitRead(p, base, start, SILENT_WAIT_MS);

            // 2) 未读到：息屏且允许时，点亮屏幕 + 去除无密码锁屏后再读
            if (!ok && !wasInteractive) {
                boolean allowWake = p.getBoolean("auto_wake", true);
                if (!allowWake) {
                    cleanup(wasInteractive, manual);
                    return fail(ctx, res, "息屏静默读取未成功（可开启「息屏时点亮屏幕」）", true);
                }
                triedWake = true;
                MainActivity.exec("input keyevent 224 >/dev/null 2>&1; wm dismiss-keyguard >/dev/null 2>&1; am start -n "
                        + Logic.q(comp) + " >/dev/null 2>&1", 8000);
                ok = waitRead(p, base, start, WAKE_WAIT_MS);
            } else if (!ok) {
                // 亮屏时：页面加载可能较慢
                ok = waitRead(p, base, start, WAKE_WAIT_MS);
            }

            cleanup(wasInteractive, manual);

            long now = System.currentTimeMillis();
            if (ok) {
                try {
                    CardFetcher.refreshCard(ctx, 0, false);
                } catch (Throwable ignored) {
                }
                String msg = CardFetcher.str(p, "a11y_msg", "");
                p.edit().putBoolean("auto_last_ok", true)
                        .putString("auto_last", CardFetcher.fmtTime(now) + " 读取成功")
                        .apply();
                res.put("ok", true);
                res.put("msg", "自动读取成功" + (msg.isEmpty() ? "" : "：" + msg));
                res.put("card", CardFetcher.snapshot(ctx));
                res.put("auto", CardFetcher.autoConfig(ctx));
                return res;
            }
            String why = CardFetcher.str(p, "a11y_msg", "");
            if (why.isEmpty()) {
                why = "未识别到余量页";
            }
            if (triedWake) {
                why += "（如有锁屏密码，息屏读取会被锁屏挡住）";
            }
            return fail(ctx, res, why, true);
        } catch (Exception e) {
            try {
                cleanup(wasInteractive, manual);
            } catch (Throwable ignored) {
            }
            try {
                res.put("ok", false);
                res.put("msg", "自动读取异常: " + e);
                res.put("card", CardFetcher.snapshot(ctx));
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    /** 收尾：回到桌面，避免把运营商 App 留在前台；原本息屏的重新熄屏。 */
    private static void cleanup(boolean originallyInteractive, boolean manual) {
        if (!originallyInteractive) {
            MainActivity.exec("input keyevent 3 >/dev/null 2>&1; input keyevent 223 >/dev/null 2>&1", 4000);
            return;
        }
        if (manual) {
            MainActivity.exec("input keyevent 3 >/dev/null 2>&1; am start -n com.hotspot.sched/com.hotspot.sched.MainActivity >/dev/null 2>&1", 5000);
        } else {
            MainActivity.exec("input keyevent 3 >/dev/null 2>&1", 3000);
        }
    }

    private static boolean waitRead(SharedPreferences p, long base, long start, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            long ts = p.getLong("card_ts", 0);
            if (ts > base && ts >= start) {
                return true;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    private static String carrierPackage(Context ctx, SharedPreferences p) {
        int subId = p.getInt("sim_sub_id", 0);
        if (subId <= 0) {
            subId = CardFetcher.defaultSubId();
        }
        JSONArray sims = CardFetcher.simsJson(ctx);
        String carrier = CardFetcher.carrierForSub(ctx, subId, sims);
        String pkg = CarrierPageParser.packageForCarrier(carrier);
        if (!pkg.isEmpty()) {
            return pkg;
        }
        carrier = p.getString("card_carrier", "");
        pkg = CarrierPageParser.packageForCarrier(carrier);
        if (!pkg.isEmpty()) {
            return pkg;
        }
        for (int i = 0; i < sims.length(); i++) {
            JSONObject s = sims.optJSONObject(i);
            if (s != null) {
                pkg = CarrierPageParser.packageForCarrier(s.optString("carrier", ""));
                if (!pkg.isEmpty()) {
                    return pkg;
                }
            }
        }
        return "";
    }

    private static JSONObject fail(Context ctx, JSONObject res, String msg, boolean maybeWoke) {
        try {
            long now = System.currentTimeMillis();
            CardFetcher.prefs(ctx).edit().putBoolean("auto_last_ok", false)
                    .putString("auto_last", CardFetcher.fmtTime(now) + " 读取失败：" + msg)
                    .apply();
            res.put("ok", false);
            res.put("msg", msg);
            res.put("card", CardFetcher.snapshot(ctx));
            res.put("auto", CardFetcher.autoConfig(ctx));
        } catch (Exception ignored) {
        }
        return res;
    }
}
