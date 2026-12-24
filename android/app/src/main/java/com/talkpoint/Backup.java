package com.talkpoint;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Settings, timetable, notes, shortcuts and learned names as one text file. Each line is
 * store, name, type and value. Plain Java, so it can be tested on a computer.
 */
final class Backup {

    static final String HEAD = "talkpoint-backup 1";

    private Backup() {}

    static String write(Map<String, Map<String, ?>> stores) {
        StringBuilder b = new StringBuilder(HEAD).append('\n');
        for (Map.Entry<String, Map<String, ?>> s : stores.entrySet()) for (Map.Entry<String, ?> e : new TreeMap<String, Object>(s.getValue()).entrySet()) {
            Object v = e.getValue();
            String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l" : v instanceof Float ? "f" : v instanceof String ? "s" : null;
            if (type != null) b.append(s.getKey()).append('\t').append(esc(e.getKey())).append('\t').append(type).append('\t').append(esc(String.valueOf(v))).append('\n');
        }
        return b.append("end\n").toString();
    }

    /** Throws IllegalArgumentException, with words for the person, when this isn't a whole backup. */
    static Map<String, Map<String, Object>> read(String text) {
        String[] lines = text.replace("\r", "").split("\n");
        if (lines.length == 0 || !lines[0].replace("\uFEFF", "").trim().equals(HEAD)) throw new IllegalArgumentException("That isn't a Talkpoint backup");
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        boolean whole = false;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty()) continue;
            if (lines[i].equals("end")) { whole = true; break; }
            String[] w = lines[i].split("\t", -1);
            if (w.length != 4) throw new IllegalArgumentException("That backup is damaged");
            Object v;
            try {
                switch (w[2]) {
                    case "b": v = Boolean.parseBoolean(w[3]); break;
                    case "i": v = Integer.parseInt(w[3]); break;
                    case "l": v = Long.parseLong(w[3]); break;
                    case "f": v = Float.parseFloat(w[3]); break;
                    case "s": v = un(w[3]); break;
                    default: throw new IllegalArgumentException("That backup is damaged");
                }
            } catch (NumberFormatException e) { throw new IllegalArgumentException("That backup is damaged"); }
            out.computeIfAbsent(w[0], k -> new LinkedHashMap<>()).put(un(w[1]), v);
        }
        if (!whole) throw new IllegalArgumentException("That backup is cut off. Part of it is missing");
        return out;
    }

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r"); }

    private static String un(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 == s.length()) { b.append(c); continue; }
            char n = s.charAt(++i);
            b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n == 'r' ? '\r' : n);
        }
        return b.toString();
    }
}
