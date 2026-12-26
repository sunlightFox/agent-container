package com.lucian.agentcontainer.harness;

/**
 * 崩溃归因纯逻辑（v0.4.7，无 Android 依赖 JVM 可测）。
 * v0.4.6 复测 6 App 崩/UI 不出，需区分三类，不再笼统报「崩了」：
 * ①转译崩（libndk_translation 把 ARM 库翻到 x86 时 SIGSEGV）；
 * ②引擎崩（libblackbox/虚拟化钩子自身）；
 * ③App 自身崩（guest 代码/native 库加载失败/位宽不匹配）。
 * 输入为日志/异常文本片段（logcat 摘录、注册诊断、启动结果），输出类别+中文说明+建议。
 */
public final class CrashClassify {
    private CrashClassify() {}

    public enum Kind {
        TRANSLATION("转译层崩溃"),
        ENGINE("引擎崩溃"),
        APP("App 自身崩溃"),
        APP_NATIVE_LOAD("App native 库加载失败"),
        ANR("ANR 主线程阻塞"),
        FROZEN("进程被 freezer 冻结"),
        UNKNOWN("未知崩溃");

        public final String label;
        Kind(String label) { this.label = label; }
    }

    public static final class Result {
        public final Kind kind;
        public final String evidence; // 命中的关键片段
        public final String advice;
        Result(Kind k, String ev, String adv) { kind = k; evidence = ev; advice = adv; }
        public String describe() {
            return kind.label + (evidence.isEmpty() ? "" : "（证据：" + evidence + "）") + "。" + advice;
        }
    }

    public static Result classify(String text) {
        if (text == null || text.isEmpty()) {
            return new Result(Kind.UNKNOWN, "", "无日志片段，先看日志页 GuestHeal/Agent 服务与系统 logcat 的 FATAL/SIGSEGV 行。");
        }
        String t = text.toLowerCase();
        // ⓪ANR / freezer（v0.4.8）：不是崩溃，处置不同，先判
        String ev0 = firstHit(t, "anr in", "application not responding", "主线程执行超时",
                "input dispatching timed out");
        if (ev0 != null) {
            return new Result(Kind.ANR, ev0,
                    "主线程阻塞（ANR）：等恢复或返回/重拉该 App，拉长 snapshot 间隔降级，"
                            + "记录停滞时长；区分 App 自身卡死与转译慢，不要误报崩溃。");
        }
        ev0 = firstHit(t, "freezer", "frozen", "疑似被 freezer 冻结", "cgroup freezer");
        if (ev0 != null && (t.contains("心跳") || t.contains("ping") || t.contains("超时")
                || t.contains("冻结"))) {
            return new Result(Kind.FROZEN, ev0,
                    "进程疑似被系统 freezer/省电冻结（没死、线程被冻）：拉前台唤醒再重试，"
                            + "给容器开电池不受限制并确认 daemon 保活在运行。");
        }
        // ①转译层：libndk_translation 出现在崩溃栈/信号行
        String ev = firstHit(t, "libndk_translation", "ndk_translation", "nativebridge",
                "translation cache", "berberis");
        if (ev != null && (t.contains("sigsegv") || t.contains("signal") || t.contains("fatal")
                || t.contains("abort") || t.contains("crash") || t.contains("崩"))) {
            return new Result(Kind.TRANSLATION, ev,
                    "ARM native 库经模拟器转译层执行时崩溃，非容器引擎问题；"
                            + "换真机或该 App 的 x86_64 版本可绕开，逐 App 记录不要误报引擎坏。");
        }
        // v0.4.17 G8：native 加载特征前置于引擎泛词（blackbox+error 不得盖过
        // UnsatisfiedLinkError）；SIGTRAP(signal 5) 为 Chromium CHECK 崩形态
        ev = firstHit(t, "unsatisfiedlinkerror", "elfclass", "wrong elf class",
                "couldn't find", "dlopen failed", "not 32-bit", "not 64-bit");
        if (ev != null) {
            return new Result(Kind.APP_NATIVE_LOAD, ev,
                    "guest native 库加载失败：多为只有 armeabi-v7a 库而宿主进程 64 位，"
                            + "或库未解压；看装入时 ABI 判定，真机/同位宽环境可解。");
        }
        // ②引擎：libblackbox / 虚拟化类出现在崩溃栈
        ev = firstHit(t, "libblackbox", "top.niunaijun.blackbox", "bactivitythread",
                "virtualspoof", "iocore", "blackboxcore");
        if (ev != null && (t.contains("sigsegv") || t.contains("fatal") || t.contains("exception")
                || t.contains("error") || t.contains("崩") || t.contains("失败"))) {
            return new Result(Kind.ENGINE, ev,
                    "虚拟化引擎自身异常，把完整日志发回修引擎，不要归咎于该 App。");
        }
        // ③App native 加载失败（位宽/架构不匹配最常见）
        ev = firstHit(t, "unsatisfiedlinkerror", "elfclass", "wrong elf class",
                "couldn't find", "dlopen failed", "not 32-bit", "not 64-bit");
        if (ev != null) {
            return new Result(Kind.APP_NATIVE_LOAD, ev,
                    "guest native 库加载失败：多为只有 armeabi-v7a 库而宿主进程 64 位，"
                            + "或库未解压；看装入时 ABI 判定，真机/同位宽环境可解。");
        }
        // ④App 自身 Java 崩溃
        ev = firstHit(t, "fatal exception", "androidruntime", "sigsegv", "signal 11", "signal 6",
                "sigtrap", "signal 5");
        if (ev != null) {
            return new Result(Kind.APP, ev,
                    "崩溃栈未见转译层与引擎，倾向 App 自身在虚拟环境/模拟器下崩溃；"
                            + "保留栈顶 guest 包名行逐 App 记录。");
        }
        return new Result(Kind.UNKNOWN, "",
                "片段不足以归因，补 logcat FATAL/SIGSEGV 前后 30 行再判。");
    }

    private static String firstHit(String lowerText, String... needles) {
        for (String n : needles) if (lowerText.contains(n)) return n;
        return null;
    }
}
