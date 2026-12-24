package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns one whole task into a plan. Tasks that come up a lot are planned by rules, at once and
 * without any AI. For the rest this holds the words a model gets, so that all models are asked
 * the same thing.
 *
 * [feature: ultra mode] Plain Java, so it can be tested on a computer.
 */
final class Planner {

    private Planner() {}

    // ------------------------------------------------------------------ what counts as a task

    /** "ultra" on its own is enough. What it's misheard as only counts together with "mode". */
    private static final String ULTRA = "(?:ultra(?: ?(?:mode|mood|mod|moat|more|made|mote))?|(?:altra|alter|ulta|ultimate|outra|all tra|older|alta) ?(?:mode|mood|mod|moat|mote))";
    private static final Pattern START = Pattern.compile("^(?:(?:hey|ok|okay|please|now) )*(?:(?:start|open|turn on|switch on|use|enter|go to) )?(?:the )?(?:" + ULTRA + "|task mode|(?:do|run|start) (?:this|a|the following) task)(?: on)?$");
    private static final Pattern WITH = Pattern.compile("(?i)^(?:(?:hey|ok|okay|please|now)[ ,]+)*(?:(?:use|in|with)[ ,]+)?(?:" + ULTRA + "|task mode|(?:do|run) (?:this|a|the following) task|task)[ ,:.-]+(?:to |and |please )*(.{6,})$");

    /** "ultra mode" by itself: the task comes next. */
    static boolean opens(String said) { return START.matcher(Fuzzy.normalize(said)).matches(); }

    /** The task in "ultra, find the last message in Unofficial and…", or null. */
    static String task(String said) {
        if (said == null || opens(said)) return null;
        Matcher m = WITH.matcher(said.trim());
        return m.matches() ? m.group(1).trim() : null;
    }

    // ------------------------------------------------------------------ by rules

    private static final String GET = "(?:(?:go (?:to|into) whatsapp and )?(?:find|find out|get|check|see|take|read|copy|look up|look for|look at|open|fetch|pick up|grab|pull up|tell me|show me)(?: me)? )?",
            WHAT = "(?:what(?:'s| is| was| are)? )?(?:the |my )?(?:very )?(?:latest|last|newest|most recent|recent|new)(?: whatsapp)? (?:message|messages|msg|text|texts|update|updates|post|announcement|thing)",
            FROM = " (?:in|from|on|of|at|by|sent in|posted in|that came in|to)(?: the| my| our)? ",
            GO = "(?:forward|send|share|pass|give|text|message|whatsapp)",
            ON = "(?: on| in| over| through| via)? ?(?:whatsapp)?",
            THEN = "(?:,)? (?:and then|and also|and|then|,) ";
    private static final Pattern
            FORWARD = p("^" + GET + WHAT + FROM + "(.+?)" + THEN + GO + "(?: it| that| this| them| the message| the same)?(?: along| on| over)? to (.+?)" + ON + "$"),
            FORWARD2 = p("^" + GO + " " + WHAT + FROM + "(.+?) to (.+?)" + ON + "$"),
            FORWARD3 = p("^(?:send|give|text|whatsapp|message|forward) (.+?) " + WHAT + FROM + "(.+?)" + ON + "$"),
            FORWARD4 = p("^(?:go to|open|check) (?:the |my )?(.+?)(?: group| chat)?" + ON + THEN + "(?:find |get |take |see |check |read |copy )?" + WHAT + "(?: there| in it)?" + THEN + GO + "(?: it| that| this| them)? to (.+?)" + ON + "$"),
            FORWARD5 = p("^(?:go to|open|check) (?:the |my )?(.+?)(?: group| chat)?" + ON + THEN + "(?:forward|send|share) " + WHAT + "(?: there| in it)? to (.+?)" + ON + "$"),
            TELL = p("^(?:tell|text|message|let|inform) (.+?)(?: know)? " + WHAT + FROM + "(.+?)(?: is| was| says| said)?$"),
            READ = p("^(?:" + GET + ")?" + WHAT + FROM + "(.+?)" + ON + "$"),
            KEEP = p("^" + GET + WHAT + FROM + "(.+?)" + THEN + "(?:save|note|write|keep|put|add)(?: it| that| this)?(?: down)?(?: (?:as a|in my|to my|in|to|in the) notes?| down)?$"),
            KEEP2 = p("^(?:save|note down|note|keep) " + WHAT + FROM + "(.+?)(?: (?:as a|in my|to my|in|to) notes?)?$"),
            ANSWER = p("^(?:reply|respond|answer) to " + WHAT + FROM + "(.+?) (?:with|saying|that says|by saying|and say|say|that) (.+)$");

