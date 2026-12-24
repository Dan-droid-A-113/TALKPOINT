package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the Needle model answers with, turned into steps Talkpoint knows. The names here are the ones it was trained with
 * (ai-training/make_needle_data.py) and the ones in assets/needle-tools.json.
 *
 * [feature: Needle] Plain Java, so it can be tested on a computer.
 */
final class NeedleCalls {

    static final class Call {
        final String name;
        final Map<String, Object> args;
        Call(String n, Map<String, Object> a) { name = n; args = a; }
        String get(String k) { return Json.text(args, k).trim(); }
        @Override public String toString() { return name + args; }
    }

    static final class Answer {
        final List<Call> calls = new ArrayList<>();
        double sure = 1;                 // how likely its least likely word was, 0 to 1
        boolean held;                    // the engine held these back, because it doesn't know which words stand for which switch
        String why = "", problem = "";
        @Override public String toString() { return calls + " sure " + Math.round(sure * 100) + "%" + (problem.isEmpty() ? "" : " (" + problem + ")"); }
    }

    /** Behind a sentence when what it wants to tap isn't in Android's list. The model was trained with exactly this mark. [feature: text reader] */
    static final String NOT_LISTED = " (not listed)";

    /** The words the text reader should look for, or null when the model decided that looking wouldn't help. */
    static String looksFor(Answer a) {
        if (a == null || !a.problem.isEmpty()) return null;
        for (Call c : a.calls) if (c.name.equals("look_for") && !c.get("words").isEmpty()) return c.get("words");
        return null;
    }

    private NeedleCalls() {}

    @SuppressWarnings("unchecked")
    static Answer read(String json) {
        Answer a = new Answer();
        Map<String, Object> o = Json.firstObject(json);
        if (o == null) { a.problem = "no answer"; return a; }
        if (!"true".equals(Json.text(o, "success"))) a.problem = Json.text(o, "error").isEmpty() ? "it failed" : Json.text(o, "error");
        a.why = Json.text(o, "reasoning");
        Object c = Json.at(o, "confidence");
        if (c instanceof Number) a.sure = ((Number) c).doubleValue();
        list(Json.at(o, "function_calls"), a.calls);
        if (a.calls.isEmpty() && onlyAnotherWord(Json.at(o, "validation"))) { list(Json.at(o, "suppressed_calls"), a.calls); a.held = !a.calls.isEmpty(); }
        return a;
    }

    /** The answer to this sentence, with small slips put right. */
    static Answer read(String json, String said) {
        Answer a = read(json);
        try {
            complete(a, said);
            mend(a.calls, said);
        } catch (RuntimeException e) { a.calls.clear(); a.problem = "an answer I couldn't read"; }
        return a;
    }

    /**
     * The engine ends an answer where a step comes for the second time, so "forward the last message of A to X, then write
     * down the last one of B" stopped in B's chat. And of two switches it sometimes keeps one. The model itself wrote the
     * whole plan down before that, so what's missing comes from there.
     */
    private static void complete(Answer a, String said) {
        if (a.held || a.calls.isEmpty()) return;
        List<Call> l = line(a.why);
        for (int i = 1; i < l.size(); i++) if (l.get(i).toString().equals(l.get(i - 1).toString())) l.remove(i--);
        int at = 0;
        for (Call c : l) if (at < a.calls.size() && a.calls.get(at).name.equals(c.name)) at++;
        if (at < a.calls.size()) return;                              // it says something else, not something more
        if (l.size() == a.calls.size()) {
            for (int i = 0; i < l.size(); i++) if (l.get(i).name.matches("switch|settings") && l.get(i).args.size() == a.calls.get(i).args.size()) a.calls.set(i, l.get(i));
            return;
        }
        List<Call> all = new ArrayList<>();
        for (Call c : l) all.add(new Call(c.name, new java.util.LinkedHashMap<>(c.args)));
        mend(all, said);
        if (madeUp(all, said) != null) return;
        a.calls.clear();
        a.calls.addAll(l);
    }

    // ---- the line it writes before its answer ----

