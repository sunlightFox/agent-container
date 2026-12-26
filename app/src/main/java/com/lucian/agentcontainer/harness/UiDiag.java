package com.lucian.agentcontainer.harness;

import java.util.List;

/**
 * 「UI 不出」归因纯逻辑（v0.4.8，无 Android 依赖 JVM 可测）。
 *
 * v0.4.7 复测：12/12 装入、淘宝/美团/京东 UI 出，其余 9 App UI 不出。
 * UI 不出不是一种病，至少五类，处置完全不同：
 * ①首帧未到（启动页/白屏，控件稀疏，等等就好——snapshot 应轮询等首帧）；
 * ②隐私/协议弹窗挡住（控件在但只有协议+同意/不同意，需用户决定，不自动同意）；
 * ③自绘不透明（Surface/Flutter/WebView 占满，控件树只到容器层，靠 swipe/back/叠加层）；
 * ④无 Activity（进程活着但页面没起来/已退出/在其他进程）；
 * ⑤主线程阻塞 ANR（tree 请求超时/主线程心跳停滞）。
 * 转译/native/引擎崩仍由 CrashClassify 按日志片段归因，本类只判控件树形态。
 */
public final class UiDiag {
    private UiDiag() {}

    /** 有信息量控件少于此数视为稀疏（启动页/白屏嫌疑），snapshot 应等首帧。 */
    public static final int SPARSE_INTERESTING = 8;

    public enum Kind {
        OK("UI 正常"),
        FIRST_FRAME_PENDING("首帧未到"),
        PRIVACY_DIALOG("隐私/协议弹窗"),
        OPAQUE_SURFACE("自绘不透明页面"),
        NO_ACTIVITY("无 Activity"),
        EMPTY_TREE("控件树为空"),
        ANR_SUSPECT("ANR 嫌疑"),
        ARCH_ERROR("架构不兼容终局页"),
        PRIVACY_PAGE("隐私页");

        public final String label;
        Kind(String label) { this.label = label; }
    }

    public static final class Result {
        public final Kind kind;
        public final String advice;
        /** 等一等重读控件树是否可能自愈（首帧/弹窗动画）。 */
        public final boolean retryable;
        Result(Kind k, String adv, boolean retry) { kind = k; advice = adv; retryable = retry; }
        public String describe() { return kind.label + "。" + advice; }
    }

    private static final String[] PRIVACY_MARKERS = {
            "隐私政策", "隐私协议", "用户协议", "服务协议", "个人信息保护",
            "隐私权政策", "使用条款", "privacy policy"
    };
    private static final String[] AGREE_MARKERS = {
            "同意并继续", "同意并使用", "同意并登录", "我已阅读并同意", "同意", "接受"
    };
    private static final String[] DISAGREE_MARKERS = {
            "不同意", "拒绝", "暂不", "取消"
    };

    /** 隐私弹窗强特征：协议类文字 + 同意类文字同时出现（单独「同意」不算）。 */
    public static boolean isPrivacyDialog(List<String> texts) {
        if (texts == null) return false;
        boolean privacy = false, agree = false;
        for (String t : texts) {
            if (t == null) continue;
            String s = t.toLowerCase();
            for (String m : PRIVACY_MARKERS) if (s.contains(m.toLowerCase())) privacy = true;
            for (String m : AGREE_MARKERS) if (t.contains(m)) agree = true;
        }
        return privacy && agree;
    }

    public static boolean hasDisagree(List<String> texts) {
        if (texts == null) return false;
        for (String t : texts) {
            if (t == null) continue;
            for (String m : DISAGREE_MARKERS) if (t.contains(m)) return true;
        }
        return false;
    }

