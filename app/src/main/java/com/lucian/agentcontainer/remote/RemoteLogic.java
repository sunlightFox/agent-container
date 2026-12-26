package com.lucian.agentcontainer.remote;

import com.lucian.agentcontainer.agent.Action;
import com.lucian.agentcontainer.agent.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 远程控制通道纯逻辑（v0.4.5，JVM 可测）：私有地址判定/选址、配对令牌
 * 生成与哈希校验、HTTP/1.1 最小请求解析、危险判定、响应 JSON。
 * 无 Android 依赖；RemoteServer 只做 socket/线程/SharedPreferences/UI 宿主。
 */
public final class RemoteLogic {
    private RemoteLogic() {}

    public static final int PORT = 8765;
    public static final String TOKEN_HEADER = "x-pair-token";
    public static final int MAX_HEADER_BYTES = 16 * 1024;
    public static final int MAX_BODY_BYTES = 1024 * 1024;

    // ---------------- 私有地址判定 ----------------
    // 只允许：Tailscale CGNAT 100.64.0.0/10（优先）、10/8、192.168/16、172.16/12。
    // 公网、回环、链路本地一律不绑。

    /** 解析点分 IPv4，非法返回 null。 */
    public static int[] parseIpv4(String ip) {
        if (ip == null) return null;
        String[] parts = ip.trim().split("\\.", -1);
        if (parts.length != 4) return null;
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            for (int j = 0; j < p.length(); j++)
                if (!Character.isDigit(p.charAt(j))) return null;
            out[i] = Integer.parseInt(p);
            if (out[i] > 255) return null;
        }
        return out;
    }

    public static boolean isTailscale(String ip) {
        int[] o = parseIpv4(ip);
        return o != null && o[0] == 100 && o[1] >= 64 && o[1] <= 127;
    }

    public static boolean isPrivate(String ip) {
        int[] o = parseIpv4(ip);
        if (o == null) return false;
        if (o[0] == 100 && o[1] >= 64 && o[1] <= 127) return true;      // Tailscale 100.64/10
        if (o[0] == 10) return true;                                      // 10/8
        if (o[0] == 192 && o[1] == 168) return true;                      // 192.168/16
        if (o[0] == 172 && o[1] >= 16 && o[1] <= 31) return true;         // 172.16/12
        return false;
    }

    /** 选址优先级：Tailscale 0 < 10/8 1 < 192.168/16 2 < 172.16/12 3；非私有 -1。 */
    public static int bindPriority(String ip) {
        int[] o = parseIpv4(ip);
        if (o == null) return -1;
        if (o[0] == 100 && o[1] >= 64 && o[1] <= 127) return 0;
        if (o[0] == 10) return 1;
        if (o[0] == 192 && o[1] == 168) return 2;
        if (o[0] == 172 && o[1] >= 16 && o[1] <= 31) return 3;
        return -1;
    }

    /** 从候选地址里选绑定地址（同优先级取第一个）；无私有地址返回 null（拒绝启动）。 */
    public static String chooseBindAddress(List<String> candidates) {
        String best = null;
        int bestPri = Integer.MAX_VALUE;
        if (candidates != null) for (String ip : candidates) {
            int pri = bindPriority(ip);
            if (pri >= 0 && pri < bestPri) { bestPri = pri; best = ip.trim(); }
        }
        return best;
    }

    // ---------------- 配对令牌 ----------------

    /** 生成随机配对令牌（24 字节 SecureRandom，base64url 无填充，32 字符）。只在 UI 显示一次。 */
    public static String generateToken(SecureRandom random) {
        byte[] buf = new byte[24];
        random.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    /** 令牌的 SHA-256 十六进制哈希（只存哈希，明文不落盘/不入日志）。 */
    public static String sha256Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 校验请求令牌：哈希后常量时间比较。无存储哈希/无令牌一律 false。 */
    public static boolean tokenMatches(String provided, String storedHashHex) {
        if (provided == null || provided.isEmpty()
                || storedHashHex == null || storedHashHex.isEmpty()) return false;
        byte[] a = sha256Hex(provided).getBytes(StandardCharsets.UTF_8);
        byte[] b = storedHashHex.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    // ---------------- HTTP 解析 ----------------

    public static final class HttpRequest {
        public String method = "";
        public String path = "";
        public final Map<String, String> headers = new LinkedHashMap<>(); // key 小写
        public String body = "";
        public String header(String name) {
            String v = headers.get(name.toLowerCase());
            return v == null ? "" : v;
        }
    }

    /**
     * 解析一个 HTTP/1.1 请求：请求行 + 头（上限 16KB）+ Content-Length 字节体（上限 1MB）。
     * 不支持 chunked/长连接；响应后关连接（Connection: close）。
     */
    public static HttpRequest parseRequest(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0; // 匹配 \r\n\r\n 的进度
        int b;
        while ((b = in.read()) >= 0) {
            head.write(b);
            if (head.size() > MAX_HEADER_BYTES) throw new IOException("请求头过大");
            if (b == '\r' && (state == 0 || state == 2)) state++;
            else if (b == '\n' && (state == 1 || state == 3)) {
                state++;
                if (state == 4) break;
            } else if (b == '\n' && state == 0) {
                // 容忍裸 \n 行尾：空行结束（上一字节也是 \n）
                byte[] h = head.toByteArray();
                if (h.length >= 2 && h[h.length - 2] == '\n') break;
                state = 0;
            } else state = 0;
        }
        if (head.size() == 0) throw new IOException("空请求");
        String headText = new String(head.toByteArray(), StandardCharsets.UTF_8);
        String[] lines = headText.split("\r?\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) throw new IOException("无请求行");
        String[] rl = lines[0].trim().split("\\s+");
        if (rl.length < 2) throw new IOException("请求行非法：" + lines[0]);
        HttpRequest req = new HttpRequest();
        req.method = rl[0].toUpperCase();
        req.path = rl[1];
        int q = req.path.indexOf('?');
        if (q >= 0) req.path = req.path.substring(0, q);
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            req.headers.put(line.substring(0, colon).trim().toLowerCase(),
                    line.substring(colon + 1).trim());
        }
        int len = 0;
        try { len = Integer.parseInt(req.header("content-length")); }
        catch (Exception ignored) { len = 0; }
        if (len < 0) len = 0;
        if (len > MAX_BODY_BYTES) throw new IOException("请求体过大（上限 1MB）");
        if (len > 0) {
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) break;
                off += n;
            }
            req.body = new String(body, 0, off, StandardCharsets.UTF_8);
        }
        return req;
    }

    // ---------------- 危险判定（复用 Action 危险词表） ----------------

    /** 远程本地命令是否命中危险词（如 /点 发送、/输入 3 发布内容）。 */
    public static boolean commandDangerous(String text) {
        return Action.containsDangerWord(text);
    }

    /** 远程 guest 动作是否危险（结合目标控件文字）；解析失败按危险处理（先确认再报错）。 */
    public static boolean guestActionDangerous(String actionJson, String targetText) {
        try { return Action.parse(actionJson).isDangerous(targetText); }
        catch (Exception e) { return true; }
    }

    // ---------------- 响应 / 摘要 ----------------

    public static String responseJson(boolean ok, Object result) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("result", result == null ? "" : result);
        return Json.write(m);
    }

    /** 日志摘要：压空白、截断。调用方不得把令牌传进来。 */
    public static String summarize(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /**
     * 远程 guest 动作是否为 snapshot（v0.4.8 /guest snapshot 动作）：
     * POST /guest {"pkg":"...","action":{"action":"snapshot"}} 读控件树，
     * 与本地 /guest snapshot、模型 guest_snapshot 同路径；只读不危险。
     */
    public static boolean isSnapshotAction(String actionJson) {
        try {
            Action a = Action.parse(actionJson);
            return "snapshot".equals(a.type);
        } catch (Exception e) {
            return false;
        }
    }

    /** 包名合法性（远程 guest 目标校验）。 */
    public static boolean validPackage(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }

    public static List<String> filterPrivate(List<String> ips) {
        List<String> out = new ArrayList<>();
        if (ips != null) for (String ip : ips) if (isPrivate(ip)) out.add(ip.trim());
        return out;
    }
}
