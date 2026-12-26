package com.lucian.agentcontainer.harness;

/**
 * snapshot 无返回归因 + UI 不出攻坚区分（v0.4.9，纯逻辑 JVM 可测）。
 *
 * v0.4.8 复测：B站/微博/抖音/网易云/闲鱼控件无返回（snapshot 请求发出后
 * 超时/EOF/空结果），旧版只抛原始异常、无归因，无法区分是 guest 主线程
 * 卡死（ANR）、进程被 freezer 冻结、进程已死（转译/native 崩）、还是
 * 引擎没把页面拉起来。9/12 UI 不出也要逐 App 区分转译/引擎/App，
 * 不能笼统报「UI 不出」。
 */
public final class SnapshotDiag {
    private SnapshotDiag() {}

    public enum NoReturnKind {
        MAIN_TIMEOUT("主线程超时（ANR 嫌疑）"),
        SOCKET_TIMEOUT("socket 超时无返回（冻结/转译慢嫌疑）"),
        PROCESS_DIED("客人进程无响应/EOF（进程已死嫌疑）"),
        CONNECT_FAIL("连接失败（进程未运行/未注册）"),
        EMPTY_RESULT("结果为空（控件树无返回）"),
        OTHER("其他无返回");

        public final String label;
        NoReturnKind(String label) { this.label = label; }
    }

    public static final class NoReturn {
        public final NoReturnKind kind;
        public final String advice;
        NoReturn(NoReturnKind k, String adv) { kind = k; advice = adv; }
        public String describe() { return kind.label + "。" + advice; }
    }

    /**
     * 按异常文本 + guest 主线程心跳年龄判 snapshot 无返回类别。
     * @param errorMsg      异常/错误文本（可空）
     * @param mainBeatAgeMs 最近 ping 带回的主线程心跳年龄，未知 -1
     * @param freezerNote   freezer 判定文本（可空）
     */
    public static NoReturn classifyNoReturn(String errorMsg, long mainBeatAgeMs,
                                            String freezerNote) {
        String t = errorMsg == null ? "" : errorMsg.toLowerCase();
        boolean frozenHint = freezerNote != null && freezerNote.contains("冻结");
        if (AnrLogic.isMainTimeout(errorMsg) || t.contains("anr")) {
            return new NoReturn(NoReturnKind.MAIN_TIMEOUT,
                    "guest 主线程 " + (mainBeatAgeMs > 0 ? "心跳停滞 " + (mainBeatAgeMs / 1000) + "s，" : "")
                            + "tree 请求在主线程排不上：页面卡死或转译初始化占满主线程。"
                            + "降级等几秒只重试一次；持续超时返回/重拉该 App 并记录停滞时长，"
                            + "区分 App 自身卡死与 ARM 库转译慢（真机同 App 是否卡可证伪）。");
        }
        // v0.4.17 G2：注册超时=进程没起来/没注册，与 socket 超时处置不同，
        // 必须前置于含「超时」的 socket 分支（旧版 CONNECT 分支不可达）
        if (t.contains("注册超时") || t.contains("未注册") || t.contains("connection refused")
                || t.contains("no such file")) {
            return new NoReturn(NoReturnKind.CONNECT_FAIL,
                    "客人进程未运行或 Agent 服务未注册（非 freezer/socket 超时）："
                            + "看注册三通道诊断与启动日志（转译冷启动慢/native 加载/引擎），"
                            + "拉前台重拉后等注册再 snapshot，不要按冻结处置。");
        }
        if (t.contains("sockettimeout") || t.contains("timed out") || t.contains("timeout")
                || t.contains("超时")) {
            if (frozenHint) {
                return new NoReturn(NoReturnKind.SOCKET_TIMEOUT,
                        "ping/tree 均超时且心跳停滞：疑似进程被 freezer 冻结（没死、线程被冻）。"
                                + "/打开 拉前台唤醒后重试，确认 daemon 保活与电池白名单（/保活）。");
            }
            return new NoReturn(NoReturnKind.SOCKET_TIMEOUT,
                    "请求发出后超时无返回：guest 进程活着但没处理（主线程忙/转译首帧慢/被冻结）。"
                            + "等首帧后重试一次；多次超时记录心跳年龄与 Activity，"
                            + "与转译崩（进程死、EOF）区分，不要误报崩溃。");
        }
        if (t.contains("无响应") || t.contains("eof") || t.contains("broken pipe")
                || t.contains("connection reset") || t.contains("客人进程无响应")) {
            return new NoReturn(NoReturnKind.PROCESS_DIED,
                    "socket 已连接但读到 EOF/无响应：客人进程多半已死（转译 SIGSEGV、"
                            + "native 加载失败或被系统杀）。/打开 重拉后看注册诊断与崩溃归因，"
                            + "逐 App 记录是转译层还是 App 自身，不要笼统报 UI 不出。");
        }
        if (t.contains("connect")) {
            return new NoReturn(NoReturnKind.CONNECT_FAIL,
                    "连不上客人进程 Agent 服务：进程未运行、未注册或 socket 已失效。"
                            + "自愈启动应已重拉；仍失败看注册三通道诊断"
                            + "（包名 socket/注册表/广播哪一层断）。");
        }
        if (t.contains("无返回") || t.contains("empty") || t.isEmpty()) {
            return new NoReturn(NoReturnKind.EMPTY_RESULT,
                    "请求有返回但控件树为空：Activity 未挂载 decorView、首帧未绘制，"
                            + "或页面在其他进程。等首帧重读；记录 Activity 名，"
                            + "持续为空按转译/native 初始化卡住攻坚。");
        }
        return new NoReturn(NoReturnKind.OTHER,
                "原始错误：" + errorMsg + "。结合注册诊断与心跳年龄再判，保留原文逐 App 记录。");
    }

