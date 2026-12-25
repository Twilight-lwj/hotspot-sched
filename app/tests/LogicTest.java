package com.hotspot.sched;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Map;

/** JVM 单测：Logic 纯逻辑（无 android 依赖）。可选参数：输出两份 conf 给集成测试。 */
public class LogicTest {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, String want, String got) {
        if (want == null ? got == null : want.equals(got)) {
            pass++;
            System.out.println("ok   " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name + " (期望 [" + want + "], 实际 [" + got + "])");
        }
    }

    private static void eqL(String name, long want, long got) {
        eq(name, String.valueOf(want), String.valueOf(got));
    }

    private static void chk(String name, boolean ok) {
        eq(name, "true", String.valueOf(ok));
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    /** 本地时区构造时间戳（秒/毫秒为 0）。 */
    private static long timeAt(int y, int mon, int d, int h, int min) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(y, mon - 1, d, h, min, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static void writeStub(java.nio.file.Path p, String content) throws Exception {
        Files.write(p, content.getBytes(StandardCharsets.UTF_8));
        p.toFile().setExecutable(true);
    }

    private static String runDetect(String cmdOut, String dumpOut) {
        try {
            java.nio.file.Path dir = Files.createTempDirectory("hsdetect");
            java.nio.file.Path bin = dir.resolve("bin");
            Files.createDirectories(bin);
            writeStub(bin.resolve("cmd"), "#!/bin/sh\nif [ \"$1 $2\" = \"wifi status\" ]; then\n"
                    + "printf '%s' '" + cmdOut.replace("'", "'\\''") + "'\nfi\n");
            writeStub(bin.resolve("dumpsys"), "#!/bin/sh\nprintf '%s' '"
                    + dumpOut.replace("'", "'\\''") + "'\n");
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", Logic.DETECT_SH);
            pb.environment().put("PATH", bin + ":/usr/bin:/bin");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor();
            return Logic.hotStateOf(out);
        } catch (Exception e) {
            return "ERR " + e;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> sec = Logic.sections(
                "@@ID\nuid=0(root)\n@@TIME\n09:41\n@@NET\ntype=NR\nop=中国广电\ndata=1\n@@END\n");
        eq("sections ID", "uid=0(root)", Logic.val(sec, "ID"));
        eq("sections TIME", "09:41", Logic.val(sec, "TIME"));
        eq("sections 缺失为空", "", Logic.val(sec, "NOPE"));
        eq("sections 空输入", "0", String.valueOf(Logic.sections(null).size()));
        eq("kv type", "NR", Logic.kv(Logic.val(sec, "NET"), "type"));
        eq("kv op 中文", "中国广电", Logic.kv(Logic.val(sec, "NET"), "op"));

        eq("热点 on: SoftAp is started", "on", Logic.detectHotspot("SoftAp is started", ""));
        eq("热点 off: SoftAp is stopped", "off", Logic.detectHotspot("SoftAp is stopped", ""));
        eq("热点 on: state enabled", "on", Logic.detectHotspot("SoftAp state: ENABLED", ""));
        eq("热点 off: not started", "off", Logic.detectHotspot("SoftAp is not started", ""));
        eq("热点 unknown", "unknown", Logic.detectHotspot("Wi-Fi is enabled", ""));
        eq("热点 dumpsys on", "on", Logic.detectHotspot("", "mSoftApState=ENABLED"));
        eq("热点 dumpsys off", "off", Logic.detectHotspot("", "SoftAp DISABLED"));
        eq("热点 dumpsys 兜底 unknown", "unknown", Logic.detectHotspot("", "abc"));

        String[] a = Logic.parseSystemHotspot("ssid=MyAP\npassphrase=12345678\nband=2\n", "");
        eq("softap.conf ssid", "MyAP", a[0]);
        eq("softap.conf pass", "12345678", a[1]);
        eq("softap.conf band", "2", a[2]);
        eq("softap.conf src", "softap.conf", a[3]);

        // Android 11+：/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml，SoftAp 段明文存储
        String xmlAosp = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                + "<WifiConfigStoreData>\n<int name=\"Version\" value=\"3\" />\n<SoftAp>\n"
                + "<string name=\"SSID\">HOTSPOT_SSID</string>\n<int name=\"ApBand\" value=\"1\" />\n"
                + "<int name=\"Channel\" value=\"0\" />\n<boolean name=\"HiddenSSID\" value=\"false\" />\n"
                + "<int name=\"SecurityType\" value=\"1\" />\n<string name=\"Passphrase\">blahblahblah</string>\n"
                + "</SoftAp>\n</WifiConfigStoreData>";
        String[] b = Logic.parseSystemHotspot("", xmlAosp);
        eq("xml 明文 ssid", "HOTSPOT_SSID", b[0]);
        eq("xml 明文 Passphrase", "blahblahblah", b[1]);
        eq("xml ApBand 1 -> 2.4G", "2", b[2]);
        eq("xml src", "WifiConfigStore.xml", b[3]);

        String xmlQuoted = "<SoftAp><string name=\"SSID\">&quot;测试热点&quot;</string>"
                + "<string name=\"Passphrase\">&quot;abc12345&quot;</string>"
                + "<int name=\"ApBand\" value=\"3\" /></SoftAp>";
        String[] bq = Logic.parseSystemHotspot("", xmlQuoted);
        eq("xml 实体引号 ssid", "测试热点", bq[0]);
        eq("xml 实体引号 pass", "abc12345", bq[1]);
        eq("xml ApBand 3 -> any", "any", bq[2]);

        String xmlB64 = "<SoftAp><string name=\"SSID\">" + b64("测试热点")
                + "</string><string name=\"Wpa2Passphrase\">" + b64("passpass")
                + "</string><int name=\"ApBand\" value=\"2\" /></SoftAp>";
        String[] bb = Logic.parseSystemHotspot("", xmlB64);
        eq("xml Base64 中文 ssid", "测试热点", bb[0]);
        eq("xml Wpa2Passphrase 键", "passpass", bb[1]);
        eq("xml ApBand 2 -> 5G", "5", bb[2]);

        String xmlMulti = "##/data/misc/wifi/WifiConfigStore.xml\n<SoftAp></SoftAp>\n"
                + "##/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml\n" + xmlAosp;
        String[] bm = Logic.parseSystemHotspot("", xmlMulti);
        eq("多文件拼接取有效段", "HOTSPOT_SSID", bm[0]);

        String[] dd = Logic.parseSystemHotspot("", "", "SoftApConfiguration{ssid=\"MyAP\", band=3, passphrase=\"12345678\", hidden=false}");
        eq("dumpsys 兜底 ssid", "MyAP", dd[0]);
        eq("dumpsys 兜底 pass", "12345678", dd[1]);
        eq("dumpsys 兜底 band", "any", dd[2]);
        eq("dumpsys 兜底 src", "dumpsys wifi", dd[3]);

        String[] d = Logic.parseSystemHotspot("", "<SoftAp><string name=\"SSID\">@@非法@@</string></SoftAp>");
        eq("xml 非法 base64 原样保留", "@@非法@@", d[0]);
        String[] d2 = Logic.parseSystemHotspot("", "<SoftAp></SoftAp>");
        eq("xml 空段忽略", "", d2[0] + d2[1] + d2[2] + d2[3]);
        String[] e = Logic.parseSystemHotspot("", "");
        eq("无配置为空", "", e[0] + e[1] + e[2] + e[3]);

        String conf = Logic.buildConf("MyAP", "12345678", "5", "08:00-12:00, 20:00", true, false, true);
        chk("conf SSID 行", conf.contains("SSID=MyAP\n"));
        chk("conf SLOTS 行", conf.contains("SLOTS=08:00-12:00, 20:00\n"));
        chk("conf DATA_ENABLE", conf.contains("DATA_ENABLE=1\n"));
        chk("conf DISABLE_WIFI", conf.contains("DISABLE_WIFI=0\n"));
        chk("conf FORCE_OFF", conf.contains("FORCE_OFF=1\n"));
        chk("conf 清理换行", Logic.buildConf("A\nB", "", "", "08:00", true, true, false).contains("SSID=AB\n"));

        eq("q 转义单引号", "'a'\\''b'", Logic.q("a'b"));
        eq("clean 去换行", "AB", Logic.clean("A\r\nB"));
        eq("brief 截断 300", "300",
                String.valueOf(Logic.brief(new String(new char[500]).replace('\0', 'x')).length()));

        // ---- 卡信息 / USSD 解析 ----
        eq("mccmnc 46000 移动", "中国移动", Logic.carrierFromMccMnc("46000"));
        eq("mccmnc 46002 移动", "中国移动", Logic.carrierFromMccMnc("46002"));
        eq("mccmnc 46001 联通", "中国联通", Logic.carrierFromMccMnc("46001"));
        eq("mccmnc 46011 电信", "中国电信", Logic.carrierFromMccMnc("46011"));
        eq("mccmnc 46015 广电", "中国广电", Logic.carrierFromMccMnc("46015"));
        eq("mccmnc 未知", "", Logic.carrierFromMccMnc("46099"));
        eq("mccmnc 空", "", Logic.carrierFromMccMnc(""));
        eq("carrierDisplay 英文移动", "中国移动", Logic.carrierDisplay("CHINA MOBILE", ""));
        eq("carrierDisplay 英文联通", "中国联通", Logic.carrierDisplay("CHINA UNICOM", ""));
        eq("carrierDisplay 英文电信", "中国电信", Logic.carrierDisplay("CHINA TELECOM", ""));
        eq("carrierDisplay 中文保留", "中国广电", Logic.carrierDisplay("中国广电", ""));
        eq("carrierDisplay mccmnc 优先", "中国电信", Logic.carrierDisplay("FOO", "46011"));

        eq("默认话费码 移动", "*100#", Logic.defaultBalanceCode("中国移动"));
        eq("默认话费码 联通", "*10010#", Logic.defaultBalanceCode("中国联通"));
        eq("默认话费码 电信", "*10001#", Logic.defaultBalanceCode("中国电信"));
        eq("默认话费码 广电", "*10099#", Logic.defaultBalanceCode("中国广电"));
        eq("默认话费码 未知", "*100#", Logic.defaultBalanceCode(""));
        eq("normalizeUssdCode 去空格", "*100#", Logic.normalizeUssdCode(" * 100 # "));
        eq("normalizeUssdCode 全角", "*100#", Logic.normalizeUssdCode("＊100＃"));
        chk("isUssdCode 合法", Logic.isUssdCode("*100#"));
        chk("isUssdCode 非法无井号", !Logic.isUssdCode("*100"));
        chk("isUssdCode 非法字母", !Logic.isUssdCode("*1a0#"));
        chk("isUssdCode 非法空", !Logic.isUssdCode(""));

        eq("parseBalance 标准", "23.45", Logic.parseBalance("您当前话费余额为23.45元，感谢使用"));
        eq("parseBalance 账户", "100", Logic.parseBalance("截至今日，您的账户余额为100元"));
        eq("parseBalance 可用冒号", "5.5", Logic.parseBalance("可用余额：5.5元"));
        eq("parseBalance 无关元", "", Logic.parseBalance("本月消费12.00元"));
        eq("parseBalance 空", "", Logic.parseBalance(""));
        eq("parseBalance 换行", "9.9", Logic.parseBalance("话费\n余额 9.9 元"));

        eq("parseDataRemain 通用", "12.34 GB", Logic.parseDataRemain("您本月剩余国内通用流量12.34GB，请留意使用"));
        eq("parseDataRemain M 补全", "500 MB", Logic.parseDataRemain("剩余流量 500M"));
        eq("parseDataRemain 首个剩余", "1.5 GB", Logic.parseDataRemain("通用流量剩余1.5G，定向流量剩余3GB"));
        eq("parseDataRemain 仅已用兜底", "1.2 GB", Logic.parseDataRemain("本月已用流量1.2GB"));
        eq("parseDataRemain 空", "", Logic.parseDataRemain(""));
        eq("parseDataRemain 无单位", "", Logic.parseDataRemain("暂无流量信息"));

        eq("formatBytes 0", "0 B", Logic.formatBytes(0));
        eq("formatBytes 1KB", "1.0 KB", Logic.formatBytes(1024));
        eq("formatBytes 1MB", "1.00 MB", Logic.formatBytes(1024L * 1024));
        eq("formatBytes 1GB", "1.00 GB", Logic.formatBytes(1024L * 1024 * 1024));
        eq("formatBytes 负数", "", Logic.formatBytes(-1));
        eq("clip 截断", "abcde…", Logic.clip("abcde\nfghij", 5));
        eq("clip 压空白", "a b", Logic.clip(" a\n\tb ", 10));

        // ---- 流量换算：已用 = 总量 − 剩余 ----
        eqL("parseBytes GB", 55L * 1024 * 1024 * 1024, Logic.parseBytes("55 GB"));
        eqL("parseBytes 小数GB", 59324235776L, Logic.parseBytes("55.25 GB"));
        eqL("parseBytes 紧凑G", 1024L * 1024 * 1024, Logic.parseBytes("1G"));
        eqL("parseBytes MB", 512L * 1024 * 1024, Logic.parseBytes("512 MB"));
        eqL("parseBytes B", 100L, Logic.parseBytes("100 B"));
        eqL("parseBytes 非法", -1L, Logic.parseBytes("未查询"));
        eqL("parseBytes 空", -1L, Logic.parseBytes(""));
        eqL("usedBytes 总量减剩余", 4L * 1024 * 1024 * 1024, Logic.usedBytes(60L * 1024 * 1024 * 1024, "56 GB"));
        eqL("usedBytes 剩余大于总量归零", 0L, Logic.usedBytes(1024L * 1024 * 1024, "2 GB"));
        eqL("usedBytes 缺总量", -1L, Logic.usedBytes(-1, "56 GB"));
        eqL("usedBytes 缺剩余", -1L, Logic.usedBytes(60L * 1024 * 1024 * 1024, ""));
        eqL("usedBytes 剩余非法", -1L, Logic.usedBytes(60L * 1024 * 1024 * 1024, "未知"));
        eq("pushTraffic GB", "55.29G", Logic.pushTraffic("55.29 GB"));
        eq("pushTraffic 已紧凑", "23.45G", Logic.pushTraffic("23.45GB"));
        eq("pushTraffic MB", "1.0M", Logic.pushTraffic("1.0 MB"));
        eq("pushTraffic B", "512B", Logic.pushTraffic("512 B"));
        eq("pushHotLabel 开启", "启用", Logic.pushHotLabel("已开启"));
        eq("pushHotLabel 关闭", "关闭", Logic.pushHotLabel("未开启"));
        eq("pushHotLabel 未知", "未知", Logic.pushHotLabel("未知"));

        // ---- 钉钉推送（单行紧凑格式） ----
        java.util.List<String> extras = new java.util.ArrayList<>();
        extras.add("热点：启用");
        eq("pushLine 示例", "12-25-15:00 中国联通剩余流量：55.29G 热点：启用",
                Logic.buildPushLine("12-25-15:00", "中国联通", "55.29G", extras));
        eq("pushLine 关闭", "12-25-15:00 中国联通剩余流量：55.29G 热点：关闭",
                Logic.buildPushLine("12-25-15:00", "中国联通", "55.29G",
                        java.util.Collections.singletonList("热点：关闭")));
        eq("pushLine 无运营商", "12-25-15:00 剩余流量：55.29G 热点：启用",
                Logic.buildPushLine("12-25-15:00", null, "55.29G", extras));
        eq("pushLine 无流量", "12-25-15:00 中国联通 热点：启用",
                Logic.buildPushLine("12-25-15:00", "中国联通", null, extras));
        eq("pushLine 流量加附加项", "12-25-15:00 中国联通剩余流量：55.29G 话费：23.50元 已用：4.71G 热点：启用",
                Logic.buildPushLine("12-25-15:00", "中国联通", "55.29G",
                        java.util.Arrays.asList("话费：23.50元", "已用：4.71G", "热点：启用")));
        // 带话费/已用时不带剩余流量：验证空格分隔
        eq("pushLine 仅附加项", "12-25-15:00 中国联通 话费：23.50元 已用：4.71G 热点：启用",
                Logic.buildPushLine("12-25-15:00", "中国联通", null,
                        java.util.Arrays.asList("话费：23.50元", "已用：4.71G", "热点：启用")));
        eq("pushContent 基本", "12-25-15:00 中国联通剩余流量：55.29G 热点：启用",
                Logic.buildPushContent("12-25-15:00 中国联通剩余流量：55.29G 热点：启用", ""));
        eq("pushContent 加关键词", "流量提醒\n12-25-15:00 中国联通剩余流量：55.29G 热点：启用",
                Logic.buildPushContent("12-25-15:00 中国联通剩余流量：55.29G 热点：启用", "流量提醒"));
        eq("pushContent 关键词已含不重复", "12-25-15:00 中国联通剩余流量：55.29G 热点：启用",
                Logic.buildPushContent("12-25-15:00 中国联通剩余流量：55.29G 热点：启用", "热点"));
        eq("dingTalkSign 测试向量", "hmPWwU%2B7lVdm3ZZz0r9tSfx0L4Q26jWOZr9%2BGs6EZQM%3D",
                Logic.dingTalkSign(1577262236757L, "this is secret"));
        eq("dingTalkUrl 无加签", "https://oapi.dingtalk.com/robot/send?access_token=abc",
                Logic.buildDingTalkUrl("https://oapi.dingtalk.com/robot/send?access_token=abc", "", 123L));
        eq("dingTalkUrl 加签",
                "https://oapi.dingtalk.com/robot/send?access_token=abc&timestamp=1577262236757"
                        + "&sign=hmPWwU%2B7lVdm3ZZz0r9tSfx0L4Q26jWOZr9%2BGs6EZQM%3D",
                Logic.buildDingTalkUrl("https://oapi.dingtalk.com/robot/send?access_token=abc",
                        "this is secret", 1577262236757L));
        eq("dingTalkUrl 无问号补问号", "https://x/y?timestamp=1&sign=" + Logic.dingTalkSign(1L, "s"),
                Logic.buildDingTalkUrl("https://x/y", "s", 1L));
        eq("dingTalkBody 转义", "{\"msgtype\":\"text\",\"text\":{\"content\":\"a\\\"b\\nc\"}}",
                Logic.buildDingTalkBody("a\"b\nc"));

        // 开启时段判断（与 hotspot_schedule.sh 的 slot_on 语义一致）
        chk("slotOn 区间起点含", Logic.slotOn("08:00-12:00", 8 * 60));
        chk("slotOn 区间终点不含", !Logic.slotOn("08:00-12:00", 12 * 60));
        chk("slotOn 区间末分钟含", Logic.slotOn("08:00-12:00", 12 * 60 - 1));
        chk("slotOn 区间前不含", !Logic.slotOn("08:00-12:00", 8 * 60 - 1));
        chk("slotOn 跨午夜晚含", Logic.slotOn("22:30-07:00", 23 * 60));
        chk("slotOn 跨午夜早含", Logic.slotOn("22:30-07:00", 30));
        chk("slotOn 跨午夜终点不含", !Logic.slotOn("22:30-07:00", 7 * 60));
        chk("slotOn 跨午夜白天不含", !Logic.slotOn("22:30-07:00", 12 * 60));
        chk("slotOn 仅开型到点含", Logic.slotOn("20:00", 20 * 60));
        chk("slotOn 仅开型到点后含", Logic.slotOn("20:00", 23 * 60 + 59));
        chk("slotOn 仅开型到点前不含", !Logic.slotOn("20:00", 19 * 60 + 59));
        chk("slotOn 起止相同无效", !Logic.slotOn("08:00-08:00", 8 * 60));
        chk("slotOn 非法时段", !Logic.slotOn("25:00-26:00", 600) && !Logic.slotOn("", 600)
                && !Logic.slotOn("abc", 600) && !Logic.slotOn("08:00-12:00", -1)
                && !Logic.slotOn("08:00-12:00", 1440));
        chk("slotOn 边界 00:00 含 / 23:59 不含", Logic.slotOn("00:00-23:59", 0)
                && Logic.slotOn("00:00-23:59", 1438)
                && !Logic.slotOn("00:00-23:59", 1439));
        chk("inSlots 多时段", Logic.inSlots("08:00-12:00, 22:30-07:00", 22 * 60 + 30)
                && Logic.inSlots("08:00-12:00, 22:30-07:00", 9 * 60 + 30)
                && !Logic.inSlots("08:00-12:00, 22:30-07:00", 15 * 60));
        chk("inSlots 空文本", !Logic.inSlots("", 600) && !Logic.inSlots(null, 600));
        chk("inSlots 空格分隔", Logic.inSlots("08:00-12:00 20:00", 20 * 60));
        chk("inSlotsAt 与分钟一致", Logic.inSlotsAt("08:00-12:00", timeAt(2026, 12, 24, 9, 15))
                && !Logic.inSlotsAt("08:00-12:00", timeAt(2026, 12, 24, 12, 0)));

        // nextSlotStart：本地时区固定时间
        long t0750 = timeAt(2026, 12, 24, 7, 50);
        long t0800 = timeAt(2026, 12, 24, 8, 0);
        long tNext0800 = timeAt(2026, 12, 25, 8, 0);
        long t1300 = timeAt(2026, 12, 24, 13, 0);
        long t2230 = timeAt(2026, 12, 24, 22, 30);
        long tNext2230 = timeAt(2026, 12, 25, 22, 30);
        long t0600 = timeAt(2026, 12, 24, 6, 0);
        eq("nextSlotStart 时段前→当天起点", String.valueOf(t0800),
                String.valueOf(Logic.nextSlotStart("08:00-12:00", t0750)));
        eq("nextSlotStart 时段后→次日起点", String.valueOf(tNext0800),
                String.valueOf(Logic.nextSlotStart("08:00-12:00", t1300)));
        eq("nextSlotStart 跨午夜当天起点", String.valueOf(t2230),
                String.valueOf(Logic.nextSlotStart("22:30-07:00", t0600)));
        eq("nextSlotStart 跨午夜次日起点", String.valueOf(tNext2230),
                String.valueOf(Logic.nextSlotStart("22:30-07:00", timeAt(2026, 12, 24, 22, 31))));
        eq("nextSlotStart 无有效时段", "-1", String.valueOf(Logic.nextSlotStart("", t0750)));
        eq("nextSlotStart 无效时段跳过", "-1", String.valueOf(Logic.nextSlotStart("08:00-08:00, bad", t0750)));

        // conf 文本取值
        eq("confValue SLOTS", "08:00-12:00, 22:30-07:00",
                Logic.confValue("SSID=AP\nSLOTS=08:00-12:00, 22:30-07:00\nBAND=5\n", "SLOTS"));
        eq("confValue 去引号", "My AP", Logic.confValue("SSID=\"My AP\"\n", "SSID"));
        eq("confValue 缺失与 null", "",
                Logic.confValue("SSID=AP\n", "SLOTS") + Logic.confValue(null, "SLOTS"));

        // ---- 热点状态：SoftApManager dump ----
        eq("检测 SoftApManager Started", "on",
                Logic.detectHotspot("Wi-Fi is enabled",
                        "Dump of SoftApManager id=1\ncurrent StateMachine mode: StartedState\nmIfaceIsUp: true"));
        eq("检测 SoftApManager Idle", "off",
                Logic.detectHotspot("", "Dump of SoftApManager id=1\ncurrent StateMachine mode: IdleState\nmIfaceIsUp: false"));
        eq("检测 SoftApManager 无状态看 iface", "off",
                Logic.detectHotspot("", "Dump of SoftApManager id=1\nmIfaceIsUp: false"));
        eq("检测 WifiService 无热点段 = off", "off",
                Logic.detectHotspot("Wi-Fi is enabled", "WifiService:\nmWifiStateMachine=..."));
        eq("hotStateOf 取最后一行", "on", Logic.hotStateOf("banner\non\n"));
        eq("hotStateOf null", "unknown", Logic.hotStateOf(null));
        eq("hotStateOf unknown 原样", "unknown", Logic.hotStateOf("unknown\n"));
        eq("hotStateOf 非标准行未知", "unknown", Logic.hotStateOf("x\ny"));

        // ---- 系统热点 XML：Android 13+ WifiSsid / BandChannelMap / 加密段 ----
        String xml13 = "<SoftAp>\n<string name=\"WifiSsid\">\"我的热点\"</string>\n"
                + "<int name=\"SecurityType\" value=\"1\" />\n"
                + "<string name=\"Passphrase\">abc12345</string>\n"
                + "<BandChannelMap><BandChannel><int name=\"Band\" value=\"2\" />"
                + "<int name=\"Channel\" value=\"36\" /></BandChannel></BandChannelMap>\n</SoftAp>";
        String[] x13 = Logic.parseSystemHotspot("", xml13);
        eq("Android13 WifiSsid ssid", "我的热点", x13[0]);
        eq("Android13 Passphrase", "abc12345", x13[1]);
        eq("Android13 BandChannelMap 5G", "5", x13[2]);
        eq("Android13 src", "WifiConfigStore.xml", x13[3]);

        String xmlDual = "<SoftAp><string name=\"WifiSsid\">\"AP\"</string>"
                + "<BandChannelMap><BandChannel><int name=\"Band\" value=\"1\" /><int name=\"Channel\" value=\"6\" /></BandChannel>"
                + "<BandChannel><int name=\"Band\" value=\"2\" /><int name=\"Channel\" value=\"36\" /></BandChannel></BandChannelMap></SoftAp>";
        String[] xd = Logic.parseSystemHotspot("", xmlDual);
        eq("Android13 双频 BandChannelMap -> any", "any", xd[2]);

        String xmlEnc = "<SoftAp><string name=\"WifiSsid\">\"AP\"</string>"
                + "<Passphrase><byte-array name=\"EncryptedData\">AAAA</byte-array>"
                + "<byte-array name=\"IV\">BBBB</byte-array></Passphrase></SoftAp>";
        String[] xe = Logic.parseSystemHotspot("", xmlEnc);
        eq("加密段 ssid", "AP", xe[0]);
        eq("加密段 pass 为空", "", xe[1]);
        eq("加密段 passState=encrypted", "encrypted", xe[4]);

        String[] xo = Logic.parseSystemHotspot("", "<SoftAp><string name=\"WifiSsid\">\"AP\"</string></SoftAp>");
        eq("无密码标记 open", "open", xo[4]);

        String xmlLegacy = "<WiFiApConfig><string name=\"SSID\">OldAP</string>"
                + "<string name=\"PreSharedKey\">12345678</string></WiFiApConfig>";
        String[] xl = Logic.parseSystemHotspot("", xmlLegacy);
        eq("旧 WifiApConfigStore ssid", "OldAP", xl[0]);
        eq("旧 WifiApConfigStore pass", "12345678", xl[1]);
        eq("旧 WifiApConfigStore src", "WifiApConfigStore.xml", xl[3]);

        // 新版 dumpsys toString（口令被脱敏）；旧版仍可读
        String[] dn = Logic.parseSystemHotspot("", "",
                "mCurrentSoftApConfiguration: SoftApConfiguration{ssid = \"NewAP\" \n bssid = 02:00:00\n Passphrase = <non-empty>\n Channels = {1=6, 2=36}}");
        eq("新 dumpsys ssid", "NewAP", dn[0]);
        eq("新 dumpsys 脱敏 pass 为空", "", dn[1]);
        eq("新 dumpsys Channels 双频 any", "any", dn[2]);
        eq("新 dumpsys src", "dumpsys wifi", dn[3]);

        // DETECT_SH 真跑 sh（假 cmd / dumpsys）
        eq("DETECT_SH status on", "on", runDetect("SoftAp is started", ""));
        eq("DETECT_SH SoftApManager Started", "on", runDetect("Wi-Fi is enabled",
                "Dump of SoftApManager id=1\ncurrent StateMachine mode: StartedState\nmIfaceIsUp: true\n"));
        eq("DETECT_SH SoftApManager Idle", "off", runDetect("Wi-Fi is enabled",
                "Dump of SoftApManager id=1\ncurrent StateMachine mode: IdleState\nmIfaceIsUp: false\n"));
        eq("DETECT_SH 无热点段=off", "off", runDetect("Wi-Fi is enabled",
                "WifiService:\nmy State:\n"));
        eq("DETECT_SH 双空=unknown", "unknown", runDetect("Wi-Fi is enabled", ""));

        if (args.length > 0) {
            Files.write(Paths.get(args[0]), Logic.buildConf("IT-AP", "12345678", "",
                    "08:00-12:00, 22:30-07:00", true, true, false)
                    .getBytes(StandardCharsets.UTF_8));
        }
        if (args.length > 1) {
            Files.write(Paths.get(args[1]), Logic.buildConf("My AP=1", "12345678", "5",
                    "08:00-12:00, 20:00", true, true, false)
                    .getBytes(StandardCharsets.UTF_8));
        }

        System.out.println("\nLogicTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