    private static Pattern p(String s) { return Pattern.compile(s, Pattern.CASE_INSENSITIVE); }

    private static final String KIN = "(?:my |our |the )?(?:good |best |close )?(?:friend|friends|buddy|bestie|bro|classmate|teammate|roommate|colleague|cousin|senior|junior|partner|contact)(?: named| called|,)? ";

    /** "my friend Gokul" is Gokul, "the Unofficial group" is Unofficial, "my dad" stays dad. */
    static String who(String said) {
        String s = said.trim().replaceAll("[.,!?]+$", "").replaceFirst("(?i)^" + KIN + "(?=\\S)", "").replaceFirst("(?i)^(?:the|my|our) (?=\\S)", "");
        s = s.replaceFirst("(?i)(?:'s)? (?:whatsapp )?(?:group chat|group|chat|dm|inbox|number)$", "").replaceFirst("(?i)^(?:whatsapp )?(?:group|chat) (?:called |named )?(?=\\S)", "").replaceFirst("(?i)(?: on| in)? whatsapp$", "").replaceFirst("(?i)^whatsapp (?=\\S)", "");
        return s.trim();
    }

    /** A plan by rules, or null when no rule fits. */
    static Script rules(String task) {
        String t = task.trim().replace('’', '\'').replaceAll("\\s+", " ").replaceAll("[.!?]+$", "").replaceFirst("(?i)^(?:(?:please|can you|could you|i want you to|i need you to|i want to|you have to|now|ok|okay|hey|just)[ ,]+)+", "").replaceFirst("(?i)(?:[ ,]+(?:please|for me|now|right now))+$", "");
        Matcher m;
        if ((m = FORWARD.matcher(t)).matches()) return forward(m.group(1), m.group(2));
        if ((m = FORWARD4.matcher(t)).matches()) return forward(m.group(1), m.group(2));
        if ((m = FORWARD5.matcher(t)).matches()) return forward(m.group(1), m.group(2));
        if ((m = FORWARD2.matcher(t)).matches()) return forward(m.group(1), m.group(2));
        if ((m = KEEP.matcher(t)).matches() || (m = KEEP2.matcher(t)).matches()) return new Script(chat(m.group(1)), new Script.Step(Script.Kind.TAKE_LAST), new Script.Step(Script.Kind.NOTE, Script.IT));
        if ((m = ANSWER.matcher(t)).matches()) return new Script(chat(m.group(1)), new Script.Step(Script.Kind.MESSAGE, who(m.group(1)), m.group(2)));
        if ((m = TELL.matcher(t)).matches() && !m.group(1).matches("(?i)me|us")) return new Script(chat(m.group(2)), new Script.Step(Script.Kind.TAKE_LAST), new Script.Step(Script.Kind.MESSAGE, who(m.group(1)), Script.IT));
        if ((m = FORWARD3.matcher(t)).matches() && !m.group(1).matches("(?i)me|us|out|it|that|this|to .*")) return forward(m.group(2), m.group(1));
        if ((m = READ.matcher(t)).matches() && !m.group(1).matches("(?i).*\\b(and|then)\\b.*")) return new Script(chat(m.group(1)), new Script.Step(Script.Kind.TAKE_LAST), new Script.Step(Script.Kind.SAY));
        return null;
    }

    private static Script.Step chat(String name) { return new Script.Step(Script.Kind.OPEN_CHAT, who(name)); }

    private static Script forward(String from, String to) {
        String a = who(from), b = who(to);
        // "…and send it to Gokul and Katin": one after the other.
        Script s = new Script(chat(a), new Script.Step(Script.Kind.TAKE_LAST));
        for (String one : b.split("(?i) and | & |, ?")) if (!one.trim().isEmpty()) s.steps.add(new Script.Step(Script.Kind.FORWARD, who(one)));
        return s;
    }

