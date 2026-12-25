package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.text.InputType;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Carries out keyboard commands (see Keys) in whatever text box is active: deleting, fixing,
 * copying, typing mode, numbered words, saved details and learned fixes.
 *
 * Every change is the smallest edit from the old text to the new one, and the old text is kept
 * for "undo". In a password box nothing is kept, copied, shown or logged.
 */
final class Writer implements Keys.Book {

    static final String PREF_CLICKS = "tongue_clicks", PREF_MY_CLICK = "my_click";
    private static final String DETAILS = "my_details", FIXES = "learned_fixes", COUNTS = "fix_counts", PREF_WARNED = "typing_mode_warned", PREF_HINTS = "keep_typing_hints";
    private static final long TYPING_IDLE_MS = 20_000;
    private static final int LEARN_AFTER = 3, MOST_WORDS = 99;

    private final TalkService s;
    private String lastTyped = "";                 // what "that" means when nothing is selected
    private final Deque<Change> redo = new ArrayDeque<>();

    Writer(TalkService service) { s = service; }

    /** One edit, for undo and redo. */
    private static final class Change {
        final String what;
        final Keys.Edit before;
        Keys.Edit after;
        Change(String w, Keys.Edit b, Keys.Edit a) { what = w; before = b; after = a; }
    }

    // ------------------------------------------------------------------ the text box

    private static final class Box {
        AccessibilityNodeInfo node;
        Keys.Edit edit;
        int base;                // where the text we were given starts in the whole box
        boolean live;            // reached through the keyboard connection
        boolean secret, lines;
    }

    private AccessibilityNodeInfo focused() {
        AccessibilityNodeInfo f = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        return f != null && f.isEditable() ? f : null;
    }

    /** True while someone could be typing: a text box has the cursor. */
    boolean active() { return focused() != null; }

    private EditorInfo editor() {
        if (Build.VERSION.SDK_INT < 33 || s.getInputMethod() == null) return null;
        return s.getInputMethod().getCurrentInputEditorInfo();
    }

    private static boolean password(int type) {
        int v = type & InputType.TYPE_MASK_VARIATION, c = type & InputType.TYPE_MASK_CLASS;
        return c == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                || c == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    /** The active box is for a password or PIN. */
    boolean secret() {
        AccessibilityNodeInfo f = focused();
        if (f == null) return false;
        EditorInfo e = editor();
        return f.isPassword() || password(f.getInputType()) || e != null && password(e.inputType);
    }

    private Box box() {
        AccessibilityNodeInfo f = focused();
        if (f == null) return null;
        f.refresh();
        Box b = new Box();
        b.node = f;
        b.secret = secret();
        EditorInfo e = editor();
        b.lines = f.isMultiLine() || e != null && (e.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection ic = connection();
            SurroundingText st = ic == null ? null : ic.getSurroundingText(20_000, 20_000, 0);
            if (st != null) {
                b.edit = new Keys.Edit(st.getText().toString(), st.getSelectionStart(), st.getSelectionEnd());
                b.base = Math.max(0, st.getOffset());
                b.live = true;
                return b;
            }
        }
        String t = s.currentText(f);
        int x = f.getTextSelectionStart(), y = f.getTextSelectionEnd();
        if (x < 0 || y < 0 || t.isEmpty()) x = y = t.length();
        b.edit = new Keys.Edit(t, x, y);
        return b;
    }

    private InputMethod.AccessibilityInputConnection connection() {
        if (Build.VERSION.SDK_INT < 33) return null;
        InputMethod im = s.getInputMethod();
        return im == null ? null : im.getCurrentInputConnection();
    }

    /** Runs once a text box is active, tapping the one on screen first if there is one. */
    private void withBox(Runnable go) {
        if (active()) { go.run(); return; }
        if (s.editableField() == null) { s.overlay.say("No text box here. Tap one first"); return; }
        s.when(() -> { Box b = box(); return b != null && (b.live || Build.VERSION.SDK_INT < 33); }, 1200, go, () -> { if (active()) go.run(); else s.overlay.say("No text box here. Tap one first"); });
    }

    private void write(Box b, Keys.Edit to) {
        int[] d = Keys.diff(b.edit.text, to.text);
        String mid = to.text.substring(d[0], d[2]);
        if (b.live && Build.VERSION.SDK_INT >= 33) {
            InputMethod.AccessibilityInputConnection ic = connection();
            if (ic != null) {
                if (d[1] > d[0] || !mid.isEmpty()) {
                    ic.setSelection(b.base + d[0], b.base + d[1]);
                    ic.commitText(mid, 1, null);
                }
                ic.setSelection(b.base + to.a, b.base + to.b);
                return;
            }
        }
        if (!to.text.equals(b.edit.text)) s.setText(b.node, to.text);
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, to.a);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, to.b);
        b.node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    /** Changes the text, keeps the old one for undo, and checks that the app took the change. */
    private void change(Box b, Keys.Edit to, String what, String say) {
        final Change c = new Change(what, b.edit, to);
        write(b, to);
        if (!b.secret) {
            redo.clear();
            s.undoWith(what, () -> back(c));
        }
        if (say != null) s.overlay.say(say);
        Log.i(TalkService.TAG, "edit: " + (Private.open() ? what : what.replaceAll("(?s)“.*”", "‹words›")) + ", " + b.edit.text.length() + " -> " + to.text.length() + " letters, live=" + b.live + (b.secret ? " (password box)" : ""));
        s.later(220, () -> check(c, b.secret));
        if (words()) s.later(300, () -> showWords(false));
    }

