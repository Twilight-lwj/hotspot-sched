package com.hotspot.sched;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 纯逻辑（不依赖 android.*），便于在 PC JVM 上单测。 */
final class Logic {
    private Logic() {
    }

    /**
     * 热点状态探测（POSIX sh，输出一行 on/off/unknown）。
     * 现代 AOSP 的 cmd wifi status 不含热点信息，真实状态在 dumpsys wifi 的
     * "Dump of SoftApManager" 段（current StateMachine mode / mIfaceIsUp），
     * 没有该段且 wifi dump 正常说明热点未运行。
     */
    static final String DETECT_SH =
            "S=$(cmd wifi status 2>/dev/null || true)\n" +
            "case \"$S\" in\n" +
            "  *\"SoftAp is started\"*|*\"SoftAP is started\"*|*\"SoftAp is enabled\"*|*\"SoftAP is enabled\"*|*\"SoftAp state: ENABLED\"*|*\"SoftAp is started successfully\"*|*\"SoftAp is running\"*|*\"SoftAP is running\"*)\n" +
            "    echo on; exit 0 ;;\n" +
            "  *\"SoftAp is stopped\"*|*\"SoftAP is stopped\"*|*\"SoftAp is not started\"*|*\"SoftAp is disabled\"*|*\"SoftAp state: DISABLED\"*|*\"SoftAp is not enabled\"*|*\"SoftAp is not running\"*|*\"SoftAP is not running\"*)\n" +
            "    echo off; exit 0 ;;\n" +
            "esac\n" +
            "D=$(dumpsys wifi 2>/dev/null || true)\n" +
            "case \"$D\" in\n" +
            "  *\"Dump of SoftApManager\"*)\n" +
            "    M=$(printf '%s\\n' \"$D\" | grep -E 'current StateMachine mode:' | head -n 1 | sed 's/.*: *//')\n" +
            "    case \"$M\" in\n" +
            "      *Idle*|*Stopped*|*Stopping*|*Failed*|*Error*) echo off; exit 0 ;;\n" +
            "      *Started*|*Enabled*|*Active*) echo on; exit 0 ;;\n" +
            "    esac\n" +
            "    case \"$D\" in\n" +
            "      *\"mIfaceIsUp: true\"*) echo on; exit 0 ;;\n" +
            "      *\"mIfaceIsUp: false\"*) echo off; exit 0 ;;\n" +
            "    esac\n" +
            "    echo on; exit 0 ;;\n" +
            "esac\n" +
            "if [ -n \"$D\" ]; then\n" +
            "  case \"$D\" in\n" +
            "    *WifiService*|*WifiController*|*ClientModeImpl*|*WifiStateMachine*|*WifiInjector*|*WifiApConfigStore*|*WifiMetrics*|*WifiLockManager*)\n" +
            "      echo off; exit 0 ;;\n" +
            "  esac\n" +
            "fi\n" +
            "echo unknown\n";

    /** 从探测输出中取最后一个非空行作为 on/off/unknown。 */
    static String hotStateOf(String out) {
        if (out == null) {
            return "unknown";
        }
        String last = "";
        for (String line : out.split("\r?\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                last = t;
            }
        }
        if (last.equals("on") || last.equals("off")) {
            return last;
        }
        return "unknown";
    }

