package com.lucian.agentcontainer.harness;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * guest 状态标记纯逻辑（v0.4.7，无 Android 依赖 JVM 可测）：
 * 装入失败/启动崩溃/ABI 警告的 App 在桌面图标上打角标，不再与正常 App 无区别。
 * 状态持久化为 pkg|STATE|原因 一行一条（原因内 | 与换行转义）。
 */
public final class GuestState {
    private GuestState() {}

    public enum State {
        OK("", ""),
        INSTALL_FAILED("装入失败", "✕"),
        CRASHED("启动崩溃", "⚠"),
        ABI_WARN("ABI 警告", "!"),
        TRANSLATED("转译运行", "⇄"),
        UI_BLANK("UI 不出", "◐"),
        ANR("ANR 卡死", "⏳"),
        FROZEN("被冻结", "❄"),
        HOST_GONE("宿主已卸载", "∅");

        public final String label;
        public final String badge;
        State(String label, String badge) { this.label = label; this.badge = badge; }
    }

    public static final class Entry {
        public State state = State.OK;
        public String reason = "";
        public long ts;
        Entry() {}
        Entry(State s, String r, long ts) { state = s; reason = r == null ? "" : r; this.ts = ts; }
    }

    public static Map<String, Entry> decode(String text) {
        Map<String, Entry> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\\|", 4);
            if (p.length < 2) continue;
            Entry e = new Entry();
            try { e.state = State.valueOf(p[1].trim()); } catch (Exception ex) { continue; }
            if (p.length > 2) {
                try { e.ts = Long.parseLong(p[2].trim()); } catch (Exception ignored) {}
            }
            if (p.length > 3) e.reason = unescape(p[3]);
            out.put(p[0].trim(), e);
        }
        return out;
    }

    public static String encode(Map<String, Entry> map) {
        StringBuilder sb = new StringBuilder();
        if (map != null) for (Map.Entry<String, Entry> en : map.entrySet()) {
            if (en.getValue() == null || en.getValue().state == State.OK) continue;
            sb.append(en.getKey()).append('|').append(en.getValue().state.name())
              .append('|').append(en.getValue().ts)
              .append('|').append(escape(en.getValue().reason)).append('\n');
        }
        return sb.toString();
    }

    public static void put(Map<String, Entry> map, String pkg, State s, String reason, long now) {
        if (pkg == null || pkg.isEmpty()) return;
        if (s == State.OK) map.remove(pkg);
        else map.put(pkg, new Entry(s, reason, now));
    }

    /** 从装入结果文本推断状态：失败→INSTALL_FAILED，ABI 警告→ABI_WARN，转译→TRANSLATED。 */
    public static State fromInstallResult(String resultText) {
        if (resultText == null) return State.OK;
        if (resultText.contains("装入失败") || resultText.contains("克隆失败")) return State.INSTALL_FAILED;
        if (resultText.contains("BITNESS_MISMATCH")) return State.ABI_WARN;
        if (resultText.contains("TRANSLATED")) return State.TRANSLATED;
        if (resultText.contains("ABI 警告")) return State.ABI_WARN;
        return State.OK;
    }

    /** 从启动/操控结果文本推断崩溃（注册超时且进程消失、SIGSEGV 等）。 */
    public static boolean looksCrashed(String text) {
        if (text == null) return false;
        String t = text.toLowerCase();
        return t.contains("sigsegv") || t.contains("signal 11") || t.contains("启动失败")
                || (t.contains("注册超时") && (t.contains("崩溃") || t.contains("被系统杀")));
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "\\n");
    }

    private static String unescape(String s) {
        return s.replace("\\n", "\n").replace("\\p", "|").replace("\\\\", "\\");
    }
}
