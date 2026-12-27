package com.talkpoint;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ultra mode: one whole task in, and Talkpoint plans it and does it step by step.
 *
 * First the rules make the plan, then a model if one is set up and the rules don't know the task.
 * The plan is checked against what was said (Script.wrong) before anything happens, every message
 * is shown and asked about before it goes, and "stop", a swipe or the kill button ends it at any
 * point. When a step of a plan can't be done and a strong model is set up, that model carries on
 * from the screen as it is (Agent).
 *
 * [feature: ultra mode] TalkService only calls this at the places marked "ultra mode".
 */
final class Ultra {

    /** What it needs from the service and can't reach itself. */
    interface Hands {
        void say(String s);
        AccessibilityNodeInfo node(String id, String label);
        boolean press(AccessibilityNodeInfo n);
        String front();
        boolean fresh(String pkg);
        boolean chatOf(Contacts.Person p);
        boolean isChatOf(Contacts.Person p);
        void confirm(String title, String detail, String yes, Runnable go, Runnable no);
        void note(String text);
        void aloud(String text);
        /** An ordinary command, as if it had been said. */
        void command(String said);
        boolean known(String said);
        void open(String app);
        String appName(String said);
        void search(String app, String words);
        void type(String text);
        boolean tapNamed(String label);
        /** Not in Android's list: the small AI decides whether the text reader should look. False when that isn't possible. */
        default boolean lookFor(String label, Runnable ok, java.util.function.Consumer<String> no) { return false; }       // the text reader, when it's there
        AccessibilityNodeInfo named(String label);
        void tapFirstResult(String words);
        void hold(AccessibilityNodeInfo n);
        void scroll(String way);
        void back();
        void home();
        boolean idle();
        void finished(boolean ok);
    }

    private static final String WA = "com.whatsapp", ID = "com\\.whatsapp:id/";

    private final TalkService s;
    private final Hands h;
    private final ExecutorService mind = Executors.newSingleThreadExecutor();
    private volatile int run;                       // goes up with every start and stop, so that nothing old goes on
    private boolean busy, waiting;                  // doing a task; "ultra mode" was said and the task comes next
    private long waitingSince;
    private String task = "";
    private Script plan;
    private boolean stepping;                       // a strong model works it out while it goes
    private int at;
    private volatile Mind asked;
    // what was picked up on the way
    private String it = "", from = "";
    private boolean itIsText;
    private String lastSearch = "";
    static final List<String> log = java.util.Collections.synchronizedList(new ArrayList<>());

    Ultra(TalkService s, Hands h) { this.s = s; this.h = h; }

    boolean busy() { return busy; }

    /** At one of several steps, not at planning them. */
    boolean steps() { return busy && (stepping || plan != null && plan.steps.size() > 1); }

    /** "Ultra mode" was said, and the next sentence is the task. */
    boolean waiting() { if (waiting && SystemClock.uptimeMillis() - waitingSince > 25_000) waiting = false; return waiting; }

    void listen() {
        waiting = true;
        waitingSince = SystemClock.uptimeMillis();
        h.say("Ultra mode. What's the whole task?");
    }

    void stop(String why) {
        waiting = false;
        if (!busy) return;
        run++;
        busy = false;
        Mind m = asked;
        if (m instanceof HttpMind) new Thread(((HttpMind) m)::stop).start();
        note("Stopped (" + why + ")");
        Log.i(TalkService.TAG, "ultra stopped: " + why);
        h.finished(false);
    }

    private static void note(String line) { synchronized (log) { log.add(line); while (log.size() > 60) log.remove(0); } }

    // ------------------------------------------------------------------ the plan

