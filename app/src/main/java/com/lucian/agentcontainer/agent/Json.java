package com.lucian.agentcontainer.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 极简 JSON 解析/写出（纯 Java，无第三方依赖，JVM 可测）。值类型：Map/List/String/Double/Boolean/null。 */
public final class Json {
    private Json() {}

    public static Object parse(String s) {
        if (s == null) throw new IllegalArgumentException("null json");
        Parser p = new Parser(s.trim());
        Object v = p.value();
        p.ws();
        if (!p.end()) throw new IllegalArgumentException("trailing chars at " + p.pos);
        return v;
    }

    /** 容错提取：从模型输出里找第一个平衡的 {...} 对象（容忍 markdown 代码块与前后废话）。 */
    public static Map<String, Object> extractObject(String s) {
        if (s == null) throw new IllegalArgumentException("empty model output");
        int start = s.indexOf('{');
        if (start < 0) throw new IllegalArgumentException("no JSON object in model output");
        int depth = 0; boolean inStr = false; boolean esc = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) {
                    Object v = parse(s.substring(start, i + 1));
                    if (v instanceof Map) return castMap(v);
                    throw new IllegalArgumentException("JSON is not an object");
                }
            }
        }
        throw new IllegalArgumentException("unbalanced JSON object");
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> castMap(Object v) { return (Map<String, Object>) v; }

    public static String str(Map<String, Object> m, String k, String def) {
        Object v = m == null ? null : m.get(k);
        return v == null ? def : String.valueOf(v);
    }
    public static int integer(Map<String, Object> m, String k, int def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v != null) { try { return Integer.parseInt(String.valueOf(v).trim()); } catch (Exception ignored) {} }
        return def;
    }
    public static double dbl(Map<String, Object> m, String k, double def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v != null) { try { return Double.parseDouble(String.valueOf(v).trim()); } catch (Exception ignored) {} }
        return def;
    }
    public static boolean bool(Map<String, Object> m, String k, boolean def) {
        Object v = m == null ? null : m.get(k);
        if (v instanceof Boolean) return (Boolean) v;
        if (v != null) return Boolean.parseBoolean(String.valueOf(v));
        return def;
    }

    public static String write(Object v) {
        StringBuilder sb = new StringBuilder();
        writeInto(sb, v);
        return sb.toString();
    }

    private static void writeInto(StringBuilder sb, Object v) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof String) { quote(sb, (String) v); return; }
        if (v instanceof Boolean || v instanceof Number) { sb.append(v); return; }
        if (v instanceof Map) {
            sb.append('{'); boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) sb.append(','); first = false;
                quote(sb, String.valueOf(e.getKey())); sb.append(':'); writeInto(sb, e.getValue());
            }
            sb.append('}'); return;
        }
        if (v instanceof Iterable) {
            sb.append('['); boolean first = true;
            for (Object o : (Iterable<?>) v) { if (!first) sb.append(','); first = false; writeInto(sb, o); }
            sb.append(']'); return;
        }
        quote(sb, String.valueOf(v));
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    private static final class Parser {
        private final String s; private int pos;
        Parser(String s) { this.s = s; }
        boolean end() { return pos >= s.length(); }
        void ws() { while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++; }
        private char peek() { ws(); if (end()) throw new IllegalArgumentException("unexpected end"); return s.charAt(pos); }
        Object value() {
            char c = peek();
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            return number();
        }
        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            pos++; // {
            if (peek() == '}') { pos++; return m; }
            while (true) {
                String k = string();
                if (peek() != ':') throw new IllegalArgumentException("expected : at " + pos);
                pos++;
                m.put(k, value());
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == '}') { pos++; return m; }
                throw new IllegalArgumentException("expected , or } at " + pos);
            }
        }
        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            pos++; // [
            if (peek() == ']') { pos++; return l; }
            while (true) {
                l.add(value());
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == ']') { pos++; return l; }
                throw new IllegalArgumentException("expected , or ] at " + pos);
            }
        }
        private String string() {
            if (peek() != '"') throw new IllegalArgumentException("expected string at " + pos);
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16)); pos += 4; break;
                        default: throw new IllegalArgumentException("bad escape \\" + e);
                    }
                } else sb.append(c);
            }
            throw new IllegalArgumentException("unterminated string");
        }
        private Double number() {
            int start = pos;
            while (pos < s.length() && "-+0123456789.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos) throw new IllegalArgumentException("bad value at " + pos);
            return Double.parseDouble(s.substring(start, pos));
        }
    }
}
