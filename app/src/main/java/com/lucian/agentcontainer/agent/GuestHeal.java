package com.lucian.agentcontainer.agent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * guest 操控自愈纯逻辑（无 Android 依赖，JVM 可测）：
 * 注册表条目匹配 + 「未注册→自动启动→轮询等待→(超时前重拉一次)→成功/失败给真实原因」状态机。
 * 背景（v0.4.3 真机）：guest 未启动时 guest_snapshot 直接失败，模型口头声称已打开；
 * 自愈后所有 guest 工具执行前先确保客人进程 Agent 服务已注册并 ping 通。
 */
public final class GuestHeal {
    private GuestHeal() {}

    /** 喂给模型的硬规则（Koog 系统提示与 v0.3 规划提示共用，防口头承诺）。 */
    public static final String PROMPT_RULES =
            "打开/操作 App 必须走 guest 工具：guest_snapshot 与 guest_action 会在目标 App 未启动时自动启动并等待其 Agent 服务注册，"
            + "snapshot 失败不是终点、不要就此放弃或让用户手动打开；"
            + "工具返回失败时如实汇报工具给出的真实原因，禁止在工具未成功、未读到控件树证据时声称已打开/已完成/已记好；"
            + "声称打开某 App 前必须有 guest_open_app 或 guest_snapshot 的成功结果（含页面名/控件文字）为据。";

    /** 注册表一条记录（客人进程周期写入的 JSON）。 */
    public static final class Entry {
        public int pid;
        public String socket = "";
        public String process = "";
        public String guestPackage = "";
        public long ts;
        public String source = "";
        /** v0.4.8：guest 主线程心跳时间戳（注册表带回），0=未知。 */
        public long mainBeatTs;
        public long seq;
        /** v0.4.9：注册表文件绝对路径（GC 删除过期条目用），扫描时填。 */
        public String file = "";
        public String describe(long now) {
            long age = ts <= 0 ? -1 : Math.max(0, (now - ts) / 1000);
            long mainAge = mainBeatTs <= 0 ? -1 : Math.max(0, (now - mainBeatTs) / 1000);
            return "pid=" + pid + " process=" + process + " guest=" + guestPackage
                    + " socket=" + socket + " age=" + age + "s mainBeatAge=" + mainAge
                    + "s seq=" + seq + " @" + source;
        }
    }

    /** 确定性包名 socket（注册多通道之一）：客人进程按 guest 包名绑定，
     *  宿主无需注册表文件即可直探，绕开 IO 重定向落点不一致。 */
    public static String pkgSocketName(String pkg) {
        return "agentcontainer-guest-" + pkg;
    }

    /**
     * ping 证据判定（v0.4.7 放宽）：旧版只认 ping 返回 guestPackage 精确相等，
     * 引擎 getAppPackageName 在部分进程/时机返回宿主包名或进程名时，明明进程活着
     * 也判注册超时。现任一证据成立即接受：ping guest 精确 / 注册表条目 guest 精确 /
     * 当前 Activity 包名精确 / 进程名以目标包名开头；全不成立才拒绝（防串到别的 guest）。
     * @return 接受理由，拒绝返回 null
     */
    public static String acceptPing(String targetPkg, String pingGuest, String entryGuest,
                                    String activityPkg, String process) {
        return acceptPing(targetPkg, pingGuest, entryGuest, activityPkg, process, "");
    }

    /**
     * v0.4.10 串包隔离：ping 明确报出别的 guest / 当前 Activity 属于别的 guest 时
     * 一律拒绝，哪怕注册表条目写着目标包名（旧 socket 被别的 stub 进程复用、
     * 注册表过期条目指向淘宝进程时，旧版靠 entryGuest 放宽会把淘宝控件当小红书返回）。
     * pingGuest 等于宿主包名视为未知（stub 早期 hint 未到），不算串包。
     * @return 串包原因，null=不串包
     */
    public static String isolationError(String targetPkg, String pingGuest,
                                        String activityPkg, String hostPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return "未选择目标 App";
        if (pingGuest != null && !pingGuest.isEmpty()
                && !targetPkg.equals(pingGuest) && !pingGuest.equals(hostPkg)) {
            return "串包隔离：目标 " + targetPkg + "，但客人进程自报 guest=" + pingGuest
                    + "，拒绝返回错包控件";
        }
        if (activityPkg != null && !activityPkg.isEmpty()
                && !targetPkg.equals(activityPkg) && !activityPkg.equals(hostPkg)) {
            return "串包隔离：目标 " + targetPkg + "，但当前 Activity 属于 " + activityPkg
                    + "（残留页/错进程），拒绝返回错包控件";
        }
        return null;
    }