    /** 按 @@SECTION 标记切分探测输出。 */
    static Map<String, String> sections(String out) {
        Map<String, StringBuilder> m = new LinkedHashMap<>();
        String cur = null;
        if (out != null) {
            for (String line : out.split("\n", -1)) {
                if (line.startsWith("@@")) {
                    cur = line.substring(2).trim();
                    m.put(cur, new StringBuilder());
                } else if (cur != null) {
                    StringBuilder b = m.get(cur);
                    if (b.length() > 0) {
                        b.append('\n');
                    }
                    b.append(line);
                }
            }
        }
        Map<String, String> res = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> e : m.entrySet()) {
            res.put(e.getKey(), e.getValue().toString());
        }
        return res;
    }

    static String val(Map<String, String> sec, String key) {
        String v = sec.get(key);
        return v == null ? "" : v;
    }

    static String kv(String block, String key) {
        for (String line : block.split("\n")) {
            int i = line.indexOf('=');
            if (i > 0 && line.substring(0, i).trim().equals(key)) {
                return line.substring(i + 1).trim();
            }
        }
        return "";
    }

    static String detectHotspot(String status, String wifiDumps) {
        String s = status == null ? "" : status.toLowerCase(Locale.ROOT);
        String[] ons = {"softap is started", "softap is enabled", "softap state: enabled",
                "soft ap is started", "softap is started successfully", "soft ap started",
                "softap is running", "soft ap is running"};
        for (String k : ons) {
            if (s.contains(k)) {
                return "on";
            }
        }
        String[] offs = {"softap is stopped", "softap is not started", "softap is disabled",
                "softap state: disabled", "softap is not enabled", "softap is stopping",
                "softap is not running", "soft ap is stopped", "soft ap is not running"};
        for (String k : offs) {
            if (s.contains(k)) {
                return "off";
            }
        }
        String w = wifiDumps == null ? "" : wifiDumps;
        String wl = w.toLowerCase(Locale.ROOT);
        // 现代 AOSP：dumpsys wifi 里的 SoftApManager 段，只在热点启动期间存在
        if (wl.contains("dump of softapmanager")) {
            Matcher m = Pattern.compile("current\\s+StateMachine\\s+mode:\\s*(\\S+)",
                    Pattern.CASE_INSENSITIVE).matcher(w);
            if (m.find()) {
                String st = m.group(1).toLowerCase(Locale.ROOT);
                if (st.contains("idle") || st.contains("stopp") || st.contains("fail")
                        || st.contains("error")) {
                    return "off";
                }
                if (st.contains("start") || st.contains("enabled") || st.contains("active")) {
                    return "on";
                }
            }
            if (wl.contains("mifaceisup: true")) {
                return "on";
            }
            if (wl.contains("mifaceisup: false")) {
                return "off";
            }
            return "on";
        }
        if (wl.contains("wifiservice") || wl.contains("wifi controller")) {
            return "off";
        }
        if (wl.contains("started") || wl.contains("enabled")) {
            return "on";
        }
        if (wl.contains("stopped") || wl.contains("disabled") || wl.contains("not_started")) {
            return "off";
        }
        return "unknown";
    }

    /** 解析系统当前热点配置，返回 {ssid, pass, band, src, passState}（读取不到为空串）。 */
    static String[] parseSystemHotspot(String softapConf, String xml) {
        return parseSystemHotspot(softapConf, xml, "");
    }

    /**
     * 解析系统热点配置：softap.conf（旧）→ SoftAp 段（WifiConfigStoreSoftAp.xml，Android 11+）
     * → 旧版 WifiApConfigStore.xml → dumpsys 兜底。
     * 兼容 Android 13+ 的 WifiSsid 标签与 BandChannelMap，passState 为 ok / open / encrypted / ""。
     * 返回 {ssid, pass, band, src, passState}；band 输出 2 / 5 / any。
     */
    static String[] parseSystemHotspot(String softapConf, String xml, String dump) {
        String ssid = "";
        String pass = "";
        String band = "";
        String src = "";
        boolean passEnc = false;
        String conf = softapConf == null ? "" : softapConf;
        for (String line : conf.split("\n")) {
            String l = line.trim();
            int i = l.indexOf('=');
            if (i <= 0) {
                continue;
            }
            String k = l.substring(0, i).trim().toLowerCase(Locale.ROOT);
            String v = unquote(l.substring(i + 1).trim());
            if (k.equals("ssid") && ssid.isEmpty() && !v.isEmpty()) {
                ssid = v;
                src = "softap.conf";
            } else if ((k.equals("passphrase") || k.equals("password") || k.equals("pre_shared_key"))
                    && pass.isEmpty()) {
                pass = v;
            } else if (k.equals("band") && band.isEmpty()) {
                band = v;
            }
        }
        if (ssid.isEmpty() && xml != null && !xml.isEmpty()) {
            int from = 0;
            while (from < xml.length()) {
                int a = xml.indexOf("<SoftAp", from);
                if (a < 0) {
                    break;
                }
                int tagEnd = xml.indexOf('>', a);
                if (tagEnd < 0) {
                    break;
                }
                if (xml.charAt(tagEnd - 1) == '/') {
                    from = tagEnd + 1;
                    continue;
                }
                int end = xml.indexOf("</SoftAp>", tagEnd + 1);
                String seg = end > 0 ? xml.substring(tagEnd + 1, end) : xml.substring(tagEnd + 1);
                from = end > 0 ? end + "</SoftAp>".length() : xml.length();
                // Android 13+ 用 WifiSsid（带引号的明文或十六进制字节串），旧版用 SSID
                String xssid = xmlField(seg, "WifiSsid");
                if (xssid.isEmpty()) {
                    xssid = xmlField(seg, "SSID");
                }
                if (!xssid.isEmpty()) {
                    ssid = xssid;
                    src = "WifiConfigStore.xml";
                    pass = xmlField(seg, "Passphrase");
                    if (pass.isEmpty()) {
                        pass = xmlField(seg, "Wpa2Passphrase");
                    }
                    if (pass.isEmpty()) {
                        pass = xmlField(seg, "PreSharedKey");
                    }
                    // 明文是 <string name="Passphrase">，加密段是 <Passphrase>...</Passphrase>
                    if (pass.isEmpty() && seg.indexOf("<Passphrase>") >= 0) {
                        passEnc = true;
                    }
                    band = bandFromXml(seg);
                    break;
                }
            }
            if (ssid.isEmpty()) {
                // Android 9 及更早：/data/misc/wifi/WifiApConfigStore.xml 根节点 <WiFiApConfig>
                int a = xml.indexOf("<WiFiApConfig>");
                if (a >= 0) {
                    int end = xml.indexOf("</WiFiApConfig>", a);
                    String seg = end > 0 ? xml.substring(a, end) : xml.substring(a);
                    String xssid = xmlField(seg, "SSID");
                    if (xssid.isEmpty()) {
                        xssid = xmlField(seg, "WifiSsid");
                    }
                    if (!xssid.isEmpty()) {
                        ssid = xssid;
                        src = "WifiApConfigStore.xml";
                        pass = xmlField(seg, "Passphrase");
                        if (pass.isEmpty()) {
                            pass = xmlField(seg, "PreSharedKey");
                        }
                        if (pass.isEmpty()) {
                            pass = xmlField(seg, "Wpa2Passphrase");
                        }
                        band = bandFromXml(seg);
                    }
                }
            }
        }
        if (ssid.isEmpty() && dump != null && !dump.isEmpty()) {
            // 新格式：SoftApConfiguration{ssid = "MyAP" ... passphrase = <non-empty> ...}
            // 旧格式：SoftApConfiguration{ssid="MyAP", band=3, passphrase="12345678"}
            Matcher m = Pattern.compile(
                    "SoftApConfiguration\\{[^}]*?(?<![A-Za-z])ssid\\s*=\\s*(\"[^\"]*\"|[^,\\s}]+)")
                    .matcher(dump);
            if (m.find()) {
                String v = unquote(unescapeXml(m.group(1).trim()));
                if (!v.isEmpty() && !v.equals("null")) {
                    ssid = v;
                    src = "dumpsys wifi";
                }
            }
            Matcher mp = Pattern.compile("(?i)passphrase\\s*=\\s*(\"[^\"]*\"|[^,\\s}]+)")
                    .matcher(dump);
            if (mp.find()) {
                String v = unquote(unescapeXml(mp.group(1).trim()));
                // 新版 toString 会把口令脱敏成 <non-empty> / <empty>
                if (!v.isEmpty() && !v.equals("null") && !v.startsWith("<")) {
                    pass = v;
                }
            }
            Matcher mb = Pattern.compile("(?i)\\bband\\s*=\\s*(-?\\d+)").matcher(dump);
            if (mb.find()) {
                band = bandFromXmlValue(mb.group(1).trim());
            } else {
                Matcher mc = Pattern.compile("(?i)\\bchannels\\s*=\\s*\\{([^}]*)\\}").matcher(dump);
                if (mc.find()) {
                    boolean b2 = false;
                    boolean b5 = false;
                    for (String kv : mc.group(1).split(",")) {
                        String k = kv.trim().split("=")[0].trim();
                        if (k.equals("1")) {
                            b2 = true;
                        } else if (k.equals("2")) {
                            b5 = true;
                        }
                    }
                    band = (b2 && b5) ? "any" : b2 ? "2" : b5 ? "5" : "";
                }
            }
        }
        String passState = passEnc ? "encrypted"
                : (pass.isEmpty() && !ssid.isEmpty() ? "open" : "");
        return new String[]{ssid, pass, band, src, passState};
    }

    static String tagValue(String seg, String key) {
        String needle = "<string name=\"" + key + "\">";
        int i = seg.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int s = i + needle.length();
        int e = seg.indexOf("</string>", s);
        return e < 0 ? null : seg.substring(s, e).trim();
    }

    static String xmlField(String seg, String key) {
        return decodeXmlValue(tagValue(seg, key));
    }

    /** XML 字段值：去实体/引号；纯文本直接用（AOSP 明文存储），仅当是 Base64 且解出非 ASCII 文本时才解码。 */
    static String decodeXmlValue(String v) {
        if (v == null) {
            return "";
        }
        String s = unquote(unescapeXml(v));
        if (s.isEmpty()) {
            return "";
        }
        if (looksBase64(s)) {
            String d = b64TextStrict(s);
            if (d != null && (hasNonAscii(d) || s.endsWith("="))) {
                return d;
            }
        }
        return s;
    }

    static String unescapeXml(String s) {
        String t = s.replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        return t;
    }

    static String unquote(String s) {
        String t = s == null ? "" : s.trim();
        if (t.length() >= 2) {
            char a = t.charAt(0);
            char b = t.charAt(t.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')) {
                t = t.substring(1, t.length() - 1).trim();
            }
        }
        return t;
    }

    static boolean looksBase64(String s) {
        if (s.length() < 8 || s.length() % 4 != 0) {
            return false;
        }
        return s.matches("[A-Za-z0-9+/]+={0,2}");
    }

    static boolean hasNonAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7F) {
                return true;
            }
        }
        return false;
    }

    /** 严格 UTF-8 Base64 解码为可读文本；非法或含控制字符返回 null。 */
    static String b64TextStrict(String v) {
        try {
            byte[] raw = Base64.getDecoder().decode(v.trim());
            if (raw.length == 0) {
                return null;
            }
            for (byte b : raw) {
                int u = b & 0xFF;
                if (u < 0x20 && u != '\t' && u != '\n') {
                    return null;
                }
            }
            java.nio.charset.CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return dec.decode(java.nio.ByteBuffer.wrap(raw)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    static String bandFromXml(String seg) {
        // Android 12+：<BandChannelMap> 内多个 <BandChannel>，Band 为 SoftApConfiguration：
        // 1=2.4G / 2=5G / 4=6G（与旧版 ApBand、Band 的编码不同，单独处理）
        int bm = seg.indexOf("<BandChannelMap>");
        if (bm >= 0) {
            int em = seg.indexOf("</BandChannelMap>", bm);
            String sub = em > 0 ? seg.substring(bm, em) : seg.substring(bm);
            boolean b2 = false;
            boolean b5 = false;
            boolean other = false;
            Matcher m = Pattern.compile("<int\\s+name=\"Band\"\\s+value=\"(-?\\d+)\"").matcher(sub);
            while (m.find()) {
                String v = m.group(1);
                if (v.equals("1")) {
                    b2 = true;
                } else if (v.equals("2")) {
                    b5 = true;
                } else {
                    other = true;
                }
            }
            if (b2 && b5) {
                return "any";
            }
            if (b2 && !other) {
                return "2";
            }
            if (b5 && !other) {
                return "5";
            }
            if (b2 || b5 || other) {
                return "any";
            }
        }
        for (String k : new String[]{"ApBand", "Band"}) {
            String needle = "<int name=\"" + k + "\" value=\"";
            int i = seg.indexOf(needle);
            if (i >= 0) {
                int s = i + needle.length();
                int e = seg.indexOf('"', s);
                if (e > s) {
                    String b = bandFromXmlValue(seg.substring(s, e).trim());
                    if (!b.isEmpty()) {
                        return b;
                    }
                }
            }
        }
        return "";
    }

    /** ApBand 位掩码 1=2.4G / 2=5G / 4=6G；旧 Band 0=2.4G、1=5G、-1=任意。 */
    static String bandFromXmlValue(String raw) {
        if (raw == null) {
            return "";
        }
        switch (raw.trim()) {
            case "1":
                return "2";
            case "2":
                return "5";
            case "3":
                return "any";
            case "5":
            case "7":
                return "any";
            case "0":
                return "2";
            case "-1":
                return "any";
            default:
                return "";
        }
    }

    /** Base64 解码为可读文本；非法或含控制字符返回 null。 */
    static String b64Text(String v) {
        try {
            byte[] raw = Base64.getDecoder().decode(v.trim());
            for (byte b : raw) {
                int u = b & 0xFF;
                if (u < 0x20 && u != '\t' && u != '\n') {
                    return null;
                }
            }
            return new String(raw, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** 生成 hotspot.conf 内容（与 hotspot_schedule.sh 的解析规则一致）。 */
    static String buildConf(String ssid, String pass, String band, String slots,
                            boolean dataEnable, boolean disableWifi, boolean forceOff) {
        StringBuilder c = new StringBuilder();
        c.append("# 由 热点管理中枢 App 面板生成\n");
        c.append("SSID=").append(clean(ssid)).append('\n');
        c.append("PASS=").append(clean(pass)).append('\n');
        c.append("BAND=").append(clean(band)).append('\n');
        c.append("SLOTS=").append(clean(slots)).append('\n');
        c.append("DATA_ENABLE=").append(dataEnable ? "1" : "0").append('\n');
        c.append("DISABLE_WIFI=").append(disableWifi ? "1" : "0").append('\n');
        c.append("FORCE_OFF=").append(forceOff ? "1" : "0").append('\n');
        return c.toString();
    }

    /** 从 hotspot.conf 文本中取单键值（去引号、去首尾空白）。 */
    static String confValue(String conf, String key) {
        if (conf == null || key == null || key.isEmpty()) {
            return "";
        }
        String[] lines = conf.split("\r?\n");
        for (String line : lines) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = line.substring(0, eq).trim();
            if (!k.equals(key)) {
                continue;
            }
            String v = line.substring(eq + 1).trim();
            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                v = v.substring(1, v.length() - 1);
            }
            return v;
        }
        return "";
    }

    // ---------------- 开启时段判断（与 hotspot_schedule.sh 的 slot_on 语义一致） ----------------

    /** "HH:MM"/"H:MM" → 当天分钟数；非法返回 -1。 */
    static int toMin(String t) {
        if (t == null) {
            return -1;
        }
        String s = t.trim();
        int c = s.indexOf(':');
        if (c <= 0 || c >= s.length() - 1) {
            return -1;
        }
        try {
            int h = Integer.parseInt(s.substring(0, c).trim());
            int m = Integer.parseInt(s.substring(c + 1).trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) {
                return -1;
            }
            return h * 60 + m;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 单个时段判定：左闭右开；起始>结束视为跨午夜；"HH:MM" 表示到点后保持开启；起止相同无效。 */
    static boolean slotOn(String slot, int nowMin) {
        if (slot == null || slot.trim().isEmpty() || nowMin < 0 || nowMin > 1439) {
            return false;
        }
        String s = slot.trim();
        int dash = s.indexOf('-');
        String start = dash >= 0 ? s.substring(0, dash).trim() : s;
        String end = dash >= 0 ? s.substring(dash + 1).trim() : "";
        int sm = toMin(start);
        if (sm < 0) {
            return false;
        }
        if (end.isEmpty()) {
            return nowMin >= sm;
        }
        int em = toMin(end);
        if (em < 0) {
            return false;
        }
        if (sm < em) {
            return nowMin >= sm && nowMin < em;
        }
        if (sm > em) {
            return nowMin >= sm || nowMin < em;
        }
        return false;
    }

    /** SLOTS 文本（逗号/空格分隔）任一有效时段包含给定分钟数；空文本返回 false。 */
    static boolean inSlots(String slots, int nowMin) {
        if (slots == null || slots.trim().isEmpty()) {
            return false;
        }
        String[] parts = slots.trim().split("[,\\s]+");
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            if (slotOn(p, nowMin)) {
                return true;
            }
        }
        return false;
    }

    /** 给定本地时间戳是否在开启时段内。 */
    static boolean inSlotsAt(String slots, long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        int min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        return inSlots(slots, min);
    }

    /**
     * 从 fromMs 起找下一个开启时段起点（本地时区，最迟次日）；无有效时段返回 -1。
     * 用于定时推送把落在时段外的触发时间挪到下一个时段开始。
     */
    static long nextSlotStart(String slots, long fromMs) {
        if (slots == null || slots.trim().isEmpty()) {
            return -1;
        }
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(fromMs);
        int dayMin = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        int sec = c.get(Calendar.SECOND);
        int milli = c.get(Calendar.MILLISECOND);
        long dayStart = fromMs - (dayMin * 60000L + sec * 1000L + milli);
        long best = -1;
        String[] parts = slots.trim().split("[,\\s]+");
        for (String p : parts) {
            if (p.isEmpty()) {
                continue;
            }
            int dash = p.indexOf('-');
            String start = dash >= 0 ? p.substring(0, dash) : p;
            int sm = toMin(start);
            if (sm < 0) {
                continue;
            }
            if (dash >= 0) {
                int em = toMin(p.substring(dash + 1));
                if (em == sm || em < 0) {
                    continue;
                }
            }
            long t0 = dayStart + sm * 60000L;
            long cand = t0 > fromMs ? t0 : t0 + 86400000L;
            if (best < 0 || cand < best) {
                best = cand;
            }
        }
        return best;
    }

    static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    static String clean(String s) {
        return s == null ? "" : s.replace("\r", "").replace("\n", "").trim();
    }

    static String brief(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        return t.length() > 300 ? t.substring(t.length() - 300) : t;
    }

    /** 截取开头 max 个字符，用于展示原始 USSD 返回。 */
    static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }

    // ---------------- 运营商 / 卡信息 ----------------

    /** MCC+MNC（如 46000）转运营商名称，未知返回空串。 */
    static String carrierFromMccMnc(String mccMnc) {
        if (mccMnc == null) {
            return "";
        }
        String s = mccMnc.replaceAll("[^0-9]", "");
        if (s.length() < 5 || !s.startsWith("460")) {
            return "";
        }
        String mnc = s.substring(3);
        if (mnc.length() > 2) {
            mnc = mnc.substring(0, 2);
        }
        if (mnc.equals("00") || mnc.equals("02") || mnc.equals("04")
                || mnc.equals("07") || mnc.equals("08")) {
            return "中国移动";
        }
        if (mnc.equals("01") || mnc.equals("06") || mnc.equals("09") || mnc.equals("10")) {
            return "中国联通";
        }
        if (mnc.equals("03") || mnc.equals("05") || mnc.equals("11") || mnc.equals("12")) {
            return "中国电信";
        }
        if (mnc.equals("15")) {
            return "中国广电";
        }
        return "";
    }

    /** 把系统返回的运营商名（可能英文）规范成中文名。 */
    static String carrierDisplay(String name, String mccMnc) {
        String m = carrierFromMccMnc(mccMnc);
        if (!m.isEmpty()) {
            return m;
        }
        String n = name == null ? "" : name.trim();
        String up = n.toUpperCase(Locale.ROOT);
        if (up.contains("MOBILE") || up.contains("CMCC")) {
            return "中国移动";
        }
        if (up.contains("UNICOM")) {
            return "中国联通";
        }
        if (up.contains("TELECOM") || up.contains("CTCC")) {
            return "中国电信";
        }
        if (up.contains("BROADNET") || up.contains("CBN")) {
            return "中国广电";
        }
        return n;
    }

    static String defaultBalanceCode(String carrier) {
        if (carrier != null) {
            if (carrier.contains("移动")) {
                return "*100#";
            }
            if (carrier.contains("联通")) {
                return "*10010#";
            }
            if (carrier.contains("电信")) {
                return "*10001#";
            }
            if (carrier.contains("广电")) {
                return "*10099#";
            }
        }
        return "*100#";
    }

    static String defaultDataCode(String carrier) {
        return defaultBalanceCode(carrier);
    }

    /** 清理 USSD 码：去空白、全角符号转半角。 */
    static String normalizeUssdCode(String c) {
        if (c == null) {
            return "";
        }
        return c.trim().replace(" ", "").replace("　", "")
                .replace("＃", "#").replace("＊", "*");
    }

    /** 粗校验 USSD 码（形如 *100#）。 */
    static boolean isUssdCode(String c) {
        return c != null && c.length() >= 3 && c.startsWith("*") && c.endsWith("#")
                && c.matches("[*#0-9]+");
    }

    /** 从 USSD 返回里提取话费余额（数字字符串），提取不到返回空串。 */
    static String parseBalance(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) {
            return "";
        }
        Pattern p1 = Pattern.compile("(?:余额|话费|结余|账户|可用)[^0-9]{0,16}(\\d+(?:\\.\\d+)?)\\s*元");
        Matcher m = p1.matcher(s);
        if (m.find()) {
            return m.group(1);
        }
        Pattern p2 = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*元");
        Matcher m2 = p2.matcher(s);
        while (m2.find()) {
            int st = Math.max(0, m2.start() - 18);
            String pre = s.substring(st, m2.start());
            if (pre.contains("余额") || pre.contains("话费") || pre.contains("结余")
                    || pre.contains("账户") || pre.contains("可用")) {
                return m2.group(1);
            }
        }
        return "";
    }

    /** 从 USSD 返回里提取剩余流量，返回如 "12.34 GB"，提取不到返回空串。 */
    static String parseDataRemain(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace('\n', ' ').replace('\r', ' ').trim();
        if (s.isEmpty()) {
            return "";
        }
        Pattern p1 = Pattern.compile(
                "(?:剩余|可用|还剩|结余|余量|未用|余下)[^0-9]{0,20}(\\d+(?:\\.\\d+)?)\\s*(TB|GB|MB|KB|T|G|M)(?![A-Za-z])",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p1.matcher(s);
        if (m.find()) {
            return m.group(1) + " " + normUnit(m.group(2));
        }
        Pattern p2 = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(TB|GB|MB|KB)(?![A-Za-z])",
                Pattern.CASE_INSENSITIVE);
        Matcher m2 = p2.matcher(s);
        if (m2.find()) {
            return m2.group(1) + " " + normUnit(m2.group(2));
        }
        return "";
    }

    static String normUnit(String u) {
        String x = u == null ? "" : u.toUpperCase(Locale.ROOT);
        if (x.equals("T")) {
            return "TB";
        }
        if (x.equals("G")) {
            return "GB";
        }
        if (x.equals("M")) {
            return "MB";
        }
        return x;
    }

    static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double d = bytes / 1024.0;
        if (d < 1024) {
            return String.format(Locale.ROOT, "%.1f KB", d);
        }
        d /= 1024.0;
        if (d < 1024) {
            return String.format(Locale.ROOT, "%.2f MB", d);
        }
        d /= 1024.0;
        if (d < 1024) {
            return String.format(Locale.ROOT, "%.2f GB", d);
        }
        d /= 1024.0;
        return String.format(Locale.ROOT, "%.2f TB", d);
    }

    // ---------------- 流量换算与推送文案 ----------------

    /** 解析流量文本（如 "55.29 GB" / "1.2G" / "500 MB" / "100 B"）为字节数，失败返回 -1。 */
    static long parseBytes(String text) {
        if (text == null) {
            return -1;
        }
        String t = text.trim().toUpperCase(Locale.ROOT);
        if (t.isEmpty()) {
            return -1;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|KB|B|T|G|M|K)$").matcher(t);
        if (!m.matches()) {
            return -1;
        }
        double v;
        try {
            v = Double.parseDouble(m.group(1));
        } catch (Exception e) {
            return -1;
        }
        String u = m.group(2);
        double mul;
        if (u.equals("TB") || u.equals("T")) {
            mul = 1024.0 * 1024 * 1024 * 1024;
        } else if (u.equals("GB") || u.equals("G")) {
            mul = 1024.0 * 1024 * 1024;
        } else if (u.equals("MB") || u.equals("M")) {
            mul = 1024.0 * 1024;
        } else if (u.equals("KB") || u.equals("K")) {
            mul = 1024.0;
        } else {
            mul = 1.0;
        }
        return Math.round(v * mul);
    }

    /** 已用流量 = 套餐总量 − 剩余流量；任一缺失或非法返回 -1，结果小于 0 按 0 处理。 */
    static long usedBytes(long totalBytes, String remaining) {
        if (totalBytes <= 0) {
            return -1;
        }
        long rem = parseBytes(remaining);
        if (rem < 0) {
            return -1;
        }
        long used = totalBytes - rem;
        return used < 0 ? 0 : used;
    }

    /** 推送用的紧凑流量文本："55.29 GB" → "55.29G"，"512 B" → "512B"。 */
    static String pushTraffic(String text) {
        if (text == null) {
            return "";
        }
        String t = text.replaceAll("\\s+", "");
        if (t.length() > 1 && t.endsWith("B")) {
            char c = t.charAt(t.length() - 2);
            if (c == 'K' || c == 'M' || c == 'G' || c == 'T') {
                t = t.substring(0, t.length() - 1);
            }
        }
        return t;
    }

    /** 推送里的热点状态：已开启 → 启用，未开启 → 关闭，其他 → 未知。 */
    static String pushHotLabel(String hs) {
        if ("已开启".equals(hs) || "on".equals(hs)) {
            return "启用";
        }
        if ("未开启".equals(hs) || "off".equals(hs)) {
            return "关闭";
        }
        return "未知";
    }

    /**
     * 生成单行推送正文：时间 + 运营商（紧跟剩余流量，无空格）+ 其余项空格分隔。
     * 例：12-25-15:00 中国联通剩余流量：55.29G 热点：启用
     */
    static String buildPushLine(String timeText, String carrier, String data, List<String> extras) {
        StringBuilder sb = new StringBuilder(timeText == null ? "" : timeText);
        boolean hasCarrier = carrier != null && !carrier.isEmpty();
        if (hasCarrier) {
            sb.append(' ').append(carrier);
        }
        if (data != null && !data.isEmpty()) {
            if (!hasCarrier) {
                sb.append(' ');
            }
            sb.append("剩余流量：").append(data);
        }
        if (extras != null) {
            for (String x : extras) {
                if (x != null && !x.isEmpty()) {
                    sb.append(' ').append(x);
                }
            }
        }
        return sb.toString();
    }

    /** 生成钉钉推送正文；keyword 非空且正文未包含时自动加在最前面。 */
    static String buildPushContent(String line, String keyword) {
        String content = line == null ? "" : line;
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty() && !content.contains(kw)) {
            content = kw + "\n" + content;
        }
        return content;
    }

    /** 钉钉自定义机器人加签：HmacSHA256(secret, timestamp + "\n" + secret) → Base64 → urlEncode。 */
    static String dingTalkSign(long timestamp, String secret) {
        try {
            String stringToSign = timestamp + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            String b64 = Base64.getEncoder().encodeToString(signData);
            return URLEncoder.encode(b64, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /** 按是否配置加签拼出最终 Webhook URL。 */
    static String buildDingTalkUrl(String webhook, String secret, long timestamp) {
        if (webhook == null) {
            return "";
        }
        String u = webhook.trim();
        String sec = secret == null ? "" : secret.trim();
        if (sec.isEmpty()) {
            return u;
        }
        String sign = dingTalkSign(timestamp, sec);
        return u + (u.contains("?") ? "&" : "?") + "timestamp=" + timestamp + "&sign=" + sign;
    }

    /** 钉钉 text 消息 JSON。 */
    static String buildDingTalkBody(String content) {
        String c = content == null ? "" : content;
        return "{\"msgtype\":\"text\",\"text\":{\"content\":" + jsonStr(c) + "}}";
    }

    static String jsonStr(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