    /** What stands before "->" in that line, for each action, in this order. The first letter tells how it's written: ' in quotes, - plain. */
    private static final String[][] LINE = {{"open_app", "'app"}, {"look_in_chat", "'chat"}, {"forward_to", "'name"}, {"message", "'name", "'text"}, {"note", "'text"}, {"search", "'words", "'app"}, {"tap", "'label"}, {"look_for", "'words"},
            {"type", "'text"}, {"timer", "'length"}, {"alarm", "'time"}, {"scroll", "-way"}, {"press", "-button"}, {"settings", "-page"}, {"brightness", "-percent"}, {"volume", "-percent"}, {"switch", "-what", "-to"}, {"call", "'name", "-with"}};

    /** That line ("'Unofficial' -> look_in_chat; newest -> pick_last_message") as actions, or an empty list when it isn't understood. */
    static List<Call> line(String why) {
        List<Call> out = new ArrayList<>();
        for (String part : why.split(";\\s+")) {
            String x = part.trim();
            if (x.isEmpty()) continue;
            int at = x.lastIndexOf("->");
            String name = x.substring(at < 0 ? 0 : at + 2).trim(), left = at < 0 ? "" : x.substring(0, at).trim();
            Map<String, Object> a = new java.util.LinkedHashMap<>();
            if (name.matches("pick_last_message|read_aloud|photo|read_picture") || name.equals("note") && left.equals("keep it")) { out.add(new Call(name, a)); continue; }
            String[] keys = null;
            for (String[] l : LINE) if (l[0].equals(name)) keys = l;
            if (keys == null || left.isEmpty()) return new ArrayList<>();
            boolean two = keys.length == 3;
            String first = left, second = "";
            if (two && keys[2].charAt(0) == '\'') {                                    // 'words' 'app', or only 'words'
                int cut = name.equals("message") ? left.indexOf("' '") : left.lastIndexOf("' '");
                if (cut > 0) { first = left.substring(0, cut + 1); second = left.substring(cut + 2); }
            } else if (two) {                                                          // silent mode off, 'harsh' whatsapp
                int cut = keys[1].charAt(0) == '\'' ? left.lastIndexOf("' ") : left.lastIndexOf(' ');
                if (cut > 0) { first = left.substring(0, keys[1].charAt(0) == '\'' ? cut + 1 : cut); second = left.substring(cut + (keys[1].charAt(0) == '\'' ? 2 : 1)); }
            }
            first = bare(first); second = bare(second);
            if (first.isEmpty()) return new ArrayList<>();
            if (keys[1].endsWith("percent")) { if (!first.matches("\\d{1,3}")) return new ArrayList<>(); a.put("percent", Double.valueOf(first)); }
            else a.put(keys[1].substring(1), first);
            if (two && !second.isEmpty()) a.put(keys[2].substring(1), second);
            if (name.matches("switch|settings")) {                                     // "dnd" is do not disturb
                String key = name.equals("switch") ? "what" : "page", v = Json.text(a, key).toLowerCase(Locale.ROOT), is = null;
                for (String k : name.equals("switch") ? SWITCHES : PAGES) if (k.equals(v)) is = k;
                if (is == null) for (String k : name.equals("switch") ? SWITCHES : PAGES) if (is == null && stands(k, " " + Fuzzy.normalize(v) + " ")) is = k;
                if (is == null) return new ArrayList<>();
                a.put(key, is);
            }
            out.add(new Call(name, a));
        }
        return out;
    }

    private static String bare(String x) {
        x = x.trim();
        return x.length() > 1 && x.startsWith("'") && x.endsWith("'") ? x.substring(1, x.length() - 1).trim() : x;
    }

    @SuppressWarnings("unchecked")
    private static void list(Object l, List<Call> to) {
        if (l instanceof List) for (Object x : (List<Object>) l) {
            Object args = Json.at(x, "arguments");
            to.add(new Call(Json.text(x, "name"), args instanceof Map ? (Map<String, Object>) args : new java.util.LinkedHashMap<>()));
        }
    }

    /**
     * The engine holds an answer back when a word from a fixed list wasn't said as it's written there: "torch" for "flash
     * light", "sound" for "audio settings". But that's just what the model was trained to do, and {@link #madeUp} knows
     * which words stand for which. For any other reason (a "don't", an invented number) it stays held back.
     */
    private static boolean onlyAnotherWord(Object v) {
        if (!(v instanceof Map) || "true".equals(Json.text(v, "negation"))) return false;
        Object u = Json.at(v, "ungrounded"), r = Json.at(v, "rules");
        if (u instanceof List && !((List<?>) u).isEmpty()) return false;
        if (r instanceof List) for (Object x : (List<?>) r) if (!String.valueOf(x).matches("guessed enum|title case")) return false;
        return true;
    }

