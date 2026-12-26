package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.List;

/** 极简 Markdown 解析（纯 Java）：标题/段落/列表/代码块/表格/引用，UI 层渲染。 */
public final class Markdown {
    private Markdown() {}

    public static final class Block {
        public String type; // h1 h2 h3 p li code table quote
        public String text = "";
        public String lang = "";
        Block(String t, String x) { type = t; text = x; }
    }

    public static List<Block> parse(String md) {
        List<Block> out = new ArrayList<>();
        if (md == null) return out;
        String[] lines = md.replace("\r\n", "\n").split("\n", -1);
        StringBuilder para = new StringBuilder();
        boolean inCode = false; StringBuilder code = new StringBuilder(); String lang = "";
        List<String> table = new ArrayList<>();
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("```")) {
                if (inCode) { Block b = new Block("code", code.toString().replaceAll("\n$", "")); b.lang = lang; out.add(b); code.setLength(0); inCode = false; }
                else { flushPara(out, para); flushTable(out, table); inCode = true; lang = t.substring(3).trim(); }
                continue;
            }
            if (inCode) { code.append(line).append('\n'); continue; }
            if (t.startsWith("|") && t.endsWith("|") && t.length() > 2) { flushPara(out, para); table.add(t); continue; }
            flushTable(out, table);
            if (t.isEmpty()) { flushPara(out, para); continue; }
            if (t.startsWith("### ")) { flushPara(out, para); out.add(new Block("h3", t.substring(4))); }
            else if (t.startsWith("## ")) { flushPara(out, para); out.add(new Block("h2", t.substring(3))); }
            else if (t.startsWith("# ")) { flushPara(out, para); out.add(new Block("h1", t.substring(2))); }
            else if (t.startsWith("- ") || t.startsWith("* ") || t.matches("^\\d+[.、)]\\s.*")) {
                flushPara(out, para);
                out.add(new Block("li", t.replaceFirst("^(-|\\*|\\d+[.、)])\\s*", "")));
            }
            else if (t.startsWith("> ")) { flushPara(out, para); out.add(new Block("quote", t.substring(2))); }
            else { if (para.length() > 0) para.append('\n'); para.append(line); }
        }
        if (inCode) { Block b = new Block("code", code.toString().replaceAll("\n$", "")); b.lang = lang; out.add(b); }
        flushPara(out, para); flushTable(out, table);
        return out;
    }

    private static void flushPara(List<Block> out, StringBuilder para) {
        if (para.length() > 0) { out.add(new Block("p", para.toString().trim())); para.setLength(0); }
    }
    private static void flushTable(List<Block> out, List<String> table) {
        if (table.isEmpty()) return;
        List<String> rows = new ArrayList<>();
        for (String r : table) {
            if (r.replaceAll("[|:\\-\\s]", "").isEmpty()) continue; // 分隔行
            rows.add(r);
        }
        if (!rows.isEmpty()) out.add(new Block("table", String.join("\n", rows)));
        table.clear();
    }

    /** 表格行拆单元格。 */
    public static List<String> tableCells(String row) {
        List<String> cells = new ArrayList<>();
        String r = row.trim();
        if (r.startsWith("|")) r = r.substring(1);
        if (r.endsWith("|")) r = r.substring(0, r.length() - 1);
        for (String c : r.split("\\|", -1)) cells.add(c.trim());
        return cells;
    }

    /** 去掉行内标记 **bold** `code` [text](url) 供纯文本展示；UI 层另做富文本。 */
    public static String stripInline(String s) {
        if (s == null) return "";
        return s.replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1");
    }
}
