package com.talkpoint;

/**
 * What the island shows, and for how long. At rest it's a small circle. When words are recognised it opens into the big
 * panel, first with what was said and then with what came of it, and shrinks back once that's been read. Whatever nobody
 * asked for, such as "Microphone paused", only gets a narrow strip.
 *
 * Without "only after its name", everyone in the room is heard. So when talk goes on that isn't a request, the panel stops
 * opening for it and only the strip shows it, until the next request.
 *
 * With the dynamic island switched off nothing ever opens: all of it is said in the strip, a small capsule.
 *
 * [feature: glass island] Plain Java with no Android in it, so it can be tested on a computer. How it looks is in IslandFace.
 */
final class IslandPlan {

    enum Form { CIRCLE, STRIP, PANEL }
    enum Mood { OFF, ASLEEP, AWAKE, LISTENING, THINKING }

    static final String TYPING = "Typing";
    static final long STRIP_MS = 3800, WARN_MS = 9000;
    private static final long TURN_MS = 6000;            // after someone spoke, what Talkpoint says is the answer to that
    private static final long AFTER_THINKING_MS = 2500, WARNING_FIRST_MS = 2500, TASK_START_MS = 2500, TASK_STEP_MS = 60_000, LATEST_MS = 20_000;
    private static final int TALK = 2;                   // so many sentences that were no request open the panel,
    private static final long TALK_MS = 90_000;          // and after this long without any, the next ones do again

    Form form = Form.CIRCLE;
    String heard = "";                                   // in the panel: what was said
    String text = "";                                    // in the panel: what came of it, or "" so far. In the strip: its words
    boolean live;                                        // what was said may still go on
    boolean warning;                                     // turned round, black on white: something the person has to notice
    boolean small;                                       // the dynamic island is off, so it stays a small capsule

    private static final long NEVER = -10_000_000;
    private boolean typing, thinking, thinkingForThem;
    private boolean theirs, answered;                    // what's in the small capsule belongs to something that was asked for; it's what Talkpoint says to that
    private long until, changedAt, heardAt = NEVER, turnUntil, talkAt = NEVER, taskAt = NEVER;
    private int talk;
    private String queued;

    // ------------------------------------------------------------------ how clear the glass is

    /** How see-through the glass is, in percent: at 0 it's haze all over, at 100 the page is seen as it is. */
    static final int CLEAREST = 100, CLEAR = 50;
    private static final String GLASS = "(?:the |my )?(?:(?:clear |frosted )?glass|dynamic island|island|panel)", MORE = "(?:(?:a )?(?:little|bit|lot|little bit) (?:more )?|much (?:more )?|even (?:more )?|some ?what |more )?";
    private static final java.util.regex.Pattern
            CLEARER = java.util.regex.Pattern.compile("(?:(?:make|turn|get|set) " + GLASS + " )?" + MORE + "(?:clearer|(?:more )(?:clear|transparent|see through|see thru|transparency)|less (?:frosted|blurry|blurred|foggy|cloudy|opaque|soft))(?: (?:for|on|of|in) " + GLASS + "| glass)?|" + GLASS + " (?:clearer|more (?:clear|transparent|see through))|(?:increase|raise) (?:the )?(?:transparency|clearness|clarity)(?: (?:of|on|in) " + GLASS + ")?|(?:decrease|reduce|lower) (?:the )?(?:blur|opacity|frost)(?: (?:of|on|in|behind) " + GLASS + ")?"),
            SOFTER = java.util.regex.Pattern.compile("(?:(?:make|turn|get|set) " + GLASS + " )?" + MORE + "(?:less (?:clear|transparent|see through|see thru|transparency)|more (?:frosted|blurry|blurred|foggy|cloudy|opaque)|(?:softer|calmer))(?: (?:for|on|of|in) " + GLASS + "| glass)?|" + GLASS + " (?:softer|less (?:clear|transparent|see through))|(?:decrease|reduce|lower) (?:the )?(?:transparency|clearness)(?: (?:of|on|in) " + GLASS + ")?|(?:increase|raise) (?:the )?(?:blur|opacity|frost)(?: (?:of|on|in|behind) " + GLASS + ")?"),
            FULLY = java.util.regex.Pattern.compile("(?:make|turn|get|set) " + GLASS + " (?:as (?:clear|transparent) as (?:possible|you can)|(?:completely|fully|totally|entirely|100 percent|hundred percent) (?:clear|transparent|see through|see thru)|invisible)");