    /** The whole answer as a plan. */
    static Script script(List<Call> calls) {
        Script s = new Script();
        for (Call c : calls) {
            Script.Step x = step(c);
            if (x == null) { s.steps.clear(); s.no = "I couldn't make a plan for that"; return s; }
            s.steps.add(x);
        }
        // It sometimes opens the app it then searches in. The search does that by itself.
        for (int i = 0; i + 1 < s.steps.size(); i++) {
            Script.Step a = s.steps.get(i), b = s.steps.get(i + 1);
            if (a.kind == Script.Kind.OPEN_APP && b.kind == Script.Kind.SEARCH && (b.b.isEmpty() || Fuzzy.normalize(b.b).equals(Fuzzy.normalize(a.a)))) { s.steps.set(i + 1, new Script.Step(Script.Kind.SEARCH, b.a, a.a)); s.steps.remove(i); }
        }
        if (s.steps.isEmpty()) s.no = "That isn't something I can do";
        return s;
    }

    private static Script.Step step(Call c) {
        switch (c.name) {
            case "open_app": return new Script.Step(Script.Kind.OPEN_APP, c.get("app"));
            case "look_in_chat": return new Script.Step(Script.Kind.OPEN_CHAT, c.get("chat"));
            case "pick_last_message": return new Script.Step(Script.Kind.TAKE_LAST);
            case "forward_to": return new Script.Step(Script.Kind.FORWARD, c.get("name"));
            case "message": return new Script.Step(Script.Kind.MESSAGE, c.get("name"), c.get("text"));
            case "note": return new Script.Step(Script.Kind.NOTE, c.get("text").isEmpty() ? Script.IT : c.get("text"));
            case "read_aloud": return new Script.Step(Script.Kind.SAY);
            case "search": return new Script.Step(Script.Kind.SEARCH, c.get("words"), c.get("app"));
            case "tap": return new Script.Step(Script.Kind.TAP, c.get("label"));
            case "look_for": return new Script.Step(Script.Kind.TAP, c.get("words"));
            case "type": return new Script.Step(Script.Kind.TYPE, c.get("text"));
            case "scroll": return new Script.Step(Script.Kind.SCROLL, c.get("way"));
            case "press": return c.get("button").equals("back") ? new Script.Step(Script.Kind.BACK) : c.get("button").equals("home") ? new Script.Step(Script.Kind.HOME) : new Script.Step(Script.Kind.DO, "recent apps");
            default: { String d = sentence(c); return d.isEmpty() ? null : new Script.Step(Script.Kind.DO, d); }
        }
    }

    /** One action as a plain command that the rules understand. Empty when it needs a plan or makes no sense. */
    static String sentence(Call c) {
        String n;
        switch (c.name) {
            case "open_app": return c.get("app").isEmpty() ? "" : "open " + c.get("app");
            case "look_in_chat": return c.get("chat").isEmpty() ? "" : "open chat with " + c.get("chat");
            case "message": return c.get("name").isEmpty() || c.get("text").isEmpty() ? "" : "text " + c.get("name") + " " + c.get("text");
            case "note": return c.get("text").isEmpty() ? "" : "take a note " + c.get("text");
            case "search": return c.get("words").isEmpty() ? "" : "search for " + c.get("words") + (c.get("app").isEmpty() ? "" : " on " + c.get("app"));
            case "tap": return c.get("label").isEmpty() ? "" : "tap " + c.get("label");
            case "type": return c.get("text").isEmpty() ? "" : "type " + c.get("text");
            case "scroll": return "scroll " + (c.get("way").equals("up") ? "up" : "down");
            case "press": return c.get("button").equals("back") ? "go back" : c.get("button").equals("home") ? "go home" : "recent apps";
            case "call": {
                if (c.get("name").isEmpty()) return "";
                String w = c.get("with");
                return (w.equals("video") ? "video call " : "call ") + c.get("name") + (w.equals("whatsapp") ? " on whatsapp" : "");
            }
            case "brightness": case "volume": n = c.get("percent"); return n.matches("\\d{1,3}") && Integer.parseInt(n) <= 100 ? c.name + " " + n + "%" : "";
            case "switch": {
                String w = c.get("what").toLowerCase(Locale.ROOT), to = c.get("to").equals("off") ? "off" : "on";
                if (w.equals("silent mode")) return to.equals("on") ? "silent mode" : "turn off silent mode";
                return "turn " + to + " " + (w.equals("torch") ? "the torch" : w);
            }
            case "settings": return "open " + c.get("page") + " settings";
            case "timer": return c.get("length").isEmpty() ? "" : "set a timer for " + c.get("length");
            case "alarm": return c.get("time").isEmpty() ? "" : "set an alarm for " + c.get("time");
            case "photo": return "take a photo";
            default: return "";
        }
    }

