package com.lucian.agentcontainer.harness;

import java.util.Arrays;
import java.util.List;

/** 本地命令参数解析（v0.4.5，纯逻辑 JVM 可测）：/点 /输入 /滑动 /搜索。 */
public final class CommandParse {
    private CommandParse() {}

    /** /点 参数：纯数字（含可选 # 前缀）为控件序号，否则为控件文字。 */
    public static final class ClickArg {
        public int index = -1;
        public String text = "";
        public boolean isIndex() { return index >= 0; }
    }

    public static ClickArg parseClick(String arg) {
        ClickArg r = new ClickArg();
        String s = arg == null ? "" : arg.trim();
        String digits = s.startsWith("#") ? s.substring(1).trim() : s;
        if (!digits.isEmpty() && digits.chars().allMatch(Character::isDigit)) {
            try { r.index = Integer.parseInt(digits); return r; }
            catch (NumberFormatException ignored) { /* 超大数字按文字处理 */ }
        }
        r.text = s;
        return r;
    }

    /** /输入 参数：<序号> <文字>，文字可含空格；解析失败返回 null。 */
    public static final class InputArg {
        public int index = -1;
        public String text = "";
    }

    public static InputArg parseInput(String arg) {
        if (arg == null) return null;
        String s = arg.trim();
        String[] parts = s.split("\\s+", 2);
        if (parts.length < 2) return null;
        String digits = parts[0].startsWith("#") ? parts[0].substring(1) : parts[0];
        if (digits.isEmpty() || !digits.chars().allMatch(Character::isDigit)) return null;
        InputArg r = new InputArg();
        try { r.index = Integer.parseInt(digits); }
        catch (NumberFormatException e) { return null; }
        r.text = parts[1].trim();
        return r.text.isEmpty() ? null : r;
    }

    public static final List<String> DIRECTIONS = Arrays.asList("up", "down", "left", "right");

    /** /滑动 参数：up/down/left/right，也接受中文 上/下/左/右；非法返回 null。 */
    public static String parseDirection(String arg) {
        if (arg == null) return null;
        String s = arg.trim().toLowerCase();
        switch (s) {
            case "up": case "上": case "上滑": return "up";
            case "down": case "下": case "下滑": return "down";
            case "left": case "左": case "左滑": return "left";
            case "right": case "右": case "右滑": return "right";
            default: return null;
        }
    }
}
