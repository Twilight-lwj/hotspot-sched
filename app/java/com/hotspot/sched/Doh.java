package com.hotspot.sched;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * DNS-over-HTTPS（RFC 8484 wire 格式）兜底解析：系统 DNS 全失败时向公共 DoH 服务器
 * 直接按 IP 获取 A 记录。查询构造与响应解析是纯函数，可在本机 JVM 单测。
 */
final class Doh {
    /** DoH 服务器：{IP, SNI/Host}，按顺序尝试，前三个失败即放弃。 */
    private static final String[][] SERVERS = {
            {"223.5.5.5", "dns.alidns.com"},
            {"1.12.12.12", "doh.pub"},
            {"223.6.6.6", "dns.alidns.com"},
            {"120.53.53.53", "doh.pub"},
    };

    private Doh() {
    }

    /** 构造 A 记录查询报文（RD=1，单个问题，QTYPE=A，QCLASS=IN）。 */
    static byte[] buildQuery(String host, int id) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write((id >> 8) & 0xFF);
        b.write(id & 0xFF);
        b.write(0x01);
        b.write(0x00);
        b.write(0);
        b.write(1);
        b.write(0);
        b.write(0);
        b.write(0);
        b.write(0);
        b.write(0);
        b.write(0);
        for (String label : host.split("\\.")) {
            byte[] lb = label.getBytes(StandardCharsets.US_ASCII);
            if (lb.length == 0 || lb.length > 63) {
                continue;
            }
            b.write(lb.length);
            b.write(lb, 0, lb.length);
        }
        b.write(0);
        b.write(0);
        b.write(1);
        b.write(0);
        b.write(1);
        return b.toByteArray();
    }

    /** 解析 DNS 响应中的 A 记录；RCODE!=0、截断或格式异常时返回已收集的部分。 */
    static List<String> parseA(byte[] msg) {
        List<String> out = new ArrayList<>();
        try {
            if (msg == null || msg.length < 12) {
                return out;
            }
            int flags = ((msg[2] & 0xFF) << 8) | (msg[3] & 0xFF);
            if ((flags & 0x0F) != 0) {
                return out;
            }
            int qd = ((msg[4] & 0xFF) << 8) | (msg[5] & 0xFF);
            int an = ((msg[6] & 0xFF) << 8) | (msg[7] & 0xFF);
            int pos = 12;
            for (int i = 0; i < qd; i++) {
                pos = skipName(msg, pos);
                if (pos < 0 || pos + 4 > msg.length) {
                    return out;
                }
                pos += 4;
            }
            for (int i = 0; i < an; i++) {
                pos = skipName(msg, pos);
                if (pos < 0 || pos + 10 > msg.length) {
                    return out;
                }
                int type = ((msg[pos] & 0xFF) << 8) | (msg[pos + 1] & 0xFF);
                int cls = ((msg[pos + 2] & 0xFF) << 8) | (msg[pos + 3] & 0xFF);
                int rdlen = ((msg[pos + 8] & 0xFF) << 8) | (msg[pos + 9] & 0xFF);
                pos += 10;
                if (pos + rdlen > msg.length) {
                    return out;
                }
                if (type == 1 && cls == 1 && rdlen == 4) {
                    out.add((msg[pos] & 0xFF) + "." + (msg[pos + 1] & 0xFF) + "."
                            + (msg[pos + 2] & 0xFF) + "." + (msg[pos + 3] & 0xFF));
                }
                pos += rdlen;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int skipName(byte[] msg, int pos) {
        int guard = 0;
        while (pos >= 0 && pos < msg.length && guard++ < 128) {
            int len = msg[pos] & 0xFF;
            if (len == 0) {
                return pos + 1;
            }
            if ((len & 0xC0) == 0xC0) {
                return (pos + 2 <= msg.length) ? pos + 2 : -1;
            }
            pos += 1 + len;
        }
        return -1;
    }

    /** 通过 DoH 解析 host 的 IPv4 地址；全部服务器失败返回空列表。 */
    static List<String> resolveIps(String host) {
        List<String> out = new ArrayList<>();
        if (host == null || host.isEmpty()) {
            return out;
        }
        int id = (int) (System.currentTimeMillis() & 0xFFFF);
        byte[] q = buildQuery(host, id);
        int tries = Math.min(SERVERS.length, 3);
        for (int i = 0; i < tries; i++) {
            String ip = SERVERS[i][0];
            String sni = SERVERS[i][1];
            try {
                TlsHttp.Resp r = TlsHttp.post(ip, 443, sni, "/dns-query",
                        "application/dns-message", "application/dns-message", q, 2500, 3000);
                if (r.code == 200) {
                    List<String> ips = parseA(r.data);
                    if (!ips.isEmpty()) {
                        return ips;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }
}
