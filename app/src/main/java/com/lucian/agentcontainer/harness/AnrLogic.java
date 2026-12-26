package com.lucian.agentcontainer.harness;

/**
 * ANR 防护纯逻辑（v0.4.8，无 Android 依赖 JVM 可测）。
 *
 * 背景：v0.4.7 复测小红书 ANR。Agent 自身也可能加重 ANR：
 * ①控件树遍历在 guest 主线程同步递归，大树/WebView innerText 同步等待
 *   会把主线程堵数秒；②snapshot 失败后高频重试持续压主线程。
 * 防护：遍历节点数/耗时预算（超预算截断并标注，不堵主线程）、
 * WebView 文本改异步缓存不 latch 等待、主线程心跳监测、
 * tree 超时归因 ANR 并降级（拉长重试间隔、提示返回/重拉）。
 */
public final class AnrLogic {
    private AnrLogic() {}

    /** 单次控件树遍历节点上限（淘宝 406 节点正常；超大树截断防堵主线程）。 */
    public static final int MAX_TREE_NODES = 1500;
    /** 单次遍历主线程耗时预算（ms）：超了截断剩余子树。 */
    public static final long TREE_BUDGET_MS = 1200;
    /** 主线程心跳周期（ms）与停滞判定（与 FreezerLogic 共用阈值）。 */
    public static final long MAIN_BEAT_PERIOD_MS = 2000;
    /** onMain 执行超时（ms）：tree/click 等主线程任务上限，超时报 ANR 嫌疑而非笼统失败。 */
    public static final long MAIN_TASK_TIMEOUT_MS = 8000;

    public enum Kind {
        OK("主线程正常"),
        SLOW("主线程迟缓"),
        BLOCKED("主线程阻塞（ANR 嫌疑）"),
        UNKNOWN("主线程状态未知");

        public final String label;
        Kind(String label) { this.label = label; }
    }

    public static final class Result {
        public final Kind kind;
        public final String advice;
        /** 建议的下次 snapshot 最小间隔（ms），阻塞时拉长降级。 */
        public final long retryAfterMs;
        Result(Kind k, String adv, long retry) { kind = k; advice = adv; retryAfterMs = retry; }
        public String describe() { return kind.label + "。" + advice; }
    }

    /** 按主线程心跳年龄判定。ageMs<0 未知。 */
    public static Result assess(long mainBeatAgeMs) {
        if (mainBeatAgeMs < 0) {
            return new Result(Kind.UNKNOWN, "无主线程心跳数据（旧版 guest 或未注册）。", 0);
        }
        if (mainBeatAgeMs > FreezerLogic.HEARTBEAT_STALE_MS) {
            return new Result(Kind.BLOCKED,
                    "主线程心跳停滞 " + (mainBeatAgeMs / 1000) + "s，疑似 ANR/卡死。"
                            + "降级：拉长 snapshot 间隔、不要连续点击；等恢复或返回/重拉该 App，"
                            + "并把停滞时长记入归因（区分 App 自身卡死与转译慢）。",
                    5000);
        }
        if (mainBeatAgeMs > MAIN_BEAT_PERIOD_MS * 2) {
            return new Result(Kind.SLOW,
                    "主线程心跳迟缓 " + (mainBeatAgeMs / 1000) + "s：页面繁忙或转译慢，"
                            + "动作间隔放宽，等首帧/加载完成再操作。",
                    1500);
        }
        return new Result(Kind.OK, "主线程心跳正常。", 0);
    }

    /** 遍历预算判定：节点数或耗时任一超限即截断。 */
    public static boolean treeBudgetExceeded(int nodesSoFar, long elapsedMs) {
        return nodesSoFar >= MAX_TREE_NODES || elapsedMs > TREE_BUDGET_MS;
    }

    /** tree 请求错误文本是否为主线程超时（ANR 嫌疑信号）。 */
    public static boolean isMainTimeout(String errorText) {
        if (errorText == null) return false;
        return errorText.contains("主线程执行超时") || errorText.contains("ANR");
    }
}
