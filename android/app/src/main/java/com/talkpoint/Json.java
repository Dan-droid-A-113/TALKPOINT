package com.talkpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Just enough JSON to talk to a model: maps, lists, text, numbers, true, false and null. Plain Java. */
final class Json {

    /** So deep and no deeper: an answer that's nothing but thousands of brackets would end the app. And so many places are tried for a beginning. */
    private static final int DEEPEST = 60, TRIES = 200;

    private final String s;
    private int i, deep;

    private Json(String s) { this.s = s; }

    /** Throws IllegalArgumentException when it isn't JSON. */
    static Object read(String s) {
        Json j = new Json(s);
        Object v = j.value();
        j.space();
        if (j.i < s.length()) throw j.bad("more after the end");
        return v;
    }

    /** The first whole {…} in a text that may have other words around it, or null. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> firstObject(String text) {
        int tries = 0;
        for (int at = text.indexOf('{'); at >= 0 && tries++ < TRIES; at = text.indexOf('{', at + 1)) {
            Json j = new Json(text);
            j.i = at;
            try { Object v = j.value(); if (v instanceof Map) return (Map<String, Object>) v; } catch (IllegalArgumentException ignored) {}
        }
        return null;
    }

    /** One value deep inside: at(o, "choices", 0, "message", "content"). Null when any part of the way is missing. */
    static Object at(Object o, Object... way) {
        for (Object w : way) {
            if (o instanceof Map && w instanceof String) o = ((Map<?, ?>) o).get(w);
            else if (o instanceof List && w instanceof Integer && (Integer) w < ((List<?>) o).size()) o = ((List<?>) o).get((Integer) w);
            else return null;
        }
        return o;
    }

    static String text(Object o, Object... way) { Object v = at(o, way); return v == null ? "" : v instanceof Double && (Double) v == Math.rint((Double) v) ? String.valueOf(((Double) v).longValue()) : String.valueOf(v); }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k + 1 < kv.length; k += 2) m.put(String.valueOf(kv[k]), kv[k + 1]);
        return m;
    }

    static String write(Object v) { StringBuilder b = new StringBuilder(); write(v, b); return b.toString(); }

    private static void write(Object v, StringBuilder b) {
        if (v == null || v instanceof Boolean || v instanceof Integer || v instanceof Long) b.append(v);
        else if (v instanceof Number) { double d = ((Number) v).doubleValue(); if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d); else b.append(d); }
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) { if (!first) b.append(','); first = false; quote(String.valueOf(e.getKey()), b); b.append(':'); write(e.getValue(), b); }
            b.append('}');
        } else if (v instanceof Iterable) {
            b.append('[');
            boolean first = true;
            for (Object x : (Iterable<?>) v) { if (!first) b.append(','); first = false; write(x, b); }
            b.append(']');
        } else quote(String.valueOf(v), b);
    }

    private static void quote(String s, StringBuilder b) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 32 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    private IllegalArgumentException bad(String why) { return new IllegalArgumentException(why + " at " + i); }

    private void space() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }

    private Object value() {
        if (++deep > DEEPEST) throw bad("too deep");
        try { return inside(); } finally { deep--; }
    }

    private Object inside() {
        space();
        if (i >= s.length()) throw bad("nothing");
        char c = s.charAt(i);
        if (c == '{') {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            space();
            if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
            while (true) {
                space();
                String k = string();
                space();
                need(':');
                m.put(k, value());
                space();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                need('}');
                return m;
            }
        }
        if (c == '[') {
            i++;
            List<Object> l = new ArrayList<>();
            space();
            if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value());
                space();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                need(']');
                return l;
            }
        }
        if (c == '"') return string();
        for (String w : new String[] {"true", "false", "null"}) if (s.startsWith(w, i)) { i += w.length(); return w.equals("null") ? null : (Object) w.equals("true"); }
        int from = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        try { return Double.valueOf(s.substring(from, i)); } catch (NumberFormatException e) { i = from; throw bad("not a value"); }
    }

    private void need(char c) { if (i >= s.length() || s.charAt(i) != c) throw bad("no " + c); i++; }

    private String string() {
        need('"');
        StringBuilder b = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            if (i >= s.length()) break;
            char n = s.charAt(i++);
            switch (n) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    if (i + 4 > s.length()) throw bad("cut off");
                    try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); } catch (NumberFormatException e) { throw bad("bad letter"); }
                    i += 4;
                    break;
                default: b.append(n);
            }
        }
        throw bad("text without an end");
    }
}