    private static final String PERCENT = "(\\d{1,3}|(?:a |one )?hundred|half|(?:zero|five|ten|fifteen|(?:twenty|thirty|forty|fourty|fifty|sixty|seventy|eighty|ninety)(?: five)?))(?: percent| per cent)?",
            HOW = "(?:transparency|transparent|clearness|clarity|see through|see thru|clear|visibility)", SOLID = "(?:opacity|opaque|frosted|blurry|blurred|blur)";
    private static final java.util.regex.Pattern
            EXACT = java.util.regex.Pattern.compile("(?:(?:make|turn|set|put|change|get|keep|bring|move|have|i want|i'd like|let's take|let's go with|go with|take) )?(?:" + GLASS + "(?: s|'s)?(?: (?<a>" + HOW + "|" + SOLID + "))?|(?:the )?(?<b>" + HOW + "|" + SOLID + ")(?: (?:of|for|on) " + GLASS + ")?|(?:it|this|that)(?= .*(?:percent|per cent).*(?:" + HOW + "|" + SOLID + ")))(?: (?:to|at|on|is|be))? " + PERCENT + "(?: (?<c>" + HOW + "|" + SOLID + "))?(?: glass)?"),
            JUST = java.util.regex.Pattern.compile("(?:(?:make|set|put|i want|let's take|let's go with|go with|take) )?" + PERCENT + " (?<c>transparency|transparent|see through|see thru)(?: (?:for |on |of )?" + GLASS + ")?"),
            BY = java.util.regex.Pattern.compile("(?:(increase|raise)|decrease|reduce|lower) (?:the )?(?:transparency|clearness|clarity)(?: (?:of|for|on) " + GLASS + ")? by " + PERCENT + "|make " + GLASS + " " + PERCENT + " (?:(clearer|more (?:clear|transparent|see through))|(?:softer|less (?:clear|transparent|see through)))");

    private static int percent(String s) { return s.equals("half") ? 50 : s.endsWith("hundred") ? 100 : s.equals("zero") ? 0 : Fuzzy.number(s.replace("fourty", "forty")); }

    /** t: a sentence, normalized; now: how clear it is. How clear it should be then, or -1 when the sentence isn't about that. */
    static int clearness(String t, int now) {
        if (t.length() < 90 && t.matches(".*(?:\\d|hundred|half|zero|five|ten|fifteen|ty\\b).*")) {
            java.util.regex.Matcher m = BY.matcher(t);
            if (m.matches()) { boolean up = m.group(1) != null || m.group(4) != null; int n = percent(m.group(2) != null ? m.group(2) : m.group(3)); return n < 0 || n > 100 ? -1 : Math.max(0, Math.min(CLEAREST, now + (up ? n : -n))); }
            m = EXACT.matcher(t);
            boolean is = m.matches(), just = !is && (m = JUST.matcher(t)).matches();
            if (is || just) {
                String how = String.valueOf(is && m.group("a") != null ? m.group("a") : is && m.group("b") != null ? m.group("b") : m.group("c"));
                int n = percent(is ? m.group(3) : m.group(1));
                return n < 0 || n > 100 ? -1 : how.matches(SOLID) ? 100 - n : n;
            }
        }
        if (!t.matches(".*(?:clear|transparen|see th|frost|blur|fogg|cloudy|opa|soft|calm|frost|invisible|clarity).*") || !t.matches(".*(?:glass|island|panel|transparen|blur|opacity|see th|clarity|clearness).*")) return -1;
        if (FULLY.matcher(t).matches()) return CLEAREST;
        int by = t.matches(".*\\b(?:much|a lot|lot)\\b.*") ? 25 : t.matches(".*\\b(?:bit|little|slightly|somewhat)\\b.*") ? 5 : 10;
        if (CLEARER.matcher(t).matches()) return Math.min(CLEAREST, now + by);
        return SOFTER.matcher(t).matches() ? Math.max(0, now - by) : -1;
    }

