package com.hotspot.sched;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 面板容器：WebView 界面 + 通过 su 执行探测/保存/控制。纯逻辑在 Logic 类。 */
public class MainActivity extends Activity {
    static final String BASE = "/data/local/hotspot_sched";
    static final String SH = BASE + "/hotspot_schedule.sh";
    static final String CONF = BASE + "/hotspot.conf";
    static final String CTL = BASE + "/ctl.sh";
    static final String SVC = "/data/adb/service.d/hotspot_sched.sh";
    private static final int BG_LIGHT = 0xFFFFFFFF;
    private static final int BG_DARK = 0xFF000000;

    /** 启动/重启守护并保证已运行。 */
    private static final String CTL_SCRIPT =
            "#!/system/bin/sh\n" +
            "BASE=/data/local/hotspot_sched\n" +
            "SH=\"$BASE/hotspot_schedule.sh\"\n" +
            "export HOTSPOT_HOME=\"$BASE\"\n" +
            "case \"$1\" in\n" +
            "  start)\n" +
            "    if [ -f \"$BASE/daemon.pid\" ] && kill -0 \"$(cat \"$BASE/daemon.pid\" 2>/dev/null)\" 2>/dev/null; then exit 0; fi\n" +
            "    if command -v setsid >/dev/null 2>&1; then\n" +
            "      setsid sh \"$SH\" run >/dev/null 2>&1 </dev/null &\n" +
            "    else\n" +
            "      sh \"$SH\" run >/dev/null 2>&1 </dev/null &\n" +
            "    fi\n" +
            "    ;;\n" +
            "  restart)\n" +
            "    sh \"$SH\" stop >/dev/null 2>&1\n" +
            "    exec sh \"$0\" start\n" +
            "    ;;\n" +
            "  *)\n" +
            "    exec sh \"$SH\" \"$@\"\n" +
            "    ;;\n" +
            "esac\n";

    /** Magisk 环境写入 service.d，实现开机自启（不依赖 App 进程）。 */
    private static final String SERVICE_D =
            "#!/system/bin/sh\n" +
            "BASE=/data/local/hotspot_sched\n" +
            "[ -x \"$BASE/hotspot_schedule.sh\" ] || exit 0\n" +
            "export HOTSPOT_HOME=\"$BASE\"\n" +
            "if command -v setsid >/dev/null 2>&1; then\n" +
            "  setsid \"$BASE/hotspot_schedule.sh\" run >/dev/null 2>&1 </dev/null &\n" +
            "else\n" +
            "  \"$BASE/hotspot_schedule.sh\" run >/dev/null 2>&1 </dev/null &\n" +
            "fi\n";

