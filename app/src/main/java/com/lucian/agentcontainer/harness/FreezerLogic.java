package com.lucian.agentcontainer.harness;

/**
 * freezer 冻结判定纯逻辑（v0.4.8，无 Android 依赖 JVM 可测）。
 *
 * 背景：Android 12+ cached app freezer（及 OEM 省电冻结）会把退到后台的
 * cached 进程整体冻结（cgroup freezer）：进程没死、socket 还在，但线程
 * 不跑——注册表心跳停滞、ping 超时、广播探活无回复。BlackBox 的 guest
 * stub 进程在容器切后台后最容易被冻，表现与「注册超时/进程崩了」很像，
 * 必须区分：冻结的解法是拉前台唤醒 + 保活（daemon 前台服务/电池白名单），
 * 不是重装或改注册通道。
 *
 * 判定输入：注册表条目是否存在、心跳年龄、ping 是否通、主线程心跳年龄。
 * 输出类别 + 中文说明 + 处置建议；是否应先「拉起唤醒」再重试。
 */
public final class FreezerLogic {
    private FreezerLogic() {}

    /** 心跳周期 3s：超过 12s 没刷新视为停滞，超过 45s 且 ping 不通疑似冻结。 */
    public static final long HEARTBEAT_STALE_MS = 12_000;
    public static final long FROZEN_SUSPECT_MS = 45_000;
    /** 心跳停滞超过 30 分钟：条目是上一会话遗留、进程早已退出，不是 freezer（v058 实测 27815s 误报）。 */
    public static final long DEAD_STALE_MS = 30 * 60_000L;

    public enum Kind {
        OK("进程活跃"),
        STALE("心跳停滞"),
        FROZEN_SUSPECT("疑似被 freezer 冻结"),
        NO_ENTRY("无注册条目"),
        MAIN_BLOCKED("主线程阻塞（非冻结）"),
        DEAD_STALE("注册条目陈旧（进程已退出，非冻结）");

        public final String label;
        Kind(String label) { this.label = label; }
    }

    public static final class Result {
        public final Kind kind;
        public final String advice;
        /** 是否应先经引擎拉起 guest（拉前台解冻）再重试，而不是直接判失败。 */
        public final boolean wakeByLaunch;
        Result(Kind k, String adv, boolean wake) { kind = k; advice = adv; wakeByLaunch = wake; }
        public String describe() { return kind.label + "。" + advice; }
    }

    /**
     * @param entryExists   注册表里有目标 guest 的条目
     * @param heartbeatAgeMs 条目心跳年龄（now-ts），无条目传 -1
     * @param pingOk        socket ping 是否通（通则进程线程在跑，未被冻）
     * @param mainBeatAgeMs guest 主线程心跳年龄（ping/注册表带回），未知传 -1
     */
    public static Result assess(boolean entryExists, long heartbeatAgeMs,
                                boolean pingOk, long mainBeatAgeMs) {
        if (pingOk) {
            // socket 线程活着但主线程心跳停滞：是 ANR/主线程阻塞，不是 freezer
            if (mainBeatAgeMs > HEARTBEAT_STALE_MS) {
                return new Result(Kind.MAIN_BLOCKED,
                        "客人进程 socket 可达但主线程心跳已停滞 " + (mainBeatAgeMs / 1000)
                                + "s：主线程被阻塞（ANR 嫌疑），不是 freezer 冻结。"
                                + "等几秒再读控件树；持续无响应可返回/重拉该 App，并记录归因，不要反复高频 snapshot 加重阻塞。",
                        false);
            }
            return new Result(Kind.OK, "客人进程心跳与 ping 正常，未被冻结。", false);
        }
        if (!entryExists) {
            return new Result(Kind.NO_ENTRY,
                    "注册表无该 guest 条目：进程从未注册或已退出。经引擎拉起后等注册；"
                            + "拉起后仍无条目看启动崩溃归因（转译/引擎/App）。",
                    true);
        }
        if (heartbeatAgeMs >= DEAD_STALE_MS) {
            return new Result(Kind.DEAD_STALE,
                    "注册条目心跳已停滞 " + (heartbeatAgeMs / 1000)
                            + "s（超过 30 分钟）：这是上一会话遗留的陈旧条目，guest 进程早已退出，"
                            + "不是 freezer 冻结。处置：经引擎重新拉起该 App 并等新注册；"
                            + "拉起后仍无新条目按启动崩溃归因（转译/ABI/引擎），不要按冻结处置。",
                    true);
        }
        if (heartbeatAgeMs >= FROZEN_SUSPECT_MS) {
            return new Result(Kind.FROZEN_SUSPECT,
                    "注册条目在但心跳已停滞 " + (heartbeatAgeMs / 1000)
                            + "s 且 ping 不通：疑似 guest 进程被系统 freezer/省电冻结"
                            + "（进程没死、线程被冻）。处置：先经引擎把该 App 拉到前台唤醒再重试；"
                            + "长期防冻：保持容器在前台、给 Agent容器 开电池「不受限制」白名单、"
                            + "BlackBox daemon 保活已开启时看通知栏保活通知是否在。",
                    true);
        }
        if (heartbeatAgeMs > HEARTBEAT_STALE_MS) {
            return new Result(Kind.STALE,
                    "心跳停滞 " + (heartbeatAgeMs / 1000) + "s 且 ping 暂不通："
                            + "可能主线程忙、进程刚被冻或正在退出。先拉起唤醒并等待注册再重试，"
                            + "不要立即判崩溃。",
                    true);
        }
        return new Result(Kind.STALE,
                "心跳新鲜但 ping 不通：socket 通道异常（进程可能刚重启换 socket），"
                        + "重新发现注册通道再试。",
                true);
    }

    /** 保活自检提示文本（daemon/电池白名单状态由宿主侧实查后拼入）。 */
    public static String keepAliveAdvice(boolean daemonRunning, boolean batteryUnrestricted) {
        StringBuilder sb = new StringBuilder();
        sb.append("BlackBox daemon 保活：").append(daemonRunning ? "运行中" : "未运行（切后台后 guest 易被 freezer 冻结）");
        sb.append("；电池优化：").append(batteryUnrestricted
                ? "已不受限制" : "受系统省电限制（建议在系统设置给 Agent容器 设为「不受限制」）");
        if (!daemonRunning || !batteryUnrestricted) {
            sb.append("。防冻结：保持容器/Agent 页在前台操作 guest；切后台回来先 /打开 目标 App 唤醒再 snapshot。");
        }
        return sb.toString();
    }
}
