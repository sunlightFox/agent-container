package com.lucian.agentcontainer.harness;

/**
 * UI 重设计令牌与纯逻辑（v058 UI 组预案，lucian 规范 2026-12-26）。
 * Figma pUgeHdQD4e7rAogovsGcwM 8 帧打不开，按转述规范落地：
 * 桌面：主色 6C5CE7、深 24365E 跟随壁纸深浅、图标 64、dock 56（不变）。
 * Agent（2026-12-26 更正，Figma 9/10/11 帧为准、旧 2/6/7 作废，完全参考 Claude）：
 * 暖白 FAF9F5、陶土橙 D97757、深 1A1A18、灰 73726C、用户浅米 F0EEE6、
 * 圆形头像 ✦、Agent 无气泡、工具白卡、输入白圆角 24、黑圆发送/新会话黑按钮。
 * 通用：圆角 16/18、字 24-26/14-16/12-13、边距 24、卡距 16。
 * 无 Android 依赖，JVM 可测；合并时拷入 harness/，与物理机组改动零冲突（新文件）。
 * 解释口径（待 lucian 确认）：dock 56 = Dock 内图标 56dp，托盘高 72dp；
 * 圆角 16=卡片/输入，18=弹窗/大卡/Dock 托盘。
 */
public final class DesignTokens {
    private DesignTokens() {}

    // ---- 颜色（ARGB）----
    public static final int PRIMARY = 0xFF6C5CE7;        // 主色：主按钮/选中/链接/运行角标
    public static final int PRIMARY_DARK = 0xFF5848C2;   // 按压态
    public static final int PRIMARY_CONTAINER = 0xFFEDEBFC; // 选中行底/芯片底（浅）
    public static final int DESKTOP_DARK = 0xFF24365E;   // 桌面深色底（无壁纸/深色兜底）
    public static final int AGENT_BG = 0xFFFAF9F5;       // Agent 暖白底（Claude 风）
    public static final int AGENT_ACCENT = 0xFFD97757;   // 陶土橙：头像/强调/链接
    public static final int USER_BUBBLE = 0xFFF0EEE6;    // 用户消息浅米底
    public static final int CARD = 0xFFFFFFFF;           // 白卡（工具卡/输入/建议卡）
    public static final int INK = 0xFF1A1A18;            // 主文字/黑按钮/黑圆发送
    public static final int MUTED = 0xFF73726C;          // 次文字（灰）
    public static final int FAINT = 0xFFA8A69E;          // 弱文字/占位（灰的浅档，推导值）
    public static final int LINE = 0xFFE9E4DA;           // 暖分隔/卡边框（推导值）
    public static final int SUCCESS = 0xFF1E9E6A;
    public static final int WARNING = 0xFFD97706;
    public static final int ERROR = 0xFFD92D20;
    public static final int ON_PRIMARY = 0xFFFFFFFF;
    public static final int DESKTOP_TEXT_LIGHT = 0xFFFFFFFF;
    public static final int DESKTOP_TEXT_DARK = 0xFF1A1A18;

    // ---- 尺寸（dp）/ 字号（sp）----
    public static final int MARGIN = 24;          // 屏边距
    public static final int CARD_GAP = 16;        // 卡间距/卡内距
    public static final int RADIUS_CARD = 16;
    public static final int RADIUS_SHEET = 18;
    public static final int ICON = 64;            // 桌面图标
    public static final int DOCK_ICON = 56;       // Dock 图标（见类注释口径）
    public static final int DOCK_HEIGHT = 72;     // 56 + 上下各 8
    public static final int ICON_RADIUS = 14;     // 64 图标约 22%
    public static final int TOUCH_MIN = 48;
    public static final int TYPE_TITLE = 25;      // 24-26 取中
    public static final int TYPE_BODY = 15;       // 14-16 取中
    public static final int TYPE_BODY_LG = 16;
    public static final int TYPE_CAPTION = 12;    // 12-13
    public static final int TYPE_LABEL = 13;
    public static final int INPUT_RADIUS = 24;    // Agent 输入框白圆角
    public static final int AVATAR_SIZE = 32;     // Agent 圆形头像 ✦
    public static final int SEND_SIZE = 40;       // 黑圆发送钮直径
    public static final int BADGE_SIZE = 20;      // 图标角标直径
    public static final int RUN_DOT = 10;         // 运行中圆点
    // Figma 24 首页 / 25 配色审批 / 27 附件 / 28 语音 / 29 设置 / 30 模型
    public static final int INPUT_BG = 0xFFF0EEE6; // 24 浅灰(暖米)输入框底
    public static final int HOME_TITLE = 28;      // 24 大字「有什么可以帮你」
    public static final int CHIP_RADIUS = 18;     // 建议胶囊
    public static final int THUMB = 64;           // 27 附件预览缩略图
    public static final String HOME_GREETING = "有什么可以帮你";
    public static final String INPUT_HINT = "问 Agent 任何事";
    public static final String[] HOME_SUGGESTIONS = {
            "打开 Chrome 查资料", "查一下淘宝订单", "整理工作区文件", "记一笔 35 元午餐"};
    public static final String[] PLUS_MENU = {
            "照片", "拍照", "文件", "装入应用", "选择目标 App", "切换模型"};
    public static final String[] SETTINGS_SECTIONS = {
            "模型与 API", "远程控制", "审批可控", "外观", "清除数据", "关于"};