    /** UI 不出攻坚类别：转译 / 引擎 / App 自身 / 弹窗 / 自绘。 */
    public enum UiBlockKind {
        TRANSLATION("转译层嫌疑"),
        ENGINE("引擎嫌疑"),
        APP("App 自身嫌疑"),
        PRIVACY("隐私弹窗挡住"),
        OPAQUE("自绘不透明"),
        UNKNOWN("待归因");

        public final String label;
        UiBlockKind(String label) { this.label = label; }
    }

    public static final class UiBlock {
        public final UiBlockKind kind;
        public final String nextStep;
        /** v0.4.10 置信：已证实/嫌疑/待归因，不把嫌疑写成事实。 */
        public final String confidence;
        UiBlock(UiBlockKind k, String ns) { this(k, ns, "待归因"); }
        UiBlock(UiBlockKind k, String ns, String conf) {
            kind = k; nextStep = ns; confidence = conf;
        }
        public String describe() {
            return kind.label + "（" + confidence + "）。" + nextStep;
        }
    }

    /**
     * 9/12 UI 不出逐 App 区分（v0.4.9）：输入控件树归因 + 崩溃归因 +
     * guest ABI 形态，输出攻坚类别与下一步，不再只报「UI 不出」。
     * @param uiKind     UiDiag 类别名（可空）
     * @param crashKind  CrashClassify 类别名（可空）
     * @param guestArmOnly guest 只有 ARM native 库（x86_64 模拟器靠转译）
     * @param hostX86    宿主为 x86/x86_64（模拟器）
     */
    public static UiBlock classifyUiBlock(String uiKind, String crashKind,
                                          boolean guestArmOnly, boolean hostX86) {
        String ui = uiKind == null ? "" : uiKind;
        String crash = crashKind == null ? "" : crashKind;
        if ("PRIVACY_DIALOG".equals(ui)) {
            return new UiBlock(UiBlockKind.PRIVACY,
                    "用户决定是否同意后 /点 同意 再 snapshot；Agent 不自动同意。", "已证实");
        }
        if ("OPAQUE_SURFACE".equals(ui)) {
            return new UiBlock(UiBlockKind.OPAQUE,
                    "控件树只到自绘容器层：靠叠加层控件 + swipe/back 操作，画面文字不编造；"
                            + "等叠加层出现后重读。", "已证实");
        }
        if ("FROZEN".equals(crash) || "SOCKET_TIMEOUT".equals(ui)) {
            return new UiBlock(UiBlockKind.APP,
                    "进程疑似被 freezer 冻结或 socket 超时无返回：/打开 拉前台唤醒后重试，"
                            + "确认 daemon 保活与电池白名单（/保活）；唤醒后仍超时再按转译慢攻坚。",
                    "嫌疑，未证实");
        }
        if ("APP".equals(crash) || "PROCESS_DIED".equals(ui)) {
            return new UiBlock(UiBlockKind.APP,
                    "客人进程已死/App 自身崩溃嫌疑：保留 logcat FATAL/SIGSEGV/SIGTRAP 栈顶行，"
                            + "区分 App 自身与转译/native 加载，不要笼统报 UI 不出。",
                    "嫌疑，未证实");
        }
        if ("CONNECT_FAIL".equals(ui)) {
            return new UiBlock(UiBlockKind.UNKNOWN,
                    "进程未注册/连接失败：先看注册诊断与启动日志，进程起来前 UI 归因无意义。");
        }
        if ("ARCH_ERROR".equals(ui)) {
            return new UiBlock(UiBlockKind.TRANSLATION,
                    "App 自身架构校验终局页（CpuArchError 类）：guest ABI/native 形态与 App 预期不符，"
                            + "等首帧无意义；真机或同 ABI 包可绕开，记录装入 ABI 判定原文。",
                    "已证实");
        }
        if ("PRIVACY_PAGE".equals(ui)) {
            return new UiBlock(UiBlockKind.PRIVACY,
                    "隐私页 Activity 挡住（非弹窗）：是否同意由用户决定，Agent 不自动同意；"
                            + "用户确认后点同意再 snapshot。", "已证实");
        }
        if ("TRANSLATION".equals(crash) || "APP_NATIVE_LOAD".equals(crash)) {
            return new UiBlock(UiBlockKind.TRANSLATION,
                    "证据指向 ARM 库转译/native 加载：真机或该 App x86_64 版可绕开；"
                            + "模拟器上逐 App 记录，不误报引擎坏。", "已证实");
        }
        if ("ENGINE".equals(crash)) {
            return new UiBlock(UiBlockKind.ENGINE,
                    "证据指向虚拟化引擎：保留完整日志发回修引擎，不要归咎该 App。", "已证实");
        }
        if (guestArmOnly && hostX86
                && ("FIRST_FRAME_PENDING".equals(ui) || "EMPTY_TREE".equals(ui)
                || "NO_ACTIVITY".equals(ui) || "ANR_SUSPECT".equals(ui))) {
            return new UiBlock(UiBlockKind.TRANSLATION,
                    "guest 只有 ARM 库、宿主 x86_64 靠转译：首帧/主线程慢优先按转译攻坚"
                            + "（等更久首帧、看 logcat 是否 libndk_translation SIGSEGV）；"
                            + "无转译崩证据时再查 App 自身初始化卡住。真机可证伪。",
                    "嫌疑，未证实");
        }
        if ("ANR".equals(crash) || "ANR_SUSPECT".equals(ui)) {
            return new UiBlock(UiBlockKind.APP,
                    "主线程阻塞：记录心跳停滞时长，降级重试；真机同流程是否卡可区分"
                            + "App 自身与转译慢。", "嫌疑，未证实");
        }
        if ("FIRST_FRAME_PENDING".equals(ui) || "EMPTY_TREE".equals(ui)
                || "NO_ACTIVITY".equals(ui)) {
            return new UiBlock(UiBlockKind.UNKNOWN,
                    "记录 Activity 名、心跳年龄、注册通道与 logcat FATAL/SIGSEGV 行，"
                            + "再按转译/引擎/App 三分；不要只报 UI 不出。");
        }
        return new UiBlock(UiBlockKind.UNKNOWN, "控件树形态正常或证据不足，逐 App 记录原文。");
    }
}