    private void check(Change c, boolean secret) {
        Box n = box();
        if (n == null || secret || n.edit.text.equals(c.after.text)) return;
        if (n.edit.text.equals(c.before.text)) {                    // nothing happened: set the whole text instead
            boolean ok = s.setText(n.node, c.after.text);
            Log.i(TalkService.TAG, "edit: the box ignored it, set the whole text instead: " + ok);
            if (!ok) s.overlay.say("This box doesn't let me change its text");
        } else {
            Log.i(TalkService.TAG, "edit: the app changed the text itself");
            c.after = n.edit;                                        // so undo still recognises it
        }
    }

    private void back(Change c) {
        Box b = box();
        if (b == null || !b.edit.text.equals(c.after.text)) throw new IllegalStateException("the text is different now");
        write(b, c.before);
        redo.push(c);
        if (words()) s.later(300, () -> showWords(false));
    }

    private void again() {
        Change c = redo.poll();
        Box b = box();
        if (c == null) { s.overlay.say("Nothing to redo"); return; }
        if (b == null || !b.edit.text.equals(c.before.text)) { s.overlay.say("Can't redo " + c.what + ", because the text is different now"); return; }
        write(b, c.after);
        s.undoWith(c.what, () -> back(c));
        s.overlay.say("Did " + c.what + " again");
    }

    /** For tests: fills the box with something that can't be said, such as an emoji. */
    void fill(String t) { Box b = box(); if (b != null) change(b, new Keys.Edit(t, t.length(), t.length()), "typing", null); }

    /** For tests: what's in the box now. */
    String inBox() {
        Box b = box();
        return b == null ? "none" : b.secret ? "password, " + b.edit.text.length() + " letters" : "'" + b.edit.toString().replace("\n", "\\n") + "' live=" + b.live + " lines=" + b.lines;
    }

    // ------------------------------------------------------------------ typing words

    void type(String said, int tries) { type(said, tries, false); }

    /** Puts words in at the cursor. The box may only just have been tapped, so wait for its keyboard connection. on: what's said after that is typed as well. */
    void type(String said, int tries, boolean on) {
        Box b = box();
        if (Build.VERSION.SDK_INT >= 33 && (b == null || !b.live) && tries > 0) { s.main.postDelayed(() -> type(said, tries - 1, on), 120); return; }
        if (b == null) { s.overlay.say("No text box here. Tap one first"); return; }
        put(b, b.secret ? said : Keys.fix(Keys.punctuate(said), fixes()), !b.secret);
        if (on && !b.secret && keeps() && !typing) keep();                      // [feature: keep typing]
    }

    private void put(Box b, String words, boolean natural) {
        Keys.Edit to;
        if (natural) to = Keys.insert(b.edit, words);
        else {                                                        // exactly as given
            String before = b.edit.text.substring(0, b.edit.a), t = before + words;
            to = new Keys.Edit(t + b.edit.text.substring(b.edit.b), t.length(), t.length());
        }
        lastTyped = b.secret ? "" : to.text.substring(Math.min(b.edit.a, to.a), to.a).trim();
        change(b, to, "typing", b.secret ? "Typed" : words.trim().isEmpty() ? null : "Typed “" + brief(lastTyped) + "”");
    }

    private static String brief(String t) {
        t = t.replace('\n', ' ').trim();
        return t.length() <= 40 ? t : "…" + t.substring(t.length() - 38);
    }

    /** The selection, or else the last thing typed. */
    private int[] that(Keys.Edit e) {
        if (e.selected()) return new int[] {e.a, e.b};
        if (lastTyped.isEmpty()) return null;
        int i = e.text.lastIndexOf(lastTyped, Math.max(0, e.a - lastTyped.length()));
        if (i < 0) i = e.text.lastIndexOf(lastTyped);
        return i < 0 ? null : new int[] {i, i + lastTyped.length()};
    }

    // ------------------------------------------------------------------ commands

    /** How long to wait before acting on these live words, or -1 if they aren't for the keyboard. */
    long settle(String said, boolean byName) {
        String t = Fuzzy.normalize(said);
        if (typing && !byName) return t.matches("stop|stop it|bas") ? 500 : keeps() && meant(t) != Dictation.Does.TYPE ? 700 : Math.max(Keys.settle(said, this), 1100);
        long ms = Keys.settle(said, this);
        if (ms < 0) return -1;
        Keys k = Keys.parse(said, this);
        return k != null && k.anywhere() || active() ? ms : -1;
    }

    /** True for a sentence that is surely a keyboard command, for lists of steps. */
    boolean command(String said) { Keys k = Keys.parse(said, this); return k != null && !k.soft && !k.bare && k.op != Keys.Op.SAVE_DETAIL; }