    // ---- small slips -----------------------------------------------------------------------------------------------

    /** The sentence the way it reads best for the model: it never met "followed by". */
    static String plain(String said) {
        return said.trim().replaceAll("(?i),?\\s+followed by\\s+", " then ").replaceAll("(?i)^(?:start|begin) (?:by|with) (?=(?:tap|open|typ|go|scroll|press|search))", "");
    }

    private static final java.util.regex.Pattern TAIL = java.util.regex.Pattern.compile("(?i)(?:\\s+(?:an? (?:line|text|message|msg|ping|note|heads up|call|ring|buzz|whatsapp|shout)|the (?:text|message)|on whatsapp|know|and then|then|and)|(?<=\\p{L})['’]s)$");
    private static final String POLITE = "(?:please|now|right now|right away|thanks|thank you|for me|okay|ok|quickly|immediately)(?: (?:please|now|thanks|thank you|for me))?",
            RING = ".* (?:call\\w*|phone|ring|dial\\w*|talk|speak|buzz|video|line) .*", PASS = ".* (?:forward\\w*|pass\\w*|send\\w*|share\\w*|give|relay|hand|get|gets|over|reach\\w*|tell|sent|have|see|needs?) .*",
            READ = ".* (?:read\\w*|tell|say|says|said|hear|what|what's|whats|updates?|catch|fill|loud|speak|listen|know|check|see|show|wrote|writing|new|news|latest) .*";

    private static final String OPENS = "(?: (?:please|can|could|would|will|you|hey|ok|okay|so|um|uh|just|now|go|ahead|and|i|want|to|quickly|kindly))* (?:open|open up|launch|start|start up|fire up|boot up|run|bring up|get me into|take me to|take me into|go to|go into|switch to|switch over to|jump to|hop on) .*",
            SEARCHES = ".* (?:search\\w*|find|look\\w*|google|hunt|dig|play|watch|results?|videos?|songs?|what|who|how|where|when|why|which|weather|news|near|for a|for an|on|about) .*";

