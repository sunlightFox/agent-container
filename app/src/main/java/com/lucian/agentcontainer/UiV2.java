package com.lucian.agentcontainer;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.lucian.agentcontainer.harness.DesignTokens;

/**
 * UI 重设计组件工厂（v058 UI 组预案，增量新文件，不改现有 Ui）。
 * 合并方式：拷入 app 包后，MainActivity/AgentActivity/ManageActivity 逐屏
 * 把 Ui.* 调用换成 UiV2.*（或合并后删 UiV2、把实现并回 Ui，二选一，
 * 见 ui-design.md §9 合并顺序）。图标字形用文本字形过渡，正式版换
 * vector drawable（无 res 目录现状下先不引入资源依赖）。
 */
public final class UiV2 {
    private UiV2() {}

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable cardBg(Context c) {
        GradientDrawable g = round(DesignTokens.CARD, DesignTokens.RADIUS_CARD, c);
        g.setStroke(dp(c, 1), DesignTokens.LINE);
        return g;
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    public static TextView title(Context c, String s) {
        return text(c, s, DesignTokens.TYPE_TITLE, DesignTokens.INK, true);
    }

    /** 桌面主按钮：主色 6C5CE7 实心圆角 16（Agent 侧用 blackButton），高 ≥48；禁用态灰底（克隆多选底钮三态用）。 */
    public static Button primary(Context c, String s, boolean enabled) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(DesignTokens.TYPE_BODY_LG);
        b.setAllCaps(false);
        b.setEnabled(enabled);
        b.setTextColor(enabled ? DesignTokens.ON_PRIMARY : DesignTokens.FAINT);
        b.setBackground(round(enabled ? DesignTokens.PRIMARY : DesignTokens.LINE,
                DesignTokens.RADIUS_CARD, c));
        b.setMinHeight(dp(c, 52));
        b.setPadding(dp(c, 20), dp(c, 12), dp(c, 20), dp(c, 12));
        return b;
    }

    public static Button secondary(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(DesignTokens.TYPE_BODY);
        b.setAllCaps(false);
        b.setTextColor(DesignTokens.INK);
        b.setBackground(cardBg(c));
        b.setMinHeight(dp(c, DesignTokens.TOUCH_MIN));
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        return b;
    }

