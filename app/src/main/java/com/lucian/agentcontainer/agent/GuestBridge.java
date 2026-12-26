package com.lucian.agentcontainer.agent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Process;
import com.lucian.agentcontainer.AppLog;
import com.lucian.agentcontainer.Catalog;
import com.lucian.agentcontainer.Engine;
import com.lucian.agentcontainer.GuestApps;
import com.lucian.agentcontainer.harness.AppAdapters;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 宿主侧桥接：发现客人进程的 Agent 服务（注册表扫描 + ping 校验 guest 包名），
 * 把 Agent 动作分发到客人进程执行；文件/授权类动作在宿主侧直接对虚拟目录操作。
 */
public final class GuestBridge implements AgentLoop.Controller {
    private final Context ctx;
    private final String targetPkg;
    private String socketName;
    private Node lastTree;
    private String lastActivity = "";
    private String lastHealNote = "";
    private String lastDiag = "";
    private String lastPingInfo = "";
    private String lastFreezerNote = "";
    private long lastMainBeatAgeMs = -1;

    public GuestBridge(Context ctx, String targetPkg) {
        this.ctx = ctx.getApplicationContext();
        this.targetPkg = targetPkg;
    }

    /** 虚拟根：与 Bcore BEnvironment 一致，cacheDir 父目录/blackbox。 */
    public File virtualRoot() {
        File parent = ctx.getCacheDir().getParentFile();
        return new File(parent, "blackbox");
    }

    public File guestDataDir(String pkg) {
        return new File(virtualRoot(), "data/user/0/" + pkg);
    }

    /** 注册表扫描目录：宿主 filesDir、虚拟根、目标 guest 数据目录，及全部 guest 数据目录
     *  （客人进程 filesDir 经引擎 IO 重定向后落点在虚拟数据目录，多侧都扫防路径不一致）。 */
    List<File> registryDirs() {
        List<File> dirs = new ArrayList<>();
        dirs.add(new File(ctx.getFilesDir(), "agent-servers"));
        dirs.add(new File(virtualRoot(), "agent-servers"));
        dirs.add(new File(guestDataDir(targetPkg), "files/agent-servers"));
        File userDir = new File(virtualRoot(), "data/user/0");
        File[] guests = userDir.listFiles();
        if (guests != null) for (File g : guests) {
            if (g.isDirectory()) dirs.add(new File(g, "files/agent-servers"));
        }
        return dirs;
    }

