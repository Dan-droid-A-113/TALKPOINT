package com.talkpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The remote controls Talkpoint knows, read from remotes.txt. Plain Java. [feature: tv and fan remote] */
final class Remotes {

    static final class Remote {
        final String kind, id, names;                    // tv or fan; never changes; the brands that use it
        private final String protocol, address;
        private final Map<String, String> keys = new LinkedHashMap<>();
        Remote(String kind, String id, String names, String protocol, String address) { this.kind = kind; this.id = id; this.names = names; this.protocol = protocol; this.address = address; }
        boolean has(String key) { return keys.containsKey(key); }
        /** The first of these buttons that it has, or null. */
        String first(String... key) { for (String k : key) if (has(k)) return k; return null; }
        Infrared.Signal signal(String key, boolean toggle) {
            String c = keys.get(key);
            if (c == null) return null;
            String[] p = c.split(":");
            return p.length == 3 ? Infrared.of(p[0], p[1], p[2], toggle) : Infrared.of(protocol, address, c, toggle);
        }
        /** The highest speed of a fan, or 0 when it only has one button for all of them. */
        int speeds() { int n = 0; while (has(String.valueOf(n + 1))) n++; return n; }
        /** The first brand, for telling somebody what's being tried. */
        String name() { return names.split(",")[0].trim(); }
        List<String> buttons() { return new ArrayList<>(keys.keySet()); }
        String code(String key) { String c = keys.get(key); return c == null ? null : c.contains(":") ? c.replace(':', ' ') : protocol + " " + address + " " + c; }
    }

    private final List<Remote> all = new ArrayList<>();

    static Remotes read(String text) {
        Remotes r = new Remotes();
        for (String l : text.split("\n")) {
            if (l.trim().isEmpty() || l.startsWith("#")) continue;
            String[] p = l.trim().split(";");
            String[] head = p[3].split(" ");
            Remote one = new Remote(p[0], p[1], p[2], head[0], head[1]);
            for (String k : p[4].split(",")) { int i = k.indexOf('='); one.keys.put(k.substring(0, i), k.substring(i + 1)); }
            r.all.add(one);
        }
        return r;
    }

    Remote byId(String id) { for (Remote r : all) if (r.id.equals(id)) return r; return null; }

    /** In the order they're worth trying: that brand's own ones first, then all the others. brand may be "". */
    List<Remote> order(String kind, String brand) {
        List<Remote> out = new ArrayList<>(), rest = new ArrayList<>();
        String b = plain(brand);
        for (Remote r : all) if (r.kind.equals(kind)) (b.length() > 1 && named(r, b) ? out : rest).add(r);
        out.addAll(rest);
        return out;
    }

    /**
     * The same, but of TVs that hear the same volume button only the first one, because the volume is what pairing tries. Those whose
     * volume button switches some other TV off come last: once it's off, that TV couldn't answer its own remote any more.
     */
    List<Remote> tries(String kind, String brand) {
        List<Remote> out = new ArrayList<>(), last = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>(), off = new java.util.HashSet<>();
        for (Remote r : all) for (String k : new String[] {"power", "off"}) if (r.kind.equals(kind) && r.has(k)) off.add(r.code(k));
        for (Remote r : order(kind, brand)) if (seen.add(r.code(test(r)))) (kind.equals("tv") && off.contains(r.code(test(r))) ? last : out).add(r);
        out.addAll(last);
        return out;
    }

    /** The button that shows whether a remote is the right one: a TV's volume, a fan's power. */
    static String test(Remote r) { return r.kind.equals("tv") ? "volup" : r.first("power", "off", "on"); }

    /** The other remotes with the same volume button. They differ in how the TV is switched on and off. */
    List<Remote> twins(Remote of) { List<Remote> out = new ArrayList<>(); for (Remote r : all) if (r != of && r.kind.equals(of.kind) && r.has("power") && r.code(test(r)).equals(of.code(test(of))) && !r.code("power").equals(of.code("power"))) out.add(r); return out; }

    /** Whether some remote of that kind is made for that brand. */
    boolean knows(String kind, String brand) { String b = plain(brand); for (Remote r : all) if (r.kind.equals(kind) && b.length() > 1 && named(r, b)) return true; return false; }

    private static boolean named(Remote r, String b) { for (String n : r.names.split(",")) { String x = plain(n); if (x.equals(b) || x.length() > 3 && b.length() > 3 && (b.startsWith(x) || x.startsWith(b))) return true; } return false; }

    /** "One Plus" and "OnePlus" are the same. The other names are what the recognizer makes of them. */
    static String plain(String brand) {
        String b = brand.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        switch (b) {
            case "sam": case "samsungs": case "samson": case "samsun": return "samsung";
            case "elg": case "l": case "algae": case "lgs": return "lg";
            case "me": case "my": case "xiaomi": case "shaomi": case "redmi": case "mi": case "mitv": case "showme": case "xiomi": case "zaomi": return "xiaomi";
            case "tc": case "tcl": case "tcs": case "pcl": return "tcl";
            case "ifalcon": case "ffalcon": case "ifalkon": case "falcon": return "iffalcon";
            case "philip": case "phillips": case "philps": return "philips";
            case "highsense": case "hisence": case "hysense": return "hisense";
            case "hire": case "higher": case "hayer": return "haier";
            case "atombug": case "atomburg": case "atomic": case "atomberg": case "autumnberg": case "atombergs": case "atomberk": return "atomberg";
            case "super": case "superfan": return "superfan";
            case "oriental": case "orient": case "orients": return "orient";
            default: return b;
        }
    }

    int size(String kind) { int n = 0; for (Remote r : all) if (r.kind.equals(kind)) n++; return n; }
    List<Remote> all() { return all; }
}