    /**
     * It should copy names and words out of the sentence and mostly does. What goes wrong now and then is easy to put
     * right, because the sentence is there to look in: a name spelled a little differently ("zhouya" for "zoya"), a
     * message that stops too early, small words that aren't part of a name ("Rammu a line", "Janani's"), another switch
     * than the one that was said, a call where nobody said "call".
     */
    static void mend(List<Call> calls, String said) {
        String s = said == null ? "" : said.trim(), n = " " + Fuzzy.normalize(s) + " ";
        boolean picked = false;
        for (int i = 0; i < calls.size(); i++) {
            Call c = calls.get(i);
            if (c.name.equals("pick_last_message")) picked = true;
            String page = c.name.equals("open_app") ? pageOf(c.get("app")) : null;
            if (page != null) { Map<String, Object> m = new java.util.LinkedHashMap<>(); m.put("page", page); calls.set(i, new Call("settings", m)); continue; }
            if (c.name.equals("switch") || c.name.equals("settings")) { c = named(c, n); calls.set(i, c); if (!c.name.equals("open_app")) continue; }
            if (c.name.matches("press|scroll")) continue;
            // "Fire up the calculator thing": an app, not something to search for.
            if (c.name.equals("search") && c.get("app").isEmpty() && calls.size() == 1 && n.matches(OPENS) && !n.matches(SEARCHES)) {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("app", c.get("words"));
                calls.set(i, c = new Call("open_app", m));
            }
            // Without the mark it's a button like any other. With it, only the text reader can help.
            boolean unlisted = s.endsWith(NOT_LISTED.trim());
            if (c.name.equals("look_for") && !unlisted || c.name.equals("tap") && unlisted) {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put(unlisted ? "words" : "label", c.get(unlisted ? "label" : "words"));
                calls.set(i, c = new Call(unlisted ? "look_for" : "tap", m));
            }
            if (c.name.equals("tap") && i > 0 && calls.get(i - 1).name.equals("look_in_chat") && c.get("label").matches("(?i)(?:catch |fill |bring )?me (?:up|in)(?: on)?")) {      // "catch me up on the exam group"
                calls.set(i, new Call("pick_last_message", new java.util.LinkedHashMap<>()));
                calls.add(i + 1, new Call("read_aloud", new java.util.LinkedHashMap<>()));
                picked = true;
                continue;
            }
            if (c.name.equals("call") && picked && !n.matches(RING) && n.matches(PASS)) { c = new Call("forward_to", c.args); c.args.remove("with"); calls.set(i, c); }
            if (c.args.containsKey("with") && !c.get("with").equals("phone") && !n.contains(c.get("with"))) c.args.remove("with");
            for (Map.Entry<String, Object> e : c.args.entrySet()) {
                if (!(e.getValue() instanceof String) || e.getKey().equals("with")) continue;
                String v = ((String) e.getValue()).trim();
                if (e.getKey().matches("name|chat")) for (String b; !(b = TAIL.matcher(v).replaceFirst("")).equals(v) && !b.isEmpty(); ) v = b;
                if (c.name.equals("open_app")) v = v.replaceFirst("(?i)^(?:the|my) (?=\\S)", "").replaceFirst("(?i)(?<=\\S) (?:thing|thingy)$", "");
                if (c.name.equals("search") && e.getKey().equals("words") && v.matches("(?i).+ up") && n.contains(" look " + Fuzzy.normalize(v) + " ")) v = v.substring(0, v.length() - 3).trim();   // "look train times up on Google"
                if (c.name.equals("type")) v = v.replaceFirst("(?i)^(?:type|write|enter) (?=\\S)", "");
                e.setValue(asSaid(v, s, e.getKey().equals("name") || e.getKey().equals("chat")));
            }
            // "save it in notes": the note is what was picked up, not the word "notes".
            if (c.name.equals("note") && picked && c.get("text").matches("(?i)(?:in |to |into )?(?:my |the )?(?:notes?|it|that|this|them)")) c.args.remove("text");
            if (c.name.equals("message") && i == calls.size() - 1) c.args.put("text", toTheEnd(c.get("text"), c.get("name"), s));
        }
        if (calls.size() < 2) return;
        // "Open the exam group": only open it. Reading out the last message has to be asked for.
        for (int i = 0; i + 2 < calls.size(); i++)
            if (calls.get(i).name.equals("look_in_chat") && calls.get(i + 1).name.equals("pick_last_message") && calls.get(i + 2).name.equals("read_aloud") && n.matches("( (?:please|can you|could you|now|so|um|uh|hey|ok|i want you to|just))* (?:open|open up|go to|take me to|launch|bring up) .*") && !n.matches(READ)) {
                calls.remove(i + 2);
                calls.remove(i + 1);
            }
        // Steps that nothing in the sentence asked for, beside others that it did ask for.
        boolean uses = false;
        for (Call c : calls) if (c.name.equals("forward_to") || c.name.equals("note") && c.get("text").isEmpty()) uses = true;
        boolean had = false;
        for (int i = 0; i < calls.size(); i++) {
            Call c = calls.get(i);
            if (c.name.equals("pick_last_message")) had = true;
            boolean extra = c.name.equals("read_aloud") && (!had || uses && !n.matches(READ))
                    || c.name.equals("timer") && !c.get("length").matches("(?i).*(?:\\d|hour|min|sec).*")                     // "10 minutes with a timer" isn't two of them
                    || c.name.equals("open_app") && c.get("app").matches("(?i)timer|alarm|whatsapp") && doing(calls, c.get("app"));
            if (extra) calls.remove(i--);
        }
    }