    /** What that is, in words. */
    static String clear(int c) { return Math.max(0, Math.min(CLEAREST, c)) + " percent see-through"; }

    // ------------------------------------------------------------------ what happens

    /**
     * Words came in. mine: they're surely for Talkpoint. room: whether the panel would cover nothing that's needed, such as
     * numbers, a question on the screen or the box that's being typed in.
     */
    void hear(String words, boolean goesOn, boolean mine, boolean room, long now) {
        if (words == null || words.trim().isEmpty()) return;
        queued = null;
        warning = false;
        if (mine || now - talkAt > TALK_MS) talk = 0;
        // Of something that may only be a sound, the second word is waited for.
        boolean open = room && (mine || talk < TALK && (!goesOn || open() || words.trim().indexOf(' ') > 0));
        if (!mine && !goesOn) { talk++; talkAt = now; }
        if (mine || open) { turnUntil = now + TURN_MS; heardAt = now; } else turnUntil = 0;
        theirs = open;
        answered = false;
        if (small) open = false;
        form = open ? Form.PANEL : Form.STRIP;
        heard = open ? words : "";
        text = open ? "" : small && !goesOn ? "“" + words + "”" : words;
        live = goesOn;
        left = -1;
        changedAt = now;
        until = now + STRIP_MS;
    }

    /** Talkpoint says something. task: it's one of the steps of a long task, which only says big what it's going to do. */
    void say(String s, boolean room, boolean task, long now) {
        if (s == null || s.trim().isEmpty()) { rest(); return; }
        if (warning && now - changedAt < WARNING_FIRST_MS) { queued = s; return; }      // the warning isn't covered up by the next small message
        show(s, false, room, task, now);
    }

    /** Something the person has to notice, such as the microphone being on again. */
    void warn(String s, long now) { queued = null; show(s, true, false, false, now); }

    private void show(String s, boolean warn, boolean room, boolean task, long now) {
        // How a long task ended is what was asked for, however long ago that was.
        boolean open = room && !warn && (task ? now - heardAt < TASK_START_MS : answer(now) || now - taskAt < TASK_STEP_MS);
        if (!warn) taskAt = task ? now : NEVER;
        theirs = open;
        answered = true;
        if (small) open = false;
        form = open ? Form.PANEL : Form.STRIP;
        if (!open) heard = "";
        text = open ? news(s, heard) : s;
        live = false;
        warning = warn;
        left = -1;
        changedAt = now;
        until = now + (warn ? WARN_MS : open ? reading(s) : small ? Math.max(STRIP_MS, reading(s)) : STRIP_MS);
    }

    /** What was said is in the panel already, so it isn't said back. "" when there's nothing else in it: then those words stay big. */
    static String news(String s, String heard) {
        if (s.matches("(?s)(?:Thinking about|Waking the AI for) “.*”…")) return "";
        String back = "Heard “" + heard + "”.";
        return heard.isEmpty() || !s.startsWith(back) ? s : ("I didn't get that." + s.substring(back.length())).trim();
    }

    /** What's said now belongs to what was asked for, so it goes in the panel. */
    private boolean answer(long now) { return now < turnUntil || open() || thinkingForThem; }

    /** The panel is open, or would be if it weren't to stay small. */
    private boolean open() { return form == Form.PANEL || small && theirs && form == Form.STRIP; }

    /** The last request isn't done yet and the person may want to stop it, so the next words are big again. */
    void turn(long now) { turnUntil = Math.max(turnUntil, now + TURN_MS); }

