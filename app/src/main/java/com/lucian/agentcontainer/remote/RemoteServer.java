package com.lucian.agentcontainer.remote;

import android.content.Context;
import android.content.SharedPreferences;
import com.lucian.agentcontainer.AppLog;
import com.lucian.agentcontainer.agent.Json;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 远程控制通道（v0.4.5）：Tailscale 私有网内的最小 HTTP/1.1 服务器。
 *
 * 安全边界（硬约束）：
 * - 默认关闭，只能由 Agent 界面菜单手动开启/关闭；不随 App 启动自启。
 * - 只绑私有网地址：优先 Tailscale 100.64.0.0/10，其次 10/8、192.168/16、
 *   172.16/12；无私有地址拒绝启动并说明，绝不绑公网/回环/链路本地地址。
 * - 配对令牌开启时随机生成、UI 显示一次；只存 SHA-256 哈希到
 *   SharedPreferences，明文不落盘、不写日志、不进源码。请求头
 *   X-Pair-Token 哈希后常量时间比较；无/错令牌 401；可撤销（清哈希+停服务）。
 * - 端点只有 GET /health、POST /command（本地命令）、POST /guest
 *   （guest_action 同路径）；危险动作在手机端弹确认（60s 超时拒绝）。
 * - 每次请求记时间/来源IP/命令摘要/结果摘要到 AppLog + filesDir/remote.log，
 *   令牌永不入日志。明文 HTTP 只应在 Tailscale 私有网内使用（WireGuard 加密）。
 */
public final class RemoteServer {
    /** 手机端宿主（AgentActivity 实现）：执行命令/guest 动作、危险确认弹窗。 */
    public interface Host {
        /** 执行本地命令文本（/页面、/点 …），返回结果文本。 */
        String executeCommand(String text);
        /** 执行 guest 动作（guest_action JSON），返回结果文本；危险确认由宿主 env 完成。 */
        String executeGuest(String pkg, String actionJson);
        /** 手机端危险确认：1=确认，0=拒绝，-1=超时/无界面。 */
        int confirmDanger(String title, String detail, long timeoutMs);
    }

    public static final long CONFIRM_TIMEOUT_MS = 60_000;
    private static final String PREFS = "remote_control";
    private static final String KEY_TOKEN_HASH = "token_hash";

    private static RemoteServer instance;

    public static synchronized RemoteServer get(Context ctx) {
        if (instance == null) instance = new RemoteServer(ctx.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private WeakReference<Host> hostRef = new WeakReference<>(null);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;
    private volatile String bindIp = "";
    // v0.4.16 命令串行化：/command 与 /guest 共用 GuestBridge 可变
    // 状态，并发会串扰且嵌套轮询占满线程致 health 超时。命令改单
    // 线程队列（深度上限 4，满回 429），health 不入队独立快速返回。
    private final java.util.concurrent.ThreadPoolExecutor commandExecutor =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                    java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(4),
                    r -> {
                        Thread t = new Thread(r, "remote-command");
                        t.setDaemon(true);
                        return t;
                    });

    private RemoteServer(Context ctx) { this.ctx = ctx; }

    public void setHost(Host host) { hostRef = new WeakReference<>(host); }
    public void clearHost(Host host) {
        if (hostRef.get() == host) hostRef = new WeakReference<>(null);
    }
    private Host host() { return hostRef.get(); }

    public boolean isRunning() { return running; }
    public String bindAddress() { return running ? bindIp + ":" + RemoteLogic.PORT : ""; }
    public boolean hasToken() { return !storedHash().isEmpty(); }

    public String statusText() {
        if (running) return "远程控制：已开启\n绑定 " + bindAddress()
                + (RemoteLogic.isTailscale(bindIp) ? "（Tailscale 私有网）" : "（局域网私有地址）")
                + "\n配对令牌已设置（只存哈希，不再显示；忘了就重置令牌重新配对）";
        return "远程控制：已关闭（默认关闭，只能在此手动开启）"
                + (hasToken() ? "\n已存配对令牌哈希（开启时将生成新令牌，旧配对失效）" : "\n未配对");
    }

    private SharedPreferences prefs() { return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private String storedHash() { return prefs().getString(KEY_TOKEN_HASH, ""); }

    /** 枚举本机 IPv4 地址（跳过回环/未启用接口）。 */
    public static List<String> localIpv4Addresses() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception ignored) { continue; }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress())
                        out.add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static final class StartResult {
        public boolean ok;
        public String message = "";
        public String token = "";   // 明文令牌，仅本次返回给 UI 显示一次
        public String bind = "";
    }

