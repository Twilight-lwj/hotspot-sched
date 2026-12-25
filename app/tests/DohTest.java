/*
 * DoH 报文编解码单测（纯 JVM，不联网）。
 * 用法: java com.hotspot.sched.DohTest
 */
package com.hotspot.sched;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;

public class DohTest {
    static int pass = 0;
    static int fail = 0;

    static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("ok   " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    /** 组装一个 DNS 响应：question 回显 + answer 列表（namePtr 压缩指针 0xC00C）。 */
    static byte[] response(String host, int rcode, int[][] answers) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x12);
        b.write(0x34);
        b.write(0x81);
        b.write(0x80 | (rcode & 0x0F));
        b.write(0);
        b.write(1);
        b.write((answers.length >> 8) & 0xFF);
        b.write(answers.length & 0xFF);
        for (int i = 0; i < 4; i++) {
            b.write(0);
        }
        for (String label : host.split("\\.")) {
            byte[] lb = label.getBytes();
            b.write(lb.length);
            b.write(lb, 0, lb.length);
        }
        b.write(0);
        b.write(0);
        b.write(1);
        b.write(0);
        b.write(1);
        for (int[] ans : answers) {
            // ans = { type, rdata... } 或 {type, 0, 0, 0, 0} 的 A 记录
            b.write(0xC0);
            b.write(0x0C);
            b.write((ans[0] >> 8) & 0xFF);
            b.write(ans[0] & 0xFF);
            b.write(0);
            b.write(1);
            b.write(0);
            b.write(0);
            b.write(0);
            b.write(30);
            int rdlen = ans.length - 1;
            b.write((rdlen >> 8) & 0xFF);
            b.write(rdlen & 0xFF);
            for (int i = 1; i < ans.length; i++) {
                b.write(ans[i] & 0xFF);
            }
        }
        return b.toByteArray();
    }

    public static void main(String[] args) {
        // 1) 查询报文结构
        byte[] q = Doh.buildQuery("oapi.dingtalk.com", 0x1A2B);
        check("query header ID", q[0] == 0x1A && q[1] == 0x2B);
        check("query RD=1", q[2] == 0x01 && q[3] == 0x00);
        check("query QDCOUNT=1", q[4] == 0 && q[5] == 1);
        check("query AN/NS/AR=0", q[6] == 0 && q[7] == 0 && q[8] == 0 && q[9] == 0 && q[10] == 0 && q[11] == 0);
        // qname: oapi.dingtalk.com = 4+1 + 8+1 + 3+1 + 根 1 = 19 字节
        check("query 长度 = 12+19+4", q.length == 35);
        check("query 首个 label 长度", q[12] == 4 && q[13] == 'o' && q[16] == 'i');
        check("query QTYPE=A QCLASS=IN", q[q.length - 4] == 0 && q[q.length - 3] == 1
                && q[q.length - 2] == 0 && q[q.length - 1] == 1);
        // 非法 label 跳过、空域名仍产出合法头
        byte[] q2 = Doh.buildQuery("", 1);
        check("空域名查询仍是 12+1+4", q2.length == 17 && q2[12] == 0);

        // 2) 响应解析：CNAME + A
        byte[] r1 = response("oapi.dingtalk.com", 0, new int[][]{
                {5, 3, 'a', 'b', 'c', 0},                    // CNAME
                {1, 203, 0, 113, 10},                        // A 203.0.113.10
                {1, 203, 0, 113, 11},                        // A 203.0.113.11
                {28, 0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}, // AAAA 忽略
        });
        List<String> ips = Doh.parseA(r1);
        check("parseA 跳过 CNAME 并读取两条 A", ips.equals(Arrays.asList("203.0.113.10", "203.0.113.11")));

        // 3) RCODE != 0
        byte[] r2 = response("oapi.dingtalk.com", 3, new int[][]{{1, 1, 2, 3, 4}});
        check("NXDOMAIN 返回空", Doh.parseA(r2).isEmpty());

        // 4) 截断与空数据不抛异常
        byte[] r3 = Arrays.copyOf(r1, r1.length - 3);
        check("截断响应不抛异常", Doh.parseA(r3) != null);
        check("null 与空数组", Doh.parseA(null).isEmpty() && Doh.parseA(new byte[0]).isEmpty());
        check("只有 12 字节头", Doh.parseA(new byte[12]).isEmpty());
        check("长度不足 12", Doh.parseA(new byte[5]).isEmpty());

        // 5) 无 answer
        byte[] r4 = response("oapi.dingtalk.com", 0, new int[0][]);
        check("无 answer 返回空", Doh.parseA(r4).isEmpty());

        // 6) 证书主机名通配符匹配（IP 直连时的 SAN 校验）
        check("hostMatch 通配符命中", TlsHttp.hostMatch("*.alidns.com", "dns.alidns.com"));
        check("hostMatch 通配符不跨层", !TlsHttp.hostMatch("*.alidns.com", "a.b.alidns.com"));
        check("hostMatch 精确命中", TlsHttp.hostMatch("doh.pub", "doh.pub"));
        check("hostMatch 裸域不命中", !TlsHttp.hostMatch("*.alidns.com", "alidns.com"));
        check("hostMatch 后缀伪装不命中", !TlsHttp.hostMatch("*.alidns.com", "evilalidns.com"));
        check("hostMatch 空值安全", !TlsHttp.hostMatch(null, "x") && !TlsHttp.hostMatch("", "x")
                && !TlsHttp.hostMatch("", ""));

        System.out.println("DohTest: PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
