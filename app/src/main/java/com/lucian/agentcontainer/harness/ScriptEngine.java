package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 受限脚本引擎（纯 Java，JVM 可测）：沙盒表达式/小脚本，不是 shell。
 * 支持：数字/字符串/布尔、算术与比较、变量赋值（; 或换行分隔）、
 * 函数 len/upper/lower/abs/sqrt/min/max/round/str/num/contains/replace、print 输出。
 * 无文件/网络/系统访问，步数与长度上限防死循环（无循环语句，天然有界）。
 */
public final class ScriptEngine {
    private ScriptEngine() {}

    public static String run(String code) {
        if (code == null || code.trim().isEmpty()) return "（空脚本）";
        if (code.length() > 20000) throw new IllegalArgumentException("脚本过长（上限 20000 字符）");
        Parser p = new Parser(code);
        StringBuilder out = new StringBuilder();
        Object last = null;
        int stmts = 0;
        while (true) {
            p.skipSep();
            if (p.end()) break;
            if (++stmts > 500) throw new IllegalArgumentException("语句过多（上限 500）");
            last = p.statement(out);
        }
        if (out.length() > 0) {
            if (last != null && !out.toString().endsWith(stringify(last) + "\n")) out.append(stringify(last));
            return out.toString().trim();
        }
        return last == null ? "（无输出）" : stringify(last);
    }

    public static String stringify(Object v) {
        if (v == null) return "null";
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return String.valueOf(v);
    }

    private static final class Parser {
        private final String s; private int pos;
        private final Map<String, Object> vars = new LinkedHashMap<>();
        Parser(String s) { this.s = s; }
        boolean end() { return pos >= s.length(); }
        void skipSep() { while (pos < s.length() && (Character.isWhitespace(s.charAt(pos)) || s.charAt(pos) == ';')) pos++; }
        private void ws() { while (pos < s.length() && (s.charAt(pos) == ' ' || s.charAt(pos) == '\t')) pos++; }
        private boolean eat(String t) { ws(); if (s.startsWith(t, pos)) { pos += t.length(); return true; } return false; }
        private void expect(String t) { if (!eat(t)) throw new IllegalArgumentException("期望 " + t + "（位置 " + pos + "）"); }

        Object statement(StringBuilder out) {
            ws();
            int save = pos;
            String ident = identOrNull();
            if (ident != null) {
                ws();
                if (pos < s.length() && s.charAt(pos) == '=' && !s.startsWith("==", pos)) {
                    pos++;
                    Object v = expr(out);
                    vars.put(ident, v);
                    return v;
                }
                pos = save;
            }
            return expr(out);
        }

        private String identOrNull() {
            ws();
            if (pos >= s.length() || !(Character.isLetter(s.charAt(pos)) || s.charAt(pos) == '_')) return null;
            int st = pos;
            while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) pos++;
            return s.substring(st, pos);
        }

