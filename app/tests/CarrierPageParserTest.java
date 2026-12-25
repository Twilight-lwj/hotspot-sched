package com.hotspot.sched;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** CarrierPageParser（运营商 App 余量查询页解析）本机 JVM 单测。 */
public final class CarrierPageParserTest {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (ok) {
            pass++;
            System.out.println("ok   " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name + " (期望 " + want + ", 实际 " + got + ")");
        }
    }

    private static List<String> page(String... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    private static long gb(double v) {
        return Math.round(v * 1024.0 * 1024.0 * 1024.0);
    }

    public static void main(String[] args) {
        // 包名 / 运营商映射
        check("移动包名映射", "中国移动", CarrierPageParser.carrierForPackage(CarrierPageParser.PKG_MOBILE));
        check("联通包名映射", "中国联通", CarrierPageParser.carrierForPackage(CarrierPageParser.PKG_UNICOM));
        check("电信包名映射", "中国电信", CarrierPageParser.carrierForPackage(CarrierPageParser.PKG_TELECOM));
        check("未知包名", "", CarrierPageParser.carrierForPackage("com.example.other"));
        check("移动→包名", CarrierPageParser.PKG_MOBILE, CarrierPageParser.packageForCarrier("中国移动"));
        check("电信→包名", CarrierPageParser.PKG_TELECOM, CarrierPageParser.packageForCarrier("中国电信"));
        check("联通→包名", CarrierPageParser.PKG_UNICOM, CarrierPageParser.packageForCarrier("中国联通"));
        check("广电无 App 映射", "", CarrierPageParser.packageForCarrier("中国广电"));

        // 中国移动 余量查询（剩余在前）
        CarrierPageParser.Reading r = CarrierPageParser.parse("中国移动",
                page("返回", "余量查询", "国内通用流量", "剩余 12.34 GB", "已用 3.66 GB"));
        check("移动流量 非空", true, r != null);
        if (r != null) {
            check("移动流量 剩余", "12.34 GB", r.data);
            check("移动流量 已用", true, Math.abs(r.usedBytes - gb(3.66)) < 2000000);
            check("移动流量 总量", true, Math.abs(r.totalBytes - gb(16)) < 2000000);
            check("移动流量 无余额", "", r.balance);
        }

        // 中国移动 余量查询（已用在前，节点顺序互换）
        r = CarrierPageParser.parse("中国移动",
                page("余量查询", "国内通用流量", "已用 1.5 GB", "剩余 8.5 GB"));
        check("移动流量 已用在前", true, r != null);
        if (r != null) {
            check("移动流量 已用在前剩余", "8.5 GB", r.data);
            check("移动流量 已用在前已用", true, Math.abs(r.usedBytes - gb(1.5)) < 2000000);
        }

        // 定向流量不能干扰通用流量
        r = CarrierPageParser.parse("中国移动",
                page("余量查询", "国内通用流量", "剩余 10.00 GB", "已用 5.00 GB",
                        "定向流量", "剩余 30.00 GB", "已用 0.00 GB"));
        check("移动 定向流量不干扰", true, r != null);
        if (r != null) {
            check("移动 取通用流量剩余", "10.00 GB", r.data);
        }

        // 中国移动 余额查询（拆分节点）
        r = CarrierPageParser.parse("中国移动",
                page("余额查询", "账户可用余额(元)", "58.20", "本月已消费 10.00 元"));
        check("移动余额 拆分节点", true, r != null);
        if (r != null) {
            check("移动余额 值", "58.20", r.balance);
            check("移动余额 无流量", "", r.data);
        }

        // 中国移动 余额查询（合并节点）
        r = CarrierPageParser.parse("中国移动",
                page("余额查询", "账户可用余额(元) 58.20 元"));
        check("移动余额 合并节点", true, r != null);
        if (r != null) {
            check("移动余额 合并值", "58.20", r.balance);
        }

        // ① 序号标记清理
        r = CarrierPageParser.parse("中国移动",
                page("① 余量查询", "国内通用流量", "剩余 12.34 GB", "已用 3.66 GB"));
        check("移动 序号标记清理", true, r != null && "12.34 GB".equals(r.data));

        // 中国联通 流量查询
        r = CarrierPageParser.parse("中国联通",
                page("查询时间 2026-12-24 16:00", "流量 语音 短信", "通用流量", "剩余 12.5 GB", "已用 7.5 GB"));
        check("联通流量 非空", true, r != null);
        if (r != null) {
            check("联通流量 剩余", "12.5 GB", r.data);
            check("联通流量 已用", true, Math.abs(r.usedBytes - gb(7.5)) < 2000000);
        }

        // 中国联通 超出套餐
        r = CarrierPageParser.parse("中国联通",
                page("查询时间 2026-12-24 16:00", "流量 语音 短信", "通用流量", "超出 1.2 GB", "已用 11.2 GB"));
        check("联通 超出", true, r != null);
        if (r != null) {
            check("联通 超出剩余为 0", "0 GB", r.data);
            check("联通 超出总量=已用-超出", true, Math.abs(r.totalBytes - gb(10)) < 2000000);
        }

        // 中国联通 余额查询
        r = CarrierPageParser.parse("中国联通",
                page("查询时间 2026-12-24 16:00", "剩余话费", "¥ 35.60", "去交费"));
        check("联通余额", true, r != null && "35.60".equals(r.balance));

        // 中国电信 流量查询
        r = CarrierPageParser.parse("中国电信",
                page("流量查询", "国内通用流量", "本月剩余 20.5 GB", "已用 9.5 GB | 总量 30 GB"));
        check("电信流量 非空", true, r != null);
        if (r != null) {
            check("电信流量 剩余", "20.5 GB", r.data);
            check("电信流量 已用", true, Math.abs(r.usedBytes - gb(9.5)) < 2000000);
            check("电信流量 总量", true, Math.abs(r.totalBytes - gb(30)) < 2000000);
        }

        // 中国电信 余额查询
        r = CarrierPageParser.parse("中国电信",
                page("账户余额", "余额说明", "¥ 42.10", "去充值"));
        check("电信余额", true, r != null && "42.10".equals(r.balance));

        // 中国电信 查询过于频繁
        r = CarrierPageParser.parse("中国电信", page("流量查询", "当前查询过于频繁"));
        check("电信 频繁查询返回 null", true, r == null);

        // 非查询页 / 首页 / 空页面 不应误读
        r = CarrierPageParser.parse("中国移动", page("中国移动", "首页", "剩余通用流量", "剩余 5 GB"));
        check("首页不误读", true, r == null);
        r = CarrierPageParser.parse("中国联通", page("通用流量", "剩余 5 GB", "已用 1 GB"));
        check("联通 无查询时间不误读", true, r == null);
        check("空页面", true, CarrierPageParser.parse("中国移动", page()) == null);
        check("null 页面", true, CarrierPageParser.parse("中国移动", null) == null);

        System.out.println("CarrierPageParserTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