    /**
     * 按控件树形态归因。
     * @param activity      当前 Activity 类名（空=无）
     * @param nodeCount     控件总数
     * @param interesting   有信息量控件数（可点/可输入/有文字）
     * @param texts         可见文字集合
     * @param notes         节点 note 集合（opaque-surface/webview 标注）
     * @param mainBeatAgeMs guest 主线程心跳年龄，未知 -1
     */
    public static Result assess(String activity, int nodeCount, int interesting,
                                List<String> texts, List<String> notes, long mainBeatAgeMs) {
        if (mainBeatAgeMs > FreezerLogic.HEARTBEAT_STALE_MS) {
            return new Result(Kind.ANR_SUSPECT,
                    "guest 主线程心跳停滞 " + (mainBeatAgeMs / 1000)
                            + "s：页面可能卡死（ANR）。等几秒再读一次；持续无响应返回/重拉该 App，"
                            + "不要高频 snapshot。归因记录主线程停滞时长。",
                    true);
        }
        if (activity == null || activity.isEmpty()) {
            return new Result(Kind.NO_ACTIVITY,
                    "客人进程在但无 Activity：页面没起来、已退出或在其他进程。"
                            + "先 /打开 重拉到前台再 snapshot；仍无 Activity 看启动日志归因"
                            + "（转译/native 加载/引擎）。",
                    true);
        }
        // v0.4.17 G7：Activity 语义终局特征，不等永远不会来的首帧
        String actLow = activity.toLowerCase();
        if (actLow.contains("cpuarch") || actLow.contains("archerror")
                || actLow.contains("architectureerror")) {
            return new Result(Kind.ARCH_ERROR,
                    "当前页 " + activity + " 是 App 自身架构校验终局页：guest ABI/native "
                            + "形态与 App 预期不符，等首帧无意义。记录装入 ABI 判定，"
                            + "真机或同 ABI 包可绕开。", false);
        }
        if (actLow.contains("privacy") && interesting < 40) {
            return new Result(Kind.PRIVACY_PAGE,
                    "当前页 " + activity + " 是隐私页 Activity（非弹窗）：是否同意由用户决定，"
                            + "Agent 不自动同意；用户确认后点同意再 snapshot。", false);
        }
        if (nodeCount <= 0) {
            return new Result(Kind.EMPTY_TREE,
                    "Activity 在但控件树为空：decorView 未挂载或首帧未绘制。"
                            + "等首帧后重读；持续为空记录 Activity 名与归因。",
                    true);
        }
        // v0.4.10 归因准：富页面（interesting 多）里出现协议链接+同意字样
        // 不等于被弹窗挡住；须弹窗形态（控件稀疏或有不同意选项）才判隐私弹窗
        if (isPrivacyDialog(texts)
                && (interesting < 40 || hasDisagree(texts))) {
            return new Result(Kind.PRIVACY_DIALOG,
                    "页面被隐私/协议弹窗挡住（协议文字+同意按钮）。"
                            + "是否同意由用户决定，Agent 不自动点同意；用户确认后 /点 同意"
                            + (hasDisagree(texts) ? "，或 /点 不同意 退出该流程。" : "。"),
                    false);
        }
        boolean opaque = false;
        if (notes != null) for (String n : notes) {
            if (n != null && n.contains("opaque-surface")) opaque = true;
        }
        if (interesting < SPARSE_INTERESTING) {
            if (opaque) {
                return new Result(Kind.OPAQUE_SURFACE,
                        "页面以自绘 Surface/Flutter 占满，控件树只到容器层（有信息量控件 "
                                + interesting + " 个）：画面文字读不到，不要编造。"
                                + "可 swipe/back/点叠加层控件；等几秒重读看叠加层是否出现。",
                        true);
            }
            return new Result(Kind.FIRST_FRAME_PENDING,
                    "控件稀疏（有信息量 " + interesting + " 个）：疑似启动页/白屏/首帧未到。"
                            + "snapshot 已等首帧轮询；仍稀疏可能是转译慢、native 加载失败或页面卡在启动阶段，"
                            + "记录 Activity 名并看日志归因，不要误判 App 已可用。",
                    true);
        }
        if (opaque && interesting < 20) {
            return new Result(Kind.OPAQUE_SURFACE,
                    "主画面为自绘不透明层，但叠加层控件可读（有信息量 " + interesting
                            + " 个）：只报叠加层文字，画面内容不要编造。",
                    false);
        }
        // v0.4.10：有自绘层但原生控件丰富（≥20）判 UI 正常，不误报不透明
        // （信息流页常带 Surface 横幅，旧版一律报自绘，9/12 归因失真）
        return new Result(Kind.OK, "控件树可读（有信息量 " + interesting + " 个）。", false);
    }

    /** 首帧等待判定：稀疏/空/无 Activity 且未超等待预算时继续轮询。 */
    public static boolean shouldWaitFirstFrame(Kind kind, long waitedMs, long budgetMs) {
        if (waitedMs >= budgetMs) return false;
        return kind == Kind.FIRST_FRAME_PENDING || kind == Kind.EMPTY_TREE
                || kind == Kind.NO_ACTIVITY;
    }
}