    /** 一次 su 调用取回全部面板数据。 */
    private static final String PROBE =
            "pm grant com.hotspot.sched android.permission.READ_PHONE_STATE 2>/dev/null\n" +
            "appops set com.hotspot.sched GET_USAGE_STATS allow 2>/dev/null\n" +
            // root 自动开启无障碍读取服务（保留已有服务，追加本服务）
            "svc='com.hotspot.sched/com.hotspot.sched.CardA11yService'\n" +
            "cur=$(settings get secure enabled_accessibility_services 2>/dev/null)\n" +
            "case \":$cur:\" in *\":$svc:\"*) ;; *) if [ -z \"$cur\" ] || [ \"$cur\" = \"null\" ]; then " +
            "settings put secure enabled_accessibility_services \"$svc\"; else " +
            "settings put secure enabled_accessibility_services \"$cur:$svc\"; fi ;; esac\n" +
            "settings put secure accessibility_enabled 1 2>/dev/null\n" +
            "echo '@@ID'\n" +
            "id\n" +
            "echo '@@TIME'\n" +
            "date +%H:%M\n" +
            "echo '@@NET'\n" +
            "echo \"type=$(getprop gsm.network.type 2>/dev/null)\"\n" +
            "echo \"op=$(getprop gsm.operator.alpha 2>/dev/null)\"\n" +
            "echo \"data=$(settings get global mobile_data 2>/dev/null)\"\n" +
            "echo '@@STATUS'\n" +
            "cmd wifi status 2>&1 | head -n 40\n" +
            "echo '@@HOTSTATE'\n" +
            "( " + Logic.DETECT_SH + " )\n" +
            "echo '@@WIFI'\n" +
            "dumpsys wifi 2>/dev/null | grep -iE -A8 'soft ?ap|ApClient' | head -n 60\n" +
            "echo '@@SOFTAP'\n" +
            // Android 11+ 热点配置在 /data/misc/apexdata/com.android.wifi/WifiConfigStore.xml，旧路径一并读
            "for f in /data/misc/apexdata/com.android.wifi/softap.conf /data/misc/wifi/softap.conf; do " +
            "if [ -f \"$f\" ]; then echo \"##$f\"; cat \"$f\" 2>/dev/null; fi; done\n" +
            "echo '@@XML'\n" +
            // 热点配置在 WifiConfigStoreSoftAp.xml（Android 12+）；旧版在 WifiConfigStore.xml / WifiApConfigStore.xml
            "for f in /data/misc/apexdata/com.android.wifi/WifiConfigStoreSoftAp.xml " +
            "/data/misc/wifi/WifiConfigStoreSoftAp.xml " +
            "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml " +
            "/data/misc/wifi/WifiConfigStore.xml " +
            "/data/misc/wifi/WifiApConfigStore.xml; do " +
            "if [ -f \"$f\" ]; then echo \"##$f\"; head -c 1048576 \"$f\" 2>/dev/null; echo; fi; done\n" +
            "echo '@@SOFTAPDUMP'\n" +
            "dumpsys wifi 2>/dev/null | grep -iE -A12 'SoftApConfiguration\\{|mSoftApConfiguration|Dump of SoftApManager' | head -n 80\n" +
            "echo '@@CONF'\n" +
            "cat " + CONF + " 2>/dev/null\n" +
            "echo '@@DEPLOYED'\n" +
            "[ -f " + SH + " ] && echo yes || echo no\n" +
            "echo '@@DAEMON'\n" +
            "if [ -f " + BASE + "/daemon.pid ]; then p=$(cat " + BASE + "/daemon.pid 2>/dev/null); " +
            "if [ -n \"$p\" ] && kill -0 \"$p\" 2>/dev/null; then echo \"running $p\"; else echo \"stale $p\"; fi; " +
            "else echo stopped; fi\n" +
            "cat " + BASE + "/last_action 2>/dev/null\n" +
            "echo '@@LOG'\n" +
            "tail -n 30 " + BASE + "/hotspot.log 2>/dev/null\n" +
            "echo '@@END'\n";