    public static String acceptPing(String targetPkg, String pingGuest, String entryGuest,
                                    String activityPkg, String process, String hostPkg) {
        if (targetPkg == null || targetPkg.isEmpty()) return null;
        if (isolationError(targetPkg, pingGuest, activityPkg, hostPkg) != null) return null;
        if (targetPkg.equals(pingGuest)) return "ping guestPackage 精确匹配";
        if (targetPkg.equals(entryGuest)) return "注册表 guestPackage 精确匹配（ping 返回 " + pingGuest + "）";
        if (targetPkg.equals(activityPkg)) return "当前 Activity 包名精确匹配";
        if (process != null && (process.equals(targetPkg) || process.startsWith(targetPkg + ":"))) {
            return "进程名匹配 " + process;
        }
        return null;
    }

    /**
     * 多进程 ping 评分（v0.4.12 物理机实测）：guest 常有子进程
     * （淘宝第二进程/美团 :PinProcess/高德 :installerror）也注册 Agent
     * 服务，旧版并行 ping 首个接受即返回，子进程抢答后 snapshot 报
     * 「当前进程无 Activity」而主进程明明有页面。现收集全部候选按分选：
     * 有当前 Activity 的进程最高，其次主进程（进程名==包名），子进程最低。
     */
    public static int pingScore(String targetPkg, String activityPkg, String process) {
        int score = 0;
        if (targetPkg != null && targetPkg.equals(activityPkg)) score += 100;
        if (process != null && targetPkg != null) {
            if (process.equals(targetPkg)) score += 50;
            else if (process.startsWith(targetPkg + ":")) score += 10;
        }
        return score;
    }

    /**
     * 候选排序：新鲜精确匹配优先（ts 新→旧）；其次过期但 10 分钟内的精确匹配
     * （v0.4.7：心跳可能因主线程忙/进程冻结停滞，ping 实测才是真相，不再一刀切排除）；
     * 其次新鲜的非宿主条目；宿主自身条目排除；同 socket 去重。
     */
    public static List<Entry> matchCandidates(List<Entry> entries, String targetPkg,
                                              String hostPkg, long now, long freshMs) {
        List<Entry> exactFresh = new ArrayList<>();
        List<Entry> exactStale = new ArrayList<>();
        List<Entry> other = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        if (entries != null) for (Entry e : entries) {
            if (e == null || e.socket == null || e.socket.isEmpty()) continue;
            if (e.ts <= 0) continue;
            long age = now - e.ts;
            boolean exact = targetPkg != null && targetPkg.equals(e.guestPackage);
            if (exact && age > 10 * 60 * 1000L) continue;
            if (!exact && age > freshMs) continue;
            if (seen.put(e.socket, Boolean.TRUE) != null) continue;
            if (exact) (age <= freshMs ? exactFresh : exactStale).add(e);
            else if (e.guestPackage == null || !e.guestPackage.equals(hostPkg)) other.add(e);
        }
        Comparator<Entry> byTsDesc = (a, b) -> Long.compare(b.ts, a.ts);
        exactFresh.sort(byTsDesc);
        exactStale.sort(byTsDesc);
        other.sort(byTsDesc);
        exactFresh.addAll(exactStale);
        exactFresh.addAll(other);
        // v0.4.9：候选上限——注册表堆积时逐个 ping 旧 socket 会把注册拖到
        // 几十秒（31-107s 超时根因之一），只 ping 最有希望的前几个。
        if (exactFresh.size() > MAX_PING_CANDIDATES) {
            return new ArrayList<>(exactFresh.subList(0, MAX_PING_CANDIDATES));
        }
        return exactFresh;
    }

