package com.hotspot.sched;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 直连指定 IP 的 HTTPS POST：连接 IP，SNI 与 Host 头填目标域名，
 * 证书链由系统 TrustManager 校验，再用系统默认 HostnameVerifier 校验证书匹配目标域名。
 * 只用于系统 DNS 不可用时的兜底（DoH 解析 / IP 直连钉钉）。
 */
final class TlsHttp {
    private static final int MAX_BODY = 1024 * 1024;

    static final class Resp {
        int code;
        byte[] data = new byte[0];

        String text() {
            return new String(data, StandardCharsets.UTF_8);
        }
    }

    private TlsHttp() {
    }

    static Resp post(String ip, int port, String host, String pathAndQuery,
                     String contentType, String accept, byte[] body,
                     int connectMs, int readMs) throws Exception {
        byte[] payload = body == null ? new byte[0] : body;
        SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) f.createSocket();
        try {
            s.connect(new InetSocketAddress(ip, port), connectMs);
            s.setSoTimeout(readMs);
            SSLParameters p = s.getSSLParameters();
            p.setServerNames(Collections.singletonList(new SNIHostName(host)));
            s.setSSLParameters(p);
            s.startHandshake();
            // 证书链由默认 TrustManager 校验；这里按 SAN 校验主机名（不依赖默认 verifier，
            // 它在 JDK/部分实现上还会比对会话 peerHost，IP 直连时会误判）
            Certificate[] chain = s.getSession().getPeerCertificates();
            if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate)
                    || !certHostMatch((X509Certificate) chain[0], host)) {
                throw new IOException("证书主机名不匹配: " + host);
            }
            StringBuilder head = new StringBuilder();
            head.append("POST ").append(pathAndQuery).append(" HTTP/1.1\r\n");
            head.append("Host: ").append(host);
            if (port != 443) {
                head.append(':').append(port);
            }
            head.append("\r\n");
            if (contentType != null && !contentType.isEmpty()) {
                head.append("Content-Type: ").append(contentType).append("\r\n");
            }
            if (accept != null && !accept.isEmpty()) {
                head.append("Accept: ").append(accept).append("\r\n");
            }
            head.append("Content-Length: ").append(payload.length).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(payload);
            out.flush();
            return readResponse(new BufferedInputStream(s.getInputStream()));
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 校验证书是否匹配 hostname：优先 SAN dNSName（支持单层通配符），无 dNSName 时回退 CN。 */
    static boolean certHostMatch(X509Certificate cert, String host) {
        if (cert == null || host == null || host.isEmpty()) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            boolean hasDns = false;
            if (sans != null) {
                for (List<?> san : sans) {
                    if (san == null || san.size() < 2 || !(san.get(0) instanceof Integer)) {
                        continue;
                    }
                    if (((Integer) san.get(0)) != 2) {
                        continue;
                    }
                    Object v = san.get(1);
                    if (v instanceof String) {
                        hasDns = true;
                        if (hostMatch(((String) v).toLowerCase(Locale.ROOT), h)) {
                            return true;
                        }
                    }
                }
            }
            if (hasDns) {
                return false;
            }
            String cn = cnOf(cert);
            return !cn.isEmpty() && hostMatch(cn.toLowerCase(Locale.ROOT), h);
        } catch (Exception e) {
            return false;
        }
    }

    /** 通配符只允许最左一个标签，例如 *.alidns.com 匹配 dns.alidns.com，不匹配 a.b.alidns.com。 */
    static boolean hostMatch(String pattern, String host) {
        if (pattern == null || host == null || pattern.isEmpty() || host.isEmpty()) {
            return false;
        }
        if (pattern.equals(host)) {
            return true;
        }
        if (!pattern.startsWith("*.")) {
            return false;
        }
        String base = pattern.substring(2);
        if (base.isEmpty() || !host.endsWith(base)) {
            return false;
        }
        String prefix = host.substring(0, host.length() - base.length());
        return prefix.length() > 1 && prefix.endsWith(".") && prefix.indexOf('.') == prefix.length() - 1;
    }

    private static String cnOf(X509Certificate cert) {
        String dn = cert.getSubjectX500Principal().getName();
        if (dn == null) {
            return "";
        }
        int i = dn.indexOf("CN=");
        if (i < 0) {
            return "";
        }
        String rest = dn.substring(i + 3);
        int end = rest.indexOf(',');
        return (end >= 0 ? rest.substring(0, end) : rest).trim();
    }

    static Resp readResponse(InputStream in) throws IOException {
        Resp r = new Resp();
        String status = readLine(in);
        if (status == null || status.isEmpty()) {
            throw new IOException("空响应");
        }
        String[] parts = status.split(" ", 3);
        if (parts.length < 2) {
            throw new IOException("状态行异常: " + status);
        }
        try {
            r.code = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            throw new IOException("状态码异常: " + status);
        }
        long contentLength = -1;
        boolean chunked = false;
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int idx = line.indexOf(':');
            if (idx <= 0) {
                continue;
            }
            String k = line.substring(0, idx).trim().toLowerCase(Locale.ROOT);
            String v = line.substring(idx + 1).trim();
            if (k.equals("content-length")) {
                try {
                    contentLength = Long.parseLong(v);
                } catch (Exception ignored) {
                }
            } else if (k.equals("transfer-encoding") && v.toLowerCase(Locale.ROOT).contains("chunked")) {
                chunked = true;
            }
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        if (chunked) {
            while (true) {
                String szLine = readLine(in);
                if (szLine == null) {
                    break;
                }
                int semi = szLine.indexOf(';');
                String hex = (semi >= 0 ? szLine.substring(0, semi) : szLine).trim();
                long size;
                try {
                    size = Long.parseLong(hex, 16);
                } catch (Exception e) {
                    break;
                }
                if (size <= 0) {
                    while (true) {
                        String t = readLine(in);
                        if (t == null || t.isEmpty()) {
                            break;
                        }
                    }
                    break;
                }
                copy(in, buf, size);
                readLine(in);
                if (buf.size() > MAX_BODY) {
                    break;
                }
            }
        } else if (contentLength >= 0) {
            copy(in, buf, contentLength);
        } else {
            byte[] tmp = new byte[4096];
            int n;
            while ((n = in.read(tmp)) > 0) {
                buf.write(tmp, 0, n);
                if (buf.size() > MAX_BODY) {
                    break;
                }
            }
        }
        r.data = buf.toByteArray();
        return r;
    }

    private static void copy(InputStream in, ByteArrayOutputStream buf, long n) throws IOException {
        byte[] tmp = new byte[4096];
        long left = n;
        while (left > 0 && buf.size() <= MAX_BODY) {
            int want = (int) Math.min(tmp.length, left);
            int got = in.read(tmp, 0, want);
            if (got < 0) {
                break;
            }
            buf.write(tmp, 0, got);
            left -= got;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                break;
            }
            b.write(c);
            if (b.size() > 8192) {
                break;
            }
        }
        if (c < 0 && b.size() == 0) {
            return null;
        }
        byte[] bytes = b.toByteArray();
        int len = bytes.length;
        if (len > 0 && bytes[len - 1] == '\r') {
            len--;
        }
        return new String(bytes, 0, len, StandardCharsets.ISO_8859_1);
    }
}
