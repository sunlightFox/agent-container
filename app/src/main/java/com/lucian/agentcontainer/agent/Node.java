package com.lucian.agentcontainer.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 控件树节点模型（纯 Java）：guest 进程遍历 View 树生成，序列化给模型，动作按 index/text/id 回查。 */
public final class Node {
    public int index = -1;
    public String path = "";          // 子节点下标路径，如 0/2/1
    public String cls = "";           // 控件类名（简名）
    public String id = "";            // 资源 id 名（entry name），无则空
    public String text = "";
    public String desc = "";          // contentDescription
    public boolean clickable;
    public boolean editable;
    public boolean scrollable;
    public boolean enabled = true;
    public boolean checked;
    public boolean visible = true;
    public int[] bounds = new int[4]; // left,top,right,bottom（屏幕坐标）
    public String note = "";
    public int window = 0; // v0.4.17 G4：所属窗口序号（0=主 Activity，>0 Dialog/Popup）          // 如 webview/fluttersurface 不透明标注、web 文本
    public final List<Node> children = new ArrayList<>();

    public boolean interesting() {
        return visible && (clickable || editable || scrollable || !text.isEmpty() || !desc.isEmpty()); // v0.4.17 id 单独不算有信息量
    }

    /** 给模型看的压缩文本：只保留有信息量的节点，一行一个，带 index 供 click/input 引用。 */
    public String toPromptText(int maxNodes) {
        StringBuilder sb = new StringBuilder();
        int[] count = {0};
        appendPrompt(sb, count, maxNodes);
        if (count[0] >= maxNodes) sb.append("…（控件过多已截断）\n");
        return sb.toString();
    }

    private void appendPrompt(StringBuilder sb, int[] count, int maxNodes) {
        if (count[0] >= maxNodes) return;
        if (interesting()) {
            count[0]++;
            sb.append('#').append(index).append(' ').append(cls);
            if (!id.isEmpty()) sb.append(" id=").append(id);
            if (!text.isEmpty()) sb.append(" text=\"").append(clip(text, 80)).append('"');
            if (!desc.isEmpty()) sb.append(" desc=\"").append(clip(desc, 60)).append('"');
            if (clickable) sb.append(" [可点]");
            if (editable) sb.append(" [可输入]");
            if (scrollable) sb.append(" [可滑动]");
            if (checked) sb.append(" [已选中]");
            if (!enabled) sb.append(" [禁用]");
            sb.append(" bounds=").append(bounds[0]).append(',').append(bounds[1])
              .append(',').append(bounds[2]).append(',').append(bounds[3]);
            if (!note.isEmpty()) sb.append(" note=").append(clip(note, 300));
            sb.append('\n');
        }
        for (Node c : children) c.appendPrompt(sb, count, maxNodes);
    }

    public Node findByIndex(int idx) {
        if (index == idx) return this;
        for (Node c : children) { Node r = c.findByIndex(idx); if (r != null) return r; }
        return null;
    }

    public Node findByText(String t) {
        if (t == null || t.isEmpty()) return null;
        // v0.4.17 G10：只命中可见控件（隐藏「同意」不得被 click text 命中）
        if (visible && (t.equals(text) || t.equals(desc))) return this;
        for (Node c : children) { Node r = c.findByText(t); if (r != null) return r; }
        return findContains(t);
    }
    private Node findContains(String t) {
        if (visible && ((text != null && text.contains(t)) || (desc != null && desc.contains(t))))
            return this;
        for (Node c : children) { Node r = c.findContains(t); if (r != null) return r; }
        return null;
    }

    public Node findById(String idName) {
        if (idName == null || idName.isEmpty()) return null;
        if (visible && idName.equals(id)) return this;
        for (Node c : children) { Node r = c.findById(idName); if (r != null) return r; }
        return null;
    }

    /** 收集全部可见控件文字+描述（适配层登录墙/入口检测用）。 */
    public java.util.List<String> collectTexts() {
        java.util.List<String> out = new ArrayList<>();
        collectTextsInto(out);
        return out;
    }

    private void collectTextsInto(java.util.List<String> out) {
        if (visible) {
            if (text != null && !text.trim().isEmpty()) out.add(text.trim());
            if (desc != null && !desc.trim().isEmpty()) out.add(desc.trim());
        }
        for (Node c : children) c.collectTextsInto(out);
    }

    /** 收集全部节点 note（opaque-surface/webview 标注，UI 归因用）。 */
    public java.util.List<String> collectNotes() {
        java.util.List<String> out = new ArrayList<>();
        collectNotesInto(out);
        return out;
    }

    private void collectNotesInto(java.util.List<String> out) {
        if (note != null && !note.isEmpty()) out.add(note);
        for (Node c : children) c.collectNotesInto(out);
    }

    public int countInteresting() {
        int n = interesting() ? 1 : 0;
        for (Node c : children) n += c.countInteresting();
        return n;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", index); m.put("path", path); m.put("cls", cls); m.put("id", id);
        m.put("text", text); m.put("desc", desc);
        m.put("clickable", clickable); m.put("editable", editable); m.put("scrollable", scrollable);
        m.put("enabled", enabled); m.put("checked", checked); m.put("visible", visible);
        List<Object> b = new ArrayList<>();
        for (int v : bounds) b.add(v);
        m.put("bounds", b);
        if (!note.isEmpty()) m.put("note", note);
        if (window != 0) m.put("window", window);
        List<Object> kids = new ArrayList<>();
        for (Node c : children) kids.add(c.toJson());
        m.put("children", kids);
        return m;
    }

    public static Node fromJson(Map<String, Object> m) {
        Node n = new Node();
        n.index = Json.integer(m, "index", -1);
        n.path = Json.str(m, "path", "");
        n.cls = Json.str(m, "cls", "");
        n.id = Json.str(m, "id", "");
        n.text = Json.str(m, "text", "");
        n.desc = Json.str(m, "desc", "");
        n.clickable = Json.bool(m, "clickable", false);
        n.editable = Json.bool(m, "editable", false);
        n.scrollable = Json.bool(m, "scrollable", false);
        n.enabled = Json.bool(m, "enabled", true);
        n.checked = Json.bool(m, "checked", false);
        n.visible = Json.bool(m, "visible", true);
        n.note = Json.str(m, "note", "");
        n.window = Json.integer(m, "window", 0);
        Object b = m.get("bounds");
        if (b instanceof List) {
            List<?> bl = (List<?>) b;
            for (int i = 0; i < Math.min(4, bl.size()); i++)
                if (bl.get(i) instanceof Number) n.bounds[i] = ((Number) bl.get(i)).intValue();
        }
        Object kids = m.get("children");
        if (kids instanceof List) {
            for (Object k : (List<?>) kids) if (k instanceof Map) n.children.add(fromJson(Json.castMap(k)));
        }
        return n;
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ').trim();
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
