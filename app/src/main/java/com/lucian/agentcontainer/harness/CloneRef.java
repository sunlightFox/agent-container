package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 克隆引用真机包纯逻辑（v0.4.11，无 Android 依赖 JVM 可测）。
 *
 * 克隆不再复制 APK：guest 的 base/split 都引用宿主已装包的
 * sourceDir / splitSourceDirs 路径（引擎 FLAG_SYSTEM 本就不复制 APK，
 * applicationInfo 直接取宿主的，含 splitSourceDirs；此前应用层额外
 * saveGuestCopy 复制一份到 files/guests/ 供静态分析，现改为静态读宿主
 * 路径，不保存副本）。guest 数据仍是容器内独立数据目录，与宿主 App
 * 数据隔离。宿主更新（versionCode/lastUpdateTime/路径变化）→ 同步刷新
 * 引用重装（不动数据目录）；宿主卸载/路径消失 → 标注失效不启动。
 * split 不能全引用（任一 split 路径缺失/不可读）→ 回退复制装入并标注。
 */
public final class CloneRef {
    private CloneRef() {}

    public enum Mode { REFERENCE, COPY_FALLBACK }

    public enum HostState { OK, UPDATED, HOST_GONE }

    public static final class Ref {
        public String pkg = "";
        public String sourceDir = "";
        public List<String> splitDirs = new ArrayList<>();
        public long versionCode;
        public long lastUpdateTime;
        public Mode mode = Mode.REFERENCE;
        public String note = "";

        public boolean isReference() { return mode == Mode.REFERENCE; }
    }

    /**
     * 决定克隆方式：base 与全部 split 路径都存在可读 → 引用；
     * 任一 split 不可引用 → 回退复制并给出原因。readable 由调用方
     * 用真实 File 检查结果传入（纯逻辑不碰文件系统）。
     */
    public static Ref decide(String pkg, String sourceDir, List<String> splitDirs,
                             List<Boolean> splitReadable, long versionCode,
                             long lastUpdateTime) {
        Ref r = new Ref();
        r.pkg = pkg == null ? "" : pkg;
        r.sourceDir = sourceDir == null ? "" : sourceDir;
        if (splitDirs != null) r.splitDirs.addAll(splitDirs);
        r.versionCode = versionCode;
        r.lastUpdateTime = lastUpdateTime;
        List<String> bad = new ArrayList<>();
        for (int i = 0; i < r.splitDirs.size(); i++) {
            boolean ok = splitReadable != null && i < splitReadable.size()
                    && Boolean.TRUE.equals(splitReadable.get(i));
            if (!ok) bad.add(r.splitDirs.get(i));
        }
        if (r.sourceDir.isEmpty()) {
            r.mode = Mode.COPY_FALLBACK;
            r.note = "宿主 sourceDir 为空，无法引用，回退复制装入";
        } else if (!bad.isEmpty()) {
            r.mode = Mode.COPY_FALLBACK;
            r.note = "split 不能全引用（不可读：" + String.join(", ", bad)
                    + "），回退复制装入 base 并标注；split 内容可能缺失";
        } else {
            r.mode = Mode.REFERENCE;
            r.note = r.splitDirs.isEmpty()
                    ? "引用宿主 sourceDir，不复制 APK"
                    : "引用宿主 sourceDir + " + r.splitDirs.size() + " 个 split，不复制 APK";
        }
        return r;
    }

    /** 宿主现状判定：包不存在/路径消失→HOST_GONE；版本/更新时间/路径变化→UPDATED。 */
    public static HostState hostState(Ref ref, boolean hostInstalled, String hostSourceDir,
                                      long hostVersionCode, long hostLastUpdateTime,
                                      boolean sourceExists) {
        if (ref == null || !hostInstalled || !sourceExists
                || hostSourceDir == null || hostSourceDir.isEmpty()) {
            return HostState.HOST_GONE;
        }
        if (!hostSourceDir.equals(ref.sourceDir)
                || hostVersionCode != ref.versionCode
                || hostLastUpdateTime != ref.lastUpdateTime) {
            return HostState.UPDATED;
        }
        return HostState.OK;
    }

    public static String describe(Ref r) {
        if (r == null) return "无克隆引用记录";
        StringBuilder sb = new StringBuilder();
        sb.append(r.pkg).append(r.isReference() ? " [引用宿主包]" : " [回退复制]");
        sb.append(" sourceDir=").append(r.sourceDir);
        if (!r.splitDirs.isEmpty()) sb.append(" splits=").append(r.splitDirs.size());
        sb.append(" versionCode=").append(r.versionCode);
        if (!r.note.isEmpty()) sb.append("；").append(r.note);
        return sb.toString();
    }

    // ---- 持久化：pkg|mode|versionCode|lastUpdateTime|sourceDir|split1;split2|note ----
    public static String encode(Map<String, Ref> map) {
        StringBuilder sb = new StringBuilder();
        if (map != null) for (Ref r : map.values()) {
            if (r == null || r.pkg.isEmpty()) continue;
            sb.append(esc(r.pkg)).append('|').append(r.mode.name()).append('|')
              .append(r.versionCode).append('|').append(r.lastUpdateTime).append('|')
              .append(esc(r.sourceDir)).append('|')
              .append(esc(String.join(";", r.splitDirs))).append('|')
              .append(esc(r.note)).append('\n');
        }
        return sb.toString();
    }

    public static Map<String, Ref> decode(String text) {
        Map<String, Ref> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) continue;
            String[] p = line.split("\\|", 7);
            if (p.length < 5) continue;
            Ref r = new Ref();
            r.pkg = unesc(p[0]);
            try { r.mode = Mode.valueOf(p[1].trim()); } catch (Exception e) { continue; }
            try { r.versionCode = Long.parseLong(p[2].trim()); } catch (Exception ignored) {}
            try { r.lastUpdateTime = Long.parseLong(p[3].trim()); } catch (Exception ignored) {}
            r.sourceDir = unesc(p[4]);
            if (p.length > 5 && !unesc(p[5]).isEmpty()) {
                for (String s : unesc(p[5]).split(";")) if (!s.isEmpty()) r.splitDirs.add(s);
            }
            if (p.length > 6) r.note = unesc(p[6]);
            if (!r.pkg.isEmpty()) out.put(r.pkg, r);
        }
        return out;
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("|", "\\p")
                .replace("\n", "\\n").replace(";", "\\s");
    }

    private static String unesc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(n == 'p' ? '|' : n == 'n' ? '\n' : n == 's' ? ';' : n);
            } else sb.append(c);
        }
        return sb.toString();
    }

    /** 克隆候选判定（v0.4.12）：第三方应用全列；系统应用只列有桌面入口的
     *  （Chrome 等系统/更新系统应用须能勾选，无入口系统组件不列）。 */
    public static boolean isCloneCandidate(boolean systemApp, boolean launchable) {
        return !systemApp || launchable;
    }
}