    /** 白卡容器：圆角 16、内距 16、1dp 边框、无投影（浅底 F7F8FA 上靠边框分层）。 */
    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardBg(c));
        int p = dp(c, DesignTokens.CARD_GAP);
        l.setPadding(p, p, p, p);
        return l;
    }

    /** 输入框：白底圆角 16（聊天输入可用 RADIUS_SHEET=18）。 */
    public static EditText input(Context c, String hint, String value) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setText(value == null ? "" : value);
        e.setTextSize(DesignTokens.TYPE_BODY);
        e.setTextColor(DesignTokens.INK);
        e.setHintTextColor(DesignTokens.FAINT);
        GradientDrawable g = round(DesignTokens.CARD, DesignTokens.RADIUS_CARD, c);
        g.setStroke(dp(c, 1), DesignTokens.LINE);
        e.setBackground(g);
        e.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        e.setMinHeight(dp(c, DesignTokens.TOUCH_MIN));
        return e;
    }

    /** 状态徽章：色底白字形圆 + 一词，色+图标+词三重编码。 */
    public static LinearLayout badge(Context c, DesignTokens.UiState st) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView dot = text(c, st.glyph, 11, 0xFFFFFFFF, true);
        dot.setGravity(Gravity.CENTER);
        dot.setBackground(round(st.color, DesignTokens.BADGE_SIZE / 2f, c));
        int s = dp(c, DesignTokens.BADGE_SIZE);
        row.addView(dot, new LinearLayout.LayoutParams(s, s));
        TextView label = text(c, st.label, DesignTokens.TYPE_CAPTION, st.color, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(c, 6);
        row.addView(label, lp);
        return row;
    }

    /** 图标右上角标（桌面网格）：只放字形圆，词在长按菜单/无障碍文案。 */
    public static TextView iconBadge(Context c, DesignTokens.UiState st) {
        TextView b = text(c, st.glyph, 11, 0xFFFFFFFF, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(st.color, DesignTokens.BADGE_SIZE / 2f, c));
        b.setContentDescription(st.label);
        return b;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** 屏容器：Agent 浅底 + 边距 24。 */
    public static LinearLayout screen(Context c) {
        LinearLayout l = col(c);
        l.setBackgroundColor(DesignTokens.AGENT_BG);
        int m = dp(c, DesignTokens.MARGIN);
        l.setPadding(m, dp(c, 16), m, dp(c, 16));
        return l;
    }

    // ---- Agent Claude 风组件（Figma 9/10/11）----
    /** 圆形头像 ✦：陶土橙底白字形。 */
    public static TextView avatar(Context c) {
        TextView a = text(c, "✦", 16, 0xFFFFFFFF, true);
        a.setGravity(Gravity.CENTER);
        a.setBackground(round(DesignTokens.AGENT_ACCENT, DesignTokens.AVATAR_SIZE / 2f, c));
        a.setContentDescription("Agent");
        return a;
    }

    /** 用户消息：右对齐浅米 F0EEE6，圆角 18（右下 6 需 GradientDrawable 四角数组，合并时补）。 */
    public static TextView userBubble(Context c, String s) {
        TextView t = text(c, s, DesignTokens.TYPE_BODY, DesignTokens.INK, false);
        t.setBackground(round(DesignTokens.USER_BUBBLE, DesignTokens.RADIUS_SHEET, c));
        t.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
        t.setMaxWidth(dp(c, 300));
        return t;
    }

    /** Agent 正文：无气泡无底色，暖白底上墨字（头像只在每轮首段出现）。 */
    public static TextView agentText(Context c, String s) {
        return text(c, s, DesignTokens.TYPE_BODY, DesignTokens.INK, false);
    }

    /** 工具/执行结构化卡：白卡圆角 16。 */
    public static LinearLayout toolCard(Context c) { return card(c); }

    /** 快捷胶囊：白底暖边框全圆，点按填入/发送由调用方定。 */
    public static Button capsule(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(DesignTokens.TYPE_LABEL);
        b.setAllCaps(false);
        b.setTextColor(DesignTokens.INK);
        GradientDrawable g = round(DesignTokens.CARD, 999, c);
        g.setStroke(dp(c, 1), DesignTokens.LINE);
        b.setBackground(g);
        b.setMinHeight(dp(c, 36));
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        return b;
    }

    /** 首页建议卡（2x2 网格单元）：白卡圆角 16，标题 15 + 副行 12 灰。 */
    public static LinearLayout suggestionCard(Context c, String title, String sub) {
        LinearLayout l = card(c);
        l.addView(text(c, title, DesignTokens.TYPE_BODY, DesignTokens.INK, true));
        if (sub != null && !sub.isEmpty()) {
            TextView st = text(c, sub, DesignTokens.TYPE_CAPTION, DesignTokens.MUTED, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = dp(c, 4);
            l.addView(st, lp);
        }
        l.setMinimumHeight(dp(c, 84));
        return l;
    }

    /** 黑按钮（新会话）：1A1A18 实心圆角 16 白字。 */
    public static Button blackButton(Context c, String s) {
        Button b = new Button(c);
        b.setText(s);
        b.setTextSize(DesignTokens.TYPE_BODY);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        b.setBackground(round(DesignTokens.INK, DesignTokens.RADIUS_CARD, c));
        b.setMinHeight(dp(c, DesignTokens.TOUCH_MIN));
        b.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        return b;
    }

    /** 黑圆发送钮 ↑（执行中切 ■ 停止，由调用方换字形/回调）。 */
    public static Button sendButton(Context c) {
        Button b = new Button(c);
        b.setText("↑");
        b.setTextSize(18);
        b.setTextColor(0xFFFFFFFF);
        b.setBackground(round(DesignTokens.INK, DesignTokens.SEND_SIZE / 2f, c));
        b.setMinWidth(dp(c, DesignTokens.SEND_SIZE));
        b.setMinHeight(dp(c, DesignTokens.SEND_SIZE));
        b.setContentDescription("发送");
        return b;
    }

    /** 聊天输入框：白底圆角 24 暖边框，多行生长由调用方 setMaxLines(6)。 */
    public static EditText chatInput(Context c, String hint) {
        EditText e = input(c, hint, "");
        GradientDrawable g = round(DesignTokens.CARD, DesignTokens.INPUT_RADIUS, c);
        g.setStroke(dp(c, 1), DesignTokens.LINE);
        e.setBackground(g);
        e.setSingleLine(false);
        e.setMaxLines(6);
        return e;
    }
}