    /** "Go to aeroplane mode": a page of the settings, not an app. */
    private static String pageOf(String app) {
        String v = app.trim().toLowerCase(Locale.ROOT).replaceAll(" (?:settings?|page)$", "");
        if (v.matches("(?:aero|air|flight) ?(?:plane)?(?: mode)")) return "airplane mode";
        return v.matches("wi ?-?fi|bluetooth|mobile data|brightness|storage|battery|location") ? v.replaceAll("wi ?-?fi", "wifi") : null;
    }

    /** The app of that name needn't be opened as well when something is done in it anyway. */
    private static boolean doing(List<Call> calls, String app) {
        for (Call c : calls) if (c.name.equalsIgnoreCase(app) || app.equalsIgnoreCase("whatsapp") && c.name.matches("message|look_in_chat|forward_to")) return true;
        return false;
    }

    private static final String[] SWITCHES = {"torch", "wifi", "bluetooth", "mobile data", "airplane mode", "location", "silent mode", "do not disturb", "hotspot", "dark mode", "auto rotate"},
            PAGES = {"wifi", "bluetooth", "mobile data", "airplane mode", "brightness", "sound", "battery", "location", "display", "storage", "notifications"};

    /** It knew that something is to be switched, but took the wrong name: the one that was said, if there's just one. */
    private static Call named(Call c, String n) {
        String key = c.name.equals("switch") ? "what" : "page", v = c.get(key), only = null;
        if (stands(v, n)) return c;
        for (String x : c.name.equals("switch") ? SWITCHES : PAGES) if (stands(x, n)) { if (only != null) return c; only = x; }
        if (only != null) c.args.put(key, only);
        else if (c.name.equals("settings") && n.contains(" settings ")) { Map<String, Object> a = new java.util.LinkedHashMap<>(); a.put("app", "settings"); return new Call("open_app", a); }
        return c;
    }

    /** The words of the sentence that it must have meant, when it spelled them a little differently. */
    private static String asSaid(String v, String said, boolean name) {
        String n = Fuzzy.normalize(v);
        if (n.isEmpty() || (" " + Fuzzy.normalize(said) + " ").contains(" " + n + " ")) return v;
        String[] w = said.split("\\s+");
        int k = n.split(" ").length;
        String best = v;
        double top = k == 1 ? 0.62 : 0.75;
        for (int size = Math.max(1, k - 1); size <= k + 1; size++) for (int i = 0; i + size <= w.length; i++) {
            String x = String.join(" ", java.util.Arrays.copyOfRange(w, i, i + size)), y = Fuzzy.normalize(x).replaceAll("'s\\b", "");
            double r = Fuzzy.ratio(n, y);
            if (name && k == 1 && size == 1 && !y.isEmpty() && y.charAt(0) == n.charAt(0) && y.length() > 2) r += 0.13;      // "zia" for "zoya"
            if (r > top) { top = r; best = x; }
        }
        return best.equals(v) ? v : best.replaceAll("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$", "").replaceAll("(?<=\\p{L})['’]s$", "");
    }

    /** A message is the rest of what was said, unless something else to do comes after it. */
    private static String toTheEnd(String text, String name, String said) {
        int at = said.toLowerCase(Locale.ROOT).lastIndexOf(text.toLowerCase(Locale.ROOT));
        if (text.isEmpty() || at <= 0) return text;
        String rest = said.substring(at + text.length());
        if (rest.isEmpty() || Character.isLetterOrDigit(rest.charAt(0))) return text;
        String r = Fuzzy.normalize(rest);
        if (r.isEmpty() || r.matches(POLITE) || r.split(" ").length > 8 || (" " + r + " ").contains(" " + Fuzzy.normalize(name) + " ") || (" " + r + " ").matches(".* (?:and|then|also|after that|on whatsapp|in whatsapp|to|for me) .*")) return text;
        return said.substring(at).trim();
    }

    // ---- made up or said ------------------------------------------------------------------------------------------------