    /** Ordinary commands joined up: "open settings, then turn on the torch and set a timer for 5 minutes". Each has to be one Talkpoint knows. */
    static Script joined(String task, java.util.function.Predicate<String> known) {
        List<String> parts = new ArrayList<>();
        for (String s : task.trim().replaceAll("[.!?]+$", "").split("(?i)\\s*(?:,|;|\\.)?\\s*\\b(?:and then|after that|then|next|finally|and after that|and)\\b\\s*,?\\s*|\\s*[;.,]\\s+")) if (!s.trim().isEmpty()) parts.add(s.trim());
        if (parts.size() < 2 || parts.size() > Script.MOST) return null;
        Script out = new Script();
        for (String s : parts) { if (!known.test(s)) return null; out.steps.add(new Script.Step(Script.Kind.DO, s)); }
        return out;
    }

    // ------------------------------------------------------------------ by a model

    /** What a model is told. Short, because a phone reads it slowly. */
    static final String SYSTEM = "You plan tasks for an Android phone. Answer with only the steps, one per line, nothing else. Use only these steps:\n"
            + "open app: NAME\n"
            + "open chat: PERSON OR GROUP  (a WhatsApp chat)\n"
            + "take last message  (remembers the newest message of the open chat as {it})\n"
            + "forward to: PERSON  (forwards {it} on WhatsApp)\n"
            + "message: PERSON | TEXT  (sends TEXT on WhatsApp, {it} is allowed in it)\n"
            + "search: WORDS | APP\n"
            + "tap: WORDS ON SCREEN\n"
            + "type: TEXT\n"
            + "scroll: down\n"
            + "back\n"
            + "home\n"
            + "wait: SECONDS\n"
            + "note: TEXT\n"
            + "say it  (tells the person what {it} says)\n"
            + "do: SIMPLE COMMAND  (such as: set a timer for 5 minutes, brightness 40%, turn on the torch, volume 30%, call Dad)\n"
            + "Copy names and words exactly as the person said them. Never add people, apps or steps they didn't ask for. If it can't be done with these steps, answer: no: REASON";

    static final String[][] EXAMPLES = {
            {"find the latest message in unofficial and forward it to my friend Gokul", "open chat: unofficial\ntake last message\nforward to: Gokul"},
            {"open youtube, search for lofi beats and play the first one", "search: lofi beats | YouTube\ntap: first result"},
            {"check what mom last sent and save it in my notes", "open chat: mom\ntake last message\nnote: {it}"},
            {"set brightness to 30% and start a timer for 20 minutes then text Ravi that I'm studying", "do: set brightness to 30%\ndo: start a timer for 20 minutes\nmessage: Ravi | I'm studying"},
            {"go to settings and turn on dark mode", "open app: Settings\ntap: Display\ntap: Dark mode"},
            {"order me a pizza and pay for it", "no: I can't pay for things"},
    };

    /** The examples and the task as one text, for models that are given only one. */
    static String prompt(String task) {
        StringBuilder b = new StringBuilder();
        for (String[] e : EXAMPLES) b.append("Task: ").append(e[0]).append("\nSteps:\n").append(e[1]).append("\n\n");
        return b.append("Task: ").append(task.trim()).append("\nSteps:").toString();
    }

    /** What a model wrote, checked against the task. The reason is in no when it can't be used. */
    static Script fromModel(String answer, String task) {
        String a = answer == null ? "" : answer;
        int more = a.indexOf("\nTask:");                     // a small model likes to go on with made-up tasks
        if (more >= 0) a = a.substring(0, more);
        a = a.trim().replaceFirst("(?i)^(?:steps|plan|answer)\\s*:\\s*", "");
        Script s = Script.read(a);
        for (int i = 0; i < s.steps.size(); i++) {
            Script.Step x = s.steps.get(i);
            // "do: open chat Unofficial" and the like: the real step is meant.
            if (x.kind == Script.Kind.DO && x.a.toLowerCase(Locale.ROOT).matches("(open chat|open app|forward to|take last message)\\b.*")) {
                Script y = Script.read(x.a.replaceFirst("(?i)^(open chat|open app|forward to) (?!:)", "$1: "));
                if (y.steps.size() == 1) s.steps.set(i, y.steps.get(0));
            }
        }
        String w = s.wrong(task);
        if (w != null) { s.steps.clear(); s.no = w; }
        return s;
    }
}
