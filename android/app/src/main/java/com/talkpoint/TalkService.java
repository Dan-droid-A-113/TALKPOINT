package com.talkpoint;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.telecom.TelecomManager;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Listens all the time, turns speech into taps, swipes and typing, and draws the overlay.
 * Runs as an accessibility service, which is the only way an Android app may touch other apps.
 */
public class TalkService extends AccessibilityService {

    static volatile boolean running;
    static final String PREFS = "talkpoint";
    static final String PREF_QUIET = "quiet_chime";

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private Overlay overlay;
    private SpeechRecognizer rec;
    private boolean onDeviceFailed;
    private boolean sleeping;
    private boolean busy;            // a recognition session is open
    private int errorsInARow;

    /** What each number on screen points at, in NUMBERS or CHOICES mode. */
    private final List<Target> shown = new ArrayList<>();

    private final Map<String, ComponentName> apps = new HashMap<>();
    private long appsLoadedAt;

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onServiceConnected() {
        running = true;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        overlay = new Overlay(this);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        wm.addView(overlay, lp);
        overlay.setEar(Overlay.Ear.LISTENING);
        overlay.say("Talkpoint is on. Say help for commands");
        listenSoon(400);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        // A new screen makes old numbers point at the wrong things.
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && (overlay.mode == Overlay.Mode.NUMBERS || overlay.mode == Overlay.Mode.CHOICES)) {
            main.postDelayed(() -> {
                if (overlay.mode == Overlay.Mode.NUMBERS) showNumbers(false);
                else { shown.clear(); overlay.clearMarks(); }
            }, 350);
        }
    }

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        if (rec != null) rec.destroy();
        if (overlay != null) wm.removeView(overlay);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ listening

    private void listenSoon(long delayMs) {
        main.removeCallbacks(listenTask);
        main.postDelayed(listenTask, delayMs);
    }

    private final Runnable listenTask = this::listen;

    private void listen() {
        if (busy) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            overlay.setEar(Overlay.Ear.SLEEPING);
            overlay.say("Open Talkpoint and allow the microphone");
            listenSoon(5000);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            overlay.say("No speech recognizer found. Install or update the Google app");
            listenSoon(10000);
            return;
        }
        if (rec == null) {
            if (Build.VERSION.SDK_INT >= 31 && !onDeviceFailed
                    && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                rec = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
            } else {
                rec = SpeechRecognizer.createSpeechRecognizer(this);
            }
            rec.setRecognitionListener(listener);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700);
        quietChime(true);
        busy = true;
        rec.startListening(i);
        main.postDelayed(() -> quietChime(false), 700);
    }

    private boolean chimeMuted;

    /** Optional: hush the beep some phones play every time listening restarts. */
    private void quietChime(boolean mute) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!p.getBoolean(PREF_QUIET, false)) return;
        if (mute == chimeMuted) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int dir = mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0);
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0);
        } catch (SecurityException ignored) {
            // Some phones tie notification volume to Do Not Disturb. Leave the chime on.
        }
        chimeMuted = mute;
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) {
            overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
        }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float db) { if (!sleeping) overlay.setLevel(db); }
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() { if (!sleeping) overlay.setEar(Overlay.Ear.WORKING); }
        @Override public void onPartialResults(Bundle b) {}
        @Override public void onEvent(int type, Bundle b) {}

        @Override public void onResults(Bundle b) {
            busy = false;
            errorsInARow = 0;
            List<String> heard = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (heard != null && !heard.isEmpty()) {
                try { handle(heard); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
            }
            overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
            listenSoon(150);
        }

        @Override public void onError(int error) {
            busy = false;
            quietChime(false);
            overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
            long delay;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    delay = 100;
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    overlay.say("Open Talkpoint and allow the microphone");
                    delay = 5000;
                    break;
                case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
                case 13: // ERROR_LANGUAGE_UNAVAILABLE: offline pack not downloaded
                    onDeviceFailed = true;
                    resetRecognizer();
                    delay = 200;
                    break;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    overlay.say("No internet for speech. Download offline speech in Settings");
                    delay = 3000;
                    break;
                default: // busy, client, audio: start over with a fresh recognizer
                    resetRecognizer();
                    delay = 600;
            }
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                errorsInARow++;
                if (errorsInARow > 6) delay = Math.max(delay, 4000);
            }
            listenSoon(delay);
        }
    };

    private void resetRecognizer() {
        if (rec != null) { rec.destroy(); rec = null; }
    }

    // ------------------------------------------------------------------ commands

    private static final Pattern MOVE = Pattern.compile(
            "^(?:move |go )?(?:cursor |pointer )?(up|down|left|right)( a bit| a little| a lot| more| slightly)?$");
    private static final Pattern SCROLL = Pattern.compile(
            "^(scroll|swipe|page|flick) (up|down|left|right)( a bit| a little| a lot| more)?$");
    private static final Pattern TYPE = Pattern.compile("^(?:type|write|dictate|enter text) (.+)$");
    private static final Pattern OPEN = Pattern.compile("^(?:open|launch|start) (app |the app )?(.+)$");
    private static final Pattern TAP_NAME = Pattern.compile(
            "^(press and hold|long press|double tap|go to|tap|click|press|select|touch|hit|choose)(?: on)?(?: the)? (.+?)(?: button| icon)?$");
    private static final Pattern NUM_ACTION = Pattern.compile(
            "^(tap|click|press|select|choose|pick|long press|double tap|open)? ?(.+)$");

    private void handle(List<String> alternatives) {
        // Prefer the first guess that is a known command; otherwise use the top guess.
        for (String alt : alternatives) {
            String t = clean(alt);
            if (sleeping ? isWake(t) : isCommand(t)) { run(t, alt); return; }
        }
        if (!sleeping) run(clean(alternatives.get(0)), alternatives.get(0));
    }

    private static String clean(String s) {
        String t = Fuzzy.normalize(s);
        t = t.replaceAll("^(please |can you |could you |ok |okay |hey talkpoint |talkpoint )+", "");
        t = t.replaceAll("( please| now| for me)+$", "");
        return t.trim();
    }

    private static boolean isWake(String t) {
        return t.matches("(wake up|start listening|talkpoint wake up|resume|i'm back)");
    }

    private boolean isCommand(String t) {
        if (Fuzzy.number(NUM_ACTION.matcher(t).replaceFirst("$2")) >= 0 && overlay.mode != Overlay.Mode.NONE) return true;
        return t.matches("(back|go back|home|go home|recents|recent apps|switch apps|notifications|show notifications|"
                + "quick settings|lock|lock screen|lock phone|screenshot|take screenshot|power menu|"
                + "show numbers|numbers|show labels|hide numbers|show grid|grid|hide grid|cancel|never mind|done|"
                + "show cursor|cursor|hide cursor|tap|click|tap here|click here|long press|double tap|"
                + "help|what can i say|stop listening|go to sleep|sleep|send|send it|enter|press enter|"
                + "clear text|clear|delete word|delete last word|backspace|volume up|volume down|"
                + "answer|answer call|answer the call|pick up|hang up|end call|reject call|decline)")
                || MOVE.matcher(t).matches() || SCROLL.matcher(t).matches() || TYPE.matcher(t).matches()
                || OPEN.matcher(t).matches() || TAP_NAME.matcher(t).matches();
    }

    private void run(String t, String raw) {
        if (t.isEmpty()) return;
        if (sleeping) {
            if (isWake(t)) { sleeping = false; overlay.setEar(Overlay.Ear.LISTENING); overlay.say("Listening"); }
            return;
        }
        overlay.helpShown = false;

        switch (t) {
            case "stop listening": case "go to sleep": case "sleep":
                sleeping = true; clearMarks(); overlay.setEar(Overlay.Ear.SLEEPING);
                overlay.say("Asleep. Say wake up"); return;
            case "help": case "what can i say":
                overlay.helpShown = true; overlay.invalidate();
                main.postDelayed(() -> { overlay.helpShown = false; overlay.invalidate(); }, 12000);
                return;
            case "cancel": case "never mind": case "done": case "hide numbers": case "hide grid":
                clearMarks(); overlay.cursorShown = false; overlay.say("Cleared"); return;
            case "back": case "go back": global(GLOBAL_ACTION_BACK, "Back"); return;
            case "home": case "go home": global(GLOBAL_ACTION_HOME, "Home"); return;
            case "recents": case "recent apps": case "switch apps": global(GLOBAL_ACTION_RECENTS, "Recent apps"); return;
            case "notifications": case "show notifications": global(GLOBAL_ACTION_NOTIFICATIONS, "Notifications"); return;
            case "quick settings": global(GLOBAL_ACTION_QUICK_SETTINGS, "Quick settings"); return;
            case "power menu": global(GLOBAL_ACTION_POWER_DIALOG, "Power menu"); return;
            case "lock": case "lock screen": case "lock phone":
                if (Build.VERSION.SDK_INT >= 28) global(GLOBAL_ACTION_LOCK_SCREEN, "Locked"); return;
            case "screenshot": case "take screenshot":
                if (Build.VERSION.SDK_INT >= 28) global(GLOBAL_ACTION_TAKE_SCREENSHOT, "Screenshot taken"); return;
            case "show numbers": case "numbers": case "show labels": showNumbers(true); return;
            case "show grid": case "grid": showGrid(); return;
            case "show cursor": case "cursor": showCursor(); return;
            case "hide cursor": overlay.cursorShown = false; overlay.invalidate(); return;
            case "tap": case "click": case "tap here": case "click here": tapCursor(Action.TAP); return;
            case "long press": tapCursor(Action.LONG); return;
            case "double tap": tapCursor(Action.DOUBLE); return;
            case "send": case "send it": send(); return;
            case "enter": case "press enter": enter(); return;
            case "clear text": case "clear": editText(""); return;
            case "delete word": case "delete last word": deleteWord(); return;
            case "backspace": backspace(); return;
            case "volume up": volume(AudioManager.ADJUST_RAISE); return;
            case "volume down": volume(AudioManager.ADJUST_LOWER); return;
            case "answer": case "answer call": case "answer the call": case "pick up": answerCall(); return;
            case "hang up": case "end call": case "reject call": case "decline": endCall(); return;
        }

        // A number picks a label, a choice, or a grid cell.
        Matcher nm = NUM_ACTION.matcher(t);
        if (nm.matches() && overlay.mode != Overlay.Mode.NONE) {
            int n = Fuzzy.number(nm.group(2));
            if (n >= 0) { pickNumber(n, nm.group(1)); return; }
        }

        Matcher m = MOVE.matcher(t);
        if (m.matches()) { moveCursor(m.group(1), m.group(2)); return; }
        m = SCROLL.matcher(t);
        if (m.matches()) { scroll(m.group(1), m.group(2), m.group(3)); return; }
        m = TYPE.matcher(t);
        if (m.matches()) { typeText(rawTail(raw, m.group(1))); return; }
        m = OPEN.matcher(t);
        if (m.matches()) { open(m.group(2), m.group(1) != null); return; }
        m = TAP_NAME.matcher(t);
        if (m.matches()) {
            String verb = m.group(1);
            Action a = verb.startsWith("long") || verb.startsWith("press and") ? Action.LONG
                    : verb.equals("double tap") ? Action.DOUBLE : Action.TAP;
            tapByName(m.group(2), a, true);
            return;
        }

        // Just a name on its own, like "Send": tap it only if it is clearly on screen.
        if (!tapByName(t, Action.TAP, false)) overlay.say("Heard “" + raw + "”. Say help for commands");
    }

    /** Keeps the user's own capitals and punctuation for typing, minus the leading "type". */
    private static String rawTail(String raw, String cleanedTail) {
        String r = raw.trim().replaceFirst("(?i)^(please |can you |could you )*(type|write|dictate|enter text)[:,]?\\s+", "");
        return r.isEmpty() ? cleanedTail : r;
    }

    // ------------------------------------------------------------------ screen contents

    enum Action { TAP, LONG, DOUBLE }

    static final class Target {
        final AccessibilityNodeInfo node;
        final Rect bounds;
        final String label;
        double score;
        Target(AccessibilityNodeInfo n, Rect b, String l) { node = n; bounds = b; label = l; }
    }

    private Rect screen() {
        if (Build.VERSION.SDK_INT >= 30) return wm.getCurrentWindowMetrics().getBounds();
        Point p = new Point();
        wm.getDefaultDisplay().getRealSize(p);
        return new Rect(0, 0, p.x, p.y);
    }

    private List<AccessibilityNodeInfo> roots() {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null) out.add(r);
            }
        } catch (RuntimeException ignored) {}
        if (out.isEmpty()) {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null) out.add(r);
        }
        return out;
    }

    private interface Visitor { void visit(AccessibilityNodeInfo n, Rect b); }

    private void walk(Visitor v) {
        Rect scr = screen();
        int[] budget = {4000};
        for (AccessibilityNodeInfo r : roots()) walk(r, v, scr, 0, budget);
    }

    private void walk(AccessibilityNodeInfo n, Visitor v, Rect scr, int depth, int[] budget) {
        if (n == null || depth > 60 || budget[0]-- <= 0) return;
        if (!n.isVisibleToUser()) return;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (!b.isEmpty() && Rect.intersects(b, scr)) v.visit(n, b);
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), v, scr, depth + 1, budget);
    }

    private static String ownLabel(AccessibilityNodeInfo n) {
        CharSequence s = n.getText();
        if (s == null || s.length() == 0) s = n.getContentDescription();
        if ((s == null || s.length() == 0) && Build.VERSION.SDK_INT >= 26) s = n.getHintText();
        if ((s == null || s.length() == 0) && Build.VERSION.SDK_INT >= 28) s = n.getTooltipText();
        return s == null ? "" : s.toString();
    }

    private static boolean actionable(AccessibilityNodeInfo n) {
        return n.isClickable() || n.isLongClickable() || n.isEditable() || n.isCheckable();
    }

    private void clearMarks() {
        shown.clear();
        overlay.clearMarks();
    }

    private void showNumbers(boolean announce) {
        clearMarks();
        List<Target> list = new ArrayList<>();
        walk((n, b) -> {
            if (!actionable(n)) return;
            for (Target t : list) if (t.bounds.equals(b)) return;   // same thing nested twice
            list.add(new Target(n, b, ownLabel(n)));
        });
        // Reading order: top to bottom, then left to right.
        list.sort((a, c) -> Math.abs(a.bounds.top - c.bounds.top) > 12
                ? Integer.compare(a.bounds.top, c.bounds.top) : Integer.compare(a.bounds.left, c.bounds.left));
        for (int i = 0; i < list.size() && i < 120; i++) shown.add(list.get(i));
        if (shown.isEmpty()) { overlay.say("Nothing to tap here. Try show grid"); return; }
        overlay.mode = Overlay.Mode.NUMBERS;
        for (Target t : shown) overlay.items.add(t.bounds);
        overlay.invalidate();
        if (announce) overlay.say("Say a number");
    }

    /** Finds what the user named. Acts if one thing clearly matches, numbers the options if several do. */
    private boolean tapByName(String name, Action action, boolean explicit) {
        name = name.replaceFirst("^(the|a|an) ", "");
        final String q = name;
        Map<String, Target> best = new HashMap<>();
        walk((n, b) -> {
            String label = ownLabel(n);
            if (label.isEmpty()) return;
            double s = Fuzzy.score(q, label);
            if (s < 0.7) return;
            AccessibilityNodeInfo target = n;
            for (int up = 0; up < 6 && target != null && !actionable(target); up++) target = target.getParent();
            if (target == null) target = n;
            Rect tb = new Rect();
            target.getBoundsInScreen(tb);
            String key = tb.flattenToString();
            Target prev = best.get(key);
            if (prev == null || prev.score < s) {
                Target t = new Target(target, tb, label);
                t.score = s;
                best.put(key, t);
            }
        });
        List<Target> found = new ArrayList<>(best.values());
        found.sort((a, b) -> Double.compare(b.score, a.score));
        // "the chat box", "search bar", "message field": a text box usually has no such words on it.
        if ((found.isEmpty() || found.get(0).score < 0.9) && name.matches(".*\\b(box|field|bar|input)$")) {
            List<Target> boxes = new ArrayList<>();
            walk((n, b) -> { if (n.isEditable() && boxes.size() < 9) boxes.add(new Target(n, b, ownLabel(n))); });
            if (boxes.size() == 1) { act(boxes.get(0), action); return true; }
            if (boxes.size() > 1) { showChoices(boxes); return true; }
        }
        if (found.isEmpty()) {
            if (explicit) overlay.say("Couldn't find “" + name + "”. Try show numbers");
            return false;
        }
        Target top = found.get(0);
        double floor = explicit ? 0.72 : 0.9;
        if (top.score < floor) {
            if (explicit) overlay.say("Couldn't find “" + name + "”. Try show numbers");
            return false;
        }
        List<Target> close = new ArrayList<>();
        for (Target t : found) if (t.score >= top.score - 0.06 && close.size() < 9) close.add(t);
        if (close.size() == 1) {
            act(top, action);
            return true;
        }
        showChoices(close);
        return true;
    }

    private void showChoices(List<Target> list) {
        clearMarks();
        shown.addAll(list);
        overlay.mode = Overlay.Mode.CHOICES;
        for (Target t : list) overlay.items.add(t.bounds);
        overlay.invalidate();
        overlay.say(list.size() + " matches. Say a number");
    }

    private void pickNumber(int n, String verb) {
        Action a = verb == null ? Action.TAP : verb.startsWith("long") ? Action.LONG
                : verb.startsWith("double") ? Action.DOUBLE : Action.TAP;
        if (overlay.mode == Overlay.Mode.GRID) {
            if (n < 1 || n > 9) { overlay.say("Say 1 to 9"); return; }
            Rect cell = Overlay.cell(overlay.grid, n);
            if (verb != null) {                     // "tap 5": tap that cell straight away
                clearMarks();
                gestureTap(cell.centerX(), cell.centerY(), a);
                overlay.say("Tapped " + n);
                return;
            }
            overlay.grid.set(cell);
            overlay.cursorShown = true;
            overlay.cursorX = cell.centerX(); overlay.cursorY = cell.centerY();
            float dp = getResources().getDisplayMetrics().density;
            if (cell.width() < 84 * dp || cell.height() < 84 * dp) {
                overlay.mode = Overlay.Mode.NONE;
                overlay.say("Say tap, or move the cursor");
            } else {
                overlay.say("Say a number to zoom, or tap");
            }
            overlay.invalidate();
            return;
        }
        if (n < 1 || n > shown.size()) { overlay.say("No number " + n + " on screen"); return; }
        Target t = shown.get(n - 1);
        clearMarks();
        act(t, a);
    }

    private void act(Target t, Action a) {
        String name = t.label.isEmpty() ? "it" : t.label;
        if (name.length() > 40) name = name.substring(0, 40) + "…";
        boolean done = false;
        AccessibilityNodeInfo n = t.node;
        n.refresh();
        if (a == Action.TAP && n.isClickable()) done = n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (a == Action.LONG && n.isLongClickable()) done = n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
        if (!done) gestureTap(t.bounds.centerX(), t.bounds.centerY(), a);
        overlay.say((a == Action.LONG ? "Long pressed " : a == Action.DOUBLE ? "Double tapped " : "Tapped ") + name);
    }

    // ------------------------------------------------------------------ grid and cursor

    private void showGrid() {
        clearMarks();
        overlay.grid.set(screen());
        overlay.mode = Overlay.Mode.GRID;
        overlay.cursorShown = false;
        overlay.invalidate();
        overlay.say("Say a number to zoom in");
    }

    private void showCursor() {
        Rect s = screen();
        if (!overlay.cursorShown) { overlay.cursorX = s.centerX(); overlay.cursorY = s.centerY(); }
        overlay.cursorShown = true;
        overlay.invalidate();
        overlay.say("Say up, down, left, right, then tap");
    }

    private void moveCursor(String dir, String amount) {
        if (!overlay.cursorShown) showCursor();
        Rect s = screen();
        float step = s.width() / 10f;
        if (amount != null) {
            amount = amount.trim();
            if (amount.equals("a bit") || amount.equals("a little") || amount.equals("slightly")) step *= 0.4f;
            else step *= 2.5f;
        }
        int dx = 0, dy = 0;
        switch (dir) {
            case "up": dy = -1; break;
            case "down": dy = 1; break;
            case "left": dx = -1; break;
            case "right": dx = 1; break;
        }
        overlay.cursorX = Math.max(s.left, Math.min(s.right - 1, (int) (overlay.cursorX + dx * step)));
        overlay.cursorY = Math.max(s.top, Math.min(s.bottom - 1, (int) (overlay.cursorY + dy * step)));
        overlay.invalidate();
    }

    private void tapCursor(Action a) {
        if (!overlay.cursorShown) {
            overlay.say(overlay.mode == Overlay.Mode.NONE
                    ? "Say show numbers, show grid or show cursor first" : "Say a number first");
            return;
        }
        gestureTap(overlay.cursorX, overlay.cursorY, a);
        overlay.say(a == Action.LONG ? "Long pressed" : a == Action.DOUBLE ? "Double tapped" : "Tapped");
    }

    // ------------------------------------------------------------------ gestures

    private void gestureTap(int x, int y, Action a) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.Builder g = new GestureDescription.Builder();
        if (a == Action.DOUBLE) {
            g.addStroke(new GestureDescription.StrokeDescription(p, 0, 40));
            g.addStroke(new GestureDescription.StrokeDescription(p, 140, 40));
        } else {
            g.addStroke(new GestureDescription.StrokeDescription(p, 0, a == Action.LONG ? 900 : 50));
        }
        dispatchGesture(g.build(), null, null);
    }

    private void swipe(float x1, float y1, float x2, float y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription.Builder g = new GestureDescription.Builder();
        g.addStroke(new GestureDescription.StrokeDescription(p, 0, ms));
        dispatchGesture(g.build(), null, null);
    }

    /** "scroll down" moves the page down, so the finger moves up. "swipe left" moves the finger left. */
    private void scroll(String verb, String dir, String amount) {
        Rect s = screen();
        float cx = overlay.cursorShown ? overlay.cursorX : s.centerX();
        float cy = overlay.cursorShown ? overlay.cursorY : s.centerY();
        float reach = 0.22f;
        long ms = 320;
        if (amount != null) {
            amount = amount.trim();
            if (amount.equals("a bit") || amount.equals("a little")) { reach = 0.1f; ms = 400; }
            else { reach = 0.38f; ms = 180; }
        }
        boolean finger = verb.equals("swipe") || verb.equals("flick");
        float sign;
        boolean vertical = dir.equals("up") || dir.equals("down");
        if (finger) sign = (dir.equals("down") || dir.equals("right")) ? 1 : -1;
        else sign = (dir.equals("down") || dir.equals("right")) ? -1 : 1;
        if (vertical) {
            float d = s.height() * reach;
            float y0 = Math.max(s.top + d, Math.min(s.bottom - d, cy));
            swipe(cx, y0 - sign * d, cx, y0 + sign * d, ms);
        } else {
            float d = s.width() * reach;
            float x0 = Math.max(s.left + d, Math.min(s.right - d, cx));
            swipe(x0 - sign * d, cy, x0 + sign * d, cy, ms);
        }
        overlay.say((finger ? "Swiped " : "Scrolled ") + dir);
    }

    private void global(int action, String done) {
        clearMarks();
        overlay.cursorShown = false;
        if (performGlobalAction(action)) overlay.say(done);
        else overlay.say("This phone doesn't allow that");
    }

    // ------------------------------------------------------------------ typing

    private AccessibilityNodeInfo editableField() {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f != null && f.isEditable()) return f;
        final AccessibilityNodeInfo[] first = {null};
        walk((n, b) -> { if (first[0] == null && n.isEditable()) first[0] = n; });
        if (first[0] != null) {
            first[0].performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            first[0].performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        return first[0];
    }

    private static String currentText(AccessibilityNodeInfo f) {
        if (Build.VERSION.SDK_INT >= 26 && f.isShowingHintText()) return "";
        CharSequence s = f.getText();
        return s == null ? "" : s.toString();
    }

    private void typeText(String words) {
        AccessibilityNodeInfo f = editableField();
        if (f == null) { overlay.say("No text box here. Tap one first"); return; }
        String now = currentText(f);
        String add = words.trim();
        boolean sentenceStart = now.trim().isEmpty() || now.trim().matches(".*[.!?]$");
        if (sentenceStart && !add.isEmpty()) add = Character.toUpperCase(add.charAt(0)) + add.substring(1);
        String next = now.isEmpty() || now.endsWith(" ") ? now + add : now + " " + add;
        if (setText(f, next)) overlay.say("Typed “" + add + "”");
        else overlay.say("This box doesn't accept typed text");
    }

    private boolean setText(AccessibilityNodeInfo f, String value) {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, value.length());
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, value.length());
        f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
        return ok;
    }

    private void editText(String value) {
        AccessibilityNodeInfo f = editableField();
        if (f == null) { overlay.say("No text box here"); return; }
        setText(f, value);
        overlay.say("Cleared the text");
    }

    private void deleteWord() {
        AccessibilityNodeInfo f = editableField();
        if (f == null) { overlay.say("No text box here"); return; }
        String now = currentText(f).replaceAll("\\s+$", "");
        int cut = now.lastIndexOf(' ');
        setText(f, cut < 0 ? "" : now.substring(0, cut + 1));
        overlay.say("Deleted a word");
    }

    private void backspace() {
        AccessibilityNodeInfo f = editableField();
        if (f == null) { overlay.say("No text box here"); return; }
        String now = currentText(f);
        if (!now.isEmpty()) setText(f, now.substring(0, now.length() - 1));
    }

    private void send() {
        if (tapByName("send", Action.TAP, false)) return;
        enter();
    }

    private void enter() {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f != null && Build.VERSION.SDK_INT >= 30
                && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
            overlay.say("Pressed enter");
            return;
        }
        overlay.say("Couldn't press enter here. Try tap send");
    }

    // ------------------------------------------------------------------ apps, volume, calls

    private void open(String name, boolean appOnly) {
        if (!appOnly && tapByName(name, Action.TAP, false)) return;
        if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
        String bestLabel = null;
        double best = 0;
        for (String label : apps.keySet()) {
            double s = Fuzzy.score(name, label);
            if (s > best) { best = s; bestLabel = label; }
        }
        if (bestLabel == null || best < 0.72) {
            if (!tapByName(name, Action.TAP, true)) overlay.say("No app called “" + name + "”");
            return;
        }
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setComponent(apps.get(bestLabel));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        clearMarks();
        startActivity(i);
        overlay.say("Opening " + bestLabel);
    }

    private void loadApps() {
        apps.clear();
        Intent q = new Intent(Intent.ACTION_MAIN);
        q.addCategory(Intent.CATEGORY_LAUNCHER);
        PackageManager pm = getPackageManager();
        for (ResolveInfo r : pm.queryIntentActivities(q, 0)) {
            apps.put(r.loadLabel(pm).toString(),
                    new ComponentName(r.activityInfo.packageName, r.activityInfo.name));
        }
        appsLoadedAt = SystemClock.uptimeMillis();
    }

    private void volume(int dir) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
        overlay.say(dir == AudioManager.ADJUST_RAISE ? "Louder" : "Quieter");
    }

    @SuppressWarnings("deprecation")
    private void answerCall() {
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            try {
                ((TelecomManager) getSystemService(TELECOM_SERVICE)).acceptRingingCall();
                overlay.say("Answered");
                return;
            } catch (RuntimeException ignored) {}
        }
        if (!tapByName("answer", Action.TAP, false)) overlay.say("Open Talkpoint and allow phone calls");
    }

    @SuppressWarnings("deprecation")
    private void endCall() {
        if (Build.VERSION.SDK_INT >= 28
                && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            try {
                if (((TelecomManager) getSystemService(TELECOM_SERVICE)).endCall()) { overlay.say("Call ended"); return; }
            } catch (RuntimeException ignored) {}
        }
        if (!tapByName("end call", Action.TAP, false) && !tapByName("decline", Action.TAP, false)) {
            overlay.say("Couldn't end the call");
        }
    }
}