    /** Carries out a keyboard command. False if this isn't one here, so it can mean something else. */
    boolean run(String said) {
        final Keys k = Keys.parse(said, this);
        final Overlay o = s.overlay;
        if (k == null) return words() && pick(said);
        // While buttons are numbered or the pointer is out, those words belong to them.
        if (o.mode != Overlay.Mode.NONE && !words() && (k.soft || k.op == Keys.Op.SELECT || k.op == Keys.Op.SELECT_ALL)) return false;
        if (k.pointer && o.cursorShown) return false;
        if (k.anywhere()) { note(said, k); return anywhere(k); }
        if (!active()) switch (k.op) {
            case SELECT_ALL: case SELECT: case SELECT_THAT: case SELECT_NONE: case CLEAR_HINT: case GO_BY: case GO_START: case GO_END: return false;
            default: if (k.soft) return false;
        }
        if (k.op == Keys.Op.ENTER) { note(said, k); s.enter(); return true; }
        if (k.soft || k.bare) {
            Box b = box();
            if (b == null || k.bare && (b.edit.text.isEmpty() || !keyboardShown()) || k.soft && k.op != Keys.Op.STOP_FIXING && find(b, k.from) == null) return false;
        }
        note(said, k);
        withBox(() -> inside(k));
        return true;
    }

    private void note(String said, Keys k) {
        s.keepWindow();
        boolean own = k.op == Keys.Op.SAVE_DETAIL || k.op == Keys.Op.SAY_DETAIL || k.op == Keys.Op.FORGET_DETAIL;
        Log.i(TalkService.TAG, "keyboard " + (own || secret() || !Private.open() ? k.op.toString() : k.toString()) + " route=rule");
        if (secret() || own) return;             // never in the history
        s.lastDone = said;
        s.remember(said);
    }

