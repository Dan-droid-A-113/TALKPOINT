package com.talkpoint;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Number mode: numbers on everything that can be tapped, and new ones by themselves on every new
 * screen, until the person says stop.
 *
 * [feature: number mode] Everything about it is here. TalkService only calls it at the places
 * marked "number mode".
 */
final class NumberMode {

    /** What it needs from the service. */
    interface Screen {
        List<TalkService.Target> tappable();
        void draw(List<TalkService.Target> t);
        boolean busyDrawing();        // the grid, a choice or numbered words are on show
        boolean hearing();            // words are coming in right now
    }

    private static final Pattern START = Pattern.compile("(?:(?:turn|switch) on |start |open |enter |go to |use |keep )?(?:the )?numbers? (?:mode|mood|mod|moat|more|made)(?: on)?|"
            + "(?:always |keep )(?:show(?:ing)? )?(?:the )?numbers(?: on)?(?: every ?where| all the time| always)?|numbers on|show numbers (?:always|all the time|every ?where|on every (?:screen|page))");
    private static final Pattern STOP = Pattern.compile("(?:(?:turn|switch) off |stop |exit |leave |close |end |quit )(?:the )?numbers?(?: (?:mode|mood|mod|moat|more|made))?|(?:the )?numbers? (?:mode|mood|mod|moat|more|made) off|"
            + "(?:hide|remove|clear) (?:the |all )?numbers|numbers off|no (?:more )?numbers");

    /** 1 to start, -1 to stop, 0 when it's about something else. */
    static int asked(String said) {
        String s = Fuzzy.normalize(said).replaceFirst("^(please |can you |could you |ok |okay )+", "").replaceFirst("( please| now)+$", "");
        return START.matcher(s).matches() ? 1 : STOP.matcher(s).matches() ? -1 : 0;
    }

    private static final long SETTLE = 300, LATEST = 900, GAP = 600, IDLE = 10 * 60_000;

    private final TalkService s;
    private final Screen screen;
    private final Handler main;
    private boolean on;
    private int eventsBefore;                  // what Android told the service about before number mode
    private long waitingSince, lastLook, usedAt, changedAt, took;
    private int quiet, held;                   // looks in a row that found nothing new; times it waited for someone talking
    private List<TalkService.Target> shown = Collections.emptyList(), before = Collections.emptyList();

    NumberMode(TalkService s, Handler main, Screen screen) { this.s = s; this.main = main; this.screen = screen; }

    boolean on() { return on; }

    int count() { return shown.size(); }

    void start() {
        usedAt = SystemClock.uptimeMillis();
        quiet = 0;
        if (!on) {
            on = true;
            listen(true);
            Log.i(TalkService.TAG, "number mode on");
        }
        shown = Collections.emptyList();
        look();
    }

    void stop(String why) {
        main.removeCallbacks(look);
        main.removeCallbacks(late);
        if (!on) return;
        on = false;
        shown = before = Collections.emptyList();
        listen(false);
        Log.i(TalkService.TAG, "number mode off (" + why + ")");
    }

    /** Scrolling and pages that fill in slowly are only reported while numbers are on. The rest of the time they cost nothing. */
    private void listen(boolean more) {
        try {
            AccessibilityServiceInfo i = s.getServiceInfo();
            if (i == null) return;
            if (more) {
                eventsBefore = i.eventTypes;
                i.eventTypes |= AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED | AccessibilityEvent.TYPE_WINDOWS_CHANGED | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED | AccessibilityEvent.TYPE_VIEW_SCROLLED;
            } else i.eventTypes = eventsBefore == 0 ? AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED : eventsBefore;
            s.setServiceInfo(i);
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "number mode: " + e); }
    }

    /** Something on the screen changed. */
    void event(AccessibilityEvent e) {
        if (!on) return;
        int t = e.getEventType();
        CharSequence from = e.getPackageName();
        if (from != null && from.toString().equals(s.getPackageName()) && t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        // The clock and signal bars change all the time.
        if (t == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && from != null && from.toString().equals("com.android.systemui")) return;
        if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || t == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            quiet = 0;
            // Pages often show up before what's on them does.
            main.removeCallbacks(late);
            main.postDelayed(late, 1500);
        } else if (t == AccessibilityEvent.TYPE_VIEW_SCROLLED) quiet = 0;
        soon(SETTLE);
    }

    private final Runnable late = () -> soon(0);

    /** Looks again shortly, once things have stopped moving. A video that never stops moving is looked at less and less. */
    void soon(long ms) {
        if (!on) return;
        long now = SystemClock.uptimeMillis();
        if (waitingSince == 0) waitingSince = now;
        long gap = Math.max(Math.min(4000, GAP << Math.min(3, Math.max(0, quiet - 2))), took > 700 ? Math.min(20_000, 5 * took) : 0);             // a page that takes long to look at is looked at less
        long wait = Math.min(ms, Math.max(0, LATEST - (now - waitingSince)));
        wait = Math.max(wait, lastLook + gap - now);
        main.removeCallbacks(look);
        main.postDelayed(look, Math.max(0, wait));
    }

    private final Runnable look = this::look;

    private void look() {
        main.removeCallbacks(look);
        if (!on) return;
        long now = SystemClock.uptimeMillis();
        if (now - usedAt > IDLE) { stop("not used for 10 minutes"); screen.draw(Collections.emptyList()); return; }
        if (screen.busyDrawing()) { waitingSince = 0; main.postDelayed(look, 1000); return; }
        // Numbers mustn't move while someone is saying one.
        if (screen.hearing() && held < 4) { held++; main.postDelayed(look, 300); return; }
        held = 0;
        waitingSince = 0;
        lastLook = now;
        List<TalkService.Target> found = screen.tappable();
        took = SystemClock.uptimeMillis() - now;
        if (same(found, shown)) { quiet++; screen.draw(shown = found); return; }
        quiet = 0;
        before = shown;
        shown = found;
        changedAt = SystemClock.uptimeMillis();
        screen.draw(found);
        Log.i(TalkService.TAG, "number mode: " + found.size() + " numbers, found in " + (changedAt - now) + " ms");
    }

    private static boolean same(List<TalkService.Target> a, List<TalkService.Target> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).bounds.equals(b.get(i).bounds) || !a.get(i).label.equals(b.get(i).label)) return false;
        return true;
    }

    /**
     * What number n meant when the person began to say it. When the numbers changed in the middle
     * of the word, the ones they were looking at count, as long as that thing is still there.
     */
    TalkService.Target pick(int n, long spokeAt) {
        usedAt = SystemClock.uptimeMillis();
        List<TalkService.Target> use = shown;
        if (spokeAt > 0 && spokeAt < changedAt && usedAt - changedAt < 3000 && n <= before.size()) {
            TalkService.Target old = before.get(n - 1);
            Rect now = new Rect();
            if (old.node == null) return n <= use.size() ? use.get(n - 1) : null;             // [feature: look at the screen] only the picture showed it
            if (old.node.refresh() && old.node.isVisibleToUser()) { old.node.getBoundsInScreen(now); if (now.equals(old.bounds)) use = before; }
        }
        return n < 1 || n > use.size() ? null : use.get(n - 1);
    }

    List<TalkService.Target> now() { return new ArrayList<>(shown); }
}
