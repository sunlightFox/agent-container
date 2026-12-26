package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 多会话纯逻辑（标题/排序/搜索/上下文压缩），JVM 可测。 */
public final class SessionLogic {
    private SessionLogic() {}

    public static final class Session {
        public long id; public String title = "新会话"; public boolean pinned;
        public String targetPkg = ""; public long profileId; public long updatedAt;
        public String preview = "";
    }

    /**
     * Koog 失败兜底决策（纯逻辑）：已执行过工具就不重跑（防重复执行），
     * 返回 "none" 只汇报部分结果；未执行工具时，有目标 App 走 v0.3 规划
     * 循环 "guest"，纯聊天走直连模型对话 "chat"。任何 Throwable 都适用。
     */
    public static String fallbackMode(boolean hasTarget, int toolExecutions) {
        if (toolExecutions > 0) return "none";
        return hasTarget ? "guest" : "chat";
    }

    public static String titleFrom(String firstMessage) {
        if (firstMessage == null) return "新会话";
        String t = firstMessage.trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) return "新会话";
        return t.length() > 24 ? t.substring(0, 24) + "…" : t;
    }

    public static List<Session> sort(List<Session> in) {
        List<Session> out = new ArrayList<>(in);
        out.sort(Comparator.comparing((Session s) -> !s.pinned)
                .thenComparing(Comparator.comparingLong((Session s) -> s.updatedAt).reversed()));
        return out;
    }

    public static List<Session> search(List<Session> in, String q) {
        if (q == null || q.trim().isEmpty()) return sort(in);
        String needle = q.trim().toLowerCase();
        List<Session> out = new ArrayList<>();
        for (Session s : in) {
            if ((s.title + " " + s.preview + " " + s.targetPkg).toLowerCase().contains(needle)) out.add(s);
        }
        return sort(out);
    }

    /**
     * 上下文压缩（抽取式兜底）：历史文本超上限时，保留最近部分，
     * 较早部分压缩为要点行（每条消息首行截断）。有模型时上层可先用模型摘要替换。
     */
    public static String compressHistory(List<String> roleTexts, int maxChars) {
        StringBuilder all = new StringBuilder();
        for (String r : roleTexts) all.append(r).append('\n');
        if (all.length() <= maxChars) return all.toString().trim();
        int keepFrom = roleTexts.size();
        int kept = 0;
        while (keepFrom > 0 && kept + roleTexts.get(keepFrom - 1).length() < maxChars / 2) {
            kept += roleTexts.get(keepFrom - 1).length() + 1;
            keepFrom--;
        }
        StringBuilder sb = new StringBuilder("【较早对话已压缩为要点】\n");
        for (int i = 0; i < keepFrom; i++) {
            String line = roleTexts.get(i).replaceAll("\\s+", " ").trim();
            if (line.length() > 80) line = line.substring(0, 80) + "…";
            sb.append("- ").append(line).append('\n');
            if (sb.length() > maxChars / 2) { sb.append("- …（更早内容省略）\n"); break; }
        }
        sb.append("【最近对话】\n");
        for (int i = keepFrom; i < roleTexts.size(); i++) sb.append(roleTexts.get(i)).append('\n');
        return sb.toString().trim();
    }

    /** 桌面布局纯逻辑：顺序/文件夹/Dock 的增删与去重。条目编码：pkg 或 folder:名称:pkg1,pkg2 */
    public static final class Layout {
        public final List<String> items = new ArrayList<>(); // 桌面条目（不含 Agent，Agent 恒首位由 UI 处理）
        public final List<String> dock = new ArrayList<>();

        public void syncInstalled(List<String> installedPkgs) {
            // 移除已卸载（文件夹内同步清理，空文件夹移除），新装按安装顺序追加
            List<String> cleaned = new ArrayList<>();
            for (String it : items) {
                if (isFolder(it)) {
                    List<String> inside = new ArrayList<>();
                    for (String p : folderPkgs(it)) if (installedPkgs.contains(p)) inside.add(p);
                    if (inside.size() == 1) cleaned.add(inside.get(0));
                    else if (!inside.isEmpty()) cleaned.add(makeFolder(folderName(it), inside));
                } else if (installedPkgs.contains(it)) cleaned.add(it);
            }
            items.clear(); items.addAll(cleaned);
            dock.removeIf(p -> !installedPkgs.contains(p));
            for (String p : installedPkgs) if (!containsPkg(p)) items.add(p);
        }
        public boolean containsPkg(String pkg) {
            if (items.contains(pkg) || dock.contains(pkg)) return true;
            for (String it : items) if (isFolder(it) && folderPkgs(it).contains(pkg)) return true;
            return false;
        }
        public void move(int from, int to) {
            if (from < 0 || from >= items.size() || to < 0 || to >= items.size() || from == to) return;
            String it = items.remove(from);
            items.add(to, it);
        }
        /** 把 pkg 拖到 target 条目上建/入文件夹，返回是否成功。 */
        public boolean dropIntoFolder(String pkg, String targetItem) {
            if (pkg.equals(targetItem)) return false;
            items.remove(pkg); dock.remove(pkg);
            int idx = items.indexOf(targetItem);
            if (idx < 0) { items.add(pkg); return false; }
            if (isFolder(targetItem)) {
                List<String> inside = folderPkgs(targetItem);
                if (!inside.contains(pkg)) inside.add(pkg);
                items.set(idx, makeFolder(folderName(targetItem), inside));
            } else {
                List<String> inside = new ArrayList<>();
                inside.add(targetItem); inside.add(pkg);
                items.set(idx, makeFolder("文件夹", inside));
            }
            return true;
        }
        public void toDock(String pkg) {
            items.remove(pkg);
            for (int i = 0; i < items.size(); i++) {
                String it = items.get(i);
                if (isFolder(it) && folderPkgs(it).contains(pkg)) {
                    List<String> inside = folderPkgs(it); inside.remove(pkg);
                    if (inside.size() == 1) items.set(i, inside.get(0));
                    else if (inside.isEmpty()) items.remove(i);
                    else items.set(i, makeFolder(folderName(it), inside));
                    break;
                }
            }
            if (!dock.contains(pkg)) dock.add(pkg);
            while (dock.size() > 4) { String back = dock.remove(0); if (!items.contains(back)) items.add(back); }
        }
        public void fromDock(String pkg) { dock.remove(pkg); if (!containsPkg(pkg)) items.add(pkg); }
        public static boolean isFolder(String it) { return it != null && it.startsWith("folder:"); }
        public static String folderName(String it) {
            String[] p = it.split(":", 3); return p.length > 1 ? p[1] : "文件夹";
        }
        public static List<String> folderPkgs(String it) {
            List<String> out = new ArrayList<>();
            String[] p = it.split(":", 3);
            if (p.length > 2 && !p[2].isEmpty()) for (String s : p[2].split(",")) out.add(s);
            return out;
        }
        public static String makeFolder(String name, List<String> pkgs) {
            return "folder:" + name.replace(":", " ") + ":" + String.join(",", pkgs);
        }
    }
}