    void start(String said) {
        stop("a new task");
        waiting = stepping = false;
        busy = true;
        plan = null;
        final int mine = ++run;
        task = said.trim();
        it = from = lastSearch = "";
        itIsText = false;
        synchronized (log) { log.clear(); }
        note("Task: " + task);
        Script p = Planner.rules(task);
        String by = "rules";
        if (p == null) { p = Planner.joined(task, h::known); }
        Log.i(TalkService.TAG, "ultra task, plan by " + (p == null ? "a model" : by) + (p == null ? "" : ": " + Private.of(p.toString().replace("\n", " / "))));
        if (p != null) { begin(p, by); return; }
        final Mind m = Minds.planner(s);
        if (m == null) { end(false, "I can't plan that one by myself. Set up an AI for ultra mode in Controls"); return; }
        asked = m;
        h.say("Planning with " + m.name() + "…");
        mind.execute(() -> {
            Script made = null;
            String wrong = null;
            long t0 = SystemClock.uptimeMillis();
            try { made = Minds.plan(m, task); } catch (Exception e) { wrong = e.getMessage() == null ? e.toString() : e.getMessage(); }
            final Script q = made;
            final String w = wrong;
            Log.i(TalkService.TAG, "ultra plan by " + m.name() + " in " + (SystemClock.uptimeMillis() - t0) + " ms: " + (q == null ? "error " + w : q.steps.isEmpty() ? "no: " + Private.of(q.no) : Private.of(q.toString().replace("\n", " / "))));
            s.main.post(() -> {
                asked = null;
                if (mine != run) return;
                if (q == null) { end(false, w); return; }
                if (q.steps.isEmpty()) {
                    if (m.sees() && !q.no.toLowerCase(Locale.ROOT).matches(".*(pay|buy|money|order|password|bank).*")) stepByStep(m, null); else end(false, q.no);
                    return;
                }
                begin(q, m.name());
            });
        });
    }

    /** Carries out a plan that Talkpoint's small AI made of an ordinary sentence. [feature: Needle] */
    void carryOut(String said, Script p, String by) {
        stop("a new task");
        waiting = stepping = false;
        busy = true;
        run++;
        task = said.trim();
        it = from = lastSearch = "";
        itIsText = false;
        synchronized (log) { log.clear(); }
        note("Task: " + task);
        Log.i(TalkService.TAG, "ultra task, plan by " + by + ": " + Private.of(p.toString().replace("\n", " / ")));
        begin(p, by);
    }