    List<GuestHeal.Entry> scanRegistry() {
        List<GuestHeal.Entry> out = new ArrayList<>();
        for (File dir : registryDirs()) {
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.getName().endsWith(".json")) continue;
                try {
                    String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                    Map<String, Object> m = Json.castMap(Json.parse(text));
                    GuestHeal.Entry e = new GuestHeal.Entry();
                    e.pid = Json.integer(m, "pid", 0);
                    e.socket = Json.str(m, "socket", "");
                    e.process = Json.str(m, "process", "");
                    e.guestPackage = Json.str(m, "guestPackage", "");
                    e.ts = m.get("ts") instanceof Number ? ((Number) m.get("ts")).longValue() : 0;
                    e.mainBeatTs = m.get("mainBeatTs") instanceof Number
                            ? ((Number) m.get("mainBeatTs")).longValue() : 0;
                    e.seq = m.get("seq") instanceof Number ? ((Number) m.get("seq")).longValue() : 0;
                    e.source = dir.getPath();
                    e.file = f.getAbsolutePath();
                    out.add(e);
                } catch (Exception ignored) {}
            }
        }
        gcRegistry(out);
        return out;
    }

    private static volatile long lastGcMs;

    /** 注册表 GC（v0.4.9）：103 条堆积清理，30s 节流；删过期/重复/超上限
     *  条目文件（GuestHeal.planRegistryGc 纯逻辑计划）。扫描在 heal 轮询里
     *  高频调用，不节流会自己制造 IO 压力。 */
    private void gcRegistry(List<GuestHeal.Entry> entries) {
        long now = System.currentTimeMillis();
        if (now - lastGcMs < 30000) return;
        lastGcMs = now;
        try {
            List<GuestHeal.Entry> drop = GuestHeal.planRegistryGc(entries, now);
            int deleted = 0;
            for (GuestHeal.Entry e : drop) {
                if (e.file != null && !e.file.isEmpty()
                        && new File(e.file).delete()) deleted++;
            }
            if (deleted > 0) AppLog.log("[GuestHeal] 注册表 GC 删除 " + deleted
                    + " 条过期/重复条目（扫描 " + entries.size() + " 条）");
            entries.removeAll(drop);
        } catch (Throwable ignored) {}
    }

    /**
     * 发现客人进程 Agent 服务（v0.4.7 注册多通道，任一通即可）：
     * ①确定性包名 socket 直探（绕注册表文件/IO 重定向）；
     * ②注册表文件扫描 + ping 证据判定（放宽：条目/Activity/进程名任一精确）；
     * ③广播探活（宿主发 PROBE，客人回 HERE 带 socket）。
     * 每通道结果都进诊断，注册超时时能定位卡在哪一层。
     */
    public String discover() {
        long now = System.currentTimeMillis();
        StringBuilder diag = new StringBuilder();
        diag.append("宿主 ABI=").append(String.join(",", Build.SUPPORTED_ABIS))
                .append(" 进程").append(Process.is64Bit() ? "64" : "32").append("位 target=").append(targetPkg);

        // ①包名 socket 直探
        String pkgSock = GuestHeal.pkgSocketName(targetPkg);
        String hit = tryPing(pkgSock, null, diag, "包名socket");
        if (hit != null) { lastDiag = diag.toString(); return hit; }

        // ②注册表文件
        List<GuestHeal.Entry> entries = scanRegistry();
        List<GuestHeal.Entry> cands = GuestHeal.matchCandidates(
                entries, targetPkg, ctx.getPackageName(), now, 15000);
        diag.append("\n注册表条目 ").append(entries.size()).append(" 个，候选 ").append(cands.size());
        // v0.4.9：诊断只列前 12 条，103 条全拼进字符串本身就是宿主负担
        int shown = 0;
        for (GuestHeal.Entry e : entries) {
            if (++shown > 12) { diag.append("\n  …其余 ").append(entries.size() - 12).append(" 条略"); break; }
            diag.append("\n  ").append(e.describe(now));
        }
        for (GuestHeal.Entry e : cands) {
            hit = tryPing(e.socket, e, diag, "注册表");
            if (hit != null) { lastDiag = diag.toString(); return hit; }
        }

        // v0.4.8 freezer 判定：条目在但心跳停滞+ping 不通 → 疑似冻结，诊断明示
        GuestHeal.Entry exact = null;
        for (GuestHeal.Entry e : entries) {
            if (targetPkg.equals(e.guestPackage)
                    && (exact == null || e.ts > exact.ts)) exact = e;
        }
        long hbAge = exact == null || exact.ts <= 0 ? -1 : Math.max(0, now - exact.ts);
        long mainAge = exact == null || exact.mainBeatTs <= 0 ? -1
                : Math.max(0, now - exact.mainBeatTs);
        com.lucian.agentcontainer.harness.FreezerLogic.Result fr =
                com.lucian.agentcontainer.harness.FreezerLogic.assess(
                        exact != null, hbAge, false, mainAge);
        lastFreezerNote = fr.describe();
        diag.append("\n  [freezer] ").append(lastFreezerNote)
                .append("；").append(keepAliveStatus());

        // ③广播探活
        hit = broadcastProbe(diag);
        lastDiag = diag.toString();
        return hit;
    }

    /** ping 一个 socket 并按证据判定接受/拒绝；接受返回 socket 名。 */
    /** ping 超时（v0.4.9）：旧版与动作共用 15s，冻结/死进程的 socket
     *  connect 成功但永不回，逐个候选等满 15s 把注册拖到 31-107s。
     *  ping 只探活，1.2s 不回即判不通换下一通道。 */
    static final int PING_TIMEOUT_MS = 1200;

    private String tryPing(String sock, GuestHeal.Entry entry, StringBuilder diag, String channel) {
        try {
            Map<String, Object> resp = sendTo(sock, GuestAgentServer.request("ping"), PING_TIMEOUT_MS);
            String guest = Json.str(resp, "guestPackage", "");
            String activityPkg = Json.str(resp, "activityPackage", "");
            String process = Json.str(resp, "process", entry == null ? "" : entry.process);
            String accept = GuestHeal.acceptPing(targetPkg, guest,
                    entry == null ? "" : entry.guestPackage, activityPkg, process);
            diag.append("\n  [").append(channel).append("] ping ").append(sock)
                    .append(" -> guest=").append(guest).append(" activityPkg=").append(activityPkg)
                    .append(" process=").append(process)
                    .append(accept == null ? " 拒绝（证据不足，防串 guest）" : " 接受（" + accept + "）");
            if (accept != null) {
                socketName = sock;
                Object mba = resp.get("mainBeatAgeMs");
                lastMainBeatAgeMs = mba instanceof Number ? ((Number) mba).longValue() : -1;
                lastPingInfo = "pid=" + Json.integer(resp, "pid", entry == null ? 0 : entry.pid)
                        + " process=" + process + " 通道=" + channel
                        + " 主线程心跳年龄=" + lastMainBeatAgeMs + "ms";
                // ping 通但主线程停滞 = ANR 嫌疑，诊断明示（非冻结）
                com.lucian.agentcontainer.harness.FreezerLogic.Result fr =
                        com.lucian.agentcontainer.harness.FreezerLogic.assess(
                                true, 0, true, lastMainBeatAgeMs);
                if (fr.kind == com.lucian.agentcontainer.harness.FreezerLogic.Kind.MAIN_BLOCKED) {
                    lastFreezerNote = fr.describe();
                    diag.append("\n  [freezer/ANR] ").append(lastFreezerNote);
                } else {
                    lastFreezerNote = "";
                }
                return sock;
            }
        } catch (Exception ex) {
            diag.append("\n  [").append(channel).append("] ping ").append(sock).append(" 失败：")
                    .append(ex.getClass().getSimpleName()).append(": ").append(ex.getMessage());
        }
        return null;
    }

    /** 广播探活：发 PROBE 等 HERE 回复（最多 900ms），拿到 socket 再 ping 确认。 */
    private String broadcastProbe(StringBuilder diag) {
        final String[] found = {null};
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                String guest = intent.getStringExtra("guestPackage");
                if (targetPkg.equals(guest)) {
                    String s = intent.getStringExtra("socket");
                    if (s != null && !s.isEmpty()) found[0] = s;
                    latch.countDown();
                }
            }
        };
        try {
            ctx.registerReceiver(receiver, new IntentFilter(GuestAgentServer.ACTION_HERE));
            Intent probe = new Intent(GuestAgentServer.ACTION_PROBE);
            probe.putExtra("targetPkg", targetPkg);
            ctx.sendBroadcast(probe);
            latch.await(400, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable e) {
            diag.append("\n  [广播] 探活异常：").append(e.getClass().getSimpleName())
                    .append(": ").append(e.getMessage());
        } finally {
            try { ctx.unregisterReceiver(receiver); } catch (Throwable ignored) {}
        }
        diag.append("\n  [广播] 探活回复 socket=").append(found[0]);
        if (found[0] == null) return null;
        return tryPing(found[0], null, diag, "广播");
    }

    private GuestHeal.Ops healOps() {
        return new GuestHeal.Ops() {
            @Override public String discoverPing() { return discover(); }
            @Override public String launch() { return GuestApps.launch(ctx, targetPkg); }
            @Override public void sleep(long ms) {
                try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            @Override public long now() { return System.currentTimeMillis(); }
        };
    }

    /**
     * 自愈确保客人进程可用：未注册则自动经引擎启动并等待注册（25s，10s 未注册重拉一次）。
     * 成功返回说明（是否自动启动/等待时长）；失败抛带真实原因的异常（引擎返回+注册表诊断）。
     */
    public String ensureRunning() throws Exception {
        if (targetPkg == null || targetPkg.isEmpty())
            throw new IllegalStateException("未选择目标 App");
        GuestHeal.Result r = GuestHeal.heal(healOps(),
                GuestHeal.DEFAULT_TIMEOUT_MS, GuestHeal.DEFAULT_POLL_MS, GuestHeal.DEFAULT_RELAUNCH_AFTER_MS);
        AppLog.log("[GuestHeal] " + r.summary(targetPkg) + " attempts=" + r.attempts);
        if (!r.ok) {
            AppLog.log("[GuestHeal] 注册诊断：\n" + lastDiag);
            String classify = com.lucian.agentcontainer.harness.CrashClassify
                    .classify(r.launchResult + "\n" + lastDiag).describe();
            throw new IllegalStateException(r.summary(targetPkg)
                    + "。注册诊断（三通道：包名socket/注册表/广播）：" + lastDiag
                    + "。归因：" + classify
                    + (lastFreezerNote.isEmpty() ? "" : "。冻结判定：" + lastFreezerNote)
                    + "。可能原因：guest 启动后崩溃/被系统杀/被 freezer 冻结、引擎未拉起 stub 进程、或客人进程 Agent 服务未注册（日志页搜 GuestHeal/Agent 服务）；/保活 看保活自检");
        }
        lastHealNote = r.launched ? "（" + r.summary(targetPkg) + "；" + lastPingInfo + "）\n" : "";
        return r.summary(targetPkg);
    }

    /** 只等待注册（open_page 已发启动指令后用）。返回是否注册成功。 */
    public boolean waitRegistered(long timeoutMs) {
        GuestHeal.Result r = GuestHeal.waitRegistered(healOps(), timeoutMs, GuestHeal.DEFAULT_POLL_MS);
        AppLog.log("[GuestHeal] 等待注册 " + targetPkg + " ok=" + r.ok + " waited=" + r.waitedMs + "ms");
        if (!r.ok) AppLog.log("[GuestHeal] 注册表诊断：\n" + lastDiag);
        return r.ok;
    }

    public String lastDiag() { return lastDiag; }

    public String lastFreezerNote() { return lastFreezerNote; }

    /**
     * BlackBox 保活自检（v0.4.8）：daemon 前台服务是否在跑 + 电池优化是否不受限制。
     * freezer 冻结的预防面：daemon 已在 App 配置开启，这里实查并给用户提示。
     */
    public String keepAliveStatus() {
        boolean daemon = false;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (android.app.ActivityManager.RunningServiceInfo s
                        : am.getRunningServices(100)) {
                    if (s.service != null && s.service.getClassName().contains("DaemonService")) {
                        daemon = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        boolean batteryFree = false;
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) batteryFree = pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable ignored) {}
        return com.lucian.agentcontainer.harness.FreezerLogic.keepAliveAdvice(daemon, batteryFree);
    }

    /** 最近一次 snapshot 的控件树（本地命令校验序号/找搜索框用），无则 null。 */
    public Node lastTree() { return lastTree; }

    public String lastActivity() { return lastActivity; }

    public String targetPkg() { return targetPkg; }

    public Map<String, Object> send(Map<String, Object> req) throws Exception {
        ensureRunning();
        try {
            return sendTo(socketName, req);
        } catch (Exception e) {
            // v0.4.8 ANR 降级：主线程超时不立即重发压主线程，直接上抛归因
            if (com.lucian.agentcontainer.harness.AnrLogic.isMainTimeout(e.getMessage())) throw e;
            // 进程可能刚退出：清缓存自愈重拉一次再重试
            AppLog.log("[GuestHeal] 发送失败自愈重试：" + e.getMessage());
            socketName = null;
            ensureRunning();
            return sendTo(socketName, req);
        }
    }

    private Map<String, Object> sendTo(String sock, Map<String, Object> req) throws Exception {
        return sendTo(sock, req, 15000);
    }

    private Map<String, Object> sendTo(String sock, Map<String, Object> req, int timeoutMs)
            throws Exception {
        try (LocalSocket s = new LocalSocket()) {
            s.connect(new LocalSocketAddress(sock, LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(timeoutMs);
            OutputStream os = s.getOutputStream();
            os.write((Json.write(req) + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            if (line == null) throw new IllegalStateException("客人进程无响应");
            return Json.castMap(Json.parse(line));
        }
    }

    /**
     * snapshot（v0.4.8 等首帧 + UI 归因）：控件稀疏/空/无 Activity 时轮询等首帧
     * （预算 4.2s，700ms 间隔），不再首帧未到就报 UI 不出；最终仍异常时附
     * UiDiag 归因（首帧/隐私弹窗/自绘/ANR）并落桌面状态角标。ANR 超时降级：
     * 不高频重试，隔 AnrLogic 建议间隔只重试一次。
     */
    @Override public String snapshot() throws Exception {
        long start = System.currentTimeMillis();
        long budgetMs = 4200;
        int attempt = 0;
        while (true) {
            attempt++;
            Map<String, Object> resp;
            try {
                resp = send(GuestAgentServer.request("tree"));
            } catch (Exception e) {
                if (com.lucian.agentcontainer.harness.AnrLogic.isMainTimeout(e.getMessage())
                        && attempt == 1) {
                    long retryAfter = com.lucian.agentcontainer.harness.AnrLogic
                            .assess(FreezerLogicStaleAge()).retryAfterMs;
                    AppLog.log("[ANR] tree 主线程超时，降级等待 " + retryAfter + "ms 后重试一次");
                    Thread.sleep(Math.max(1000, retryAfter));
                    continue;
                }
                // v0.4.9 控件无返回归因（B站/微博/抖音/网易云/闲鱼）：
                // 不再抛原始异常，分类主线程超时/socket 超时/进程死/连接失败，
                // 附心跳与冻结判定落角标，逐 App 可区分转译/引擎/App。
                String note0 = lastHealNote;
                lastHealNote = "";
                com.lucian.agentcontainer.harness.SnapshotDiag.NoReturn nr =
                        com.lucian.agentcontainer.harness.SnapshotDiag.classifyNoReturn(
                                e.getClass().getSimpleName() + ": " + e.getMessage(),
                                lastMainBeatAgeMs, lastFreezerNote);
                AppLog.log("[SnapshotDiag] " + targetPkg + " " + nr.kind + " " + e.getMessage());
                try {
                    GuestApps.recordState(ctx, targetPkg,
                            nr.kind == com.lucian.agentcontainer.harness.SnapshotDiag.NoReturnKind.MAIN_TIMEOUT
                                    ? com.lucian.agentcontainer.harness.GuestState.State.ANR
                                    : com.lucian.agentcontainer.harness.GuestState.State.UI_BLANK,
                            nr.describe());
                } catch (Throwable ignored) {}
                return note0 + "页面：" + lastActivity
                        + "\n（控件无返回：" + e.getMessage() + "）"
                        + "\n[UI归因] " + nr.describe()
                        + uiBlockNote(null, nr.kind.name());
            }
            String note = lastHealNote;
            lastHealNote = "";
            Object result = resp.get("result");
            if (!(result instanceof Map)) {
                com.lucian.agentcontainer.harness.SnapshotDiag.NoReturn nr =
                        com.lucian.agentcontainer.harness.SnapshotDiag.classifyNoReturn(
                                "控件树无返回", lastMainBeatAgeMs, lastFreezerNote);
                return note + "（控件树无返回）\n[UI归因] " + nr.describe()
                        + uiBlockNote(null, nr.kind.name());
            }
            Map<String, Object> m = Json.castMap(result);
            lastActivity = Json.str(m, "activity", "");
            Object mba = m.get("mainBeatAgeMs");
            if (mba instanceof Number) lastMainBeatAgeMs = ((Number) mba).longValue();
            String err = Json.str(m, "error", "");
            int nodeCount = Json.integer(m, "nodeCount", 0);
            Object tree = m.get("tree");
            Node parsed = tree instanceof Map ? Node.fromJson(Json.castMap(tree)) : null;
            int interesting = parsed == null ? 0 : parsed.countInteresting();
            com.lucian.agentcontainer.harness.UiDiag.Result diag =
                    com.lucian.agentcontainer.harness.UiDiag.assess(
                            lastActivity, nodeCount, interesting,
                            parsed == null ? java.util.Collections.emptyList() : parsed.collectTexts(),
                            parsed == null ? java.util.Collections.emptyList() : parsed.collectNotes(),
                            lastMainBeatAgeMs);
            long waited = System.currentTimeMillis() - start;
            if (com.lucian.agentcontainer.harness.UiDiag.shouldWaitFirstFrame(
                    diag.kind, waited, budgetMs)) {
                AppLog.log("[UiDiag] " + targetPkg + " " + diag.kind
                        + " 等首帧 attempt=" + attempt + " waited=" + waited + "ms");
                Thread.sleep(700);
                continue;
            }
            if (!err.isEmpty() && parsed == null) {
                lastTree = null;
                recordUiState(diag);
                return note + "页面：" + lastActivity + "\n（" + err + "）"
                        + "\n[UI归因] " + diag.describe() + uiBlockNote(diag.kind.name(), null)
                        + (waited > 0 ? "（等首帧 " + waited + "ms）" : "");
            }
            if (parsed != null) {
                lastTree = parsed;
                recordUiState(diag);
                String hint = AppAdapters.snapshotHint(targetPkg, lastTree.collectTexts());
                String diagNote = diag.kind
                        == com.lucian.agentcontainer.harness.UiDiag.Kind.OK
                        ? "" : "\n[UI归因] " + diag.describe()
                                + uiBlockNote(diag.kind.name(), null);
                boolean truncated = Json.bool(m, "truncated", false);
                return note + "页面：" + lastActivity + "（控件 " + nodeCount
                        + " 个，有信息量 " + interesting + " 个"
                        + (truncated ? "，遍历预算截断" : "")
                        + (waited > 700 ? "，等首帧 " + waited + "ms" : "") + "）\n"
                        + lastTree.toPromptText(200) + hint + diagNote;
            }
            lastTree = null;
            recordUiState(diag);
            return note + "页面：" + lastActivity + "\n（控件树为空）\n[UI归因] " + diag.describe()
                    + uiBlockNote(diag.kind.name(), null);
        }
    }

    /**
     * UI 不出攻坚区分（v0.4.9，9/12 UI）：结合崩溃归因与 guest ABI 形态
     * （只有 ARM 库 + x86 宿主靠转译）判转译/引擎/App/弹窗/自绘。
     * guest ABI 形态从装入状态角标与 guest APK lib 目录粗判，证据不足如实待归因。
     */
    private String uiBlockNote(String uiKind, String noReturnKind) {
        try {
            String crashKind = com.lucian.agentcontainer.harness.CrashClassify
                    .classify(lastDiag + "\n" + lastFreezerNote).kind.name();
            boolean hostX86 = false;
            for (String abi : Build.SUPPORTED_ABIS) if (abi.startsWith("x86")) hostX86 = true;
            boolean armOnly = false;
            com.lucian.agentcontainer.harness.GuestState.Entry st =
                    GuestApps.states(ctx).get(targetPkg);
            if (st != null && (st.state
                    == com.lucian.agentcontainer.harness.GuestState.State.TRANSLATED
                    || st.state
                    == com.lucian.agentcontainer.harness.GuestState.State.ABI_WARN)) {
                armOnly = true;
            }
            String ui = uiKind;
            if (ui == null && noReturnKind != null) {
                ui = "MAIN_TIMEOUT".equals(noReturnKind) ? "ANR_SUSPECT" : "EMPTY_TREE";
            }
            com.lucian.agentcontainer.harness.SnapshotDiag.UiBlock block =
                    com.lucian.agentcontainer.harness.SnapshotDiag.classifyUiBlock(
                            ui, crashKind, armOnly, hostX86);
            return "\n[攻坚区分] " + block.describe();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static long FreezerLogicStaleAge() {
        return com.lucian.agentcontainer.harness.FreezerLogic.HEARTBEAT_STALE_MS + 1;
    }

    /** UI 归因落桌面角标（UI 不出/ANR）；恢复正常时清这两类标记。 */
    private void recordUiState(com.lucian.agentcontainer.harness.UiDiag.Result diag) {
        try {
            switch (diag.kind) {
                case ANR_SUSPECT:
                    GuestApps.recordState(ctx, targetPkg,
                            com.lucian.agentcontainer.harness.GuestState.State.ANR, diag.describe());
                    break;
                case FIRST_FRAME_PENDING:
                case EMPTY_TREE:
                case NO_ACTIVITY:
                    GuestApps.recordState(ctx, targetPkg,
                            com.lucian.agentcontainer.harness.GuestState.State.UI_BLANK, diag.describe());
                    break;
                case OK:
                    com.lucian.agentcontainer.harness.GuestState.Entry e =
                            GuestApps.states(ctx).get(targetPkg);
                    if (e != null && (e.state
                            == com.lucian.agentcontainer.harness.GuestState.State.UI_BLANK
                            || e.state
                            == com.lucian.agentcontainer.harness.GuestState.State.ANR
                            || e.state
                            == com.lucian.agentcontainer.harness.GuestState.State.FROZEN)) {
                        GuestApps.recordState(ctx, targetPkg,
                                com.lucian.agentcontainer.harness.GuestState.State.OK, "");
                    }
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {}
    }

    /** 打开目标 App 并等 Agent 服务注册确认（真启动证据，不口头承诺）。 */
    public String openAndWait(String pkg) throws Exception {
        if (pkg != null && !pkg.isEmpty() && !pkg.equals(targetPkg)) {
            return new GuestBridge(ctx, pkg).openAndWait(pkg);
        }
        String heal = ensureRunning();
        return "已打开 " + targetPkg + "：" + heal + "（" + lastPingInfo
                + "）。随后用 guest_snapshot 读当前页面确认。";
    }

    @Override public String peekTarget(Action a) {
        if (lastTree == null) return "";
        Node hit = null;
        if (a.index >= 0) hit = lastTree.findByIndex(a.index);
        if (hit == null && !a.id.isEmpty()) hit = lastTree.findById(a.id);
        if (hit == null && !a.text.isEmpty() && "click".equals(a.type)) hit = lastTree.findByText(a.text);
        return hit == null ? "" : (hit.text + " " + hit.desc).trim();
    }

    @Override public String execute(Action a) throws Exception {
        switch (a.type) {
            case "open_app": {
                String pkg = a.pkg.isEmpty() ? targetPkg : a.pkg;
                socketName = null;
                // 自愈启动并等注册确认；失败抛真实原因，不口头报已启动
                return openAndWait(pkg);
            }
            case "open_page": {
                String pkg = a.pkg.isEmpty() ? targetPkg : a.pkg;
                String r;
                if (a.page.contains("://")) r = Engine.openDeepLink(ctx, a.page);
                else r = Engine.openActivity(ctx, pkg, a.page);
                // 页面指令会拉起客人进程，等 Agent 服务注册确认后再报
                GuestBridge b = pkg.equals(targetPkg) ? this : new GuestBridge(ctx, pkg);
                boolean registered = b.waitRegistered(15000);
                if (registered) {
                    socketName = b.socketName;
                    return r + "；客人进程 Agent 服务已注册（" + b.lastPingInfo + "），用 guest_snapshot 确认当前页面";
                }
                return "失败：" + r + "，但等待客人进程 Agent 服务注册超时（15s）。注册表诊断：" + b.lastDiag;
            }
            case "snapshot": {
                // v0.4.8：/guest snapshot 动作（远程/本地/模型 guest_action 统一路径）
                String pkg = a.pkg.isEmpty() ? targetPkg : a.pkg;
                if (!pkg.equals(targetPkg)) return new GuestBridge(ctx, pkg).snapshot();
                return snapshot();
            }
            case "key": {
                Map<String, Object> req = GuestAgentServer.request("key");
                // v0.4.9：key 与 text 双写，guest 侧任一字段都认，back 不变 enter
                String k = a.text.isEmpty() ? "enter" : a.text;
                req.put("key", k);
                req.put("text", k);
                Map<String, Object> resp = send(req);
                if (!Json.bool(resp, "ok", false)) return "失败：" + Json.str(resp, "error", "未知");
                Thread.sleep(700);
                return String.valueOf(resp.get("result"));
            }
            case "click":
            case "input":
            case "swipe":
            case "back": {
                Map<String, Object> req = GuestAgentServer.request(a.type);
                req.put("index", a.index);
                req.put("id", a.id);
                req.put("text", a.text);
                req.put("direction", a.direction);
                Map<String, Object> resp = send(req);
                if (!Json.bool(resp, "ok", false)) return "失败：" + Json.str(resp, "error", "未知");
                Thread.sleep(700);
                return String.valueOf(resp.get("result"));
            }
            case "wait":
                Thread.sleep(a.ms);
                return "已等待 " + a.ms + "ms";
            case "send_broadcast":
            case "call_provider": {
                Map<String, Object> req = GuestAgentServer.request(
                        "send_broadcast".equals(a.type) ? "broadcast" : "provider");
                req.put("text", a.text);
                req.put("component", a.component);
                req.put("op", a.op);
                req.put("uri", a.uri);
                req.put("where", a.where);
                if (a.values != null) req.put("values", a.values);
                Map<String, Object> resp = send(req);
                if (!Json.bool(resp, "ok", false)) return "失败：" + Json.str(resp, "error", "未知");
                return String.valueOf(resp.get("result"));
            }
            case "grant_permission":
                return grantPermission(a.pkg.isEmpty() ? targetPkg : a.pkg, a.permission);
            case "list_guest_dir":
                return listGuestDir(a.uri);
            case "read_guest_file":
                return readGuestFile(a.uri);
            default:
                return "失败：不支持的动作 " + a.type;
        }
    }

    /**
     * 虚拟系统内授予权限：写入虚拟根 system/agent-grants.txt（pkg|permission），
     * Bcore 的 checkPermission 钩子（已改造）据此对 guest 返回 GRANTED；
     * 真实系统权限仍取决于宿主 uid 是否持有（宿主 Manifest 已声明常用危险权限，需用户在系统设置授予宿主）。
     */
    public String grantPermission(String pkg, String permission) {
        try {
            File dir = new File(virtualRoot(), "system");
            dir.mkdirs();
            File f = new File(dir, "agent-grants.txt");
            String line = pkg + "|" + permission;
            String existing = f.exists() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            if (!existing.contains(line)) {
                Files.write(f.toPath(), (existing + line + "\n").getBytes(StandardCharsets.UTF_8));
            }
            AppLog.log("虚拟授权 " + pkg + " " + permission);
            return "已在虚拟系统内授予 " + pkg + " 权限 " + permission
                    + "（guest checkPermission 将返回已授予；真实硬件/系统能力还需宿主本身持有该权限）";
        } catch (Exception e) {
            return "失败：虚拟授权写入失败 " + e.getMessage();
        }
    }

    public List<String> grantedPermissions(String pkg) {
        List<String> out = new ArrayList<>();
        try {
            File f = new File(virtualRoot(), "system/agent-grants.txt");
            if (!f.exists()) return out;
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String[] p = line.split("\\|", 2);
                if (p.length == 2 && p[0].equals(pkg)) out.add(p[1]);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private File resolveGuestPath(String rel) throws Exception {
        File base = guestDataDir(targetPkg).getCanonicalFile();
        File f = new File(base, rel).getCanonicalFile();
        if (!f.getPath().startsWith(base.getPath())) throw new IllegalArgumentException("路径越界，拒绝");
        return f;
    }

    public String listGuestDir(String rel) {
        try {
            File dir = resolveGuestPath(rel.isEmpty() ? "." : rel);
            if (!dir.exists()) return "失败：客人数据目录不存在 " + dir.getPath() + "（guest 可能尚未运行或引擎布局不同）";
            StringBuilder sb = new StringBuilder("客人数据目录 ").append(dir.getPath()).append('\n');
            File[] kids = dir.listFiles();
            if (kids == null || kids.length == 0) sb.append("（空）");
            else for (File k : kids) {
                sb.append(k.isDirectory() ? "[目录] " : "[文件] ").append(k.getName());
                if (k.isFile()) sb.append("  ").append(k.length()).append(" B");
                sb.append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return "失败：" + e.getMessage();
        }
    }

    public String readGuestFile(String rel) {
        try {
            File f = resolveGuestPath(rel);
            if (!f.isFile()) return "失败：文件不存在 " + f.getPath();
            if (f.length() > 1024 * 1024) return "失败：文件过大（" + f.length() + " B），只读上限 1MB";
            byte[] data;
            try (FileInputStream in = new FileInputStream(f)) { data = in.readAllBytes(); }
            for (byte b : data) if (b == 0) return "（二进制文件 " + f.length() + " B，不以文本返回）";
            return Node.clip(new String(data, StandardCharsets.UTF_8), 8000);
        } catch (Exception e) {
            return "失败：" + e.getMessage();
        }
    }

    /** 动作目录文本（页面/广播/Provider/声明权限），喂给模型规划。 */
    public String catalogText(File apk) {
        if (apk == null || !apk.exists()) return "（本地无客人 APK 副本，动作目录不可用；可先 open_app 后靠控件树操作）";
        Catalog.Result r = Catalog.analyze(ctx, apk);
        StringBuilder sb = new StringBuilder(r.summary).append('\n');
        for (Catalog.Action act : r.actions) sb.append("页面 ").append(act.cls).append(act.exported ? "（已导出）" : "（未导出）").append('\n');
        for (String s : r.receivers) sb.append("广播接收器 ").append(s).append('\n');
        for (String s : r.providers) sb.append("Provider ").append(s).append('\n');
        for (String s : r.permissions) sb.append("声明权限 ").append(s).append('\n');
        return sb.toString();
    }

    public Map<String, Object> pingInfo() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            String sock = discover();
            m.put("socket", sock);
            if (sock != null) m.putAll(send(GuestAgentServer.request("ping")));
        } catch (Exception e) {
            m.put("error", e.getMessage());
        }
        return m;
    }
}