    /** 单次 discover 最多 ping 的注册表候选数。 */
    public static final int MAX_PING_CANDIDATES = 4;
    /** 注册表保留上限（条）：超出删最旧。 */
    public static final int REGISTRY_MAX_ENTRIES = 24;
    /** 注册表条目过期阈值：心跳超过此年龄且非该 guest 最新条目则删。 */
    public static final long REGISTRY_EXPIRE_MS = 10 * 60 * 1000L;
    /** 同一 guest 最多保留条目数（多进程/多目录副本）。 */
    public static final int REGISTRY_PER_GUEST_MAX = 3;

    /**
     * 注册表 GC 计划（v0.4.9，纯逻辑）：复测注册表堆到 103 条（每进程
     * pid.json × 多目录，进程死了文件不删），扫描+逐个 ping 拖慢注册。
     * 规则：同 socket 只留最新；同 guest 只留最新 3 条；过期（>10min）
     * 且非该 guest 最新一条的删；总量超 24 删最旧。返回应删除的条目。
     */
    public static List<Entry> planRegistryGc(List<Entry> entries, long now) {
        List<Entry> drop = new ArrayList<>();
        if (entries == null || entries.isEmpty()) return drop;
        List<Entry> sorted = new ArrayList<>(entries);
        sorted.sort((a, b) -> Long.compare(b.ts, a.ts));
        Map<String, Boolean> seenSocket = new LinkedHashMap<>();
        Map<String, Integer> perGuest = new LinkedHashMap<>();
        List<Entry> keep = new ArrayList<>();
        for (Entry e : sorted) {
            String guest = e.guestPackage == null ? "" : e.guestPackage;
            int guestCount = perGuest.getOrDefault(guest, 0);
            boolean expired = e.ts <= 0 || now - e.ts > REGISTRY_EXPIRE_MS;
            if (e.socket != null && !e.socket.isEmpty()
                    && seenSocket.put(e.socket, Boolean.TRUE) != null) {
                drop.add(e); continue;
            }
            if (guestCount >= REGISTRY_PER_GUEST_MAX) { drop.add(e); continue; }
            if (expired && guestCount >= 1) { drop.add(e); continue; }
            if (keep.size() >= REGISTRY_MAX_ENTRIES) { drop.add(e); continue; }
            perGuest.put(guest, guestCount + 1);
            keep.add(e);
        }
        return drop;
    }

    /**
     * 当前 Activity 选择（v0.4.10 残留页根除，纯逻辑）：stub 进程被复用时
     * mActivities 里可能残留上一个 guest 的 paused Activity，旧版 fallback
     * 无条件返回它，snapshot 就串到淘宝页。规则：finishing/destroyed 跳过；
     * 包名明确不是目标 guest 的跳过（残留页）；优先未 paused 未 stopped；
     * 其次同包名 fallback。返回下标，-1=无可用 Activity。
     */
    public static int chooseActivityIndex(String[] pkgs, boolean[] paused,
                                          boolean[] stopped, boolean[] finishing,
                                          String guestPkg, String hostPkg) {
        if (pkgs == null) return -1;
        int fallback = -1;
        for (int i = 0; i < pkgs.length; i++) {
            if (finishing != null && i < finishing.length && finishing[i]) continue;
            String pkg = pkgs[i] == null ? "" : pkgs[i];
            boolean known = guestPkg != null && !guestPkg.isEmpty()
                    && !guestPkg.equals(hostPkg);
            if (known && !pkg.isEmpty() && !guestPkg.equals(pkg)) continue;
            // v0.4.17 G5：guest 未知（=宿主）时不选残留他 guest 的 Activity
            if (!known && !pkg.isEmpty() && hostPkg != null && !pkg.equals(hostPkg)) continue;
            if (fallback < 0) fallback = i; // 全 paused 取第一个而非迭代序最后一个
            boolean p = paused != null && i < paused.length && paused[i];
            boolean st = stopped != null && i < stopped.length && stopped[i];
            if (!p && !st) return i;
        }
        return fallback;
    }

