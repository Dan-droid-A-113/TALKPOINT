package com.talkpoint;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** What Talkpoint is doing right now, a switch for each part of it, and the tools for finding out why something went wrong. */
public class ControlsActivity extends Page {

    private static final int SAVE = 11, OPEN = 12;
    private static final String UNDO_FILE = "before-restore.txt";

    private final TextView[] now = new TextView[6];
    private TextView speedText;
    private final Handler tick = new Handler(Looper.getMainLooper());
    private final Runnable second = new Runnable() { @Override public void run() { showNow(); tick.postDelayed(this, 1000); } };

    @Override protected void onCreate(Bundle b) { super.onCreate(b); go(getIntent()); }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); build(); go(i); }

    @Override protected void onResume() { super.onResume(); TalkService.endExamIfOver(this); tick.post(second); if (Whistle.there(this) != ear) build(); }

    @Override protected void onPause() { tick.removeCallbacks(second); super.onPause(); }

    /** "Make a backup" opens this screen at that part. */
    private void go(Intent i) {
        View v = places.get(String.valueOf(i.getStringExtra("at")));
        if (v != null) scroll.post(() -> scroll.smoothScrollTo(0, Math.max(0, v.getTop() - px(16))));
    }

    private boolean ear;               // the second listener's file was there when this page was made [feature: second listener]

    @Override void fill() {
        ear = Whistle.there(this);
        add(text("Controls", 28, INK, true), 0);
        state();
        silence();
        island();
        assistant();
        model();
        ultra();
        recordings();
        remotes();
        switches();
        sentence();
        missed();
        speed();
        microphone();
        important();
        backup();
    }

    // ------------------------------------------------------------------ right now

    private void state() {
        String[] names = {"Microphone", "Class", "AI", "Sound", "Voice lock", "Test"};
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int c = 0; c < 2; c++) {
                int i = r * 2 + c;
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.addView(text(names[i], 14, GRAPHITE, false));
                now[i] = text("", 16, INK, true);
                now[i].setMaxLines(2);
                box.addView(now[i]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                if (c == 1) lp.leftMargin = px(16);
                row.addView(box, lp);
            }
            add(row, r == 0 ? 16 : 12);
        }
        showNow();
    }

    private void showNow() {
        boolean on = TalkService.isOn();
        long end = TalkService.classEnds(this), left = TestRun.until(this) - System.currentTimeMillis();
        now[0].setText(!on ? "Off: Talkpoint isn't on" : MicLog.isOn() ? "On" : "Off: " + (MicLog.why().isEmpty() ? "starting" : MicLog.why()));
        now[1].setText(end == 0 ? "None now" : (TalkService.examOn(this) ? "Exam until " : "Until ") + TalkService.clockText(end));
        now[2].setText(!Features.on(this, Features.AI) ? "Switched off" : shortAi(TalkService.aiState(this)));
        now[3].setText(TalkService.panicked(this) ? "All silenced" : TalkService.headphones(this).isEmpty() ? "No headphones" : "Headphones in");
        now[4].setText(VoiceLock.isOn(this) ? "On" : "Off, anyone can use it");
        now[5].setText(TestRun.active(this) ? String.format(Locale.ROOT, "%d:%02d left", left / 60_000, left / 1000 % 60) : "None");
        if (speedText != null) speedText.setText(speedNow());
    }

    private static String shortAi(String s) { return s.startsWith("asleep") ? "Asleep" : s.startsWith("ready") ? "Awake" : s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private void silence() {
        final boolean off = TalkService.panicked(this);
        add(button(off ? "Put everything back" : "Silence everything", !off, v -> { TalkService.silence(!off); v.postDelayed(this::build, 700); }), 20);
        add(text("Media, ringer, speech and the microphone, all at once. Also by saying “panic”, by holding Talkpoint's words at the top, or from its notification.", 15, GRAPHITE, false), 6);
    }

    private void model() {
        heading("AI model", "model");
        java.io.File f = TalkService.bestModel(this);
        String small = Models.smallScore(this);
        if (PhoneMind.needle(this)) add(text("Talkpoint's own small AI" + (small.isEmpty() ? "" : ". " + small), 15, INK, false), 4);
        else add(text(f == null ? "None on this phone yet. Commands still work, only freer sentences don't." : Models.name(this, f) + ", " + Models.gb(f.length()) + (Models.score(this, f).isEmpty() ? "" : ". " + Models.score(this, f)), 15, INK, false), 4);
        add(button("Choose a model", false, v -> startActivity(new Intent(this, ModelsActivity.class))), 10);
    }

    // [feature: digital assistant]
    private void assistant() {
        heading("Call it with a button", "assistant");
        boolean chosen = AssistActivity.chosen(this);
        add(text(chosen ? "Talkpoint is this phone's digital assistant. Hold the power button, or swipe in from a bottom corner, and it listens at once."
                : "Make Talkpoint this phone's digital assistant. Holding the power button then calls it, and it listens at once. Google's assistant no longer opens that way.", 15, INK, false), 4);
        add(button(chosen ? "Choose another one" : "Choose Talkpoint", false, v -> AssistActivity.choose(this)), 10);
        if (chosen) add(text("If holding the button does nothing, look for “Power button” in the phone's settings and set it to the digital assistant.", 14, GRAPHITE, false), 8);
    }

    // [feature: ultra mode]
    private void ultra() {
        heading("Ultra mode", "ultra");
        add(text("One whole task, planned and done step by step: “ultra, find the latest message in Unofficial and forward it to Varun”.", 15, INK, false), 4);
        add(button("Open ultra mode", false, v -> startActivity(new Intent(this, UltraActivity.class))), 10);
    }

    // [feature: record action]
    private void recordings() {
        if (!Features.on(this, Features.RECORD)) return;
        heading("Recorded actions", "recordings");
        List<String> all = RecordMode.names(this);
        add(text("Do something once, give it a name, and “commit” with that name does it again." + (all.isEmpty() ? "" : " You have " + String.join(", ", all) + "."), 15, INK, false), 4);
        add(button("Open recorded actions", false, v -> startActivity(new Intent(this, RecordingsActivity.class))), 10);
    }

    // [feature: glass island]
    /** What the phone's infrared light is a remote for. Only on phones that have one. [feature: tv and fan remote] */
    private void remotes() {
        if (!RemoteControl.there(this) || !Features.on(this, Features.REMOTE)) return;
        heading("TV and fan", "remote");
        for (String kind : new String[] {"tv", "fan"}) {
            String it = kind.equals("tv") ? "TV" : "fan", name = RemoteControl.name(this, kind);
            add(text(name.isEmpty() ? "No " + it + " paired yet" : "The " + it + " is paired: " + name, 17, INK, false), 10);
            add(button("Pair " + (name.isEmpty() ? "the " : "another ") + it, false, v -> { if (!TalkService.pair(kind)) toast("Switch Talkpoint on first"); }), 6);
        }
        add(text("Switch it on, point the top of the phone at it, and say or tap “Yes” as soon as it reacts. After that: “turn off the TV”, “TV volume up 5”, “channel 205”, “TV mute”, “fan speed 3”, “turn off the fan”.", 14, GRAPHITE, false), 8);
    }

    private void island() {
        heading("The glass at the top", "island");
        boolean on = Features.on(this, Features.ISLAND);
        add(toggle("Dynamic island", on, yes -> { Features.set(this, Features.ISLAND, yes); scroll.post(this::build); }), 6);
        add(text(on ? "The small circle opens into a big panel when something is recognised, and shrinks again afterwards. Off: it stays small, and the words are in a small capsule of the same glass."
                : "Off, so it stays small: a circle, and the words in a small capsule of the same glass. On: it opens into a big panel when something is recognised. Also by saying “turn on the dynamic island”.", 14, GRAPHITE, false), 0);
        for (String[] f : Features.ALL) if (ofIsland(f[0])) {
            add(toggle(f[1], Features.on(this, f[0]), yes -> { Features.set(this, f[0], yes); scroll.post(this::build); }), 10);
            add(text(f[2], 14, GRAPHITE, false), 0);
        }
        boolean colours = !Features.on(this, Features.CLEAR);
        if (!colours) {
            final SharedPreferences p = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
            final TextView how = text("The glass is " + IslandPlan.clear(Island.clearness(this)), 17, INK, false);
            add(how, 14);
            android.widget.SeekBar bar = new android.widget.SeekBar(this);
            bar.setMax(IslandPlan.CLEAREST / 5);                                     // in steps of 5 percent
            bar.setProgress(Math.round(Island.clearness(this) / 5f));
            bar.setMinimumHeight(px(48));
            bar.setContentDescription("How see-through the glass is");
            bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar b, int now, boolean finger) { if (!finger) return; p.edit().putInt(Island.PREF_CLEAR, 5 * now).apply(); how.setText("The glass is " + IslandPlan.clear(5 * now)); TalkService.clearnessChanged(); }
                @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
                @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
            });
            add(bar, 0);
            add(text("Haze on the left, nothing but the page on the right. Also by saying “set the glass to 70 percent”, “make the glass clearer” or “make the glass less clear”.", 14, GRAPHITE, false), 0);
        }
        state(IslandPlan.Mood.AWAKE, "Awake", "The eye is open");
        state(IslandPlan.Mood.LISTENING, "Listening", (colours ? "A touch of blue. " : "") + "The eye opens wider with your voice");
        state(IslandPlan.Mood.THINKING, "Thinking", (colours ? "A touch of amber. " : "") + "The eye looks around");
        state(IslandPlan.Mood.ASLEEP, "Asleep", "The eye is closed. Say “wake up”");
        add(text("With the microphone off there's no circle.", 14, GRAPHITE, false), 10);
    }

    /** Switches that are about the glass at the top, so they're next to that of the island. */
    private static boolean ofIsland(String id) { return id.equals(Features.CLEAR) || id.equals(Features.GLASS) || id.equals(Features.MOVES); }

    private void state(IslandPlan.Mood m, String name, String what) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(new Island.Key(this, m));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(14), 0, 0, 0);
        col.addView(text(name, 17, INK, true));
        col.addView(text(what, 14, GRAPHITE, false));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        add(r, 12);
    }

    // ------------------------------------------------------------------ switches

    private void switches() {
        heading("Switches", "switches");
        add(text("If a part misbehaves, turn it off here. Nothing else changes.", 15, GRAPHITE, false), 4);
        for (String[] f : Features.ALL) {
            if (f[0].equals(Features.EAR) && !Whistle.there(this)) { second(f); continue; }         // [feature: second listener]
            if (f[0].equals(Features.ISLAND) || ofIsland(f[0])) continue;                            // [feature: glass island] they have a place of their own, above
            Switch s = toggle(f[1], Features.on(this, f[0]), on -> { Features.set(this, f[0], on); if (f[0].equals(Features.RECORD)) scroll.post(this::build); });
            add(s, 10);
            if (!f[2].isEmpty()) add(text(f[2], 14, GRAPHITE, false), 0);
        }
        final boolean exact = SoundAccess.allowed(this);
        add(text("Exact rewind", 17, INK, false), 18);
        add(text(exact ? "On. “Rewind 30 seconds” goes back exactly that far." : "Without it, “rewind 30 seconds” uses the player's own steps. Android calls this notification access, "
                + "because that's the only way to see where a song is. Talkpoint leaves as soon as Android connects it, so it never gets your notifications.", 14, GRAPHITE, false), 0);
        if (!exact) add(button("Turn on exact rewind", false, v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))), 8);
    }

    /** Its file isn't on this phone yet, so there's nothing to switch on. [feature: second listener] */
    private void second(String[] f) {
        add(toggle(f[1], false, on -> { startActivity(new Intent(this, ModelsActivity.class).putExtra("at", "ear")); scroll.post(this::build); }), 10);
        add(text(f[2], 14, GRAPHITE, false), 0);
    }

    // ------------------------------------------------------------------ trying a sentence

    private void sentence() {
        heading("Try a sentence", "try");
        add(text("Type what you'd say. It shows what Talkpoint would do, without doing it.", 15, GRAPHITE, false), 4);
        final EditText in = new EditText(this);
        in.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        in.setTextColor(INK);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setContentDescription("Sentence to try");
        in.setHint("brightness 30% and start a 20-minute timer");
        add(in, 4);
        final TextView what = text("", 17, INK, true), how = text("", 14, GRAPHITE, false);
        add(what, 4);
        add(how, 0);
        in.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) {
                String s = e.toString().trim();
                String[] r = s.isEmpty() ? new String[] {"", "", ""} : TalkService.tryOut(ControlsActivity.this, s);
                what.setText(r[0]);
                how.setText(r[1].isEmpty() ? "" : r[1] + ", " + r[2] + " ms");
            }
        });
        add(button("That's wrong, keep it", false, v -> {
            String s = in.getText().toString().trim();
            if (s.isEmpty()) return;
            Missed.add(this, s, what.getText().toString().replace('\n', ' '));
            toast("Kept in the list below");
            build();
        }), 8);
        final TextView result = text("", 15, INK, false);
        add(button("Check all fixed sentences", false, v -> {
            result.setText("Checking…");
            new Thread(() -> {
                String say;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(getAssets().open("golden.txt"), StandardCharsets.UTF_8))) {
                    Golden.Result g = Golden.run(r);
                    say = g.right + " of " + g.all + " understood as they should be, " + String.format(Locale.ROOT, "%.2f", g.nanos / 1e6 / g.all) + " ms each";
                    if (!g.wrong.isEmpty()) say += "\n" + String.join("\n", g.wrong.subList(0, Math.min(5, g.wrong.size())));
                } catch (IOException e) { say = "Couldn't read them: " + e.getMessage(); }
                final String s = say;
                runOnUiThread(() -> result.setText(s));
            }).start();
        }), 8);
        add(result, 6);
    }

    private void missed() {
        heading("Not understood", "missed");
        List<String[]> all = Missed.list(this);
        add(text(all.isEmpty() ? "Nothing yet. Sentences Talkpoint misses are kept here, on this phone only. When it does the wrong thing, say “that was wrong”."
                : "Kept on this phone only.", 15, GRAPHITE, false), 4);
        for (int i = 0; i < Math.min(12, all.size()); i++) {
            String[] m = all.get(i);
            add(text("“" + m[0] + "”" + (m[1].isEmpty() ? "" : "\nIt did: " + m[1]), 16, INK, false), 10);
        }
        if (all.isEmpty()) return;
        if (all.size() > 12) add(text("and " + (all.size() - 12) + " more", 15, GRAPHITE, false), 8);
        add(button("Copy all " + all.size(), true, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Talkpoint sentences", Missed.export(this)));
            toast("Copied. Paste them to whoever builds Talkpoint");
        }), 12);
        add(button("Clear the list", false, v -> { Missed.clear(this); build(); }), 8);
    }

    // ------------------------------------------------------------------ speed and the microphone

    private void speed() {
        heading("Speed", "speed");
        speedText = text(speedNow(), 15, INK, false);
        add(speedText, 4);
        SharedPreferences p = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
        add(toggle("Show it on screen after each command", p.getBoolean(Speed.PREF_SHOW, false), on -> p.edit().putBoolean(Speed.PREF_SHOW, on).apply()), 12);
    }

    private static String speedNow() {
        Speed.Run r = Speed.last();
        if (r == null) return "Say a command, then look here to see where the time went.";
        StringBuilder b = new StringBuilder("Last command: ").append(r);
        String[] names = {"Waiting for you to finish", "Working out what it means", "AI", "Doing it"};
        Speed.Part[] parts = {x -> x.waited, x -> x.understood, x -> x.ai, x -> x.carriedOut};
        b.append("\n\nLast ").append(Speed.count()).append(Speed.count() == 1 ? " command" : " commands, usually and at worst");
        for (int i = 0; i < parts.length; i++) {
            double[] m = Speed.middle(parts[i]);
            if (m != null) b.append('\n').append(names[i]).append(": ").append(ms(m[0])).append(Speed.count() == 1 ? "" : ", " + ms(m[1]));
        }
        return b.toString();
    }

    private static String ms(double v) { return v < 10 ? String.format(Locale.ROOT, "%.1f ms", v) : Math.round(v) + " ms"; }

    private void microphone() {
        heading("Microphone", "mic");
        String ear = TalkService.earState(this);
        if (!ear.isEmpty()) add(text(ear, 15, INK, false), 4);
        if (!TalkService.stillState(this).isEmpty()) add(text(TalkService.stillState(this), 15, INK, false), 4);          // [feature: rests in silence]
        add(text("Every time the microphone went on or off, and why. Nothing you say is written here.", 15, GRAPHITE, false), 4);
        List<String> log = MicLog.read(this, 15);
        TextView t = text(log.isEmpty() ? "Nothing yet" : String.join("\n", log), 14, INK, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        add(t, 8);
        add(toggle("Detailed log", getSharedPreferences(TalkService.PREFS, MODE_PRIVATE).getBoolean(Private.PREF, false), on -> Private.detailed(this, on)), 12);
        add(text("Also writes what's said, names and messages into the phone's own log, to find out why something went wrong. Turn it off again afterwards.", 14, GRAPHITE, false), 0);
    }

    private void important() {
        heading("Important people", "important");
        add(text("Before a message goes to a teacher, sir, madam or doctor, Talkpoint asks and waits for a clear yes. For anyone else, say “always ask before messaging” and the name.", 15, GRAPHITE, false), 4);
        for (Map.Entry<String, Boolean> e : Important.chosen(this).entrySet()) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.addView(text(e.getKey() + (e.getValue() ? "" : ": doesn't ask"), 17, INK, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView x = text("Remove", 15, INK, true);
            x.setGravity(Gravity.CENTER);
            x.setMinHeight(px(48));
            x.setPadding(px(16), 0, 0, 0);
            x.setContentDescription("Remove " + e.getKey());
            tap(x, v -> { getSharedPreferences(Important.STORE, MODE_PRIVATE).edit().remove(e.getKey()).apply(); build(); });
            r.addView(x);
            add(r, 6);
        }
    }

    // ------------------------------------------------------------------ backup

    /** Settings worth keeping. Anything not named here (what's scheduled, what was said, this phone's own state) stays out. */
    private static final Set<String> KEEP = new java.util.HashSet<>(Arrays.asList(TalkService.PREF_QUIET, TalkService.PREF_SEGMENTED, TalkService.PREF_READY_BEEP, TalkService.PREF_INDIAN,
            TalkService.PREF_WAKE, TalkService.PREF_SCREEN_OFF, TalkService.PREF_SPEAKER, TalkService.PREF_SMS, TalkService.PREF_AUTO_SEND, Asker.PREF_ASK_CALL, Writer.PREF_CLICKS, Speed.PREF_SHOW, "class_week", "off_features"));
    private static final String[] STORES = {"notes", "spoken_shortcuts", "learned_names", "learned_fixes", "my_details", Important.STORE, "recordings", LearnedWords.STORE};

    private void backup() {
        heading("Backup", "backup");
        add(text("One small file with your settings, timetable, notes, lists, shortcuts, learned names and words, and saved details. It isn't locked, so keep it somewhere private. "
                + "Voices, history and scheduled messages stay out.", 15, GRAPHITE, false), 4);
        add(button("Save a backup", true, v -> pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "Talkpoint backup " + new java.text.SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(new java.util.Date()) + ".txt"), SAVE)), 12);
        add(button("Restore a backup", false, v -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)), 8);
        if (new java.io.File(getFilesDir(), UNDO_FILE).exists()) add(button("Undo the last restore", false, v -> {
            try { put(Backup.read(new String(java.nio.file.Files.readAllBytes(new java.io.File(getFilesDir(), UNDO_FILE).toPath()), StandardCharsets.UTF_8))); new java.io.File(getFilesDir(), UNDO_FILE).delete(); toast("Back as it was"); }
            catch (IOException | IllegalArgumentException e) { toast("Couldn't undo it: " + e.getMessage()); }
            build();
        }), 8);
    }

    private void pick(Intent i, int code) { try { startActivityForResult(i, code); } catch (RuntimeException e) { toast("This phone has no file picker"); } }

    static String everything(Context c) {
        Map<String, Map<String, ?>> all = new LinkedHashMap<>();
        Map<String, Object> mine = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : c.getSharedPreferences(TalkService.PREFS, MODE_PRIVATE).getAll().entrySet()) if (KEEP.contains(e.getKey())) mine.put(e.getKey(), e.getValue());
        all.put(TalkService.PREFS, mine);
        for (String s : STORES) all.put(s, c.getSharedPreferences(s, MODE_PRIVATE).getAll());
        return Backup.write(all);
    }

    /** Replaces only what the file has. */
    private void put(Map<String, Map<String, Object>> stores) {
        for (Map.Entry<String, Map<String, Object>> s : stores.entrySet()) {
            boolean settings = s.getKey().equals(TalkService.PREFS);
            if (!settings && !Arrays.asList(STORES).contains(s.getKey())) continue;
            SharedPreferences.Editor e = getSharedPreferences(s.getKey(), MODE_PRIVATE).edit();
            if (!settings) e.clear(); else for (String k : KEEP) e.remove(k);
            for (Map.Entry<String, Object> v : s.getValue().entrySet()) {
                if (settings && !KEEP.contains(v.getKey())) continue;
                Object x = v.getValue();
                if (x instanceof Boolean) e.putBoolean(v.getKey(), (Boolean) x);
                else if (x instanceof Integer) e.putInt(v.getKey(), (Integer) x);
                else if (x instanceof Long) e.putLong(v.getKey(), (Long) x);
                else if (x instanceof Float) e.putFloat(v.getKey(), (Float) x);
                else e.putString(v.getKey(), (String) x);
            }
            e.commit();
        }
        Features.reload();
        Contacts.forgetRecent();
        OneShot.forget();
        TalkService.classEdge(this);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Uri u = data == null ? null : data.getData();
        if (result != RESULT_OK || u == null) return;
        if (code == SAVE) {
            try (OutputStream out = getContentResolver().openOutputStream(u, "wt")) { out.write(everything(this).getBytes(StandardCharsets.UTF_8)); toast("Backup saved"); }
            catch (IOException | RuntimeException e) { toast("Couldn't save it: " + e.getMessage()); }
            return;
        }
        final Map<String, Map<String, Object>> found;
        try (InputStream in = getContentResolver().openInputStream(u)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) { all.write(b, 0, n); if (all.size() > 5_000_000) throw new IllegalArgumentException("That file is too big to be a Talkpoint backup"); }
            found = Backup.read(new String(all.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) { toast(e.getMessage() == null ? "Couldn't read that file" : e.getMessage()); return; }
        StringBuilder what = new StringBuilder();
        String[][] names = {{TalkService.PREFS, "settings and timetable"}, {"notes", "notes and lists"}, {"spoken_shortcuts", "shortcuts"}, {"learned_names", "learned names"}, {"learned_fixes", "learned corrections"}, {"my_details", "saved details"}, {Important.STORE, "important people"}, {"recordings", "recorded actions"}, {LearnedWords.STORE, "learned words"}};
        for (String[] n : names) if (found.containsKey(n[0]) && !found.get(n[0]).isEmpty()) what.append("• ").append(found.get(n[0]).size()).append(' ').append(n[1]).append('\n');
        new AlertDialog.Builder(this).setTitle("Restore this backup?").setMessage(what + "\nThese replace what's in Talkpoint now. You can undo it here afterwards.")
                .setPositiveButton("Restore", (d, w) -> {
                    try { java.nio.file.Files.write(new java.io.File(getFilesDir(), UNDO_FILE).toPath(), everything(this).getBytes(StandardCharsets.UTF_8)); }
                    catch (IOException e) { toast("Nothing changed: this phone is out of space"); return; }
                    put(found);
                    toast("Restored");
                    build();
                }).setNegativeButton("Cancel", null).show();
    }
}
