package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A plan for ultra mode: a few plain steps, one on each line, such as "open chat: Unofficial".
 * The rules, a model on the phone, one on a computer and one in the cloud all have to write
 * their plan in this form, and only these steps can ever be carried out.
 *
 * [feature: ultra mode] Plain Java, so it can be tested on a computer.
 */
final class Script {

    enum Kind { OPEN_APP, OPEN_CHAT, TAKE_LAST, FORWARD, MESSAGE, SEARCH, TAP, TYPE, SCROLL, BACK, HOME, WAIT, NOTE, SAY, DO }

    /** What was picked up on the way, such as the newest message, goes where this stands. */
    static final String IT = "{it}";
    static final int MOST = 12;

    static final class Step {
        final Kind kind;
        final String a, b;
        Step(Kind k, String a, String b) { kind = k; this.a = a.trim(); this.b = b.trim(); }
        Step(Kind k, String a) { this(k, a, ""); }
        Step(Kind k) { this(k, "", ""); }

        /** As it's written in a plan. */
        @Override public String toString() {
            switch (kind) {
                case OPEN_APP: return "open app: " + a;
                case OPEN_CHAT: return "open chat: " + a;
                case TAKE_LAST: return "take last message";
                case FORWARD: return "forward to: " + a;
                case MESSAGE: return "message: " + a + " | " + b;
                case SEARCH: return "search: " + a + (b.isEmpty() ? "" : " | " + b);
                case TAP: return "tap: " + a;
                case TYPE: return "type: " + a;
                case SCROLL: return "scroll: " + a;
                case BACK: return "back";
                case HOME: return "home";
                case WAIT: return "wait: " + a;
                case NOTE: return "note: " + a;
                case SAY: return "say it";
                default: return "do: " + a;
            }
        }

        /** For the person. */
        String plain() {
            String x = b.isEmpty() ? a : b;
            String it = x.equals(IT) ? "it" : "“" + x.replace(IT, "…") + "”";
            switch (kind) {
                case OPEN_APP: return "Open " + a;
                case OPEN_CHAT: return "Open the chat " + a;
                case TAKE_LAST: return "Find the latest message";
                case FORWARD: return "Forward it to " + a;
                case MESSAGE: return "Send " + it + " to " + a;
                case SEARCH: return "Search " + (b.isEmpty() ? "" : b + " ") + "for " + a;
                case TAP: return "Tap " + a;
                case TYPE: return "Type " + it;
                case SCROLL: return "Scroll " + a;
                case BACK: return "Go back";
                case HOME: return "Go home";
                case WAIT: return "Wait";
                case NOTE: return "Save " + it + " as a note";
                case SAY: return "Tell you what it says";
                default: return Character.toUpperCase(a.isEmpty() ? ' ' : a.charAt(0)) + (a.length() > 1 ? a.substring(1) : "");
            }
        }
    }

    final List<Step> steps = new ArrayList<>();
    /** Why there's no plan, in words for the person. */
    String no = "";

    Script(Step... s) { steps.addAll(Arrays.asList(s)); }

    @Override public String toString() {
        StringBuilder b = new StringBuilder();
        for (Step s : steps) b.append(b.length() == 0 ? "" : "\n").append(s);
        return b.toString();
    }

    private static final Pattern LINE = Pattern.compile("(?i)^(?:step )?(?:\\d{1,2}[.):] ?|[-*•] ?)?(open app|open chat|take last message|take the last message|forward to|forward|message|send to|send|search|tap|type|scroll|back|go back|home|go home|wait|note|say it|say|do)\\b\\s*[:=-]?\\s*(.*)$");