    private WebView web;
    private FrameLayout rootView;
    private boolean pageReady = false;
    private int insL = 0, insT = 0, insR = 0, insB = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupWindow();
        boolean sysDark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int bg = sysDark ? BG_DARK : BG_LIGHT;

        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(bg);
        web = new WebView(this);
        web.setBackgroundColor(bg);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setDomStorageEnabled(true);
        if (Build.VERSION.SDK_INT >= 33) s.setAlgorithmicDarkeningAllowed(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                pushInsets();
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (Build.VERSION.SDK_INT >= 30) {
                    // 内容铺到状态栏与导航条（手势小横条）下方，页面用 CSS 变量 --sat/--sab/--sal/--sar 让位；
                    // 键盘弹出时仅给 WebView 让出 IME 高度，避免输入框被挡。
                    Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout());
                    Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    insL = i.left;
                    insT = i.top;
                    insR = i.right;
                    insB = i.bottom;
                    v.setPadding(0, 0, 0, ime.bottom);
                    pushInsets();
                } else {
                    v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                }
                return insets;
            }
        });
        setContentView(root);
        applySystemBars(sysDark);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    public void onBackPressed() {
        if (web != null) {
            web.evaluateJavascript("(function(){return !!(window.__androidBack && window.__androidBack());})()",
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (!"true".equals(value)) {
                                MainActivity.super.onBackPressed();
                            }
                        }
                    });
            return;
        }
        super.onBackPressed();
    }

    private void setupWindow() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            // 透明导航条/状态栏不再叠加系统半透明遮罩，让内容真正透到小横条下方
            w.setNavigationBarContrastEnforced(false);
            w.setStatusBarContrastEnforced(false);
        }
    }

    /** 把系统栏/刘海尺寸传给页面（--sat/--sab/--sal/--sar）。 */
    private void pushInsets() {
        if (!pageReady || web == null) return;
        web.evaluateJavascript("window.__setInsets&&window.__setInsets("
                + insL + "," + insT + "," + insR + "," + insB + ")", null);
    }

    /** 浅色页面用深色状态栏图标，深色页面用浅色图标（页面背景由 WebView 铺满）。 */
    private void applySystemBars(boolean dark) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(dark ? 0 : flags, flags);
            }
        } else {
            View d = w.getDecorView();
            int f = d.getSystemUiVisibility();
            if (dark) f &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            d.setSystemUiVisibility(f);
        }
    }

    // ---------------- JS 桥 ----------------

    private final class Bridge {
        @JavascriptInterface
        public String probe() {
            return probeJson();
        }

        @JavascriptInterface
        public String apply(String json) {
            return applyJson(json);
        }

        @JavascriptInterface
        public String control(String action) {
            return controlAction(action);
        }

        @JavascriptInterface
        public String refreshCard(String json) {
            return refreshCardJson(json);
        }

        @JavascriptInterface
        public String readCardNow() {
            return readCardNowJson();
        }

        @JavascriptInterface
        public String saveAuto(String json) {
            return saveAutoJson(json);
        }

        @JavascriptInterface
        public String savePush(String json) {
            return savePushJson(json);
        }

        @JavascriptInterface
        public String pushNow() {
            return pushNowJson();
        }

        @JavascriptInterface
        public String openCarrier() {
            return openCarrierJson();
        }

        /** 面板切换浅色/深色时同步状态栏图标与 WebView 底色。 */
        @JavascriptInterface
        public void setTheme(final String mode) {
            final boolean dark = "dark".equals(mode);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    int bg = dark ? BG_DARK : BG_LIGHT;
                    if (rootView != null) rootView.setBackgroundColor(bg);
                    if (web != null) web.setBackgroundColor(bg);
                    applySystemBars(dark);
                }
            });
        }
    }

    // ---------------- 探测 ----------------

    private String probeJson() {
        try {
            Result r = exec(PROBE, 30000);
            Map<String, String> sec = Logic.sections(r.out);
            String idOut = Logic.val(sec, "ID");
            boolean root = idOut.contains("uid=0");
            JSONObject o = new JSONObject();
            o.put("root", root);
            if (!root) {
                String msg = r.err != null ? r.err
                        : (idOut.trim().isEmpty() ? "未授权或 su 不可用" : idOut.trim());
                o.put("rootMsg", msg);
                return o.toString();
            }
            o.put("rootMsg", "已授权 (uid=0)");
            o.put("now", Logic.val(sec, "TIME").trim());

            JSONObject net = new JSONObject();
            String netRaw = Logic.val(sec, "NET");
            net.put("type", Logic.kv(netRaw, "type"));
            net.put("op", Logic.kv(netRaw, "op"));
            net.put("data", Logic.kv(netRaw, "data"));
            o.put("net", net);

            String hot = Logic.hotStateOf(Logic.val(sec, "HOTSTATE"));
            if ("unknown".equals(hot)) {
                hot = Logic.detectHotspot(Logic.val(sec, "STATUS"), Logic.val(sec, "WIFI"));
            }
            o.put("hotspot", hot);

            String confText = Logic.val(sec, "CONF");
            String[] sys = Logic.parseSystemHotspot(Logic.val(sec, "SOFTAP"),
                    Logic.val(sec, "XML"), Logic.val(sec, "SOFTAPDUMP"));
            // 系统文件读不到（或密码被加密）时回退到 App 自己的配置：守护进程就是用这份配置开热点的
            String cSsid = Logic.confValue(confText, "SSID");
            String cPass = Logic.confValue(confText, "PASS");
            String cBand = Logic.confValue(confText, "BAND");
            if (sys[0].isEmpty() && !cSsid.isEmpty()) {
                sys[0] = cSsid;
                sys[1] = cPass;
                if ("2".equals(cBand) || "5".equals(cBand) || "any".equals(cBand)) {
                    sys[2] = cBand;
                }
                sys[3] = "本地配置";
                sys[4] = cPass.isEmpty() ? "open" : "ok";
            } else if (!sys[0].isEmpty() && sys[1].isEmpty()
                    && "encrypted".equals(sys[4]) && !cPass.isEmpty()
                    && (cSsid.isEmpty() || cSsid.equals(sys[0]))) {
                sys[1] = cPass;
                sys[4] = "ok";
            }
            JSONObject so = new JSONObject();
            so.put("ssid", sys[0]);
            so.put("pass", sys[1]);
            so.put("band", sys[2]);
            so.put("src", sys[3]);
            so.put("passEnc", "encrypted".equals(sys[4]));
            o.put("sys", so);
            o.put("conf", confText);
            try {
                CardFetcher.prefs(this).edit().putString("conf_text", confText).apply();
            } catch (Throwable ignored) {
            }
            o.put("deployed", Logic.val(sec, "DEPLOYED").trim().equals("yes"));

            JSONObject d = new JSONObject();
            String[] lines = Logic.val(sec, "DAEMON").split("\n", -1);
            String head = lines.length > 0 ? lines[0].trim() : "";
            String state;
            if (head.startsWith("running")) {
                state = "running";
            } else if (head.startsWith("stale")) {
                state = "stale";
            } else {
                state = "stopped";
            }
            d.put("state", state);
            d.put("pid", head.replaceAll("[^0-9]", ""));
            String last = lines.length > 1 ? lines[1].trim() : "";
            d.put("last", last.endsWith(" on") ? "on" : last.endsWith(" off") ? "off" : "none");
            o.put("daemon", d);
            o.put("log", Logic.val(sec, "LOG"));
            try {
                o.put("card", CardFetcher.snapshot(this));
                o.put("push", CardFetcher.pushConfig(this));
                o.put("auto", CardFetcher.autoConfig(this));
            } catch (Throwable ignored) {
            }
            return o.toString();
        } catch (Exception e) {
            return err("探测失败: " + e);
        }
    }

    // ---------------- 保存/部署 ----------------

    private String applyJson(String json) {
        try {
            JSONObject req = new JSONObject(json);
            String ssid = Logic.clean(req.optString("ssid", ""));
            String pass = Logic.clean(req.optString("pass", ""));
            String band = Logic.clean(req.optString("band", ""));
            String slots = Logic.clean(req.optString("slots", ""));
            if (ssid.isEmpty()) {
                return err("热点名称不能为空");
            }
            if (slots.isEmpty()) {
                return err("至少需要一个时段");
            }
            if (!pass.isEmpty() && pass.length() < 8) {
                return err("WPA2 密码至少 8 位；留空表示开放热点");
            }
            String conf = Logic.buildConf(ssid, pass, band, slots,
                    req.optBoolean("dataEnable", true),
                    req.optBoolean("disableWifi", true),
                    req.optBoolean("forceOff", false));
            Result w = writeFile(CONF, conf, "644");
            if (w.code != 0) {
                return err("写配置失败: " + Logic.brief(w.out));
            }
            String deployed = deployScripts();
            if (deployed != null) {
                return err(deployed);
            }
            try {
                CardFetcher.prefs(this).edit().putString("conf_slots", slots)
                        .putString("conf_text", conf).apply();
            } catch (Throwable ignored) {
            }
            Result rr = exec("sh " + Logic.q(CTL) + " restart", 25000);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("msg", "已保存并应用，守护进程已重启");
            o.put("out", Logic.brief(rr.out));
            return o.toString();
        } catch (Exception e) {
            return err("保存失败: " + e);
        }
    }

    /** 部署脚本与开机自启；返回 null 表示成功，否则为错误信息。 */
    private String deployScripts() {
        try {
            String sh = readAsset("hotspot_schedule.sh");
            if (sh.isEmpty()) {
                return "资源脚本为空";
            }
            Result r = writeFile(SH, sh, "755");
            if (r.code != 0) {
                return "部署主脚本失败: " + Logic.brief(r.out);
            }
            r = writeFile(CTL, CTL_SCRIPT, "755");
            if (r.code != 0) {
                return "部署控制脚本失败: " + Logic.brief(r.out);
            }
            Result adb = exec("if [ -d /data/adb ]; then echo yes; else echo no; fi", 10000);
            if (adb.out.contains("yes")) {
                r = writeFile(SVC, SERVICE_D, "755");
                if (r.code != 0) {
                    return "注册开机自启失败: " + Logic.brief(r.out);
                }
            }
            return null;
        } catch (Exception e) {
            return "部署脚本异常: " + e;
        }
    }

    private String refreshCardJson(String json) {
        try {
            JSONObject req = new JSONObject(json == null ? "{}" : json);
            boolean persist = req.has("subId");
            return CardFetcher.refreshCard(this, req.optInt("subId", 0), persist).toString();
        } catch (Exception e) {
            return err("刷新失败: " + e);
        }
    }

    /** 自动读取：root 启动运营商 App，无障碍服务读取余量页后返回。 */
    private String readCardNowJson() {
        try {
            return AutoReader.runSync(this, true).toString();
        } catch (Exception e) {
            return err("读取失败: " + e);
        }
    }

    private String saveAutoJson(String json) {
        try {
            return CardFetcher.saveAuto(this, new JSONObject(json == null ? "{}" : json)).toString();
        } catch (Exception e) {
            return err("保存失败: " + e);
        }
    }

    private String savePushJson(String json) {
        try {
            return CardFetcher.savePush(this, new JSONObject(json == null ? "{}" : json)).toString();
        } catch (Exception e) {
            return err("保存失败: " + e);
        }
    }

    private String pushNowJson() {
        try {
            return CardFetcher.pushNow(this, true, true).toString();
        } catch (Exception e) {
            return err("推送失败: " + e);
        }
    }

    /** 打开当前 SIM 对应的运营商 App，供无障碍服务读取余量查询页。 */
    private String openCarrierJson() {
        try {
            JSONObject card = CardFetcher.snapshot(this);
            String pkg = CarrierPageParser.packageForCarrier(card.optString("carrier", ""));
            if (pkg.isEmpty()) {
                org.json.JSONArray sims = card.optJSONArray("sims");
                if (sims != null) {
                    for (int i = 0; i < sims.length() && pkg.isEmpty(); i++) {
                        JSONObject s = sims.optJSONObject(i);
                        if (s != null) {
                            pkg = CarrierPageParser.packageForCarrier(s.optString("carrier", ""));
                        }
                    }
                }
            }
            if (pkg.isEmpty()) {
                return err("未识别到运营商，无法打开运营商 App");
            }
            String name = CarrierPageParser.carrierForPackage(pkg);
            Intent it = getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null) {
                return err("未安装" + name + " App（包名 " + pkg + "）");
            }
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("msg", "已打开" + name + " App，请进入「余量查询 / 余额查询」页");
            return o.toString();
        } catch (Exception e) {
            return err("打开运营商 App 失败: " + e);
        }
    }

    private String controlAction(String action) {
        try {
            if (!"on".equals(action) && !"off".equals(action) && !"restart".equals(action)
                    && !"stop".equals(action) && !"tick".equals(action) && !"start".equals(action)) {
                return err("未知操作");
            }
            String cmd;
            if ("restart".equals(action) || "start".equals(action)) {
                cmd = "sh " + Logic.q(CTL) + " " + action;
            } else {
                cmd = "sh " + Logic.q(SH) + " " + action;
            }
            Result r = exec(cmd, 45000);
            JSONObject o = new JSONObject();
            o.put("ok", r.code == 0);
            String out = r.out.trim();
            if (out.length() > 1200) {
                out = out.substring(out.length() - 1200);
            }
            o.put("msg", out.isEmpty() ? ("已执行: " + action) : out);
            return o.toString();
        } catch (Exception e) {
            return err("操作失败: " + e);
        }
    }

    private String readAsset(String name) throws Exception {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ---------------- root 执行 ----------------

    static final class Result {
        final int code;
        final String out;
        final String err;

        Result(int code, String out, String err) {
            this.code = code;
            this.out = out;
            this.err = err;
        }
    }

    static Result exec(String cmd, long timeoutMs) {
        String lastErr = "找不到 su";
        for (String bin : new String[]{"su", "/debug_ramdisk/su", "/system/bin/su",
                "/system/xbin/su", "/sbin/su"}) {
            try {
                final Process p = new ProcessBuilder(bin, "-c", cmd).redirectErrorStream(true).start();
                final ByteArrayOutputStream buf = new ByteArrayOutputStream();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try (InputStream in = p.getInputStream()) {
                            byte[] b = new byte[8192];
                            int n;
                            while ((n = in.read(b)) > 0) {
                                buf.write(b, 0, n);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
                t.start();
                boolean done;
                try {
                    done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    p.destroyForcibly();
                    return new Result(-1, "", "被中断");
                }
                if (!done) {
                    p.destroyForcibly();
                    t.join(500);
                    return new Result(-1, new String(buf.toByteArray(), StandardCharsets.UTF_8), "命令超时");
                }
                t.join(1000);
                return new Result(p.exitValue(),
                        new String(buf.toByteArray(), StandardCharsets.UTF_8), null);
            } catch (Exception e) {
                lastErr = e.toString();
            }
        }
        return new Result(-1, "", lastErr);
    }

    static Result writeFile(String path, String content, String mode) {
        String b64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        String cmd = "mkdir -p " + Logic.q(BASE) + " && printf '%s' " + Logic.q(b64)
                + " | base64 -d > " + Logic.q(path) + " && chmod " + mode + " " + Logic.q(path);
        return exec(cmd, 20000);
    }

    static String err(String msg) {
        return "{\"ok\":false,\"msg\":" + JSONObject.quote(msg) + "}";
    }
}