        Object expr(StringBuilder out) { return or(out); }
        private Object or(StringBuilder out) {
            Object v = and(out);
            while (eat("||")) { Object r = and(out); v = truthy(v) || truthy(r); }
            return v;
        }
        private Object and(StringBuilder out) {
            Object v = cmp(out);
            while (eat("&&")) { Object r = cmp(out); v = truthy(v) && truthy(r); }
            return v;
        }
        private Object cmp(StringBuilder out) {
            Object v = add(out);
            while (true) {
                if (eat("==")) v = eq(v, add(out));
                else if (eat("!=")) v = !eq(v, add(out));
                else if (eat(">=")) v = num(v) >= num(add(out));
                else if (eat("<=")) v = num(v) <= num(add(out));
                else if (eat(">")) v = num(v) > num(add(out));
                else if (eat("<")) v = num(v) < num(add(out));
                else return v;
            }
        }
        private Object add(StringBuilder out) {
            Object v = mul(out);
            while (true) {
                if (eat("+")) { Object r = mul(out); v = (v instanceof String || r instanceof String) ? stringify(v) + stringify(r) : num(v) + num(r); }
                else if (eat("-")) v = num(v) - num(mul(out));
                else return v;
            }
        }
        private Object mul(StringBuilder out) {
            Object v = unary(out);
            while (true) {
                if (eat("*")) v = num(v) * num(unary(out));
                else if (eat("/")) { double d = num(unary(out)); if (d == 0) throw new IllegalArgumentException("除以零"); v = num(v) / d; }
                else if (eat("%")) { double d = num(unary(out)); if (d == 0) throw new IllegalArgumentException("除以零"); v = num(v) % d; }
                else return v;
            }
        }
        private Object unary(StringBuilder out) {
            if (eat("-")) return -num(unary(out));
            if (eat("!")) return !truthy(unary(out));
            return atom(out);
        }
        private Object atom(StringBuilder out) {
            ws();
            if (end()) throw new IllegalArgumentException("表达式不完整");
            char c = s.charAt(pos);
            if (c == '(') { pos++; Object v = expr(out); expect(")"); return v; }
            if (c == '"' || c == '\'') return stringLit(c);
            if (Character.isDigit(c) || c == '.') return numberLit();
            String id = identOrNull();
            if (id == null) throw new IllegalArgumentException("无法解析（位置 " + pos + "）");
            if (id.equals("true")) return Boolean.TRUE;
            if (id.equals("false")) return Boolean.FALSE;
            if (id.equals("null")) return null;
            ws();
            if (pos < s.length() && s.charAt(pos) == '(') {
                pos++;
                List<Object> args = new ArrayList<>();
                ws();
                if (!(pos < s.length() && s.charAt(pos) == ')')) {
                    while (true) { args.add(expr(out)); if (!eat(",")) break; }
                }
                expect(")");
                return call(id, args, out);
            }
            if (!vars.containsKey(id)) throw new IllegalArgumentException("未定义变量：" + id);
            return vars.get(id);
        }
        private Object call(String fn, List<Object> a, StringBuilder out) {
            switch (fn) {
                case "print": {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < a.size(); i++) { if (i > 0) sb.append(' '); sb.append(stringify(a.get(i))); }
                    out.append(sb).append('\n');
                    return sb.toString();
                }
                case "len": need(fn, a, 1); return (double) stringify(a.get(0)).length();
                case "upper": need(fn, a, 1); return stringify(a.get(0)).toUpperCase();
                case "lower": need(fn, a, 1); return stringify(a.get(0)).toLowerCase();
                case "abs": need(fn, a, 1); return Math.abs(num(a.get(0)));
                case "sqrt": need(fn, a, 1); return Math.sqrt(num(a.get(0)));
                case "round": need(fn, a, 1); return (double) Math.round(num(a.get(0)));
                case "min": { double m = Double.POSITIVE_INFINITY; for (Object o : a) m = Math.min(m, num(o)); return m; }
                case "max": { double m = Double.NEGATIVE_INFINITY; for (Object o : a) m = Math.max(m, num(o)); return m; }
                case "str": need(fn, a, 1); return stringify(a.get(0));
                case "num": need(fn, a, 1); return num(a.get(0));
                case "contains": need(fn, a, 2); return stringify(a.get(0)).contains(stringify(a.get(1)));
                case "replace": need(fn, a, 3); return stringify(a.get(0)).replace(stringify(a.get(1)), stringify(a.get(2)));
                default: throw new IllegalArgumentException("未知函数：" + fn + "（受限沙盒仅支持 len/upper/lower/abs/sqrt/min/max/round/str/num/contains/replace/print）");
            }
        }
        private void need(String fn, List<Object> a, int n) {
            if (a.size() != n) throw new IllegalArgumentException(fn + " 需要 " + n + " 个参数");
        }
        private String stringLit(char q) {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == q) return sb.toString();
                if (c == '\\' && pos < s.length()) {
                    char e = s.charAt(pos++);
                    sb.append(e == 'n' ? '\n' : e == 't' ? '\t' : e);
                } else sb.append(c);
            }
            throw new IllegalArgumentException("字符串未闭合");
        }
        private Double numberLit() {
            int st = pos;
            while (pos < s.length() && "0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            return Double.parseDouble(s.substring(st, pos));
        }
        private boolean truthy(Object v) {
            if (v == null) return false;
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).doubleValue() != 0;
            return !String.valueOf(v).isEmpty();
        }
        private boolean eq(Object a, Object b) {
            if (a instanceof Number && b instanceof Number) return num(a) == num(b);
            return String.valueOf(a).equals(String.valueOf(b));
        }
        private double num(Object v) {
            if (v instanceof Number) return ((Number) v).doubleValue();
            try { return Double.parseDouble(String.valueOf(v).trim()); }
            catch (Exception e) { throw new IllegalArgumentException("不是数字：" + v); }
        }
    }
}