    private boolean anywhere(Keys k) {
        switch (k.op) {
            case STOP_TYPING:
                if (!typing) { s.overlay.say("Typing mode is already off"); return true; }
                stopTyping("Typing mode is off"); return true;
            case TEACH_CLICK: teachClick(); return true;                          // [feature: keep typing]
            case FORGET_CLICK: {                                                  // [feature: keep typing]
                final SharedPreferences p = s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
                final String was = p.getString(PREF_MY_CLICK, "");
                if (was.isEmpty()) { s.overlay.say("I haven't learned your click"); return true; }
                p.edit().remove(PREF_MY_CLICK).apply();
                s.setClicks();
                s.undoWith("forgetting your click", () -> { p.edit().putString(PREF_MY_CLICK, was).apply(); s.setClicks(); });
                s.overlay.say("Forgot your click. Any tongue click counts now"); return true;
            }
            case HIDE_KEYBOARD: keyboard(false); return true;
            case SAVE_DETAIL: save(k.from, k.to); return true;
            case SAY_DETAIL: {
                String v = details().get(k.from);
                s.overlay.say(v == null ? missing(k.from) : "Your " + k.from + ": " + v); return true;
            }
            case FORGET_DETAIL: {
                final String key = k.from, old = details().get(key);
                store(DETAILS).edit().remove(key).apply();
                s.undoWith("forgetting your " + key, () -> store(DETAILS).edit().putString(key, old).apply());
                s.overlay.say("Forgot your " + key + ". Say “undo” to bring it back"); return true;
            }
            case ALWAYS_FIX:
                if (offered == null || SystemClock.elapsedRealtime() - offeredAt > 90_000) { s.overlay.say("Nothing to always fix yet. Correct the same word " + LEARN_AFTER + " times first"); return true; }
                final String from = offered[0], to = offered[1];
                offered = null;
                store(FIXES).edit().putString(from, to).apply();
                s.undoWith("always fixing “" + from + "”", () -> store(FIXES).edit().remove(from).apply());
                s.overlay.say("From now on “" + from + "” becomes “" + to + "”. Say “stop fixing " + from + "” to end that"); return true;
            case STOP_FIXING: {
                String key = Fuzzy.normalize(k.from);
                for (Map.Entry<String, String> f : fixes().entrySet()) if (f.getKey().equals(key) || Fuzzy.normalize(f.getValue()).equals(key)) {
                    final String a = f.getKey(), b = f.getValue();
                    store(FIXES).edit().remove(a).apply();
                    store(COUNTS).edit().remove(a + "\t" + b).apply();
                    s.undoWith("that", () -> store(FIXES).edit().putString(a, b).apply());
                    s.overlay.say("Stopped changing “" + a + "” to “" + b + "”"); return true;
                }
                return false;
            }
            case CLICKS_ON: case CLICKS_OFF: {
                boolean on = k.op == Keys.Op.CLICKS_ON;
                s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREF_CLICKS, on).apply();
                s.overlay.say(on ? "Two tongue clicks now clear the text box you're in" : "Tongue clicks are off"); return true;
            }
            default:
                s.startActivity(new Intent(s, WriteActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
        }
    }

    private void inside(Keys k) {
        Box b = box();
        if (b == null) { s.overlay.say("No text box here. Tap one first"); return; }
        Keys.Edit e = b.edit;
        if (b.secret) switch (k.op) {
            case BACKSPACE: case DELETE_ALL: case SHOW_KEYBOARD: case NEXT_BOX: case PREVIOUS_BOX: case CLEAR_HINT: break;
            default: s.overlay.say("In a password box I only type, backspace and clear"); return;
        }
        int[] r;
        switch (k.op) {
            case BACKSPACE:
                if (e.selected()) { change(b, Keys.cut(e, e.a, e.b, false), "backspace", b.secret ? "Deleted" : "Deleted the selection"); return; }
                r = Keys.range(e, Keys.Unit.LETTER, k.n, false, false);
                if (r == null) { s.overlay.say("Nothing before the cursor"); return; }
                change(b, Keys.cut(e, r[0], r[1], false), "backspace", b.secret ? "Deleted" : "Deleted “" + brief(e.text.substring(r[0], r[1])) + "”");
                return;
            case DELETE:
                r = Keys.range(e, k.unit, k.n, k.next, k.here);
                delete(b, r, k.unit != Keys.Unit.LETTER);
                return;
            case DELETE_THAT:
                r = that(e);
                if (r == null) { s.overlay.say(e.text.isEmpty() ? "It's already empty" : "Delete how much? Say “delete the last word”"); return; }
                delete(b, r, !e.selected());
                return;
            case DELETE_PHRASE:
                r = find(b, k.from);
                if (r == null) { notThere(k.from); return; }
                delete(b, r, true);
                return;
            case DELETE_ALL: clear(b, "Cleared. Say “undo” to bring it back"); return;
            case CLEAR_HINT: s.overlay.say(e.text.isEmpty() ? "It's already empty" : "Say “clear text” to empty this box"); return;
            case NEWLINE: case PARAGRAPH:
                if (!b.lines) { s.overlay.say("This box has only one line"); return; }
                change(b, Keys.insert(e, k.op == Keys.Op.NEWLINE ? "\n" : "\n\n"), "that new line", k.op == Keys.Op.NEWLINE ? "New line" : "New paragraph");
                return;
            case SPACE: {
                StringBuilder sp = new StringBuilder();
                for (int i = 0; i < k.n; i++) sp.append(' ');
                put(b, sp.toString(), false);
                s.overlay.say("Space");
                return;
            }
            case NEXT_BOX: case PREVIOUS_BOX: otherBox(k.op == Keys.Op.NEXT_BOX ? 1 : -1); return;

            case SELECT_ALL: select(b, new int[] {0, e.text.length()}); return;
            case SELECT: select(b, Keys.range(e, k.unit, k.n, k.next, k.here)); return;
            case SELECT_THAT: select(b, that(e)); return;
            case SELECT_PHRASE: select(b, find(b, k.from)); return;
            case SELECT_NONE: write(b, new Keys.Edit(e.text, e.b, e.b)); s.overlay.say("Nothing is selected"); return;

            case COPY: case CUT:
                r = !k.from.isEmpty() ? find(b, k.from) : k.unit == Keys.Unit.THAT ? that(e) : Keys.range(e, k.unit, k.n, k.next, k.here);
                if (r == null && k.from.isEmpty() && k.unit == Keys.Unit.THAT && !e.text.isEmpty()) r = new int[] {0, e.text.length()};
                if (r == null || r[0] == r[1]) { s.overlay.say("Nothing to " + (k.op == Keys.Op.CUT ? "cut" : "copy")); return; }
                String part = e.text.substring(r[0], r[1]);
                copy(part);
                if (k.op == Keys.Op.CUT) change(b, Keys.cut(e, r[0], r[1], !e.selected()), "cutting that", "Cut “" + brief(part) + "”");
                else s.overlay.say("Copied “" + brief(part) + "”");
                return;
            case PASTE: paste(b); return;
            case REDO: again(); return;

            case REPLACE: replace(b, k); return;
            case MEANT:
                r = Keys.closest(e.text, k.to);
                if (r == null) { s.overlay.say("Nothing here sounds like “" + k.to + "”. Say “show words”, then “replace 3 with " + k.to + "”"); return; }
                fixWord(b, r, k.to, 1);
                return;

            case GO_START: case GO_END: {
                boolean end = k.op == Keys.Op.GO_END;
                int at = end ? e.text.length() : 0;
                if (k.unit != Keys.Unit.ALL) { r = Keys.range(new Keys.Edit(e.text, e.a, e.a), k.unit, 1, false, true); if (r != null) at = end ? r[1] : r[0]; }
                go(b, at, end ? "At the end" : "At the start");
                return;
            }
            case GO_BEFORE: case GO_AFTER:
                r = find(b, k.from);
                if (r == null) { notThere(k.from); return; }
                go(b, k.op == Keys.Op.GO_AFTER ? r[1] : r[0], (k.op == Keys.Op.GO_AFTER ? "After “" : "Before “") + brief(e.text.substring(r[0], r[1])) + "”");
                return;
            case GO_BY:
                r = Keys.range(new Keys.Edit(e.text, k.next ? e.b : e.a, k.next ? e.b : e.a), k.unit, k.n, k.next, false);
                if (r == null) { s.overlay.say("Can't go further " + (k.next ? "right" : "left")); return; }
                go(b, k.next ? r[1] : r[0], "Moved the cursor");
                return;

            case SHOW_KEYBOARD: keyboard(true); return;
            case START_TYPING: startTyping(); return;
            case SHOW_WORDS: showWords(true); return;
            case HIDE_WORDS: s.clearMarks(); s.overlay.say("Numbers hidden"); return;
            case TYPE_DETAIL: {
                String v = details().get(k.from);
                if (v == null) { s.overlay.say(missing(k.from)); return; }
                boolean glued = !e.text.substring(0, e.a).isEmpty() && !Character.isWhitespace(e.text.charAt(Math.max(0, e.a - 1)));
                put(b, (glued ? " " : "") + v, false);
                s.overlay.say("Typed your " + k.from);
                return;
            }
            default:
        }
    }

    private void delete(Box b, int[] r, boolean tidy) {
        if (r == null || r[0] == r[1]) { s.overlay.say("Nothing to delete"); return; }
        String gone = b.edit.text.substring(r[0], r[1]);
        change(b, Keys.cut(b.edit, r[0], r[1], tidy), "deleting “" + brief(gone) + "”", "Deleted “" + brief(gone) + "”");
    }

    private void clear(Box b, String say) {
        if (b.edit.text.isEmpty()) { s.overlay.say("It's already empty"); return; }
        change(b, new Keys.Edit("", 0, 0), "clearing the text", b.secret ? "Cleared" : say);
    }

    private void select(Box b, int[] r) {
        if (r == null || r[0] == r[1]) { s.overlay.say(b.edit.text.isEmpty() ? "There's no text here" : "Nothing to select"); return; }
        write(b, new Keys.Edit(b.edit.text, r[0], r[1]));
        s.overlay.say("Selected “" + brief(b.edit.text.substring(r[0], r[1])) + "”");
    }

    private void go(Box b, int at, String say) {
        write(b, new Keys.Edit(b.edit.text, at, at));
        s.overlay.say(say);
    }

    private void notThere(String said) { s.overlay.say("“" + said + "” isn't in this text. Say “show words” to pick by number"); }

    /** Where these words are: by number while words are numbered, else the newest before the cursor, else what sounds the same. */
    private int[] find(Box b, String said) {
        if (words()) { int[] n = numbered(b.edit.text, said); if (n != null) return n; }
        List<int[]> all = Keys.find(b.edit.text, said);
        int[] best = null;
        for (int[] r : all) if (best == null || r[1] <= b.edit.b) best = r;
        return best;
    }

    private void replace(Box b, Keys k) {
        String t = b.edit.text;
        if (k.every) {
            List<int[]> all = Keys.find(t, k.from);
            if (all.isEmpty()) { notThere(k.from); return; }
            Keys.Edit e = b.edit;
            for (int i = all.size() - 1; i >= 0; i--) e = Keys.swap(e, all.get(i)[0], all.get(i)[1], k.to);
            change(b, e, "replacing “" + k.from + "”", "Changed " + all.size() + (all.size() == 1 ? " place" : " places"));
            return;
        }
        int[] r = find(b, k.from);
        if (r == null) {                               // the phone may have misheard the wrong word again
            r = Keys.closest(t, k.from);
            if (r != null && Keys.alike(t.substring(r[0], r[1]), k.from) < 0.7) r = null;
        }
        if (r == null) { notThere(k.from); return; }
        fixWord(b, r, k.to, words() ? 1 : Keys.find(t, k.from).size());
    }

    private void fixWord(Box b, int[] r, String to, int places) {
        String was = b.edit.text.substring(r[0], r[1]);
        Keys.Edit next = Keys.swap(b.edit, r[0], r[1], to);
        int[] typed = that(new Keys.Edit(b.edit.text, b.edit.b, b.edit.b));
        if (typed != null && typed[0] <= r[0] && typed[1] >= r[1]) lastTyped = next.text.substring(typed[0], typed[1] + next.text.length() - b.edit.text.length());
        change(b, next, "changing “" + brief(was) + "”", "Changed “" + brief(was) + "” to “" + brief(to) + "”" + (places > 1 ? ". Say “replace all” for all " + places : ""));
        learn(was, to);
    }

    // ------------------------------------------------------------------ copy and paste

    static String testClip;                  // during a test the person's own clipboard is left alone

    private void copy(String text) {
        if (TestRun.active(s)) { testClip = text; TestRun.ledger(s, "copied", text.length() + " letters, not to the real clipboard"); return; }
        s.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Talkpoint", text));
    }

    private void paste(Box b) {
        if (TestRun.active(s)) {
            if (testClip == null) { s.overlay.say("Nothing to paste"); return; }
            put(b, testClip, false);
            return;
        }
        // Only the app itself may read the clipboard, so ask its text box to paste.
        final Keys.Edit before = b.edit;
        if (b.live && Build.VERSION.SDK_INT >= 33 && connection() != null) connection().performContextMenuAction(android.R.id.paste);
        else b.node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        s.when(() -> { Box n = box(); return n != null && !n.edit.text.equals(before.text); }, 1200, () -> {
            Box n = box();
            if (n == null) return;
            final Change c = new Change("pasting", before, n.edit);
            lastTyped = n.edit.a > before.a ? n.edit.text.substring(before.a, n.edit.a).trim() : "";
            redo.clear();
            s.undoWith("pasting", () -> back(c));
            s.overlay.say("Pasted");
        }, () -> s.overlay.say("Nothing to paste here"));
    }

    // ------------------------------------------------------------------ keyboard and boxes

    private boolean keyboardShown() {
        try {
            for (AccessibilityWindowInfo w : s.getWindows()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                Rect r = new Rect();
                w.getBoundsInScreen(r);
                if (r.height() > 100) return true;
            }
        } catch (RuntimeException ignored) {}
        return false;
    }

    private void keyboard(boolean show) {
        if (show == keyboardShown()) { s.overlay.say(show ? "The keyboard is already open" : "The keyboard is already hidden"); return; }
        if (show) {
            AccessibilityNodeInfo f = focused();
            s.getSoftKeyboardController().setShowMode(AccessibilityService.SHOW_MODE_AUTO);
            if (f != null) f.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } else s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);     // with the keyboard open, back only closes the keyboard
        s.when(() -> keyboardShown() == show, 1500, () -> s.overlay.say(show ? "Keyboard open" : "Keyboard hidden"),
                () -> s.overlay.say(show ? "This box didn't open the keyboard" : "The keyboard didn't close"));
    }