    /** Reads a plan someone else wrote. Lines that aren't one of the steps make the whole plan invalid, rather than being guessed at. */
    static Script read(String text) {
        Script p = new Script();
        String t = text == null ? "" : text.replaceAll("(?s)<think>.*?</think>", "").replaceAll("(?s)^.*</think>", "").replace("```", "\n").trim();
        for (String raw : t.split("\n")) {
            String line = raw.trim().replaceAll("^[`>]+|[`]+$", "").trim();
            if (line.isEmpty() || line.matches("(?i)(plan|steps?|text|plaintext)\\s*:?")) continue;
            if (line.matches("(?i)no\\s*[:,-].*|no")) { p.steps.clear(); p.no = line.replaceFirst("(?i)^no\\s*[:,-]?\\s*", ""); if (p.no.isEmpty()) p.no = "I can't do that"; return p; }
            Matcher m = LINE.matcher(line);
            if (!m.matches()) { p.steps.clear(); p.no = "I couldn't make a plan for that"; return p; }
            String verb = m.group(1).toLowerCase(Locale.ROOT), rest = unquote(m.group(2).trim());
            String[] two = rest.split("\\s*\\|\\s*", 2);
            String a = unquote(two[0]), b = two.length > 1 ? unquote(two[1]) : "";
            switch (verb) {
                case "open app": p.steps.add(new Step(Kind.OPEN_APP, a)); break;
                case "open chat": p.steps.add(new Step(Kind.OPEN_CHAT, a)); break;
                case "take last message": case "take the last message": p.steps.add(new Step(Kind.TAKE_LAST)); break;
                case "forward to": case "forward": p.steps.add(new Step(Kind.FORWARD, a.replaceFirst("(?i)^(it )?to ", ""))); break;
                case "message": case "send to": case "send": p.steps.add(new Step(Kind.MESSAGE, a, b)); break;
                case "search": p.steps.add(new Step(Kind.SEARCH, a, b)); break;
                case "tap": p.steps.add(new Step(Kind.TAP, a)); break;
                case "type": p.steps.add(new Step(Kind.TYPE, rest)); break;
                case "scroll": p.steps.add(new Step(Kind.SCROLL, a.toLowerCase(Locale.ROOT).contains("up") ? "up" : "down")); break;
                case "back": case "go back": p.steps.add(new Step(Kind.BACK)); break;
                case "home": case "go home": p.steps.add(new Step(Kind.HOME)); break;
                case "wait": p.steps.add(new Step(Kind.WAIT, a.replaceAll("\\D+", "").isEmpty() ? "2" : a.replaceAll("\\D+", ""))); break;
                case "note": p.steps.add(new Step(Kind.NOTE, rest)); break;
                case "say it": case "say": p.steps.add(new Step(Kind.SAY)); break;
                default: p.steps.add(new Step(Kind.DO, rest));
            }
        }
        if (p.steps.isEmpty() && p.no.isEmpty()) p.no = "I couldn't make a plan for that";
        return p;
    }

    private static String unquote(String s) {
        String t = s.trim();
        if (t.length() > 1 && "\"'“‘<[".indexOf(t.charAt(0)) >= 0 && "\"'”’>]".indexOf(t.charAt(t.length() - 1)) >= 0) t = t.substring(1, t.length() - 1).trim();
        return t;
    }

    /**
     * Whether this plan may be carried out for this task. A person or group that messages go to, or
     * a chat that gets opened, has to be one the person named: nobody else can be brought in by a
     * model's mistake or by something written in a message. Returns what's wrong, or null.
     */
    String wrong(String task) {
        if (steps.isEmpty()) return no.isEmpty() ? "There are no steps" : no;
        if (steps.size() > MOST) return "That's more than " + MOST + " steps";
        boolean has = false;
        for (Step s : steps) {
            switch (s.kind) {
                case TAKE_LAST: has = true; break;
                case OPEN_CHAT: case FORWARD: case MESSAGE:
                    if (s.a.isEmpty()) return "Someone's name is missing";
                    if (!said(s.a, task)) return "“" + s.a + "” isn't someone you named";
                    if (s.kind == Kind.FORWARD && !has) return "There's nothing to forward yet";
                    if (s.kind == Kind.MESSAGE && s.b.isEmpty()) return "The message is empty";
                    if (s.kind == Kind.MESSAGE && s.b.contains(IT) && !has) return "There's nothing to send yet";
                    break;
                case SAY: if (!has) return "There's nothing to say yet"; break;
                case NOTE: case TYPE: if (s.a.isEmpty()) return "A step is empty"; if (s.a.contains(IT) && !has) return "There's nothing to save yet"; break;
                case OPEN_APP: case SEARCH: case TAP: case DO: if (s.a.isEmpty()) return "A step is empty"; break;
                default:
            }
        }
        return null;
    }

    /** The name's own words are in what was said, or sound like something in it. */
    static boolean said(String name, String task) {
        String t = " " + Fuzzy.normalize(task) + " " + Fuzzy.normalize(task.replaceAll("(?<=\\p{L})['’]s\\b", "")) + " ";       // "Harsh's chat" says Harsh
        int all = 0, found = 0;
        for (String w : Fuzzy.normalize(name).split(" ")) {
            if (w.isEmpty() || w.matches("the|my|a|an|group|chat|of|and")) continue;
            all++;
            if (t.contains(" " + w + " ")) { found++; continue; }
            for (String h : t.trim().split(" ")) if (h.length() > 2 && Fuzzy.ratio(w, h) >= 0.75) { found++; break; }
        }
        return all > 0 && found * 10 >= all * 7;
    }

    /** The same people, apps and order, whatever the capitals. */
    boolean same(Script o) {
        if (steps.size() != o.steps.size()) return false;
        for (int i = 0; i < steps.size(); i++) {
            Step x = steps.get(i), y = o.steps.get(i);
            if (x.kind != y.kind || !Fuzzy.normalize(x.a).equals(Fuzzy.normalize(y.a)) || !Fuzzy.normalize(x.b).equals(Fuzzy.normalize(y.b))) return false;
        }
        return true;
    }
}