    /** 28 语音计时 mm:ss。 */
    public static String formatTimer(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    /** 28 波形柱高归一：rms dB(-2..10 常见) -> 0.08..1。 */
    public static float waveformLevel(float rmsDb) {
        float v = (rmsDb + 2f) / 12f;
        return Math.max(0.08f, Math.min(1f, v));
    }

    /** 27 附件芯片文案：图片/文件区分 + 大小。 */
    public static String attachmentLabel(String name, long size, boolean image) {
        String sz = size >= 1024 * 1024 ? String.format(java.util.Locale.US, "%.1f MB", size / 1048576.0)
                : size >= 1024 ? (size / 1024) + " KB" : size + " B";
        return (image ? "图片 · " : "文件 · ") + name + " · " + sz;
    }

    /** 桌面列数：边距 24、图标 64、格距≥12 时能放几列；窄屏保 4 列压缩格距。 */
    public static int gridColumns(int widthDp) {
        if (widthDp >= 720) return 6;
        if (widthDp >= 540) return 5;
        return 4;
    }

    /** 每格宽度 dp（扣边距均分），用于校验 64 图标+标签不挤。 */
    public static int cellWidthDp(int widthDp) {
        int cols = gridColumns(widthDp);
        return (widthDp - MARGIN * 2) / cols;
    }

    // ---- 壁纸深浅跟随 ----
    /** 相对亮度 0..1（sRGB 近似）。 */
    public static double luminance(int argb) {
        double r = ((argb >> 16) & 0xFF) / 255.0;
        double g = ((argb >> 8) & 0xFF) / 255.0;
        double b = (argb & 0xFF) / 255.0;
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
    }
    private static double lin(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** 对比度（WCAG），正文须 ≥4.5，大字/图标 ≥3。 */
    public static double contrast(int fg, int bg) {
        double l1 = luminance(fg), l2 = luminance(bg);
        double hi = Math.max(l1, l2), lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** 壁纸平均色 → 桌面文字色：亮壁纸深字，暗壁纸白字（阈值取对比更优者）。 */
    public static int desktopTextOn(int wallpaperAvgArgb) {
        return contrast(DESKTOP_TEXT_DARK, wallpaperAvgArgb)
                >= contrast(DESKTOP_TEXT_LIGHT, wallpaperAvgArgb)
                ? DESKTOP_TEXT_DARK : DESKTOP_TEXT_LIGHT;
    }

    /** 壁纸遮罩 alpha：深色模式压暗保白字，浅色轻提亮；无壁纸用 DESKTOP_DARK 纯色。 */
    public static int shadeAlpha(boolean darkMode) { return darkMode ? 90 : 26; }

    // ---- 状态徽章：色 + 图标字形 + 一词（永不只靠颜色）----
    public enum UiState {
        EMPTY("还没有应用", "＋", PRIMARY),
        CLONE_INVALID("克隆失效", "!", WARNING),       // 宿主已卸载/引用失效
        PAUSED("已暂停", "Ⅱ", WARNING),
        FAILED("失败", "✕", ERROR),
        RETRYABLE("可重试", "↻", ERROR),
        DANGER("需确认", "⚠", WARNING),
        OFFLINE("无网络", "⊘", MUTED),
        UNCONFIGURED("未配置", "○", MUTED),
        RUNNING("运行中", "●", PRIMARY),
        INSTALL_FAILED("装入失败", "✕", ERROR),
        ABI_WARN("ABI 警告", "!", WARNING),
        TRANSLATED("转译运行", "⇄", PRIMARY),
        UI_BLANK("UI 不出", "◐", WARNING),
        ANR("ANR 卡死", "⏳", ERROR);
        public final String label;
        public final String glyph;
        public final int color;
        UiState(String label, String glyph, int color) {
            this.label = label; this.glyph = glyph; this.color = color;
        }
    }

    /** GuestState.State 名 → UiState（OK 返回 null=无角标）；未知返回 null 不乱标。 */
    public static UiState fromGuestState(String name) {
        if (name == null || name.equals("OK")) return null;
        try { return UiState.valueOf(name); } catch (IllegalArgumentException e) { return null; }
    }

    // ---- 添加/克隆多选底部按钮三态（未选不是错误，永不红报）----
    public static final class BottomAction {
        public final String text;
        public final boolean enabled;
        BottomAction(String t, boolean e) { text = t; enabled = e; }
    }

    public static BottomAction cloneAction(int selected, int alreadyInContainer, boolean busy) {
        if (busy) return new BottomAction("正在添加…", false);
        int fresh = Math.max(0, selected - Math.max(0, alreadyInContainer));
        if (selected <= 0) return new BottomAction("先选择应用", false);
        if (fresh == 0) return new BottomAction("所选已在容器", false);
        return new BottomAction("添加 " + fresh + " 个应用", true);
    }

    // ---- 危险确认分级呈现（L1 内嵌卡 / L2 底部弹窗 / L3 亲自操作）----
    public enum DangerLevel { L0_NONE, L1_INLINE, L2_SHEET, L3_MANUAL }

    /** 主钮文案必须动词+对象（+金额）；L2 永不带「不再询问」。 */
    public static boolean dangerNeedsSheet(DangerLevel lv) {
        return lv == DangerLevel.L2_SHEET;
    }
    public static boolean dangerAllowRemember(DangerLevel lv) {
        return lv == DangerLevel.L1_INLINE;
    }

    // ---- 会话状态点 ----
    /** 0=无点 1=运行(主色呼吸) 2=待确认(琥珀) 3=失败(红)。 */
    public static int sessionDot(boolean running, boolean awaitingConfirm, boolean failed) {
        if (awaitingConfirm) return 2;
        if (running) return 1;
        if (failed) return 3;
        return 0;
    }
    public static int sessionDotColor(int dot) {
        switch (dot) {
            case 1: return PRIMARY;
            case 2: return WARNING;
            case 3: return ERROR;
            default: return 0;
        }
    }
}