    void thinking(boolean on, long now) {
        if (on == thinking) return;
        thinking = on;
        if (on) thinkingForThem = now < turnUntil;
        else if (thinkingForThem) { thinkingForThem = false; turnUntil = Math.max(turnUntil, now + AFTER_THINKING_MS); }
    }

    /** Keeps "Typing" on show for as long as everything said is written down. */
    void typing(boolean on) {
        typing = on;
        if (on && form == Form.CIRCLE || !on && form == Form.STRIP && text.equals(TYPING)) rest();
    }

    // [feature: record action] stays on show as well, until it's empty: "Recording · 3"
    private String kept = "";
    void recording(String s) { boolean atRest = !words(); kept = s; if (atRest) rest(); }

    private long left = -1;

    /** Under a finger it doesn't shrink. Let go, it stays for as long as it had left. */
    void finger(boolean down, long now) {
        if (down && left < 0) { left = Math.max(700, until - now); until = now + LATEST_MS; }
        else if (!down && left >= 0) { until = now + left; left = -1; }
    }

    /** Flicked or tapped away. What's said after that is no longer the answer to anything. */
    void away() { turnUntil = 0; taskAt = NEVER; thinkingForThem = false; rest(); }

    /** Back to the circle, or to "Typing". */
    void rest() {
        queued = null;
        heard = "";
        live = warning = theirs = answered = false;
        form = typing ? Form.STRIP : Form.CIRCLE;
        text = typing ? TYPING : "";
        if (!kept.isEmpty()) { form = Form.STRIP; text = kept; }                // [feature: record action]
    }

    /** Words are showing that go away by themselves. "Typing" stays. */
    boolean words() {
        if (!kept.isEmpty() && form == Form.STRIP && text.equals(kept)) return false;                   // [feature: record action]
        return form != Form.CIRCLE && !(typing && form == Form.STRIP && text.equals(TYPING));
    }

    /**
     * Looks whether it's time to shrink. underWay: what was asked for is still being done, so its panel stays until that's
     * over. Returns in how many ms to look again, or -1 when nothing is waiting.
     */
    long look(boolean underWay, boolean room, boolean task, long now) {
        if (queued != null) {
            long left = changedAt + WARNING_FIRST_MS - now;
            if (left > 0) return left;
            String s = queued;
            queued = null;
            show(s, false, room, task, now);
        }
        if (!words()) return -1;
        if (now < until) return until - now;
        if (open() && (thinking || underWay && !task) && now - changedAt < LATEST_MS) return 400;
        if (open() && (small ? answered : !text.isEmpty())) turnUntil = 0;              // answered. What comes later is about something else
        rest();
        return -1;
    }

    /** Long enough to read it, and a moment more. */
    static long reading(String s) { return Math.max(1600, Math.min(7000, 1400 + 42L * s.length())); }

    // ------------------------------------------------------------------ the voice

    private long loudSince, voiceUntil;

    /** How loud it is, 0 to 1. A voice counts once it's lasted a moment, so that a knock on the table doesn't. */
    void voice(float level, long now) {
        if (level < 0.5f) { if (now > voiceUntil) loudSince = 0; return; }
        if (loudSince == 0) loudSince = now;
        if (now - loudSince >= 150) voiceUntil = now + 600;
    }

    /** attentive: what's said now counts, for example right after "Talkpoint". */
    Mood mood(boolean off, boolean asleep, boolean attentive, long now) {
        return off ? Mood.OFF : asleep ? Mood.ASLEEP : thinking ? Mood.THINKING : attentive || live && words() && now < until || now < voiceUntil ? Mood.LISTENING : Mood.AWAKE;
    }

    /** When the mood changes by itself because the voice stopped, or -1. */
    long quietIn(long now) { return now < voiceUntil ? voiceUntil - now : -1; }

    static String name(Mood m) {
        switch (m) {
            case ASLEEP: return "Asleep";
            case LISTENING: return "Listening";
            case THINKING: return "Thinking";
            case OFF: return "Microphone off";
            default: return "Awake";
        }
    }
}