    /** 哪些动作执行前必须确保客人进程已注册（宿主侧文件/授权动作不需要）。 */
    public static boolean needsGuestProcess(String actionType) {
        if (actionType == null) return false;
        switch (actionType) {
            case "click": case "input": case "swipe": case "back":
            case "snapshot": case "key":
            case "send_broadcast": case "call_provider":
                return true;
            default:
                return false;
        }
    }

    public interface Ops {
        /** 发现并 ping 校验，通则返回 socket 名，否则 null；诊断细节由实现方记录。 */
        String discoverPing();
        /** 经引擎启动目标 guest，返回引擎结果文本。 */
        String launch();
        void sleep(long ms);
        long now();
    }

    public static final class Result {
        public boolean ok;
        public String socket;
        public boolean launched;
        public int launchCount;
        public String launchResult = "";
        public long waitedMs;
        public int attempts;
        public String summary(String targetPkg) {
            if (ok) return launched
                    ? "已自动启动 " + targetPkg + " 并等待 Agent 服务注册成功（等待 " + waitedMs
                            + "ms，启动 " + launchCount + " 次，引擎返回：" + launchResult + "）"
                    : "客人进程 Agent 服务已注册（socket=" + socket + "）";
            return "自动启动 " + targetPkg + " 后等待 Agent 服务注册超时（等待 " + waitedMs
                    + "ms，启动 " + launchCount + " 次，引擎返回：" + launchResult + "）";
        }
    }

    public static final long DEFAULT_TIMEOUT_MS = 25000;
    public static final long DEFAULT_POLL_MS = 250;
    public static final long DEFAULT_RELAUNCH_AFTER_MS = 12000;

    /**
     * 自愈：先发现；没有就启动并轮询等待注册，relaunchAfterMs 仍无则再启动一次；
     * timeoutMs 到期失败（调用方拼注册表诊断给真实原因）。
     */
    public static Result heal(Ops ops, long timeoutMs, long pollMs, long relaunchAfterMs) {
        Result r = new Result();
        long start = ops.now();
        r.attempts++;
        String sock = ops.discoverPing();
        if (sock != null) { r.ok = true; r.socket = sock; r.waitedMs = ops.now() - start; return r; }
        r.launched = true;
        r.launchCount = 1;
        r.launchResult = safeLaunch(ops);
        boolean relaunched = false;
        while (true) {
            long elapsed = ops.now() - start;
            if (elapsed >= timeoutMs) break;
            if (!relaunched && elapsed >= relaunchAfterMs) {
                relaunched = true;
                r.launchCount = 2;
                String second = safeLaunch(ops);
                r.launchResult = r.launchResult + "；第二次启动：" + second;
            }
            ops.sleep(Math.min(pollMs, Math.max(1, timeoutMs - elapsed)));
            r.attempts++;
            sock = ops.discoverPing();
            if (sock != null) {
                r.ok = true; r.socket = sock; r.waitedMs = ops.now() - start;
                return r;
            }
        }
        r.waitedMs = ops.now() - start;
        return r;
    }

    /** 只等待注册（open_page 已发出启动指令时用，不重复拉主页面）。 */
    public static Result waitRegistered(Ops ops, long timeoutMs, long pollMs) {
        Result r = new Result();
        long start = ops.now();
        while (true) {
            r.attempts++;
            String sock = ops.discoverPing();
            if (sock != null) { r.ok = true; r.socket = sock; r.waitedMs = ops.now() - start; return r; }
            long elapsed = ops.now() - start;
            if (elapsed >= timeoutMs) break;
            ops.sleep(Math.min(pollMs, Math.max(1, timeoutMs - elapsed)));
        }
        r.waitedMs = ops.now() - start;
        return r;
    }

    private static String safeLaunch(Ops ops) {
        try {
            String s = ops.launch();
            return s == null ? "（引擎无返回）" : s;
        } catch (Throwable t) {
            return "启动抛异常：" + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }
}
