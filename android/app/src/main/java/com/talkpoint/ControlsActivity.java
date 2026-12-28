package com.talkpoint;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * The page for controls and features, as tiles on the grid of a home screen: whether it's listening, the switches that are used most, and everything else in groups that
 * say what can be said. A whole line is one switch, so "tap media filter" works here like anywhere else. Holding a tile or a line shows more about
 * it. What's in which group is in ControlsPlan, the colours and the drawn things are in Look. [feature: controls page]
 */
public class ControlsActivity extends Page {

    static final String GROUP = "group";

    private static final Map<String, String> ICONS = new HashMap<>();
    static {
        String[] i = {
                "mic", "M14 3 a4 4 0 0 1 4 4 v6 a4 4 0 0 1 -8 0 v-6 a4 4 0 0 1 4 -4 z M6 13 a8 8 0 0 0 16 0 M14 21 v4 M10 25 h8",
                "music", "M10 21 a3 3 0 1 1 -3 -3 h3 z M22 18 a3 3 0 1 1 -3 -3 h3 z M10 21 V7 L22 4 V18",
                "wake", "M4 14 h4 M12 14 h4 M20 14 h4 M8 8 l-4 6 l4 6 M20 8 l4 6 l-4 6",
                "hush", "M5 11 v6 h4 l6 5 V6 L9 11 z M19 11 l6 6 M25 11 l-6 6",
                "hear", "M9 12 a6 6 0 1 1 12 0 c0 4 -4 4.5 -4 8 a3.5 3.5 0 0 1 -7 0 M12.5 12 a2.5 2.5 0 0 1 5 0",
                "messages", "M4 6 h20 v13 h-11 l-5 5 v-5 h-4 z",
                "screen", "M11 15 V6 a2 2 0 0 1 4 0 v7 l6 1.5 a2.5 2.5 0 0 1 2 2.8 l-1 6.7 h-10 l-5 -7 a2 2 0 0 1 3 -2.5 z",
                "writing", "M5 23 l1.5 -6 L18 5.5 a2.1 2.1 0 0 1 3 0 l1.5 1.5 a2.1 2.1 0 0 1 0 3 L11 21.5 z",
                "phone", "M9 3 h10 a2 2 0 0 1 2 2 v18 a2 2 0 0 1 -2 2 h-10 a2 2 0 0 1 -2 -2 v-18 a2 2 0 0 1 2 -2 z M12.5 21.5 h3",
                "laptop", "M7 6 h14 a1.5 1.5 0 0 1 1.5 1.5 v10.5 h-17 v-10.5 a1.5 1.5 0 0 1 1.5 -1.5 z M3 22 h22",
                "remote", "M4 6 h20 v13 h-20 z M10 24 h8",
                "fan", "M14 14 c-6 -3 -5 -10 0 -10 c3 0 3 5 0 10 z M14 14 c6 -3 11 2 9 6 c-2 3 -6 0 -9 -6 z M14 14 c0 7 -6 9 -9 6 c-2 -3 3 -6 9 -6 z",
                "glass", "M14 4 a10 10 0 1 1 0 20 a10 10 0 1 1 0 -20 z M8.5 12 a6 6 0 0 1 4 -3.8",
                "safety", "M7 13 h14 v11 h-14 z M10 13 V9 a4 4 0 0 1 8 0 v4",
                "ai", "M8 8 h12 v12 h-12 z M12 4 v4 M16 4 v4 M12 20 v4 M16 20 v4 M4 12 h4 M4 16 h4 M20 12 h4 M20 16 h4",
                "tools", "M18 4 a6 6 0 0 0 -5.5 8.5 L4 21 l3 3 l8.5 -8.5 A6 6 0 0 0 24 10 l-4 1.5 l-3 -3 z",
                "person", "M14 5 a4.5 4.5 0 1 1 0 9 a4.5 4.5 0 1 1 0 -9 z M5.5 24 a8.5 7 0 0 1 17 0",
                "island", "M9 9 h10 a5 5 0 0 1 0 10 h-10 a5 5 0 0 1 0 -10 z M9.5 14 h0.01",
                "numbers", "M7 9 l3 -2 v12 M16 9.5 a3 3 0 1 1 5 2.5 l-5 7 h6",
                "kill", "M14 5 v9 M8.5 8 a8.5 8.5 0 1 0 11 0",
                "again", "M22 10 a9 9 0 1 0 1 6 M23 5 v5 h-5",
                "quest", "M10 10 a4 4 0 1 1 5.5 3.7 c-1.2 0.6 -1.5 1.3 -1.5 2.8 M14 21.5 h0.01",
                "box", "M14 4 v12 M9.5 11.5 l4.5 4.5 l4.5 -4.5 M5 18 v5 h18 v-5",
                "find", "M12 5 a7 7 0 1 1 0 14 a7 7 0 1 1 0 -14 z M17.5 17.5 L23 23",
                "on", "M10 6 l8 8 l-8 8"};
        for (int k = 0; k < i.length; k += 2) ICONS.put(i[k], i[k + 1]);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    String group;
    private String open = "";
    private Look.Eye eye;
    private TextView word, under;

    @Override protected void onCreate(Bundle b) {
        group = getIntent().getStringExtra(GROUP);
        if (group != null && !group.equals("all") && ControlsPlan.of(group) == null) group = null;
        open = String.valueOf(getIntent().getStringExtra("open"));
        super.onCreate(b);
    }

    private final Runnable second = new Runnable() { @Override public void run() { state(); main.postDelayed(this, 700); } };
    private boolean seen;
    @Override protected void onResume() { super.onResume(); if (seen) build(); seen = true; main.post(second); }
    @Override protected void onPause() { main.removeCallbacks(second); super.onPause(); }

    // ------------------------------------------------------------------ what's on

    private SharedPreferences prefs() { return getSharedPreferences(TalkService.PREFS, MODE_PRIVATE); }

    private boolean on(String id) {
        switch (id) {
            case "@mic": return TalkService.isOn() && !TalkService.paused(this);
            case "@hush": return TalkService.panicked(this);
            case "@voicelock": return VoiceLock.isOn(this);
            case "@indian": return TalkService.wantsIndian(this);
            case "@wake": return TalkService.wakeOn(this);
            case "@dark": return prefs().getBoolean(TalkService.PREF_SCREEN_OFF, false);
            case "@speaker": return prefs().getBoolean(TalkService.PREF_SPEAKER, false);
            case "@segmented": return prefs().getBoolean(TalkService.PREF_SEGMENTED, false);
            case "@sms": return prefs().getBoolean(TalkService.PREF_SMS, true);
            case "@autosend": return prefs().getBoolean(TalkService.PREF_AUTO_SEND, true);
            case "@askcall": return prefs().getBoolean(Asker.PREF_ASK_CALL, true);
            case "@beep": return prefs().getBoolean(TalkService.PREF_READY_BEEP, true);
            case "@quiet": return prefs().getBoolean(TalkService.PREF_QUIET, false);
            case "@ultra": return !TalkService.buttonOnly(this);                                   // [feature: button only]
            case "@bare": return prefs().getBoolean(TalkService.PREF_NAME_DECIDES, true);          // [feature: laptop]
            case Features.EAR: return Whistle.there(this) && Features.on(this, id);
            default: return Features.on(this, id);
        }
    }

    private void set(String id, boolean yes) {
        String pref = null;
        switch (id) {
            case "@mic": if (!TalkService.isOn()) startActivity(new Intent(this, MainActivity.class)); else TalkService.setPaused(this, !yes); break;
            case "@ultra": if (!yes && !AssistActivity.chosen(this)) { android.widget.Toast.makeText(this, "Choose Talkpoint as the digital assistant first, so the power button calls it", android.widget.Toast.LENGTH_LONG).show(); AssistActivity.choose(this); } else TalkService.setUltra(this, yes); main.postDelayed(this::build, 400); break;          // [feature: button only]
            case "@hush": TalkService.silence(yes); main.postDelayed(this::build, 700); break;
            case "@voicelock": startActivity(new Intent(this, VoiceActivity.class)); break;
            case "@indian": pref = TalkService.PREF_INDIAN; break;
            case "@wake": pref = TalkService.PREF_WAKE; break;
            case "@dark": pref = TalkService.PREF_SCREEN_OFF; break;
            case "@speaker": pref = TalkService.PREF_SPEAKER; break;
            case "@segmented": pref = TalkService.PREF_SEGMENTED; break;
            case "@sms": pref = TalkService.PREF_SMS; break;
            case "@autosend": pref = TalkService.PREF_AUTO_SEND; break;
            case "@askcall": pref = Asker.PREF_ASK_CALL; break;
            case "@beep": pref = TalkService.PREF_READY_BEEP; break;
            case "@quiet": pref = TalkService.PREF_QUIET; break;
            case "@bare": pref = TalkService.PREF_NAME_DECIDES; break;                              // [feature: laptop]
            case Features.EAR: if (yes && !Whistle.there(this)) { startActivity(new Intent(this, ModelsActivity.class).putExtra("at", "ear")); break; } Features.set(this, id, yes); break;
            default: Features.set(this, id, yes);
        }
        if (pref != null) prefs().edit().putBoolean(pref, yes).apply();
        build();
    }

    private static String more(String id) { for (String[] f : Features.ALL) if (f[0].equals(id)) return f[2]; return ""; }
    private static String others(String id) { for (String[] f : Features.ALL) if (f[0].equals(id)) return f[3].replaceAll("[|?()\\[\\]]", " "); return ""; }

    /** At the right of a group: how much of it is on, or what matters more. */
    private String count(ControlsPlan.Group g) {
        if (g.id.equals("remote")) return !RemoteControl.there(this) ? "Not on this phone" : RemoteControl.name(this, "tv").isEmpty() && RemoteControl.name(this, "fan").isEmpty() ? "Not paired" : "Paired";
        if (g.id.equals("laptop")) return !Features.on(this, Features.LAPTOP) ? "Off" : LaptopActivity.paired(this) == null ? "Not paired" : "Paired";        // [feature: laptop]
        if (g.id.equals("glass")) return Features.on(this, Features.CLEAR) ? Island.clearness(this) + " percent" : "Frosted";
        if (g.id.equals("ai")) return !Features.on(this, Features.AI) ? "Off" : TalkService.smallAiAwake() ? "Awake" : "Asleep";
        if (g.rows.length == 0) return "";
        int n = 0;
        for (ControlsPlan.Row r : g.rows) if (on(r.id)) n++;
        return n == g.rows.length ? "All on" : n + " of " + g.rows.length + " on";
    }

    private Look.State now() { return !TalkService.isOn() || TalkService.paused(this) ? Look.State.OFF : TalkService.asleep() || TalkService.waitsForButton(this) ? Look.State.SLEEPS : Look.State.LISTENS; }

    /** What's going on may change while the page is open: "go to sleep" works here too. */
    private void state() {
        if (eye == null) return;
        Look.State s = now();
        eye.show(s);
        String w = !TalkService.isOn() ? "OFF" : s == Look.State.OFF ? "MIC OFF" : s == Look.State.SLEEPS ? TalkService.buttonOnly(this) ? "HOLD POWER" : "ASLEEP" : "LISTENING";
        if (!w.contentEquals(word.getText())) {
            word.setText(w);
            under.setText(!TalkService.isOn() ? "Tap to set it up" : s == Look.State.OFF ? "Tap for microphone on" : s == Look.State.SLEEPS ? "Say “wake up”" : "Tap for microphone off");
        }
    }

    // ------------------------------------------------------------------ pieces

    /** Under an icon, where there's room for one word and not more: with very big letters on the phone these only grow a little. */
    private TextView label(String s, float sp, int color) {
        TextView t = text(s, sp, color, false);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp * Math.min(1.12f, big()));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void rule(LinearLayout in) { View v = new View(this); v.setBackgroundColor(Look.LINE); in.addView(v, lp(MATCH, Math.max(1, px(1)), 0)); }

    /** Two lines of text below each other. */
    private LinearLayout words(String big, float bigSp, String small, float smallSp, int ink, int soft) {
        LinearLayout l = box(true);
        l.addView(text(big, bigSp, ink, true));
        if (!small.isEmpty()) put(l, text(small, smallSp, soft, false), 3);
        return l;
    }

    /** It's called that for whoever reads the screen, Talkpoint included, and it's a switch. */
    private void isSwitch(View v, String name, boolean yes) {
        v.setContentDescription(name);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View h, AccessibilityNodeInfo i) { super.onInitializeAccessibilityNodeInfo(h, i); i.setClassName("android.widget.Switch"); i.setCheckable(true); i.setChecked(yes); }
        });
    }

    /** One line that is a switch. Held, it tells more. */
    private View line(ControlsPlan.Row r) {
        final boolean yes = on(r.id);
        final String more = more(r.id);
        LinearLayout all = box(true), l = box(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(px(72));
        l.setPadding(0, px(10), 0, px(10));
        String what = r.id.equals("@wake") && TalkService.nameDecides(this) ? "Needed anyway: “open WhatsApp” alone is for " + LaptopActivity.paired(this) : r.what;        // [feature: laptop]
        LinearLayout w = words(r.name, 18, what, 14, Look.INK, Look.SOFT);
        w.setPadding(0, 0, px(14), 0);
        l.addView(w, lp(0, WRAP, 1));
        l.addView(new Look.Toggle(this, yes));
        all.addView(l);
        if (r.id.equals(open) && !more.isEmpty()) { TextView t = text(more, 15, Look.INK, false); t.setLineSpacing(0, 1.35f); t.setPadding(0, 0, 0, px(14)); all.addView(t); }
        isSwitch(l, r.name, yes);
        tap(l, v -> set(r.id, !yes));
        l.setOnLongClickListener(v -> { open = r.id.equals(open) ? "" : r.id; build(); return true; });
        return all;
    }

    private void go(String to, String what) { startActivity(new Intent(this, ControlsActivity.class).putExtra(GROUP, to).putExtra("open", what)); }
    private void tool(String at) { startActivity(new Intent(this, ToolsActivity.class).putExtra("at", at)); }

    /** A group in the list. */
    private View door(ControlsPlan.Group g) {
        LinearLayout l = box(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(px(74));
        l.setPadding(0, px(8), 0, px(8));
        LinearLayout.LayoutParams p = lp(WRAP, WRAP, 0);
        p.rightMargin = px(16);
        l.addView(new Look.Icon(this, ICONS.get(g.id), 26, Look.INK), p);
        l.addView(words(g.name, 18.5f, g.under, 14.5f, Look.INK, Look.SOFT), lp(0, WRAP, 1));
        TextView n = text(count(g), 14, Look.INK, false);
        n.setPadding(px(10), 0, 0, 0);
        if (big() <= 1.3f) l.addView(n);                  // there's no room for it beside very big letters
        LinearLayout.LayoutParams on = lp(WRAP, WRAP, 0);
        on.leftMargin = px(6);
        l.addView(new Look.Icon(this, ICONS.get("on"), 20, 0xFF757575), on);
        l.setContentDescription(g.name);
        tap(l, v -> go(g.id, ""));
        return l;
    }

    private TextView button(String s, View.OnClickListener go) { return button(s, false, go); }

    /** A sheet with lines on it. */
    private LinearLayout lines() { LinearLayout l = sheet(); l.setPadding(px(22), px(8), px(22), px(8)); return l; }

    // ------------------------------------------------------------------ the page

    @Override void fill() {
        eye = null;
        if (group == null) tiles();
        else if (group.equals("all")) { title("All switches"); groups(lines()); }
        else one(ControlsPlan.of(group));
        state();
    }

    private void groups(LinearLayout in) {
        boolean first = true;
        for (ControlsPlan.Group g : ControlsPlan.ALL) { if (!first) rule(in); first = false; in.addView(door(g)); }
    }

    // ------------------------------------------------------------------ tiles

    /** One cell of the grid. Four of them lie beside each other, as on a home screen: one is a circle, two are a pill, two by two are a square. */
    private int cell() { return (getResources().getDisplayMetrics().widthPixels - 2 * px(SIDE) - 3 * px(GAP)) / 4; }

    private LinearLayout tileRow(int h) { LinearLayout l = box(false); LinearLayout.LayoutParams p = lp(MATCH, h, 0); p.topMargin = px(GAP); page.addView(l, p); return l; }
    private void into(LinearLayout row, View v) { LinearLayout.LayoutParams p = lp(0, MATCH, 1); if (row.getChildCount() > 0) p.leftMargin = px(GAP); row.addView(v, p); }

    /** With bigger letters every pill gets a row of its own. */
    private boolean large() { return big() > 1.12f; }
    private void pills(View... v) { LinearLayout r = null; for (View x : v) { if (r == null || large()) r = tileRow(cell()); into(r, x); } }

    /** What a tile does. id: a switch, or null for a door. Held, a switch shows where it is and what can be said. */
    private void works(View v, String name, String id, Runnable go) {
        if (id == null) { v.setContentDescription(name); tap(v, x -> go.run()); return; }
        final boolean yes = on(id);
        isSwitch(v, name, yes);
        tap(v, x -> set(id, !yes));
        v.setOnLongClickListener(x -> { ControlsPlan.Group g = ControlsPlan.with(id); if (g != null) go(g.id, id); return g != null; });
    }

    /** One cell: a circle, and its name below it. */
    private View round(String icon, String name, String id) {
        final boolean yes = on(id);
        LinearLayout l = box(true), disc = box(false);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        disc.setGravity(Gravity.CENTER);
        disc.setBackground(new Look.Sheet(this, 999, yes ? Look.INK : Look.TILE));
        disc.addView(new Look.Icon(this, ICONS.get(icon), 30, yes ? Look.LIGHT : Look.INK));
        l.addView(disc, lp(cell(), cell(), 0));
        put(l, label(name, 13, Look.INK), 7);
        works(l, name, id, null);
        return l;
    }

    /** Two cells: a pill with an icon, a name and what it does. */
    private View pill(String icon, String name, String yesWords, String noWords, String id, Runnable go) {
        final boolean yes = id != null && on(id);
        LinearLayout l = box(false);
        l.setBackground(new Look.Sheet(this, 999, yes ? Look.INK : Look.TILE));
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(px(20), 0, px(8), 0);
        l.addView(new Look.Icon(this, ICONS.get(icon), 27, yes ? Look.LIGHT : Look.INK));
        LinearLayout.LayoutParams p = lp(0, WRAP, 1);
        p.leftMargin = px(11);
        l.addView(words(name, cap(15.5f), yes ? yesWords : noWords, cap(13), yes ? Look.LIGHT : Look.INK, yes ? Look.DIM : Look.SOFT), p);
        works(l, name, id, go);
        return l;
    }

    private View remote(String kind, String name) { String it = RemoteControl.name(this, kind); return pill(kind.equals("tv") ? "remote" : "fan", name, "", it.isEmpty() ? "Tap to pair it" : it, null, () -> pair(kind)); }

    /** What the page is called, and what comes between that and the tiles. */
    String called() { return "Controls"; }
    void above() {}

    final void tiles() {
        final int cell = cell(), gap = px(GAP);
        LinearLayout head = box(false);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(name(called(), 34), lp(0, WRAP, 1));
        TextView all = text("All switches", cap(15), Look.INK, true);
        all.setGravity(Gravity.CENTER);
        all.setMinHeight(px(48));
        all.setPadding(px(20), 0, px(20), 0);
        all.setBackground(new Look.Sheet(this, 999, Look.TILE));
        tap(all, v -> go("all", ""));
        head.addView(all);
        head.setPadding(px(4), 0, 0, px(4));
        page.addView(head);
        above();

        LinearLayout top = tileRow(large() ? WRAP : 2 * cell + gap), big = box(true);
        big.setBackground(new Look.Sheet(this, Look.ROUND, Look.INK));
        big.setPadding(px(20), px(18), px(8), px(16));
        big.setMinimumHeight(2 * cell + gap);
        eye = new Look.Eye(this, 85);
        big.addView(eye);
        big.addView(new View(this), large() ? lp(MATCH, px(14), 0) : lp(MATCH, 0, 1));
        word = dots("", cap(22), Look.LIGHT);
        under = text("", cap(13), Look.DIM, false);
        big.addView(word);
        put(big, under, 3);
        works(big, "Microphone", "@mic", null);
        into(top, big);
        View media = pill("music", "Media filter", "Reels aren't heard", "Reels can be heard", "media", null), hush = pill("hush", "Silence everything", "Tap to undo it", "Sound and mic", "@hush", null);
        if (large()) pills(media, hush);
        else {
            LinearLayout right = box(true);
            into(top, right);
            right.addView(media, lp(MATCH, 0, 1));
            LinearLayout.LayoutParams p = lp(MATCH, 0, 1);
            p.topMargin = gap;
            right.addView(hush, p);
        }

        LinearLayout r = tileRow(WRAP);
        into(r, round("person", "Voice lock", "@voicelock"));
        into(r, round("wake", "Only after its name", "@wake"));
        into(r, round("island", "Dynamic island", "island"));
        into(r, round("hear", "Second listener", "ear"));

        LinearLayout s = box(true);
        s.setBackground(new Look.Sheet(this, Look.ROUND, Look.TILE));
        s.setPadding(px(24), px(18), px(24), px(10));
        LinearLayout.LayoutParams sp = lp(MATCH, WRAP, 0);
        sp.topMargin = px(GAP + 4);
        page.addView(s, sp);
        slider(s, "The glass at the top");

        pills(pill("ai", "Ultra mode", "Always listening", "Hold power to talk", "@ultra", null),
                pill("again", "Recorded actions", "", "Say “commit”", null, () -> startActivity(new Intent(this, RecordingsActivity.class))));
        // [feature: laptop]
        final String laptop = LaptopActivity.paired(this);
        final boolean there = Features.on(this, Features.LAPTOP);
        into(tileRow(cell()), pill("laptop", laptop == null ? "Laptop" : laptop, "", !there ? "Switched off" : laptop == null ? "Tap to pair it" : TalkService.nameDecides(this) ? "“Open WhatsApp” opens it there" : "“Open WhatsApp on my laptop”",
                null, () -> { if (there) startActivity(new Intent(this, LaptopActivity.class)); else go("laptop", "laptop"); }));
        if (RemoteControl.there(this)) pills(remote("tv", "TV"), remote("fan", "Fan"));
        pills(pill("messages", "Things to say", "", "All of them", null, () -> tool("say")), pill("quest", "Try a sentence", "", "Without doing it", null, () -> tool("try")));
        r = tileRow(WRAP);
        into(r, round("safety", "Lock guard", "lock"));
        into(r, round("writing", "Keep typing", "keep"));
        into(r, round("numbers", "Number mode", "numbers"));
        into(r, round("kill", "Kill button", "kill"));
        put(page, text("Hold a tile to see what it does and what you can say.", 14.5f, Look.SOFT, false), 20);
    }

    // ------------------------------------------------------------------ one group

    private void one(ControlsPlan.Group g) {
        title(g.name);
        if (g.rows.length > 0) {
            LinearLayout s = lines();
            boolean first = true;
            for (ControlsPlan.Row r : g.rows) { if (!first) rule(s); first = false; s.addView(line(r)); }
        }
        LinearLayout x = box(true);
        extras(g.id, x);
        if (x.getChildCount() > 0) sheet().addView(x);
        LinearLayout s = sheet();
        put(s, text(g.id.equals("tools") ? "You can say" : "Or say", 18, Look.INK, true), 0);
        for (String w : g.say) put(s, text("“" + Character.toUpperCase(w.charAt(0)) + w.substring(1) + "”", 16.5f, Look.INK, false), 11);
        if (g.rows.length > 0) put(page, text("Hold a line to read more about it.", 14, Look.SOFT, false), 18);
    }

    private void more(LinearLayout in, String name, Class<?> to, String at) { put(in, button(name, v -> startActivity(new Intent(this, to).putExtra("at", at))), in.getChildCount() == 0 ? 0 : 10); }

    /** What a group has besides its switches. */
    private void extras(String id, LinearLayout x) {
        switch (id) {
            case "hear": more(x, "What it has learned", NamesActivity.class, "words"); more(x, "Second listener, 17 MB", ModelsActivity.class, "ear"); break;
            case "messages": more(x, "Teach it a name", NamesActivity.class, ""); put(x, button("Important people", v -> tool("important")), 10); break;
            case "screen": more(x, "Recorded actions", RecordingsActivity.class, ""); break;
            case "writing": more(x, "Practise, and teach it your tongue click", WriteActivity.class, ""); break;
            case "music": put(x, button("Exact rewind: " + (SoundAccess.allowed(this) ? "on" : "off"), v -> tool("exact")), 0); break;
            case "remote":
                if (!RemoteControl.there(this)) { x.addView(text("This phone has no infrared light.", 15, Look.SOFT, false)); break; }
                for (String kind : new String[] {"tv", "fan"}) { String it = kind.equals("tv") ? "TV" : "fan", n = RemoteControl.name(this, kind); put(x, button(n.isEmpty() ? "Pair the " + it : "Pair another " + it + " (now " + n + ")", v -> pair(kind)), x.getChildCount() == 0 ? 0 : 10); }
                break;
            case "glass": slider(x, "How see-through it is"); break;
            case "laptop": more(x, LaptopActivity.paired(this) == null ? "Pair a laptop" : "See if " + LaptopActivity.paired(this) + " answers", LaptopActivity.class, ""); break;          // [feature: laptop]
            case "safety":
                more(x, VoiceLock.isOn(this) ? "Voice lock is on: manage voices" : "Voice lock is off: add your voice", VoiceActivity.class, "");
                put(x, button(on("@hush") ? "Put everything back" : "Silence everything", v -> set("@hush", !on("@hush"))), 10);
                break;
            case "ai":
                more(x, "Open task mode", UltraActivity.class, "");
                more(x, "Choose an AI model", ModelsActivity.class, "");
                final long cache = TalkService.aiCacheBytes(this);
                if (cache > 1_000_000) {
                    put(x, button("Free up " + cache / 1_000_000 + " MB", v -> { TalkService.clearAiCache(this); build(); }), 10);
                    put(x, text("The AI keeps a working copy so that it wakes faster. It comes back when it's needed, and goes by itself after a week without use.", 14, Look.SOFT, false), 8);
                }
                break;
            case "tools":
                for (String[] t : new String[][] {{"Try a sentence", "try"}, {"Not understood", "missed"}, {"What you asked", "asked"}, {"Speed", "speed"}, {"When the microphone was on", "mic"}, {"Backup", "backup"}, {"Call it with a button", "assistant"}})
                    put(x, button(t[0], v -> tool(t[1])), x.getChildCount() == 0 ? 0 : 10);
                more(x, "Set up and permissions", MainActivity.class, "setup");
                break;
            default:
        }
    }

    private void pair(String kind) { if (!TalkService.pair(kind)) startActivity(new Intent(this, MainActivity.class)); }

    /** One dot for every five percent. */
    private void slider(LinearLayout in, String title) {
        LinearLayout h = box(false);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(text(title, 15.5f, Look.INK, true), lp(0, WRAP, 1));
        final TextView n = dots(Island.clearness(this) + "%", cap(26), Look.INK);
        h.addView(n);
        in.addView(h);
        Look.Dots b = new Look.Dots(this, IslandPlan.CLEAREST / 5);
        b.setProgress(Math.round(Island.clearness(this) / 5f));
        b.setPadding(0, 0, 0, 0);
        b.setContentDescription(title);
        b.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int now, boolean finger) { if (!finger) return; prefs().edit().putInt(Island.PREF_CLEAR, 5 * now).apply(); n.setText(5 * now + "%"); TalkService.clearnessChanged(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        in.addView(b, lp(MATCH, px(52), 0));
    }
}