    private void begin(Script p, String by) {
        String wrong = p.wrong(task);
        if (wrong != null) { end(false, wrong); return; }
        plan = p;
        at = 0;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < p.steps.size(); i++) b.append(i == 0 ? "" : ", ").append(i + 1).append(" ").append(p.steps.get(i).plain());
        note("Plan by " + by + ": " + b);
        h.say(p.steps.size() == 1 ? p.steps.get(0).plain() : p.steps.size() + " steps: " + p.steps.get(0).plain() + "…");
        s.later(p.steps.size() == 1 ? 100 : 900, this::next);
    }

    private void next() {
        if (!busy) return;
        if (at >= plan.steps.size()) { end(true, summary()); return; }
        final Script.Step st = plan.steps.get(at++);
        final int mine = run;
        h.say((plan.steps.size() > 1 ? at + " of " + plan.steps.size() + ": " : "") + st.plain());
        Log.i(TalkService.TAG, "ultra step " + at + "/" + plan.steps.size() + ": " + (Private.open() ? st : st.kind));
        try { act(st, () -> { if (mine == run) { note("✓ " + st.plain()); s.later(250, this::next); } }, why -> { if (mine == run) failed(st, why); }); }
        catch (RuntimeException e) { failed(st, String.valueOf(e.getMessage())); }
    }

    private void failed(Script.Step st, String why) {
        note("✗ " + st.plain() + ": " + why);
        Log.i(TalkService.TAG, "ultra step failed: " + Private.of(why));
        final Mind m = Minds.seeing(s);
        boolean askedNo = why.startsWith("Not ");
        if (m != null && !askedNo) stepByStep(m, st); else end(false, why);
    }

    private String summary() {
        String s = "";
        for (Script.Step x : plan.steps) {
            if (x.kind == Script.Kind.FORWARD) s += (s.isEmpty() ? "Forwarded to " : " and ") + x.a;
            if (x.kind == Script.Kind.MESSAGE) s += (s.isEmpty() ? "" : ", ") + "sent to " + x.a;
        }
        return s.isEmpty() ? "Done" : "Done. " + Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private void end(boolean ok, String say) {
        busy = false;
        run++;
        note((ok ? "" : "Stopped: ") + say);
        Log.i(TalkService.TAG, "ultra " + (ok ? "done: " : "ended: ") + Private.of(say));
        // What the last step read out stays on show.
        if (!(ok && plan != null && !plan.steps.isEmpty() && plan.steps.get(plan.steps.size() - 1).kind == Script.Kind.SAY)) h.say(say);
        h.finished(ok);
    }

    // ------------------------------------------------------------------ the steps

    private interface No { void because(String why); }

    private void act(Script.Step st, Runnable ok, No no) {
        switch (st.kind) {
            case OPEN_CHAT: openChat(st.a, ok, no); break;
            case TAKE_LAST: takeLast(ok, no); break;
            case FORWARD: forward(st.a, ok, no); break;
            case MESSAGE: message(st.a, st.b.replace(Script.IT, it), ok, no); break;
            case NOTE: {
                String t = st.a.replace(Script.IT, it);
                if (t.trim().isEmpty()) { no.because("There's no text in that message to save"); break; }
                h.note((st.a.equals(Script.IT) && !from.isEmpty() ? from + ": " : "") + t);
                ok.run();
                break;
            }
            case SAY: {
                String t = it.isEmpty() ? "The newest thing in " + from + " isn't text" : from + ": " + it;
                h.say(t.length() > 180 ? t.substring(0, 180) + "…" : t);
                h.aloud(t);
                note("“" + t + "”");
                s.later(2500, ok);
                break;
            }
            case OPEN_APP: {
                String app = h.appName(st.a);
                if (app == null) { no.because("There's no app called “" + st.a + "”"); break; }
                final String was = h.front();
                h.open(app);
                s.when(() -> !h.front().equals(was) && !h.front().isEmpty(), 6000, () -> s.later(700, ok), () -> s.later(100, ok));       // it may have been open already
                break;
            }
            case SEARCH:
                lastSearch = st.a;
                h.search(st.b.toLowerCase(Locale.ROOT), st.a);
                settle(12_000, ok);
                break;
            case TAP: tap(st.a, 3, ok, no); break;
            case TYPE: h.type(st.a.replace(Script.IT, it)); settle(5000, ok); break;
            case SCROLL: h.scroll(st.a); s.later(900, ok); break;
            case BACK: h.back(); s.later(900, ok); break;
            case HOME: h.home(); s.later(900, ok); break;
            case WAIT: s.later(Math.min(20, Math.max(1, Integer.parseInt(st.a))) * 1000L, ok); break;
            default: h.command(st.a); settle(45_000, ok);
        }
    }

    /** Until the service has finished what it was given, questions to the person included. */
    private void settle(long ms, Runnable ok) {
        final int mine = run;
        final long end = SystemClock.uptimeMillis() + ms;
        s.main.postDelayed(new Runnable() {
            @Override public void run() {
                if (mine != Ultra.this.run) return;
                if (!h.idle() && SystemClock.uptimeMillis() < end) { s.main.postDelayed(this, 300); return; }
                s.main.postDelayed(() -> { if (mine == Ultra.this.run) ok.run(); }, 600);
            }
        }, 900);
    }

    private void tap(String label, int tries, Runnable ok, No no) {
        if (Fuzzy.normalize(label).matches("(the )?(first|top)( one| result| video| song| link| thing| item)?") && !lastSearch.isEmpty()) {
            h.tapFirstResult(lastSearch);
            settle(10_000, ok);
            return;
        }
        String off = Guard.app(h.front());
        if (off != null) { no.because(off); return; }
        final AccessibilityNodeInfo n = h.named(label);
        if (n == null) {
            if (tries <= 0) {
                if (Guard.chosen(label, "") == Guard.Say.GO && h.lookFor(label, () -> s.later(900, ok), no::because)) return;        // [feature: text reader] never for "pay" and the like
                no.because("I can't find “" + label + "” on the screen");
                return;
            }
            if (tries == 1) h.scroll("down");
            s.later(tries == 1 ? 1100 : 900, () -> tap(label, tries - 1, ok, no));
            return;
        }
        Guard.Say g = Guard.chosen(label, n.getViewIdResourceName());
        if (g == Guard.Say.NEVER) { no.because("I stop before “" + label + "”. That's for you to do"); return; }
        Runnable go = () -> { if (h.press(n)) s.later(900, ok); else no.because("Couldn't press “" + label + "”"); };
        if (g == Guard.Say.ASK) h.confirm("Press “" + label + "”?", "For: " + task, "Yes", go, () -> no.because("Not pressed. You didn't say yes")); else go.run();
    }

    // ---- WhatsApp

    private boolean groupMeant(String name) {
        String t = " " + Fuzzy.normalize(task) + " ", n = java.util.regex.Pattern.quote(Fuzzy.normalize(name));
        return t.matches(".* " + n + " (whatsapp )?group .*") || t.matches(".* group (called |named )?" + n + " .*");
    }

    private boolean inChat() { return h.front().equals(WA) && (h.node(ID + "entry", null) != null || h.node(ID + "conversation_contact_name", null) != null); }

    private String chatTitle() {
        AccessibilityNodeInfo t = h.node(ID + "conversation_contact_name", null);
        return t == null || t.getText() == null ? "" : t.getText().toString();
    }

    private static boolean fits(String said, String title) {
        String a = Fuzzy.normalize(said), b = Fuzzy.normalize(Contacts.latin(title));
        return !b.isEmpty() && Math.max(Fuzzy.score(a, b), Names.score(Names.tidy(said), Names.sound(Names.tidy(said)), new Names.Entry(b))) >= 0.75;
    }

    private void openChat(String name, Runnable ok, No no) {
        Contacts.Person p = groupMeant(name) ? null : Contacts.find(name).person;
        Runnable there = () -> { from = chatTitle().isEmpty() ? name : chatTitle(); s.later(700, ok); };
        if (p != null && p.onWhatsApp()) {
            if (!h.chatOf(p)) { no.because("Couldn't open WhatsApp"); return; }
            s.when(() -> inChat() && h.isChatOf(p), 9000, there, () -> no.because("Couldn't open " + p.name + "'s chat"));
            return;
        }
        // A group, or someone who isn't in the contacts: WhatsApp's own search.
        if (!h.fresh(WA)) { no.because("WhatsApp isn't installed"); return; }
        s.when(() -> h.front().equals(WA) && searchKey() != null, 7000, () -> {
            h.press(searchKey());
            s.when(() -> searchBox() != null, 4000, () -> {
                s.setText(searchBox(), name);
                final AccessibilityNodeInfo[] row = {null};
                s.later(900, () -> s.when(() -> (row[0] = bestRow(name)) != null, 5000, () -> {
                    h.press(row[0]);
                    s.when(this::inChat, 6000, there, () -> no.because("Couldn't open the chat “" + name + "”"));
                }, () -> no.because("There's no chat called “" + name + "”")));
            }, () -> no.because("Couldn't use WhatsApp's search"));
        }, () -> no.because("Couldn't find WhatsApp's search"));
    }

    private AccessibilityNodeInfo searchKey() {
        AccessibilityNodeInfo n = h.node(ID + "(my_search_bar|search_bar|menuitem_search|search_text.*|menuitem_search_.*)", null);
        return n != null ? n : h.node(null, "(ask meta ai or search|search)(…|\\.\\.\\.)?");
    }

    private AccessibilityNodeInfo searchBox() {
        final AccessibilityNodeInfo[] out = {null};
        s.walk((n, b) -> { if (n.isEditable() && !String.valueOf(n.getViewIdResourceName()).endsWith("id/entry") && (out[0] == null || n.isFocused())) out[0] = n; });
        return out[0];
    }

    private AccessibilityNodeInfo bestRow(String name) {
        final AccessibilityNodeInfo[] best = {null};
        final double[] score = {0.74};
        s.walk((n, b) -> {
            String id = n.getViewIdResourceName();
            if (id == null || n.getText() == null || !id.matches(ID + ".*(contact_name|row_name|contactpicker_row_name)")) return;
            String l = Fuzzy.normalize(Contacts.latin(n.getText().toString()));
            if (l.isEmpty() || Fuzzy.normalize(name).length() * 5 < l.length() * 2) return;
            String tidy = Names.tidy(name);
            double v = Math.max(Fuzzy.score(name, l), Names.score(tidy, Names.sound(tidy), new Names.Entry(l)));
            if (v > score[0] + 0.02) { score[0] = v; best[0] = n; }
        });
        return best[0];
    }

    /** The newest message of the open chat. With unread messages a chat opens at the first of those, so go to the end first. */
    private void takeLast(Runnable ok, No no) { toTheEnd(8, () -> {
        AccessibilityNodeInfo n = newest();
        if (n == null) { no.because("I can't see any message in this chat"); return; }
        Log.i(TalkService.TAG, "ultra took the last message, text=" + itIsText + " letters=" + it.length());
        note("From " + from + ": " + (itIsText ? "“" + (it.length() > 200 ? it.substring(0, 200) + "…" : it) + "”" : "something that isn't text"));
        ok.run();
    }); }

    private void toTheEnd(int tries, Runnable then) {
        AccessibilityNodeInfo down = h.node(ID + "(scroll_bottom.*|jump_to_bottom.*|scroll_to_bottom.*)", "(scroll|jump|go) to (the )?(bottom|latest|end|last).*");
        if (down == null || tries <= 0) { then.run(); return; }
        h.press(down);
        s.later(700, () -> toTheEnd(tries - 1, then));
    }

    /** Finds the lowest message on the screen, and remembers its words. */
    private AccessibilityNodeInfo newest() {
        final AccessibilityNodeInfo[] text = {null}, stamp = {null};
        final int[] textLow = {-1}, stampLow = {-1};
        AccessibilityNodeInfo box = h.node(ID + "entry", null);
        final Rect e = new Rect(0, 0, 0, Integer.MAX_VALUE);
        if (box != null) box.getBoundsInScreen(e);
        final int floor = box == null ? Integer.MAX_VALUE : e.top;
        s.walk((n, b) -> {
            String id = n.getViewIdResourceName();
            if (id == null || b.top >= floor) return;
            if (id.matches(ID + "(message_text|caption|quoted_text_dummy)") && n.getText() != null && b.bottom >= textLow[0]) { textLow[0] = b.bottom; text[0] = n; }
            if (id.matches(ID + "(date|date_wrapper)") && b.bottom >= stampLow[0]) { stampLow[0] = b.bottom; stamp[0] = n; }
        });
        float dp = s.getResources().getDisplayMetrics().density;
        // The time sits at the bottom of each message. If the lowest time is well under the lowest text, the newest thing is a photo or a file.
        itIsText = text[0] != null && stampLow[0] - textLow[0] < 56 * dp;
        it = itIsText ? text[0].getText().toString().replaceAll("[\\u200B-\\u200F\\u2060\\uFEFF]+", "").trim() : "";
        return itIsText ? text[0] : stamp[0] != null ? stamp[0] : text[0];
    }

    /** Holds the message, WhatsApp's own Forward, the person's name, and then the question before it goes. */
    private void forward(String name, Runnable ok, No no) {
        if (!inChat()) {                                                     // it's the second person: back to where the message is
            if (from.isEmpty()) { no.because("There's nothing to forward yet"); return; }
            openChat(from, () -> toTheEnd(8, () -> forward(name, ok, no)), no);
            return;
        }
        final String was = it;
        AccessibilityNodeInfo n = newest();
        if (n == null) { no.because("I can't see the message any more"); return; }
        if (!was.isEmpty() && !it.equals(was)) Log.i(TalkService.TAG, "ultra: a newer message came in meanwhile");
        h.hold(n);
        s.when(() -> forwardKey() != null, 3500, () -> {
            h.press(forwardKey());
            s.when(() -> h.front().equals(WA) && forwardKey() == null && (h.node(ID + ".*(contactpicker_row_name|contact_name|row_name)", null) != null || searchKey() != null), 5000,
                    () -> choose(name, ok, no), () -> no.because("WhatsApp didn't show who to forward to"));
        }, () -> no.because("Couldn't pick up the message to forward it"));
    }

    private AccessibilityNodeInfo forwardKey() {
        AccessibilityNodeInfo n = h.node(ID + "menuitem_forward.*", null);
        return n != null ? n : h.node(null, "forward( message| messages)?");
    }

    private void choose(String name, Runnable ok, No no) {
        Contacts.Person p = Contacts.find(name).person;
        final String look = p == null || groupMeant(name) ? name : p.name;
        Runnable out = () -> leave(4);
        Runnable pick = () -> {
            final AccessibilityNodeInfo[] row = {null};
            s.when(() -> (row[0] = bestRow(look)) != null, 5000, () -> {
                final String exact = row[0].getText().toString();
                h.press(row[0]);
                s.when(() -> h.node(ID + "send.*", "send") != null, 4000, () -> h.confirm("Forward to " + exact + "?", (it.isEmpty() ? "The newest thing" : "“" + (it.length() > 220 ? it.substring(0, 220) + "…" : it) + "”") + " from " + from, "Forward", () -> {
                    if (TestRun.held(s, "send", "forwarding to " + exact)) { out.run(); s.later(1500, ok); return; }
                    if (!h.press(h.node(ID + "send.*", "send"))) { no.because("Couldn't find the send button"); return; }
                    s.later(1200, () -> {
                        // A photo or file gets one more page before it goes.
                        if (h.node(ID + ".*contactpicker_row_name", null) == null && h.node(ID + "entry", null) == null && h.node(ID + "send.*", "send") != null) h.press(h.node(ID + "send.*", "send"));
                        note("Forwarded to " + exact);
                        s.later(700, ok);
                    });
                }, () -> { out.run(); no.because("Not forwarded. You didn't say yes"); }), () -> { out.run(); no.because("Couldn't choose " + exact); });
            }, () -> { out.run(); no.because("There's nobody called “" + look + "” to forward to"); });
        };
        AccessibilityNodeInfo key = searchKey();
        if (key == null) { pick.run(); return; }
        h.press(key);
        s.when(() -> searchBox() != null, 3500, () -> { s.setText(searchBox(), look); s.later(900, pick); }, pick);
    }

    /** Out of the forward page and the selected message, without sending. */
    private void leave(int tries) {
        if (tries <= 0 || h.node(ID + "entry", null) != null && forwardKey() == null) return;
        h.back();
        s.main.postDelayed(() -> leave(tries - 1), 450);
    }

    private void message(String name, String text, Runnable ok, No no) {
        if (text.trim().isEmpty()) { no.because("There's no text to send"); return; }
        final String keep = from;
        openChat(name, () -> {
            final String who = from;
            from = keep.isEmpty() ? from : keep;
            AccessibilityNodeInfo box = h.node(ID + "entry", null);
            if (box == null || !box.isEditable()) { no.because("I can't write in that chat"); return; }
            s.setText(box, text);
            s.when(() -> { AccessibilityNodeInfo b = h.node(ID + "entry", null); return b != null && String.valueOf(b.getText()).replaceAll("\\s+", "").equals(text.replaceAll("\\s+", "")) && h.node(ID + "send", "send") != null; }, 3000,
                    () -> h.confirm("Send to " + who + "?", "“" + (text.length() > 220 ? text.substring(0, 220) + "…" : text) + "”", "Send", () -> {
                        AccessibilityNodeInfo b = h.node(ID + "entry", null);
                        if (TestRun.held(s, "send", "ultra message to " + who)) { if (b != null) s.setText(b, ""); s.later(300, ok); return; }
                        if (b == null || !String.valueOf(b.getText()).replaceAll("\\s+", "").equals(text.replaceAll("\\s+", "")) || !chatTitle().isEmpty() && !fits(who, chatTitle())) { no.because("Not sent, because the chat changed"); return; }
                        if (!h.press(h.node(ID + "send", "send"))) { no.because("Couldn't find the send button"); return; }
                        note("Sent to " + who);
                        s.later(900, ok);
                    }, () -> { AccessibilityNodeInfo b = h.node(ID + "entry", null); if (b != null && TestRun.active(s)) s.setText(b, ""); no.because("Not sent. It's still written in the chat"); }),
                    () -> no.because("Couldn't write the message"));
        }, no);
    }

    // ------------------------------------------------------------------ step by step with a strong model

    private void stepByStep(Mind m, Script.Step stuckAt) {
        final int mine = run;
        final String goal = stuckAt == null || at <= 1 ? task : task + "\n(Already done: " + done() + ". Not possible that way: " + stuckAt.plain() + ")";
        asked = m;
        h.say("Working it out with " + m.name() + "…");
        stepping = true;
        note("Step by step with " + m.name());
        mind.execute(() -> {
            Agent.End e;
            try { e = new Agent(new AgentPhone(s, h, () -> mine != run), m).run(goal); }
            catch (Exception x) { e = new Agent.End(false, x.getMessage() == null ? x.toString() : x.getMessage(), 0); }
            final Agent.End end = e;
            s.main.post(() -> { asked = null; if (mine == run) end(end.done, end.say); });
        });
    }

    private String done() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < at - 1; i++) b.append(b.length() == 0 ? "" : ", ").append(plan.steps.get(i).plain());
        return b.toString();
    }

    void close() { stop("Talkpoint stopped"); mind.shutdownNow(); }
}
