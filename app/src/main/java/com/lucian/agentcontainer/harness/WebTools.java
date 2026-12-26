package com.lucian.agentcontainer.harness;

import com.lucian.agentcontainer.agent.Json;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 联网工具：可配置搜索服务 + 抓公开网页正文 + MCP（Streamable HTTP JSON-RPC）最小客户端。
 * 搜索 endpoint 约定：GET {endpoint}?q=关键词（或 endpoint 含 {q} 占位），Bearer Key（可空）；
 * 解析常见 JSON 形状（results/data/items 数组，title/url/link/snippet/description/content 字段），
 * 兼容 Brave/Tavily 类返回。无配置时明确提示，不编造结果。
 */
public final class WebTools {
    private WebTools() {}

    public static String search(String endpoint, String key, String query) {
        if (endpoint == null || endpoint.trim().isEmpty())
            return "失败：未配置搜索服务。请在 Agent 菜单「设置」里填搜索 endpoint（GET ?q= 返回 JSON）与 Key；或让我直接抓你给的网页链接。";
        try {
            String url = endpoint.contains("{q}")
                    ? endpoint.replace("{q}", URLEncoder.encode(query, "UTF-8"))
                    : endpoint + (endpoint.contains("?") ? "&" : "?") + "q=" + URLEncoder.encode(query, "UTF-8")
                      + "&query=" + URLEncoder.encode(query, "UTF-8");
            String body = http("GET", url, null, key);
            return formatSearchResults(body, query);
        } catch (Exception e) {
            return "失败：搜索请求失败 " + e.getMessage();
        }
    }

