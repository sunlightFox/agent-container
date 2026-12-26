import com.lucian.agentcontainer.harness.DesignTokens;

/** v058 UI 令牌单测（纯 JVM）：lucian 规范数值、对比度、状态映射、底钮三态。 */
public class V058UiTest {
    static int pass = 0, fail = 0;
    static void ok(boolean cond, String name) {
        if (cond) pass++; else { fail++; System.out.println("FAIL " + name); }
    }
    public static void main(String[] args) {
        // lucian 规范数值锁定，防合并时漂移
        ok(DesignTokens.PRIMARY == 0xFF6C5CE7, "primary 6C5CE7");
        ok(DesignTokens.DESKTOP_DARK == 0xFF24365E, "desktop dark 24365E");
        ok(DesignTokens.AGENT_BG == 0xFFFAF9F5, "agent bg FAF9F5 claude");
        ok(DesignTokens.AGENT_ACCENT == 0xFFD97757, "terracotta D97757");
        ok(DesignTokens.USER_BUBBLE == 0xFFF0EEE6, "user bubble F0EEE6");
        ok(DesignTokens.INK == 0xFF1A1A18 && DesignTokens.MUTED == 0xFF73726C, "ink/gray claude");
        ok(DesignTokens.INPUT_RADIUS == 24, "input radius 24");
        ok(DesignTokens.CARD == 0xFFFFFFFF, "white card");
        ok(DesignTokens.RADIUS_CARD == 16 && DesignTokens.RADIUS_SHEET == 18, "radius 16/18");
        ok(DesignTokens.MARGIN == 24 && DesignTokens.CARD_GAP == 16, "margin24 gap16");
        ok(DesignTokens.ICON == 64 && DesignTokens.DOCK_ICON == 56, "icon64 dock56");
        ok(DesignTokens.TYPE_TITLE >= 24 && DesignTokens.TYPE_TITLE <= 26, "title 24-26");
        ok(DesignTokens.TYPE_BODY >= 14 && DesignTokens.TYPE_BODY <= 16, "body 14-16");
        ok(DesignTokens.TYPE_CAPTION >= 12 && DesignTokens.TYPE_CAPTION <= 13, "caption 12-13");
        ok(DesignTokens.DOCK_HEIGHT >= DesignTokens.DOCK_ICON + 16, "dock height fits icon");

        // 对比度：正文/次文/主色按钮白字
        ok(DesignTokens.contrast(DesignTokens.INK, DesignTokens.AGENT_BG) >= 4.5, "ink on agent bg AA");
        ok(DesignTokens.contrast(DesignTokens.MUTED, DesignTokens.CARD) >= 4.5, "muted on card AA");
        ok(DesignTokens.contrast(DesignTokens.INK, DesignTokens.USER_BUBBLE) >= 4.5, "ink on user bubble AA");
        ok(DesignTokens.contrast(0xFFFFFFFF, DesignTokens.INK) >= 4.5, "white on black btn AA");
        ok(DesignTokens.contrast(DesignTokens.ON_PRIMARY, DesignTokens.PRIMARY) >= 4.5, "white on primary AA");
        ok(DesignTokens.contrast(DesignTokens.DESKTOP_TEXT_LIGHT, DesignTokens.DESKTOP_DARK) >= 4.5,
                "white on desktop dark AA");

        // 壁纸深浅跟随
        ok(DesignTokens.desktopTextOn(0xFFFFFFFF) == DesignTokens.DESKTOP_TEXT_DARK, "bright wallpaper dark text");
        ok(DesignTokens.desktopTextOn(DesignTokens.DESKTOP_DARK) == DesignTokens.DESKTOP_TEXT_LIGHT,
                "dark wallpaper light text");
        ok(DesignTokens.shadeAlpha(true) > DesignTokens.shadeAlpha(false), "dark shade stronger");

        // 网格：360dp 宽 4 列，格宽容得下 64 图标
        ok(DesignTokens.gridColumns(360) == 4, "360dp 4 cols");
        ok(DesignTokens.gridColumns(800) == 6, "800dp 6 cols");
        ok(DesignTokens.cellWidthDp(360) >= DesignTokens.ICON + 8, "cell fits icon64");

        // 状态映射：OK 无角标，未知不乱标，8 类必备状态齐全
        ok(DesignTokens.fromGuestState("OK") == null, "OK no badge");
        ok(DesignTokens.fromGuestState("NOPE") == null, "unknown no badge");
        ok(DesignTokens.fromGuestState("UI_BLANK") == DesignTokens.UiState.UI_BLANK, "ui blank maps");
        for (String n : new String[]{"EMPTY", "CLONE_INVALID", "PAUSED", "FAILED", "RETRYABLE",
                "DANGER", "OFFLINE", "UNCONFIGURED"})
            ok(DesignTokens.UiState.valueOf(n).label.length() > 0
                    && DesignTokens.UiState.valueOf(n).glyph.length() > 0, "state " + n + " word+glyph");

        // 克隆多选底钮三态：未选禁用不报错、已在容器禁用、忙碌禁用
        ok(!DesignTokens.cloneAction(0, 0, false).enabled
                && DesignTokens.cloneAction(0, 0, false).text.equals("先选择应用"), "clone none selected");
        ok(!DesignTokens.cloneAction(3, 3, false).enabled, "clone all already in");
        ok(DesignTokens.cloneAction(3, 1, false).enabled
                && DesignTokens.cloneAction(3, 1, false).text.equals("添加 2 个应用"), "clone fresh count");
        ok(!DesignTokens.cloneAction(2, 0, true).enabled, "clone busy disabled");

        // 危险分级：L2 弹窗且不许记住，L1 可记住
        ok(DesignTokens.dangerNeedsSheet(DesignTokens.DangerLevel.L2_SHEET), "L2 sheet");
        ok(!DesignTokens.dangerAllowRemember(DesignTokens.DangerLevel.L2_SHEET), "L2 no remember");
        ok(DesignTokens.dangerAllowRemember(DesignTokens.DangerLevel.L1_INLINE), "L1 remember ok");

        // 会话状态点优先级：待确认 > 运行 > 失败
        ok(DesignTokens.sessionDot(true, true, true) == 2, "dot confirm first");
        ok(DesignTokens.sessionDot(true, false, true) == 1, "dot running");
        ok(DesignTokens.sessionDot(false, false, true) == 3, "dot failed");
        ok(DesignTokens.sessionDot(false, false, false) == 0, "dot none");

        System.out.println("V058UiTest PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
