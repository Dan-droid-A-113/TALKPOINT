package com.talkpoint;

/**
 * What the island shows, and for how long. At rest it's a small circle. When words are recognised it opens into the big
 * panel, first with what was said and then with what came of it, and shrinks back once that's been read. Whatever nobody
 * asked for, such as "Microphone paused", only gets a narrow strip.
 *
 * Without "only after its name", everyone in the room is heard. So when talk goes on that isn't a request, the panel stops
 * opening for it and only the strip shows it, until the next request.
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

    private static final long NEVER = -10_000_000;
    private boolean typing, thinking, thinkingForThem;
    private long until, changedAt, heardAt = NEVER, turnUntil, talkAt = NEVER, taskAt = NEVER;
    private int talk;
    private String queued;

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
        boolean open = room && (mine || talk < TALK && (!goesOn || form == Form.PANEL || words.trim().indexOf(' ') > 0));
        if (!mine && !goesOn) { talk++; talkAt = now; }
        if (mine || open) { turnUntil = now + TURN_MS; heardAt = now; } else turnUntil = 0;
        form = open ? Form.PANEL : Form.STRIP;
        heard = open ? words : "";
        text = open ? "" : words;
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
        form = open ? Form.PANEL : Form.STRIP;
        if (!open) heard = "";
        text = open ? news(s, heard) : s;
        live = false;
        warning = warn;
        left = -1;
        changedAt = now;
        until = now + (warn ? WARN_MS : open ? reading(s) : STRIP_MS);
    }

    /** What was said is in the panel already, so it isn't said back. "" when there's nothing else in it: then those words stay big. */
    static String news(String s, String heard) {
        if (s.matches("(?s)(?:Thinking about|Waking the AI for) “.*”…")) return "";
        String back = "Heard “" + heard + "”.";
        return heard.isEmpty() || !s.startsWith(back) ? s : ("I didn't get that." + s.substring(back.length())).trim();
    }

    /** What's said now belongs to what was asked for, so it goes in the panel. */
    private boolean answer(long now) { return now < turnUntil || form == Form.PANEL || thinkingForThem; }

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
        live = warning = false;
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
        if (form == Form.PANEL && (thinking || underWay && !task) && now - changedAt < LATEST_MS) return 400;
        if (form == Form.PANEL && !text.isEmpty()) turnUntil = 0;              // answered. What comes later is about something else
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