    /**
     * 开启远程控制：选私有绑定地址 → 生成新配对令牌（存哈希）→ 绑端口 8765。
     * 无私有地址时拒绝启动（不绑公网）。重复开启先停旧服务。
     */
    public synchronized StartResult start() {
        StartResult r = new StartResult();
        stopLocked();
        List<String> ips = localIpv4Addresses();
        String chosen = RemoteLogic.chooseBindAddress(ips);
        if (chosen == null) {
            r.ok = false;
            r.message = "拒绝启动：本机没有可绑定的私有网地址（当前地址："
                    + (ips.isEmpty() ? "无" : String.join(", ", ips))
                    + "）。远程控制只绑 Tailscale 100.64.0.0/10 或局域网私有地址"
                    + "（10/8、192.168/16、172.16/12），绝不绑公网地址。"
                    + "请先连接 Tailscale（或同一局域网 WiFi）后重试。";
            logRemote("-", "start", "拒绝启动：无私有地址 " + ips);
            return r;
        }
        String token = RemoteLogic.generateToken(new SecureRandom());
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress(InetAddress.getByName(chosen), RemoteLogic.PORT), 16);
            serverSocket = ss;
            bindIp = chosen;
            running = true;
            // 只存哈希；明文只经 StartResult 交 UI 显示一次
            prefs().edit().putString(KEY_TOKEN_HASH, RemoteLogic.sha256Hex(token)).apply();
            acceptThread = new Thread(this::acceptLoop, "remote-server");
            acceptThread.setDaemon(true);
            acceptThread.start();
            r.ok = true;
            r.token = token;
            r.bind = bindAddress();
            r.message = "远程控制已开启，绑定 " + r.bind
                    + (RemoteLogic.isTailscale(chosen) ? "（Tailscale）" : "（局域网）");
            logRemote("-", "start", "已开启 绑定 " + r.bind);
            return r;
        } catch (Exception e) {
            running = false;
            bindIp = "";
            r.ok = false;
            r.message = "启动失败：" + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + "（端口 " + RemoteLogic.PORT + " 可能被占用）";
            logRemote("-", "start", "启动失败 " + e.getMessage());
            return r;
        }
    }

    /** 重置令牌（运行中）：生成新令牌存哈希，旧令牌立即失效；返回明文供 UI 显示一次。 */
    public synchronized String resetToken() {
        if (!running) return null;
        String token = RemoteLogic.generateToken(new SecureRandom());
        prefs().edit().putString(KEY_TOKEN_HASH, RemoteLogic.sha256Hex(token)).apply();
        logRemote("-", "reset-token", "已重置配对令牌（旧令牌失效）");
        return token;
    }

    /** 关闭服务（保留已存哈希；下次开启会生成新令牌）。 */
    public synchronized void stop() {
        boolean was = running;
        stopLocked();
        if (was) logRemote("-", "stop", "已关闭");
    }

    /** 撤销令牌：清哈希并断开/停服务，之后所有请求 401（服务已停则连接拒绝）。 */
    public synchronized void revoke() {
        prefs().edit().remove(KEY_TOKEN_HASH).apply();
        stopLocked();
        logRemote("-", "revoke", "已撤销配对令牌并停止服务");
    }

    private void stopLocked() {
        running = false;
        bindIp = "";
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (Exception ignored) {}
            serverSocket = null;
        }
        acceptThread = null;
    }

    private void acceptLoop() {
        ServerSocket ss = serverSocket;
        while (running && ss != null && !ss.isClosed()) {
            try {
                Socket client = ss.accept();
                Thread t = new Thread(() -> handle(client), "remote-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (running) AppLog.log("[Remote] accept 失败：" + e.getMessage());
                break;
            }
        }
    }

    private void handle(Socket client) {
        String src = "-";
        try {
            client.setSoTimeout(180_000);
            InetAddress remote = client.getInetAddress();
            src = remote == null ? "-" : remote.getHostAddress();
            InputStream in = client.getInputStream();
            RemoteLogic.HttpRequest req = RemoteLogic.parseRequest(in);
            Response resp = dispatch(src, req);
            writeResponse(client.getOutputStream(), resp.status, resp.body);
        } catch (Exception e) {
            try {
                writeResponse(client.getOutputStream(), 400,
                        RemoteLogic.responseJson(false, "请求解析失败：" + e.getMessage()));
            } catch (Exception ignored) {}
            logRemote(src, "bad-request", String.valueOf(e.getMessage()));
        } finally {
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private static final class Response {
        int status; String body;
        Response(int status, boolean ok, Object result) {
            this.status = status;
            this.body = RemoteLogic.responseJson(ok, result);
        }
    }

    private Response dispatch(String src, RemoteLogic.HttpRequest req) {
        // 鉴权：所有端点都要配对令牌（含 /health）
        if (!RemoteLogic.tokenMatches(req.header(RemoteLogic.TOKEN_HEADER), storedHash())) {
            logRemote(src, req.method + " " + req.path, "401 无/错配对令牌");
            return new Response(401, false, "未授权：缺少或错误的 X-Pair-Token 配对令牌");
        }
        try {
            switch (req.method + " " + req.path) {
                case "GET /health": {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("version", appVersion());
                    info.put("bind", bindAddress());
                    info.put("tailscale", RemoteLogic.isTailscale(bindIp));
                    logRemote(src, "GET /health", "ok");
                    return new Response(200, true, info);
                }
                case "POST /command":
                case "POST /guest": {
                    try {
                        java.util.concurrent.Future<Response> fut = commandExecutor.submit(() ->
                                "/command".equals(req.path)
                                        ? handleCommand(src, req) : handleGuest(src, req));
                        // /装入 官方下载可能数百 MB：长命令放宽到 900s，其余 170s
                        long timeoutSec = (req.body != null
                                && (req.body.contains("/装入") || req.body.contains("install_official")))
                                ? 900 : 170;
                        return fut.get(timeoutSec, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (java.util.concurrent.RejectedExecutionException e) {
                        logRemote(src, req.method + " " + req.path, "429 命令队列满");
                        return new Response(429, false,
                                "远程命令队列满（串行执行中），稍后重试；GET /health 不受影响");
                    } catch (java.util.concurrent.TimeoutException e) {
                        logRemote(src, req.method + " " + req.path, "504 命令执行超时");
                        return new Response(504, false, "远程命令执行超时，命令可能仍在后台执行");
                    }
                }
                default:
                    if ("/health".equals(req.path) || "/command".equals(req.path) || "/guest".equals(req.path)) {
                        logRemote(src, req.method + " " + req.path, "405 方法不允许");
                        return new Response(405, false, "方法不允许：" + req.method + " " + req.path);
                    }
                    logRemote(src, req.method + " " + req.path, "404 未知端点");
                    return new Response(404, false, "未知端点 " + req.path
                            + "（只有 GET /health、POST /command、POST /guest）");
            }
        } catch (Exception e) {
            logRemote(src, req.method + " " + req.path, "500 " + e.getMessage());
            return new Response(500, false, "执行失败：" + e.getMessage());
        }
    }

    private Response handleCommand(String src, RemoteLogic.HttpRequest req) throws Exception {
        Map<String, Object> body = parseBodyObject(req.body);
        String text = Json.str(body, "text", "").trim();
        if (text.isEmpty())
            return new Response(400, false, "缺少 text（本地命令，如 {\"text\":\"/页面\"}）");
        if (!text.startsWith("/")) {
            logRemote(src, "POST /command", "拒绝非本地命令：" + RemoteLogic.summarize(text, 80));
            return new Response(400, false,
                    "远程 /command 只接受本地命令（/ 开头，如 /打开 /页面 /点 /搜索），不走模型自然语言");
        }
        Host h = host();
        if (h == null) {
            logRemote(src, "POST /command " + RemoteLogic.summarize(text, 80), "503 Agent 界面未打开");
            return new Response(503, false, "Agent 界面未打开，远程执行不可用（请在手机上打开 Agent 页后重试）");
        }
        // 危险命令手机端确认（复用 Action 危险词表）
        if (RemoteLogic.commandDangerous(text)) {
            int ans = h.confirmDanger("远程危险命令确认",
                    "远程来源 " + src + " 请求执行含危险词的命令：\n" + text
                            + "\n\n确认执行吗？拒绝/超时将不执行。", CONFIRM_TIMEOUT_MS);
            if (ans != 1) {
                String why = ans == 0 ? "用户在手机端拒绝了远程危险命令，未执行"
                        : "远程危险命令确认超时（60s）或手机端无确认界面，未执行";
                logRemote(src, "POST /command " + RemoteLogic.summarize(text, 80), why);
                return new Response(ans == 0 ? 403 : 408, false, why + "：" + text);
            }
        }
        String result = h.executeCommand(text);
        boolean ok = result != null && !result.startsWith("失败")
                && !result.startsWith("本地命令失败") && !result.startsWith("用户拒绝");
        logRemote(src, "POST /command " + RemoteLogic.summarize(text, 80),
                RemoteLogic.summarize(result, 160));
        return new Response(200, ok, result == null ? "" : result);
    }

    private Response handleGuest(String src, RemoteLogic.HttpRequest req) throws Exception {
        Map<String, Object> body = parseBodyObject(req.body);
        String pkg = Json.str(body, "pkg", "").trim();
        Object actionObj = body.get("action");
        String actionJson;
        if (actionObj instanceof Map) actionJson = Json.write(actionObj);
        else if (actionObj instanceof String) actionJson = (String) actionObj;
        else return new Response(400, false,
                "缺少 action（guest_action JSON，如 {\"pkg\":\"com.xingin.xhs\",\"action\":{\"action\":\"snapshot\"}} 读控件树，"
                        + "或 {\"action\":{\"action\":\"click\",\"text\":\"首页\"}}）");
        if (!RemoteLogic.validPackage(pkg))
            return new Response(400, false, "pkg 不合法：「" + pkg + "」");
        Host h = host();
        if (h == null) {
            logRemote(src, "POST /guest " + pkg, "503 Agent 界面未打开");
            return new Response(503, false, "Agent 界面未打开，远程执行不可用（请在手机上打开 Agent 页后重试）");
        }
        // 危险判定+手机端确认在宿主 executeGuest 内经 HarnessTools.executeGuestAction 完成
        //（peek 目标控件 + Action.isDangerous + confirmDangerTimed 60s 超时）。
        String result = h.executeGuest(pkg, actionJson);
        int status = 200;
        boolean ok = true;
        if (result == null) { result = ""; ok = false; }
        else if (result.startsWith("远程危险动作确认超时")) { status = 408; ok = false; }
        else if (result.startsWith("用户拒绝")) { status = 403; ok = false; }
        else if (result.startsWith("失败")) { ok = false; }
        logRemote(src, "POST /guest " + pkg + " " + RemoteLogic.summarize(actionJson, 120),
                RemoteLogic.summarize(result, 160));
        return new Response(status, ok, result);
    }

    private static Map<String, Object> parseBodyObject(String body) {
        if (body == null || body.trim().isEmpty())
            throw new IllegalArgumentException("请求体为空（需要 JSON 对象）");
        Object v = Json.parse(body.trim());
        if (!(v instanceof Map)) throw new IllegalArgumentException("请求体须为 JSON 对象");
        return Json.castMap(v);
    }

    private String appVersion() {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private void writeResponse(OutputStream out, int status, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 408: return "Request Timeout";
            case 429: return "Too Many Requests";
            case 503: return "Service Unavailable";
            case 504: return "Gateway Timeout";
            default: return "Internal Server Error";
        }
    }

    /** 操作日志：AppLog（内存环+container.log，日志页可见）+ filesDir/remote.log。令牌永不入日志。 */
    private synchronized void logRemote(String src, String what, String resultSummary) {
        String line = "[Remote] " + src + " " + what + " -> " + resultSummary;
        AppLog.log(line);
        try (FileWriter w = new FileWriter(new File(ctx.getFilesDir(), "remote.log"), true)) {
            w.write(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date())
                    + "  " + line + "\n");
        } catch (Exception ignored) {}
    }
}