    public static String formatSearchResults(String body, String query) {
        try {
            Object parsed = Json.parse(body);
            List<Object> items = findItems(parsed);
            if (items == null || items.isEmpty())
                return "搜索「" + query + "」无结果或返回格式不识别（原文截断）：\n" + clip(body, 1500);
            StringBuilder sb = new StringBuilder("搜索「").append(query).append("」结果：\n");
            int n = 0;
            for (Object o : items) {
                if (!(o instanceof Map) || n >= 8) continue;
                Map<String, Object> m = Json.castMap(o);
                String title = first(m, "title", "name");
                String url = first(m, "url", "link", "href");
                String snip = first(m, "snippet", "description", "content", "text");
                n++;
                sb.append(n).append(". ").append(title.isEmpty() ? url : title).append('\n');
                if (!url.isEmpty()) sb.append("   ").append(url).append('\n');
                if (!snip.isEmpty()) sb.append("   ").append(clip(snip.replaceAll("\\s+", " "), 220)).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "搜索返回非 JSON（原文截断）：\n" + clip(body, 1500);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> findItems(Object v) {
        if (v instanceof List) return (List<Object>) v;
        if (v instanceof Map) {
            Map<String, Object> m = Json.castMap(v);
            for (String k : new String[]{"results", "data", "items", "web", "organic"}) {
                Object x = m.get(k);
                if (x instanceof List) return (List<Object>) x;
                if (x instanceof Map) { List<Object> r = findItems(x); if (r != null) return r; }
            }
        }
        return null;
    }
    private static String first(Map<String, Object> m, String... keys) {
        for (String k : keys) { Object v = m.get(k); if (v != null && !String.valueOf(v).isEmpty()) return String.valueOf(v); }
        return "";
    }

    /** 原始 HTML 抓取（v0.4.11 Chrome extract 结构化提取用，失败抛异常由调用方标注）。 */
    public static String fetchRaw(String url) throws Exception {
        if (!url.startsWith("http://") && !url.startsWith("https://"))
            throw new IllegalArgumentException("只支持 http/https 链接");
        return http("GET", url, null, null);
    }

    public static final class DownloadResult {
        public java.io.File file;
        public String finalUrl = "";
        public long size;
    }

    /**
     * 官方 APK 下载到隔离区：https only、逐跳重定向复查域名白名单、
     * 大小上限 600MB。hostAllowed 由调用方按官方注册表判定。
     */
    public static DownloadResult downloadOfficial(String url, java.io.File dst,
            java.util.function.Predicate<String> hostAllowed) throws Exception {
        return downloadOfficial(url, dst, hostAllowed, null);
    }

    /** mirrorAllowed：官方镜像重定向判定（首跳官方+https+同文件名），可空=严格白名单。 */
    public static DownloadResult downloadOfficial(String url, java.io.File dst,
            java.util.function.Predicate<String> hostAllowed,
            java.util.function.Predicate<String> mirrorAllowed) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 8; hop++) {
            if (!cur.toLowerCase().startsWith("https://"))
                throw new IllegalStateException("只允许 https 官方下载，拒绝：" + cur);
            String host = new URL(cur).getHost();
            if (hostAllowed != null && !hostAllowed.test(host)
                    && !(hop > 0 && mirrorAllowed != null && mirrorAllowed.test(cur)))
                throw new IllegalStateException("下载域名非官方（" + host + "），拒绝：" + cur);
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "AgentContainer/0.4 (Android)");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                if (loc == null || loc.isEmpty())
                    throw new IllegalStateException("重定向无 Location，HTTP " + code);
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300)
                throw new IllegalStateException("下载 HTTP " + code + "：" + cur);
            dst.getParentFile().mkdirs();
            long total = 0;
            try (InputStream in = conn.getInputStream();
                 java.io.FileOutputStream out = new java.io.FileOutputStream(dst)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 600L * 1024 * 1024) {
                        out.close(); dst.delete();
                        throw new IllegalStateException("下载文件超过 600MB 上限，已删除");
                    }
                    out.write(buf, 0, n);
                }
            }
            DownloadResult r = new DownloadResult();
            r.file = dst; r.finalUrl = cur; r.size = total;
            return r;
        }
        throw new IllegalStateException("重定向次数过多：" + url);
    }

    public static String fetchUrl(String url) {
        try {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return "失败：只支持 http/https 链接";
            String body = http("GET", url, null, null);
            String text = htmlToText(body);
            return "网页 " + url + " 正文（截断）：\n" + clip(text, 8000);
        } catch (Exception e) {
            return "失败：抓取失败 " + e.getMessage() + "（反爬/付费墙/需登录的页面可能抓不到，如实说明）";
        }
    }

    public static String htmlToText(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("(?is)<noscript.*?</noscript>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|li|h[1-6]|tr)>", "\n")
                .replaceAll("<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        s = s.replaceAll("[ \\t]+", " ").replaceAll("\n\\s*\n+", "\n\n");
        return s.trim();
    }

    /** MCP 最小客户端：initialize → tools/list 或 tools/call（Streamable HTTP JSON-RPC）。stdio 型 MCP 在 Android 上做不到。 */
    public static String mcp(String url, String key, String method, String toolName, String argsJson) {
        if (url == null || url.trim().isEmpty())
            return "失败：未配置 MCP 服务器。请在设置里填 MCP URL（Streamable HTTP）；stdio 型 MCP 在手机上做不到。";
        try {
            Map<String, Object> init = rpc(url, key, 1, "initialize", params(
                    "protocolVersion", "2025-03-26",
                    "capabilities", new LinkedHashMap<>(),
                    "clientInfo", params("name", "AgentContainer", "version", "0.4")));
            if (init.containsKey("error")) return "失败：MCP initialize 出错 " + clip(Json.write(init.get("error")), 400);
            // notifications/initialized（无响应也无妨）
            try { http("POST", url, Json.write(params("jsonrpc", "2.0", "method", "notifications/initialized")), key); } catch (Exception ignored) {}
            if ("tools/list".equals(method)) {
                Map<String, Object> r = rpc(url, key, 2, "tools/list", new LinkedHashMap<>());
                return "MCP 工具列表：\n" + clip(Json.write(r.get("result")), 6000);
            }
            Map<String, Object> args = new LinkedHashMap<>();
            if (argsJson != null && !argsJson.trim().isEmpty()) args = Json.extractObject(argsJson);
            Map<String, Object> r = rpc(url, key, 3, "tools/call", params("name", toolName, "arguments", args));
            if (r.containsKey("error")) return "失败：MCP 工具出错 " + clip(Json.write(r.get("error")), 600);
            return "MCP 工具 " + toolName + " 结果：\n" + clip(Json.write(r.get("result")), 8000);
        } catch (Exception e) {
            return "失败：MCP 请求失败 " + e.getMessage();
        }
    }

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }
    private static Map<String, Object> rpc(String url, String key, int id, String method, Map<String, Object> params) throws Exception {
        Map<String, Object> req = params("jsonrpc", "2.0", "id", id, "method", method, "params", params);
        String body = http("POST", url, Json.write(req), key);
        // Streamable HTTP 可能返回 SSE（data: {...}）或纯 JSON
        String json = body.trim();
        if (json.startsWith("event:") || json.contains("\ndata:")) {
            String last = "";
            for (String line : json.split("\n")) if (line.startsWith("data:")) last = line.substring(5).trim();
            json = last;
        }
        return Json.castMap(Json.parse(json));
    }

    static String http(String method, String url, String jsonBody, String bearerKey) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "AgentContainer/0.4 (Android)");
        conn.setRequestProperty("Accept", "application/json, text/html, text/event-stream");
        if (bearerKey != null && !bearerKey.isEmpty())
            conn.setRequestProperty("Authorization", "Bearer " + bearerKey);
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = conn.getOutputStream()) { os.write(jsonBody.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            String charset = "UTF-8";
            String ct = conn.getContentType();
            if (ct != null) {
                java.util.regex.Matcher cm = java.util.regex.Pattern
                        .compile("charset=([A-Za-z0-9_\\-]+)").matcher(ct);
                if (cm.find()) charset = cm.group(1);
            }
            java.nio.charset.Charset cs;
            try { cs = java.nio.charset.Charset.forName(charset); }
            catch (Exception e) { cs = StandardCharsets.UTF_8; }
            long deadline = System.currentTimeMillis() + 60_000;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, cs))) {
                char[] buf = new char[8192]; int n;
                while ((n = r.read(buf)) > 0 && sb.length() < 512 * 1024) {
                    sb.append(buf, 0, n);
                    if (System.currentTimeMillis() > deadline)
                        throw new IllegalStateException("抓取超时（60s 总时限）：" + url);
                }
            }
        }
        if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code + "：" + clip(sb.toString(), 300));
        return sb.toString();
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