    /** The words that stand for a switch, a page or a button. */
    private static final String[][] WORDS = {
            {"torch", "torch(?:light)?|flash ?lights?|flash|lights?|lamp|lantern"}, {"wifi", "wi ?fi|wireless|internet|network|net"}, {"bluetooth", "blue ?tooth"}, {"mobile data", "data|internet|net|cellular|network|[45]g"},
            {"airplane mode", "plane|airplane|aeroplane|flight"}, {"location", "location|gps|maps?"}, {"silent mode", "silent|silence|mute|quiet|vibrat\\w*|ring\\w*"}, {"do not disturb", "disturb|dnd|focus"},
            {"hotspot", "hot ?spot|tether\\w*"}, {"dark mode", "dark|night|black"}, {"auto rotate", "rotat\\w*|landscape|portrait"}, {"brightness", "bright\\w*|dim\\w*"}, {"sound", "sounds?|ring\\w*|audio|volume|tones?|noise"},
            {"battery", "batter\\w*|power|charg\\w*"}, {"display", "display|screen"}, {"storage", "storage|memory|space"}, {"notifications", "notif\\w*|alerts?"},
            {"back", "back|previous|last|return"}, {"home", "home|main|start"}, {"recents", "recents?|open apps|switcher|running|all apps"}, {"down", "down\\w*|below|lower|further|more|next|bottom"}, {"up", "up\\w*|above|higher|top|back"}};
    private static final String OFF = ".* (?:off|stop|disable|kill|shut|close|band|disconnect|don't|dont|no|end|cancel|remove|without|deactivate) .*",
            ON = ".* (?:on|enable|start|activate|put|want|need|chalu|connect|use|give|get|go|into) .*";

    /** Actions that need a word of their own. Without it the model only guessed, and a guess must never ring someone. */
    private static final String[][] NEEDS = {{"call", RING.substring(3, RING.length() - 3)}, {"photo", "(?:photo\\w*|picture\\w*|pics?|selfie\\w*|snap\\w*|camera|capture|shot)"}, {"alarm", "(?:alarm\\w*|wake|wakes)"},
            {"read_picture", "(?:pictures?|photos?|images?|screenshots?|posters?|memes?|notice|sign|page|board|scan\\w*|tickets?|captions?|timetable|screen)"},
            {"timer", "(?:timer\\w*|count\\w*|remind\\w*|minutes?|mins?|hours?|seconds?|secs?|wake)"}, {"type", "(?:typ\\w*|write|enter|put|key|dictate|input|insert)"},
            {"tap", "(?:tap\\w*|click\\w*|press\\w*|hit|select|choose|touch|play\\w*|open|start|watch|pick|first|second|third|hold|push|like|send|subscribe|follow|go|then|switch|into|under)"}};

    private static boolean stands(String value, String s) {
        for (String[] w : WORDS) if (w[0].equals(value)) return s.matches(".* (?:" + w[1] + ") .*");
        return s.contains(" " + value + " ");
    }

    /** Whether every name, number and word it wants to use really was said. A small model sometimes fills in one of its own. */
    static String madeUp(List<Call> calls, String said) {
        String s = " " + Fuzzy.normalize(said) + " ";
        for (Call c : calls) {
            for (String[] x : NEEDS) if (x[0].equals(c.name) && !s.matches(".* " + x[1] + " .*")) return c.name;
            if (c.name.equals("message") && !c.get("name").isEmpty() && (" " + Fuzzy.normalize(c.get("text")) + " ").contains(" " + Fuzzy.normalize(c.get("name")) + " ") && s.split(java.util.regex.Pattern.quote(" " + Fuzzy.normalize(c.get("name")) + " "), -1).length < 3) return c.get("name");      // the same words as the person and as the message
            if (c.name.matches("note|message") && Fuzzy.normalize(c.get("text")).matches("(?:the |her |his |their )?(?:last|latest|newest|final|recent|most recent) (?:message|msg|one|text|thing)")) return c.get("text");
        }
        for (Call c : calls) for (Map.Entry<String, Object> e : c.args.entrySet()) {
            String v = Json.text(c.args, e.getKey());
            if (e.getKey().equals("with")) continue;                       // looked at in mend()
            if (c.name.equals("switch") && e.getKey().equals("to")) { if (v.equals("off") ? !s.matches(OFF) : s.matches(OFF) && !s.matches(ON)) return v; continue; }
            if (c.name.matches("switch|settings|press|scroll")) { if (!stands(v, s)) return v; continue; }
            if (e.getValue() instanceof Number) { if (!s.contains(" " + v + " ") && !s.contains(" " + v + "%") && !said.contains(v)) return v; continue; }
            if (!Script.said(v, said)) return v;
        }
        return null;
    }
}
