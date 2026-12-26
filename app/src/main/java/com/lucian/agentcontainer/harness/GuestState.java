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
        BITNESS("32位库不可用", "32"),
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
        /** 展示/动态槽：UI_BLANK/ANR/CRASHED/INSTALL_FAILED/HOST_GONE 优先，
         *  无动态问题时回落 abi 槽。 */
        public State state = State.OK;
        /** v0.4.17 双槽：ABI 形态持久槽（TRANSLATED/ABI_WARN/BITNESS），
         *  snapshot 的 UI 判定不得覆写它（G1：第二次归因丢转译证据）。 */
        public State abi = State.OK;
        /** 装入槽：INSTALL_FAILED/HOST_GONE 持久，UI 判定不得覆写重试资格。 */
        public State install = State.OK;
        public String reason = "";
        public long ts;
        public boolean isAbi(State s) {
            return s == State.TRANSLATED || s == State.ABI_WARN || s == State.BITNESS;
        }
        Entry() {}
        Entry(State s, String r, long ts) { state = s; reason = r == null ? "" : r; this.ts = ts; }
    }

    public static Map<String, Entry> decode(String text) {
        Map<String, Entry> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\\|", 6);
            if (p.length < 2) continue;
            Entry e = new Entry();
            try { e.state = State.valueOf(p[1].trim()); } catch (Exception ex) { continue; }
            if (p.length > 2) {
                try { e.ts = Long.parseLong(p[2].trim()); } catch (Exception ignored) {}
            }
            if (p.length > 3) e.reason = unescape(p[3]);
            // v0.4.17 新格式第 5/6 段 abi/install；旧格式从 state 推导
            if (p.length > 4) { try { e.abi = State.valueOf(p[4].trim()); } catch (Exception ignored) {} }
            if (p.length > 5) { try { e.install = State.valueOf(p[5].trim()); } catch (Exception ignored) {} }
            if (e.abi == State.OK && e.isAbi(e.state)) e.abi = e.state;
            if (e.install == State.OK && (e.state == State.INSTALL_FAILED
                    || e.state == State.HOST_GONE)) e.install = e.state;
            out.put(p[0].trim(), e);
        }
        return out;
    }

    public static String encode(Map<String, Entry> map) {
        StringBuilder sb = new StringBuilder();
        if (map != null) for (Map.Entry<String, Entry> en : map.entrySet()) {
            Entry e = en.getValue();
            if (e == null || (e.state == State.OK && e.abi == State.OK
                    && e.install == State.OK)) continue;
            sb.append(en.getKey()).append('|').append(e.state.name())
              .append('|').append(e.ts)
              .append('|').append(escape(e.reason))
              .append('|').append(e.abi.name())
              .append('|').append(e.install.name()).append('\n');
        }
        return sb.toString();
    }

    public static void put(Map<String, Entry> map, String pkg, State s, String reason, long now) {
        if (pkg == null || pkg.isEmpty() || s == null) return;
        Entry e = map.get(pkg);
        if (e == null) { e = new Entry(); map.put(pkg, e); }
        if (s == State.OK) {
            // 只清动态/装入槽，ABI 形态保留；全清才删条目
            e.install = State.OK;
            e.state = e.abi;
            e.reason = reason == null ? "" : reason;
            e.ts = now;
            if (e.abi == State.OK) map.remove(pkg);
            return;
        }
        if (e.isAbi(s)) {
            e.abi = s;
            if (e.state == State.OK || e.isAbi(e.state)) e.state = s;
        } else if (s == State.INSTALL_FAILED || s == State.HOST_GONE) {
            e.install = s;
            e.state = s;
        } else {
            e.state = s; // UI_BLANK/ANR/CRASHED/FROZEN 动态槽，不动 abi/install
        }
        e.reason = reason == null ? "" : reason;
        e.ts = now;
    }

    /** 从装入结果文本推断状态：失败→INSTALL_FAILED，ABI 警告→ABI_WARN，转译→TRANSLATED。 */
    public static State fromInstallResult(String resultText) {
        if (resultText == null || resultText.trim().isEmpty()) return State.INSTALL_FAILED;
        boolean success = resultText.contains("装入完成") || resultText.contains("克隆完成");
        if (!success) return State.INSTALL_FAILED;
        if (resultText.contains("BITNESS_MISMATCH")) return State.BITNESS;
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
