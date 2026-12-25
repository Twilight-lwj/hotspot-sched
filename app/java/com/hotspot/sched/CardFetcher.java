package com.hotspot.sched;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 卡信息（运营商 / 话费 / 流量）静默获取 + 钉钉推送。 */
final class CardFetcher {
    static final String PREFS = "hs_prefs";
    static final long STALE_MS = 5 * 60 * 1000L;
    static final String SH = "/data/local/hotspot_sched/hotspot_schedule.sh";

    private CardFetcher() {
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String str(SharedPreferences p, String key, String def) {
        String v = p.getString(key, def);
        return v == null ? def : v;
    }

    static String fmtTime(long ms) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    /** 推送正文用的时间：MM-dd-HH:mm（如 12-25-15:00）。 */
    static String fmtMsgTime(long ms) {
        return new SimpleDateFormat("MM-dd-HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    // ---------------- SIM / 运营商 ----------------

    static JSONArray simsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            SubscriptionManager sm = (SubscriptionManager) ctx.getSystemService(
                    Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm == null) {
                return arr;
            }
            List<SubscriptionInfo> list = sm.getActiveSubscriptionInfoList();
            if (list == null) {
                return arr;
            }
            for (SubscriptionInfo si : list) {
                JSONObject o = new JSONObject();
                o.put("id", si.getSubscriptionId());
                o.put("slot", si.getSimSlotIndex());
                String mccmnc = "";
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        String mcc = si.getMccString();
                        String mnc = si.getMncString();
                        if (mcc != null && mnc != null) {
                            mccmnc = mcc + mnc;
                        }
                    }
                } catch (Throwable ignored) {
                }
                CharSequence cn = si.getCarrierName();
                CharSequence dn = si.getDisplayName();
                String carrier = Logic.carrierDisplay(cn == null ? "" : cn.toString(), mccmnc);
                o.put("carrier", carrier);
                o.put("name", dn == null ? "" : dn.toString());
                String num = "";
                try {
                    num = si.getNumber();
                } catch (Throwable ignored) {
                }
                o.put("number", num == null ? "" : num);
                o.put("mccmnc", mccmnc);
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr;
    }

    static String carrierForSub(Context ctx, int subId, JSONArray sims) {
        for (int i = 0; i < sims.length(); i++) {
            JSONObject o = sims.optJSONObject(i);
            if (o != null && o.optInt("id", -1) == subId) {
                String c = o.optString("carrier", "");
                if (!c.isEmpty()) {
                    return c;
                }
            }
        }
        if (sims.length() > 0) {
            JSONObject o = sims.optJSONObject(0);
            if (o != null) {
                String c = o.optString("carrier", "");
                if (!c.isEmpty()) {
                    return c;
                }
            }
        }
        String op = "";
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                op = tm.getNetworkOperatorName();
            }
        } catch (Throwable ignored) {
        }
        return Logic.carrierDisplay(op == null ? "" : op, "");
    }

    static int defaultSubId() {
        try {
            int d = SubscriptionManager.getDefaultDataSubscriptionId();
            if (d > 0) {
                return d;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // ---------------- 刷新 + 快照 ----------------

    /** 刷新运营商并保存所选 SIM；话费与剩余流量由无障碍读取运营商 App 得到，已用流量 = 总量 − 剩余。 */
    static synchronized JSONObject refreshCard(Context ctx, int subId, boolean persistSub) {
        JSONObject res = new JSONObject();
        try {
            SharedPreferences p = prefs(ctx);
            JSONArray sims = simsJson(ctx);
            int reqSub = subId;
            if (subId <= 0) {
                subId = p.getInt("sim_sub_id", 0);
            }
            if (subId <= 0) {
                subId = defaultSubId();
            }
            String carrier = carrierForSub(ctx, subId, sims);
            SharedPreferences.Editor ed = p.edit();
            if (persistSub) {
                if (reqSub > 0) {
                    ed.putInt("sim_sub_id", subId);
                } else {
                    ed.remove("sim_sub_id");
                }
            }
            if (!carrier.isEmpty()) {
                ed.putString("card_carrier", carrier);
            }
            ed.apply();
            res.put("ok", true);
            res.put("msg", "已刷新运营商信息");
            res.put("card", snapshot(ctx));
            res.put("auto", autoConfig(ctx));
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("msg", e.getMessage() == null ? "刷新失败" : e.getMessage());
                res.put("card", snapshot(ctx));
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    static JSONObject snapshot(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = prefs(ctx);
            JSONArray sims = simsJson(ctx);
            int subId = p.getInt("sim_sub_id", 0);
            String carrier = str(p, "card_carrier", "");
            if (carrier.isEmpty()) {
                carrier = carrierForSub(ctx, subId > 0 ? subId : defaultSubId(), sims);
            }
            o.put("carrier", carrier);
            o.put("balance", str(p, "card_balance", ""));
            o.put("balanceRaw", str(p, "card_balance_raw", ""));
            o.put("data", str(p, "card_data", ""));
            o.put("dataRaw", str(p, "card_data_raw", ""));
            long total = p.getLong("a11y_total", -1);
            long used = Logic.usedBytes(total, str(p, "card_data", ""));
            o.put("used", used >= 0 ? Logic.formatBytes(used) : "");
            o.put("usedBytes", used);
            long ts = p.getLong("card_ts", 0);
            o.put("ts", ts);
            o.put("tsText", ts > 0 ? fmtTime(ts) : "");
            o.put("subId", subId);
            o.put("sims", sims);
            o.put("source", str(p, "card_source", ""));
            o.put("a11yOn", p.getBoolean("a11y_connected", false));
            o.put("a11yMsg", str(p, "a11y_msg", ""));
            o.put("dataTotal", total >= 0 ? Logic.formatBytes(total) : "");
        } catch (Throwable t) {
            try {
                o.put("error", t.toString());
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    // ---------------- 自动读取与推送的统一任务配置 ----------------

    /** 旧版「自动读取 + 定时推送」两套配置迁移为统一任务：开关取或，间隔优先取推送间隔。 */
    static void migrateTaskConfig(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            if (p.getBoolean("task_migrated", false)) {
                return;
            }
            boolean pushOn = p.getBoolean("push_enabled", false);
            boolean autoOn = p.getBoolean("auto_read", false);
            int iv = pushOn ? p.getInt("push_interval", 60) : p.getInt("auto_interval", 30);
            if (iv < 1 || iv > 1440) {
                iv = 30;
            }
            p.edit().putBoolean("task_enabled", autoOn || pushOn)
                    .putInt("task_interval", iv)
                    .putBoolean("task_migrated", true).apply();
        } catch (Throwable ignored) {
        }
    }

    static boolean hasWebhook(Context ctx) {
        String wh = str(prefs(ctx), "push_webhook", "");
        return wh.startsWith("http://") || wh.startsWith("https://");
    }

    static JSONObject autoConfig(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = prefs(ctx);
            o.put("enabled", p.getBoolean("task_enabled", false));
            o.put("interval", p.getInt("task_interval", 30));
            o.put("wake", p.getBoolean("auto_wake", true));
            o.put("last", str(p, "auto_last", ""));
            o.put("lastOk", p.getBoolean("auto_last_ok", false));
            o.put("subId", p.getInt("sim_sub_id", 0));
        } catch (Throwable t) {
            try {
                o.put("error", t.toString());
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    static JSONObject saveAuto(Context ctx, JSONObject req) {
        JSONObject res = new JSONObject();
        try {
            int interval = req.optInt("interval", 30);
            if (interval < 1) {
                interval = 1;
            }
            if (interval > 1440) {
                interval = 1440;
            }
            boolean enabled = req.optBoolean("enabled", false);
            boolean wake = req.optBoolean("wake", true);
            int subId = req.optInt("subId", 0);
            SharedPreferences.Editor ed = prefs(ctx).edit();
            ed.putBoolean("task_enabled", enabled);
            ed.putInt("task_interval", interval);
            ed.putBoolean("auto_wake", wake);
            ed.putBoolean("task_migrated", true);
            if (subId > 0) {
                ed.putInt("sim_sub_id", subId);
            } else {
                ed.remove("sim_sub_id");
            }
            ed.apply();
            TaskScheduler.reschedule(ctx);
            try {
                refreshCard(ctx, subId > 0 ? subId : 0, true);
            } catch (Throwable ignored) {
            }
            res.put("ok", true);
            res.put("msg", enabled ? ("已保存，每 " + interval + " 分钟自动读取并推送一次") : "已保存，定时读取与推送已关闭");
            res.put("auto", autoConfig(ctx));
            res.put("card", snapshot(ctx));
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("msg", "保存失败: " + e);
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    // ---------------- 钉钉推送配置 / 发送 ----------------

    /** 当前热点开启时段 SLOTS：优先保存配置时的缓存，其次探测缓存，最后直接读 conf。 */
    static String slotsText(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            String s = p.getString("conf_slots", "");
            if (!s.isEmpty()) {
                return s;
            }
            s = Logic.confValue(p.getString("conf_text", ""), "SLOTS");
            if (!s.isEmpty()) {
                return s;
            }
            MainActivity.Result r = MainActivity.exec(
                    "cat " + Logic.q(MainActivity.CONF) + " 2>/dev/null", 6000);
            if (r != null && r.out != null) {
                return Logic.confValue(r.out, "SLOTS");
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 当前是否在热点开启时段内（未读到时段配置时不做限制）。 */
    static boolean inSlotNow(Context ctx) {
        String slots = slotsText(ctx);
        return slots.isEmpty() || Logic.inSlotsAt(slots, System.currentTimeMillis());
    }

    static JSONObject pushConfig(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = prefs(ctx);
            o.put("webhook", str(p, "push_webhook", ""));
            o.put("secret", str(p, "push_secret", ""));
            o.put("keyword", str(p, "push_keyword", ""));
            o.put("items", str(p, "push_items", "carrier,balance,data,used,hotspot"));
            o.put("last", str(p, "push_last", ""));
            o.put("lastOk", p.getBoolean("push_last_ok", false));
            String slots = slotsText(ctx);
            o.put("slots", slots);
            o.put("inSlot", slots.isEmpty() || Logic.inSlotsAt(slots, System.currentTimeMillis()));
        } catch (Throwable t) {
            try {
                o.put("error", t.toString());
            } catch (Exception ignored) {
            }
        }
        return o;
    }

    static JSONObject savePush(Context ctx, JSONObject req) {
        JSONObject res = new JSONObject();
        try {
            String webhook = Logic.clean(req.optString("webhook", ""));
            if (!webhook.isEmpty() && !(webhook.startsWith("http://") || webhook.startsWith("https://"))) {
                res.put("ok", false);
                res.put("msg", "Webhook 地址需以 https:// 开头");
                return res;
            }
            SharedPreferences.Editor ed = prefs(ctx).edit();
            ed.putString("push_webhook", webhook);
            ed.putString("push_secret", Logic.clean(req.optString("secret", "")));
            ed.putString("push_keyword", Logic.clean(req.optString("keyword", "")));
            ed.putString("push_items", Logic.clean(req.optString("items", "")));
            ed.apply();
            res.put("ok", true);
            res.put("msg", "已保存推送设置");
            res.put("push", pushConfig(ctx));
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("msg", "保存失败: " + e);
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    static String hotspotState(Context ctx) {
        try {
            // 直接看 cmd wifi status + dumpsys wifi 的 SoftApManager 段，不依赖已部署的脚本
            MainActivity.Result r = MainActivity.exec(Logic.DETECT_SH, 8000);
            String st = Logic.hotStateOf(r == null ? "" : r.out);
            if ("on".equals(st)) {
                return "已开启";
            }
            if ("off".equals(st)) {
                return "未开启";
            }
        } catch (Throwable ignored) {
        }
        return "未知";
    }

    private static final Object PUSH_LOCK = new Object();

    static JSONObject pushNow(Context ctx, boolean refresh) {
        return pushNow(ctx, refresh, false);
    }

    static JSONObject pushNow(Context ctx, boolean refresh, boolean manual) {
        synchronized (PUSH_LOCK) {
            return pushNowLocked(ctx, refresh, manual);
        }
    }

    private static JSONObject pushNowLocked(Context ctx, boolean refresh, boolean manual) {
        JSONObject res = new JSONObject();
        try {
            SharedPreferences p = prefs(ctx);
            String webhook = str(p, "push_webhook", "");
            if (!(webhook.startsWith("http://") || webhook.startsWith("https://"))) {
                res.put("ok", false);
                res.put("msg", "未配置钉钉 Webhook");
                res.put("push", pushConfig(ctx));
                return res;
            }
            // 定时推送限定在热点开启时段内（与 SLOTS 一致）；手动「立即推送」不受限
            String slots = slotsText(ctx);
            boolean inSlot = slots.isEmpty() || Logic.inSlotsAt(slots, System.currentTimeMillis());
            if (!manual && !inSlot) {
                String skip = fmtTime(System.currentTimeMillis()) + " 不在热点开启时段，已跳过";
                prefs(ctx).edit().putString("push_last", skip).apply();
                res.put("ok", false);
                res.put("skipped", true);
                res.put("msg", "当前不在热点开启时段，已跳过本次定时推送");
                res.put("push", pushConfig(ctx));
                return res;
            }
            // 定时推送前确认热点确实已开启；未确认就跳过，由 TaskScheduler 短周期重查，
            // 确认开启后再发出首次推送（手动「立即推送」不受限）
            String hs = hotspotState(ctx);
            if (!manual && !"已开启".equals(hs)) {
                String why = "未开启".equals(hs) ? "热点未开启，等待开启后推送"
                        : "热点状态未知，等待确认开启后推送";
                prefs(ctx).edit().putString("push_last",
                        fmtTime(System.currentTimeMillis()) + " " + why).apply();
                res.put("ok", false);
                res.put("skipped", true);
                res.put("waiting", true);
                res.put("msg", why);
                res.put("push", pushConfig(ctx));
                return res;
            }
            long ts = p.getLong("card_ts", 0);
            if (refresh && System.currentTimeMillis() - ts > STALE_MS) {
                if (p.getBoolean("task_enabled", false)) {
                    try {
                        AutoReader.runSync(ctx, manual);
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    refreshCard(ctx, p.getInt("sim_sub_id", 0), false);
                } catch (Throwable ignored) {
                }
                p = prefs(ctx);
            }
            String items = str(p, "push_items", "carrier,balance,data,used,hotspot");
            String carrier = str(p, "card_carrier", "");
            String balance = str(p, "card_balance", "");
            String balanceRaw = str(p, "card_balance_raw", "");
            String data = str(p, "card_data", "");
            String dataRaw = str(p, "card_data_raw", "");
            long total = p.getLong("a11y_total", -1);
            long used = Logic.usedBytes(total, data);
            // 单行紧凑格式：12-25-15:00 中国联通剩余流量：55.29G 热点：启用
            String carrierPart = items.contains("carrier") ? (carrier.isEmpty() ? "未知" : carrier) : null;
            String dataPart = null;
            if (items.contains("data")) {
                dataPart = !data.isEmpty() ? Logic.pushTraffic(data)
                        : (dataRaw.isEmpty() ? "未查询" : Logic.clip(dataRaw, 120));
            }
            List<String> extras = new ArrayList<>();
            if (items.contains("balance")) {
                String v = !balance.isEmpty() ? balance + "元"
                        : (balanceRaw.isEmpty() ? "未查询" : Logic.clip(balanceRaw, 120));
                extras.add("话费：" + v);
            }
            if (items.contains("used")) {
                extras.add("已用：" + (used >= 0 ? Logic.pushTraffic(Logic.formatBytes(used)) : "未知"));
            }
            if (items.contains("hotspot")) {
                extras.add("热点：" + Logic.pushHotLabel(hs));
            }
            String line = Logic.buildPushLine(fmtMsgTime(System.currentTimeMillis()), carrierPart, dataPart, extras);
            String content = Logic.buildPushContent(line, str(p, "push_keyword", ""));
            JSONObject post = dingPost(ctx, webhook, str(p, "push_secret", ""), content);
            boolean ok = post.optBoolean("ok", false);
            String last = fmtTime(System.currentTimeMillis())
                    + (ok ? " 推送成功" : (" 推送失败: " + post.optString("msg", "")));
            prefs(ctx).edit().putString("push_last", last).putBoolean("push_last_ok", ok).apply();
            res.put("ok", ok);
            res.put("msg", ok ? "推送成功" : ("推送失败: " + post.optString("msg", "")));
            res.put("content", content);
            res.put("http", post.optInt("http", 0));
            res.put("resp", Logic.clip(post.optString("resp", ""), 200));
            res.put("push", pushConfig(ctx));
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("msg", "推送异常: " + e);
            } catch (Exception ignored) {
            }
        }
        return res;
    }

    /** 候选网络：validated 蜂窝 → validated 非 VPN → validated VPN → 未验证（均有 INTERNET 能力）。 */
    static List<Network> candidateNetworks(Context ctx) {
        List<Network> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return out;
            }
            Network[] all = cm.getAllNetworks();
            if (all == null) {
                return out;
            }
            List<Network> cell = new ArrayList<>();
            List<Network> other = new ArrayList<>();
            List<Network> vpn = new ArrayList<>();
            List<Network> weak = new ArrayList<>();
            for (Network n : all) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    continue;
                }
                boolean validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                if (!validated) {
                    weak.add(n);
                } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpn.add(n);
                } else if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    cell.add(n);
                } else {
                    other.add(n);
                }
            }
            out.addAll(cell);
            out.addAll(other);
            out.addAll(vpn);
            out.addAll(weak);
        } catch (Throwable ignored) {
        }
        return out;
    }

    static boolean isUnknownHost(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof java.net.UnknownHostException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDingOk(int code, String resp) {
        if (code != 200) {
            return false;
        }
        try {
            JSONObject j = new JSONObject(resp);
            return j.optInt("errcode", -1) == 0;
        } catch (Throwable t) {
            return resp != null && resp.contains("\"errcode\":0");
        }
    }

    /**
     * 发送钉钉机器人消息：每个候选网络各试一次（只绑单条连接，不影响进程其他请求），
     * 最后再试一次系统默认路由；全部 DNS 失败时用 DoH 解析 IP 直连兜底。
     * 依赖 HotspotApp 已关闭 DNS 负缓存，失败后的下一次尝试才会真正重新解析。
     */
    static JSONObject dingPost(Context ctx, String webhook, String secret, String content) {
        JSONObject out = new JSONObject();
        String lastMsg = "网络错误";
        int lastHttp = 0;
        String lastResp = "";
        int attempts = 0;
        boolean dnsFail = false;
        long started = System.currentTimeMillis();
        List<Network> plan = candidateNetworks(ctx);
        if (plan.size() > 3) {
            plan = new ArrayList<>(plan.subList(0, 3));
        }
        plan.add(null); // null = 不指定网络，走系统默认路由
        for (Network net : plan) {
            if (attempts > 0 && System.currentTimeMillis() - started > 20000) {
                break;
            }
            attempts++;
            HttpURLConnection conn = null;
            try {
                String url = Logic.buildDingTalkUrl(webhook, secret, System.currentTimeMillis());
                URL u = new URL(url);
                if (net != null) {
                    // 先在该网络上显式解析域名，失败立刻换下一个网络
                    net.getAllByName(u.getHost());
                    conn = (HttpURLConnection) net.openConnection(u);
                } else {
                    conn = (HttpURLConnection) u.openConnection();
                }
                conn.setUseCaches(false);
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(8000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] body = Logic.buildDingTalkBody(content).getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
                int code = conn.getResponseCode();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String resp = in == null ? "" : readAll(in);
                lastHttp = code;
                lastResp = resp;
                if (isDingOk(code, resp)) {
                    out.put("ok", true);
                    out.put("http", code);
                    out.put("resp", resp);
                    out.put("msg", "ok");
                    out.put("attempts", attempts);
                    out.put("via", net == null ? "default" : "net");
                    return out;
                }
                lastMsg = "HTTP " + code + " " + Logic.clip(resp, 160);
                // 业务错误（token / 加签 / 关键词）重试无意义
                if (code >= 200 && code < 500 && code != 408 && code != 429) {
                    dnsFail = false;
                    break;
                }
            } catch (Exception e) {
                lastHttp = 0;
                lastResp = "";
                if (isUnknownHost(e)) {
                    dnsFail = true;
                    lastMsg = "DNS 解析失败（无法解析 oapi.dingtalk.com，请检查网络或切换移动数据）";
                } else {
                    lastMsg = "网络错误: " + e;
                }
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (dnsFail) {
            JSONObject fb = dingPostViaDoh(webhook, secret, content, started);
            if (fb.optBoolean("ok", false)) {
                try {
                    fb.put("attempts", attempts);
                } catch (Exception ignored) {
                }
                return fb;
            }
            String fm = fb.optString("msg", "");
            if (!fm.isEmpty()) {
                lastMsg = lastMsg + "；DoH 兜底失败: " + fm;
            }
        }
        try {
            out.put("ok", false);
            out.put("http", lastHttp);
            out.put("resp", lastResp);
            out.put("msg", lastMsg);
            out.put("attempts", attempts);
            out.put("via", dnsFail ? "doh-failed" : "net");
        } catch (Exception ignored) {
        }
        return out;
    }

    /** 系统 DNS 失效时的兜底：DoH 解析 webhook 域名 → 按 IP 直连 HTTPS（SNI + 证书主机名校验）。 */
    private static JSONObject dingPostViaDoh(String webhook, String secret, String content, long started) {
        JSONObject out = new JSONObject();
        String msg = "未获取到解析结果";
        int http = 0;
        String resp = "";
        try {
            URL base = new URL(webhook.trim());
            if (!"https".equalsIgnoreCase(base.getProtocol())) {
                out.put("ok", false);
                out.put("msg", "非 https 地址无法走 DoH 兜底");
                return out;
            }
            String host = base.getHost();
            int port = base.getPort() == -1 ? 443 : base.getPort();
            List<String> ips = Doh.resolveIps(host);
            if (ips.isEmpty()) {
                out.put("ok", false);
                out.put("msg", "DoH 服务器未返回 A 记录");
                return out;
            }
            byte[] body = Logic.buildDingTalkBody(content).getBytes(StandardCharsets.UTF_8);
            int tries = Math.min(ips.size(), 2);
            for (int i = 0; i < tries; i++) {
                if (i > 0 && System.currentTimeMillis() - started > 40000) {
                    break;
                }
                try {
                    String signed = Logic.buildDingTalkUrl(webhook, secret, System.currentTimeMillis());
                    URL su = new URL(signed);
                    TlsHttp.Resp r = TlsHttp.post(ips.get(i), port, host, su.getFile(),
                            "application/json; charset=utf-8", "application/json", body, 5000, 8000);
                    http = r.code;
                    resp = r.text();
                    if (isDingOk(http, resp)) {
                        out.put("ok", true);
                        out.put("http", http);
                        out.put("resp", resp);
                        out.put("msg", "ok");
                        out.put("via", "doh");
                        return out;
                    }
                    msg = "HTTP " + http + " " + Logic.clip(resp, 160);
                    if (http >= 200 && http < 500 && http != 408 && http != 429) {
                        break;
                    }
                } catch (Exception e) {
                    msg = "网络错误: " + e;
                }
            }
        } catch (Exception e) {
            msg = "DoH 兜底异常: " + e;
        }
        try {
            out.put("ok", false);
            out.put("http", http);
            out.put("resp", resp);
            out.put("msg", msg);
            out.put("via", "doh");
        } catch (Exception ignored) {
        }
        return out;
    }

    static String readAll(InputStream in) throws Exception {
        try (InputStream is = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