    private void otherBox(int by) {
        final List<AccessibilityNodeInfo> all = new ArrayList<>();
        final int[] at = {-1};
        AccessibilityNodeInfo f = focused();
        s.walk((n, r) -> { if (n.isEditable() && n.isEnabled()) { if (n.equals(f)) at[0] = all.size(); all.add(n); } });
        int to = at[0] + by;
        if (at[0] < 0 || to < 0 || to >= all.size()) { s.overlay.say(by > 0 ? "There's no text box after this one" : "There's no text box before this one"); return; }
        AccessibilityNodeInfo n = all.get(to);
        if (!n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        lastTyped = "";
        s.overlay.say(by > 0 ? "Next box" : "Previous box");
    }

    // ------------------------------------------------------------------ typing mode

    private final Rect boxAt = new Rect();
    private long boxLooked;

    /** The box that's being typed in lies there, so nothing big should. Looked up once a second at most. [feature: glass island] */
    boolean under(Rect r) {
        long now = SystemClock.uptimeMillis();
        if (now - boxLooked > 1000) {
            boxLooked = now;
            boxAt.setEmpty();
            AccessibilityNodeInfo f = focused();
            if (f != null) f.getBoundsInScreen(boxAt);
        }
        return Rect.intersects(boxAt, r);
    }

    private boolean typing;
    private final Runnable idle = () -> stopTyping("Nothing said for " + idleMs() / 1000 + " seconds, so typing mode is off");

    boolean typing() { return typing; }

    /** Typing goes on until a tongue click. [feature: keep typing] */
    private boolean keeps() { return Features.on(s, Features.KEEP); }

    private long idleMs() { return keeps() ? Dictation.IDLE_MS : TYPING_IDLE_MS; }

    private void startTyping() {
        begin();
        SharedPreferences p = s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
        boolean warn = !VoiceLock.isOn(s) && !p.getBoolean(PREF_WARNED, false);
        if (warn && !TestRun.active(s)) p.edit().putBoolean(PREF_WARNED, true).apply();
        String end = keeps() && s.hearsClicks() ? "Click your tongue once to end" : "Say “stop typing” to end";
        s.overlay.say(warn ? "Typing. Anyone nearby can type too, until you add your voice. " + end : "Typing what you say. " + end);
    }

    private void begin() {
        typing = true;
        s.overlay.setTyping(true);
        stay();
        s.setClicks();
        Log.i(TalkService.TAG, "typing mode on");
    }

    /** "Type…" was the beginning: what's said next belongs to it. How to end it is said the first few times. [feature: keep typing] */
    private void keep() {
        begin();
        SharedPreferences p = s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
        int told = p.getInt(PREF_HINTS, 0);
        if (told >= 6) return;
        if (!TestRun.active(s)) p.edit().putInt(PREF_HINTS, told + 1).apply();
        s.overlay.say("Typed. Go on talking, or " + (s.hearsClicks() ? "click your tongue once" : "say “stop typing”") + " to end");
    }

    void stay() { if (typing) { s.main.removeCallbacks(idle); s.main.postDelayed(idle, idleMs()); } }

    void stopTyping(String why) {
        if (!typing) return;
        typing = false;
        s.main.removeCallbacks(idle);
        s.overlay.setTyping(false);
        if (!why.isEmpty()) s.overlay.say(why);
        s.setClicks();
        Log.i(TalkService.TAG, "typing mode off: " + why);
    }

    // [feature: keep typing] one tongue click

    /** Whether one click means something now. */
    boolean wantsClick() { return lessons != null || typing && keeps(); }

    boolean learningClick() { return lessons != null; }

    /** What this person's click sounds like, or "". */
    String myClick() { return s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getString(PREF_MY_CLICK, ""); }

    /** Somebody clicked. rest: what was said before it and isn't typed yet. */
    void click(ClickFinder.Click c, String rest) {
        if (lessons != null) { lesson(c); return; }
        if (!typing) return;
        Log.i(TalkService.TAG, "tongue click: typing ends");
        if (!rest.trim().isEmpty()) heard(rest);
        stopTyping("Commands again");
        s.keepWindow();
        Buzz.waiting(s);
    }

    private List<ClickFinder.Click> lessons;
    private final Runnable lessonOver = () -> lessonsEnd(lessons == null || lessons.size() < 3 ? "I didn't hear enough clicks, so nothing changed. Come closer and try again" : null);

    private void teachClick() {
        if (!s.hearsClicks()) { s.overlay.say("For that, turn on Talkpoint's own microphone first"); return; }
        stopTyping("");
        lessons = new ArrayList<>();
        s.setClicks();
        s.main.removeCallbacks(lessonOver);
        s.main.postDelayed(lessonOver, 25_000);
        s.overlay.say("Click your tongue " + Dictation.LESSONS + " times, one second apart");
    }

    private void lesson(ClickFinder.Click c) {
        if (c == null) return;
        lessons.add(c);
        if (lessons.size() >= Dictation.LESSONS) { lessonsEnd(null); return; }
        s.overlay.say(lessons.size() + " of " + Dictation.LESSONS);
        Buzz.done(s);
    }

    /** What's said meanwhile isn't a command, except to stop. */
    boolean lessonHeard(String said) {
        if (lessons == null) return false;
        if (Fuzzy.normalize(said).matches("(stop|cancel|never mind|leave it|bas)( it)?")) lessonsEnd("Stopped. Nothing changed");
        return true;
    }

    /** why: it came to nothing. null: it's learned. */
    private void lessonsEnd(String why) {
        List<ClickFinder.Click> all = lessons;
        lessons = null;
        s.main.removeCallbacks(lessonOver);
        if (all == null) return;
        if (why == null) {
            final SharedPreferences p = s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
            final String was = p.getString(PREF_MY_CLICK, "");
            if (!TestRun.active(s)) p.edit().putString(PREF_MY_CLICK, ClickFinder.Click.of(all).toString()).apply();
            s.undoWith("learning your click", () -> { p.edit().putString(PREF_MY_CLICK, was).apply(); s.setClicks(); });
            why = "Learned your click. From now on only that one ends typing";
            Buzz.waiting(s);
        }
        s.setClicks();
        s.overlay.say(why);
        Log.i(TalkService.TAG, "tongue click lessons: " + all.size() + ", " + why);
    }

    /** Whether exactly this app is on the phone, or exactly this can be tapped now. */
    private Dictation.Does meant(String t) { return Dictation.what(t, s::hasApp, s::showsExactly); }

    /** In typing mode: types what was said, unless it is a writing command. False if it should be handled as usual. */
    boolean heard(String said) {
        if (!typing) return false;
        String t = Fuzzy.normalize(said);
        if (t.isEmpty()) return true;
        stay();
        if (keeps()) {                                                          // [feature: keep typing]
            if (!active()) { stopTyping(""); return false; }                    // the box is gone, so this isn't for it any more
            if (words() && pick(said)) return true;
            switch (meant(t)) {
                case END: stopTyping("Commands again"); s.keepWindow(); return true;
                case COMMAND: stopTyping(""); s.keepWindow(); return false;
                case ENTER: stopTyping(""); s.keepWindow(); s.enter(); return true;
                default: said = Dictation.plain(said);
            }
        } else {
            if (t.matches("stop|stop it|bas")) { stopTyping("Typing mode is off"); return true; }
            if (t.matches("send it|send the message")) { stopTyping("Typing mode is off"); return false; }
            if (!active()) { stopTyping("The text box is gone, so typing mode is off"); return true; }
            if (words() && pick(said)) return true;
        }
        Keys k = Keys.parse(said, this);
        boolean command = k != null && (!k.soft || words() && k.op == Keys.Op.DELETE_PHRASE || k.op == Keys.Op.GO_AFTER || k.op == Keys.Op.GO_BEFORE)
                && !k.bare && k.op != Keys.Op.SAVE_DETAIL && k.op != Keys.Op.START_TYPING;
        if (command && run(said)) return true;
        if (t.matches("undo( (that|it|typing))?|undo the last \\w+ (things|changes)")) return false;
        type(said, 3);
        s.keepWindow();
        return true;
    }

    // ------------------------------------------------------------------ numbered words

    boolean words() { return s.overlay.mode == Overlay.Mode.WORDS; }

    /** Puts a number on each word, in place where the app says where its letters are, and in a list where it doesn't. */
    private void showWords(boolean announce) {
        Box b = box();
        if (b == null || b.secret || b.edit.text.trim().isEmpty()) { s.clearMarks(); if (announce) s.overlay.say("There's no text here"); return; }
        List<int[]> w = Keys.words(b.edit.text);
        s.clearMarks();
        RectF[] at = letters(b);
        Rect clip = new Rect();
        b.node.getBoundsInScreen(clip);
        int placed = 0;
        for (int i = 0; i < w.size() && i < MOST_WORDS; i++) {
            RectF first = at == null || w.get(i)[0] >= at.length ? null : at[w.get(i)[0]], last = at == null || w.get(i)[1] - 1 >= at.length ? null : at[w.get(i)[1] - 1];
            Rect r = new Rect();
            if (first != null && !first.isEmpty()) {
                r.set(Math.round(first.left), Math.round(first.top), Math.round(last != null && last.top == first.top ? last.right : first.right), Math.round(first.bottom));
                if (Rect.intersects(r, clip)) placed++; else r.setEmpty();
            }
            s.overlay.items.add(r);
            s.overlay.names.add(brief(b.edit.text.substring(w.get(i)[0], w.get(i)[1])));
        }
        s.overlay.inPlace = placed > 0;
        s.overlay.mode = Overlay.Mode.WORDS;
        s.overlay.invalidate();
        Log.i(TalkService.TAG, "words numbered: " + w.size() + ", in place: " + placed);
        if (announce) s.overlay.say("Say “delete 4” or “replace 4 with…”");
    }

    private RectF[] letters(Box b) {
        CharSequence shown = b.node.getText();
        if (Build.VERSION.SDK_INT < 26 || shown == null || !shown.toString().equals(b.edit.text)) return null;
        try {
            Bundle a = new Bundle();
            a.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0);
            a.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, Math.min(5000, shown.length()));
            if (!b.node.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, a)) return null;
            Parcelable[] p = b.node.getExtras().getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY);
            if (p == null) return null;
            RectF[] out = new RectF[p.length];
            for (int i = 0; i < p.length; i++) out[i] = (RectF) p[i];
            return out;
        } catch (RuntimeException e) { Log.i(TalkService.TAG, "letter positions: " + e); return null; }
    }

    /** "4", "4 to 7" or "4 and 5" as a part of the text. */
    private int[] numbered(String text, String said) {
        String t = Fuzzy.normalize(said).replaceFirst("^(words?|numbers?|no) ", "");
        List<int[]> w = Keys.words(text);
        int a = Fuzzy.number(t), z = a;
        if (a < 0) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.+?) (?:to|through|till|until|and|-) (.+)$").matcher(t);
            if (!m.matches()) return null;
            a = Fuzzy.number(m.group(1));
            z = Fuzzy.number(m.group(2));
        }
        if (a < 1 || z < a || z > w.size()) return null;
        return new int[] {w.get(a - 1)[0], w.get(z - 1)[1]};
    }

    /** A number on its own while words are numbered: select that word. */
    private boolean pick(String said) {
        Box b = box();
        int[] r = b == null ? null : numbered(b.edit.text, said);
        if (r == null) return false;
        s.keepWindow();
        select(b, r);
        return true;
    }

    // ------------------------------------------------------------------ saved details

    /** A test gets its own empty copies, so nothing it saves mixes with the person's. */
    private SharedPreferences store(String name) { return s.getSharedPreferences(TestRun.active(s) ? name + "_test" : name, Context.MODE_PRIVATE); }

    void clearTestCopies() {
        for (String n : new String[] {DETAILS, FIXES, COUNTS}) s.getSharedPreferences(n + "_test", Context.MODE_PRIVATE).edit().clear().apply();
        testClip = null;
        lastTyped = "";
        redo.clear();
        stopTyping("Typing mode is off");
    }

    private Map<String, String> details() { return all(store(DETAILS)); }
    private Map<String, String> fixes() { return all(store(FIXES)); }

    static Map<String, String> details(Context c) { return all(c.getSharedPreferences(DETAILS, Context.MODE_PRIVATE)); }
    static Map<String, String> fixes(Context c) { return all(c.getSharedPreferences(FIXES, Context.MODE_PRIVATE)); }
    static void setDetail(Context c, String key, String value) {
        SharedPreferences.Editor e = c.getSharedPreferences(DETAILS, Context.MODE_PRIVATE).edit();
        if (value == null) e.remove(key).apply(); else e.putString(key, value).apply();
    }
    static void removeFix(Context c, String from) { c.getSharedPreferences(FIXES, Context.MODE_PRIVATE).edit().remove(from).apply(); }

    private static Map<String, String> all(SharedPreferences p) {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) out.put(e.getKey(), String.valueOf(e.getValue()));
        return new LinkedHashMap<>(out);
    }

    @Override public boolean has(String key) { return store(DETAILS).contains(key); }

    private void save(String key, String value) {
        if (Keys.secret(key)) { s.overlay.say("I don't save passwords, PINs, or card and ID numbers"); return; }
        final String old = details().get(key);
        store(DETAILS).edit().putString(key, value).apply();
        s.undoWith("saving your " + key, () -> { SharedPreferences.Editor e = store(DETAILS).edit(); if (old == null) e.remove(key).apply(); else e.putString(key, old).apply(); });
        s.overlay.say("Saved. Your " + key + " is " + value);
    }

    private static String missing(String key) { return "I don't have your " + key + ". Say “save my " + key + " as…”"; }

    // ------------------------------------------------------------------ learned fixes

    private String[] offered;
    private long offeredAt;

    private void learn(String was, String now) {
        if (!Keys.misheard(was, now)) return;
        final String from = Fuzzy.normalize(was), to = now.trim(), key = from + "\t" + to;
        if (to.equals(fixes().get(from))) return;
        int n = store(COUNTS).getInt(key, 0) + 1;
        store(COUNTS).edit().putInt(key, n).apply();
        Log.i(TalkService.TAG, "same correction " + n + (n == 1 ? " time" : " times"));
        if (n < LEARN_AFTER) return;
        offered = new String[] {from, to};
        offeredAt = SystemClock.elapsedRealtime();
        s.main.postDelayed(() -> { s.keepWindow(); s.overlay.say("You've changed “" + from + "” to “" + to + "” " + n + " times. Say “always fix it”"); }, 1800);
    }

    // ------------------------------------------------------------------ two tongue clicks

    static boolean clicksOn(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getBoolean(PREF_CLICKS, false); }

    /** Listens for clicks only while there is a text box to clear. */
    boolean wantsClicks() { return clicksOn(s) && active(); }

    /** Select all, backspace. */
    void doubleClick() {
        Box b = box();
        if (b == null || b.edit.text.isEmpty()) { Log.i(TalkService.TAG, "two clicks, but nothing to clear"); return; }
        Log.i(TalkService.TAG, "two clicks: clearing the box");
        clear(b, "Two clicks, so I cleared it. Say “undo” to bring it back");
        s.keepWindow();
    }
}
