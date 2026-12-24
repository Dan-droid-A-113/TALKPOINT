package com.talkpoint;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Whose voices may control the phone. Everything here is behind the fingerprint or screen lock,
 * and it locks again as soon as the screen is left.
 */
public class VoiceActivity extends Activity {

    private static final int INK = 0xFF000000, PAPER = 0xFFFFFFFF, GRAPHITE = 0xFF4D4D4D, MIST = 0xFFF2F2F2;
    private static final int REQUEST_UNLOCK = 7;
    private static final long RECORD_MS = 4000;

    /** Read aloud when adding a voice: full sentences, and short commands like the real ones. */
    private static final String[] LINES = {
            "Open WhatsApp and send a message to my friend",
            "Scroll down, then go back to the home screen",
            "Go home. Go back. Tap search.",
            "Turn on the torch and make the screen brighter",
            "Show numbers. Scroll up. Open camera.",
            "Wake up, Talkpoint, and listen to what I say" };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final VoiceTap tap = new VoiceTap();
    private final List<float[]> prints = new ArrayList<>();
    private LinearLayout page;
    private float dp;
    private boolean unlocked, asking, recording;
    private String newName = "";
    private String note = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        showLocked();
        unlock();
    }

    @Override protected void onStop() {
        super.onStop();
        stopRecording();
        if (!asking) { unlocked = false; note = ""; showLocked(); }
    }

    @Override protected void onDestroy() {
        stopRecording();
        work.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (recording) { stopRecording(); showPeople(); } else super.onBackPressed();
    }

    // ------------------------------------------------------------------ fingerprint or screen lock

    private void unlock() {
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (!km.isDeviceSecure()) {
            note = "This phone has no screen lock. Set a fingerprint, PIN or pattern in Settings first, "
                    + "so nobody else can change whose voice works.";
            showLocked();
            return;
        }
        if (asking) return;
        asking = true;
        if (Build.VERSION.SDK_INT >= 30) {
            new BiometricPrompt.Builder(this)
                    .setTitle("Voice lock")
                    .setSubtitle("Confirm it's you to manage voices")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { answered(true); }
                        @Override public void onAuthenticationError(int code, CharSequence msg) { answered(false); }
                    });
        } else {
            startActivityForResult(km.createConfirmDeviceCredentialIntent("Voice lock",
                    "Confirm it's you to manage voices"), REQUEST_UNLOCK);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_UNLOCK) answered(result == RESULT_OK);
    }

    private void answered(boolean ok) {
        asking = false;
        unlocked = ok;
        if (ok) { note = ""; showPeople(); } else showLocked();
    }

    // ------------------------------------------------------------------ screens

    private void showLocked() {
        newPage("Voice lock");
        add(text("Use your fingerprint or screen lock to see and change whose voices work.", 17, GRAPHITE, false), 12);
        if (!note.isEmpty()) add(text(note, 16, INK, true), 16);
        add(button("Unlock", true, v -> unlock()), 24);
    }

    private void showPeople() {
        if (!unlocked) { showLocked(); return; }
        List<VoiceLock.Person> people = VoiceLock.people(this);
        newPage("Voice lock");
        if (!note.isEmpty()) add(text(note, 16, INK, true), 12);

        Switch on = new Switch(this);
        on.setText("Only these voices can use Talkpoint");
        on.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        on.setTextColor(INK);
        on.setMinHeight(px(48));
        on.setEnabled(!people.isEmpty());
        on.setChecked(VoiceLock.isOn(this));
        on.setOnCheckedChangeListener((CompoundButton b, boolean c) -> { VoiceLock.setOn(this, c); note = ""; showPeople(); });
        add(on, 16);
        add(text(people.isEmpty() ? "Add a voice first."
                : VoiceLock.isOn(this) ? "On. Everyone else, and the TV, is ignored."
                : "Off. Talkpoint obeys any voice.", 15, GRAPHITE, false), 4);

        add(text("Voices", 22, INK, true), 32);
        for (VoiceLock.Person p : people) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(px(16), px(8), px(8), px(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(MIST);
            bg.setCornerRadius(px(12));
            r.setBackground(bg);
            r.addView(text(p.name, 18, INK, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            View del = button("Remove", false, v -> new AlertDialog.Builder(this)
                    .setMessage("Remove " + p.name + "'s voice? Talkpoint will stop obeying it."
                            + (people.size() == 1 ? " It's the only one, so the voice lock turns off." : ""))
                    .setPositiveButton("Remove", (d, w) -> {
                        try { VoiceLock.remove(this, p.name); note = ""; }
                        catch (java.io.IOException e) { note = "Couldn't remove it: " + e.getMessage(); }
                        showPeople();
                    })
                    .setNegativeButton("Keep", null).show());
            del.setContentDescription("Remove " + p.name);
            r.addView(del);
            add(r, 12);
        }
        add(button("Add a voice", true, v -> askName()), 16);

        if (people.isEmpty()) return;
        add(text("Test", 22, INK, true), 32);
        add(text("Say any command and see who Talkpoint thinks it is. Try other people too.", 15, GRAPHITE, false), 4);
        add(button("Test a voice", false, v -> test()), 12);

        add(text("Tune for this room", 22, INK, true), 32);
        float moved = VoiceLock.tuned(this);
        add(text("For a noisy place like a classroom. First stay quiet while others talk, then say three short commands."
                + (moved == 0 ? "" : " Now " + Math.round(Math.abs(moved) * 100) + (moved > 0 ? " stricter" : " easier") + " than usual."), 15, GRAPHITE, false), 4);
        add(button("Tune now", false, v -> tuneRoom()), 12);
        if (moved != 0) add(button("Back to the usual level", false, v -> { VoiceLock.setTuned(this, 0); note = "Back to the usual level."; showPeople(); }), 12);

        add(text("How strict", 22, INK, true), 32);
        RadioGroup g = new RadioGroup(this);
        String[] names = { "Easier: rarely ignores you, others may get through",
                "Normal", "Strict: others rarely get through, you may need to repeat" };
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(100 + i);
            rb.setText(names[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            rb.setTextColor(INK);
            rb.setMinHeight(px(48));
            g.addView(rb);
        }
        g.check(101 + VoiceLock.strictness(this));
        g.setOnCheckedChangeListener((gr, id) -> VoiceLock.setStrictness(this, id - 101));
        add(g, 4);
        List<String> log = VoiceLock.log(this, 12);
        if (!log.isEmpty()) {
            add(text("Recent checks", 22, INK, true), 32);
            add(text("Scores only. No sound or words are kept.", 15, GRAPHITE, false), 4);
            add(text(String.join("\n", log), 15, INK, false), 8);
            add(button("Clear the list", false, v -> { VoiceLock.clearLog(this); showPeople(); }), 12);
        }
        add(text("Voices are checked on this phone and never sent anywhere. This stops other people and the TV, "
                + "but it isn't a password: a recording of your voice could fool it.", 15, GRAPHITE, false), 24);
    }

    private void askName() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1);
            return;
        }
        newPage("Add a voice");
        add(text("Whose voice is it?", 18, INK, true), 20);
        EditText name = new EditText(this);
        name.setHint("Name");
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        name.setTextColor(INK);
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        add(name, 4);
        add(text("They will read " + LINES.length + " short lines aloud, 4 seconds each. Do it somewhere quiet, "
                + "holding the phone the way it's normally used, in a normal voice.", 16, GRAPHITE, false), 16);
        add(button("Start", true, v -> {
            newName = name.getText().toString().trim();
            if (newName.isEmpty()) { name.setError("Type a name"); return; }
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(name.getWindowToken(), 0);
            prints.clear();
            if (startRecording()) line(0, "");
        }), 20);
        add(button("Cancel", false, v -> showPeople()), 12);
    }

    // ------------------------------------------------------------------ recording

    private boolean startRecording() {
        TalkService.setEnrolling(true);          // so the lines aren't run as commands
        recording = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (tap.start()) return true;
        stopRecording();
        note = "The microphone isn't available: " + tap.problem;
        showPeople();
        return false;
    }

    private void stopRecording() {
        if (!recording) return;
        recording = false;
        main.removeCallbacksAndMessages(null);
        tap.stop();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        TalkService.setEnrolling(false);
    }

    /** Shows one line, records it, and moves on by itself. */
    private void line(int i, String problem) {
        newPage("Read this aloud");
        add(text("Line " + (i + 1) + " of " + LINES.length, 16, GRAPHITE, false), 8);
        if (!problem.isEmpty()) add(text(problem, 16, INK, true), 8);
        add(text(LINES[i], 30, INK, true), 20);
        TextView state = text("Get ready…", 18, GRAPHITE, false);
        add(state, 24);
        ProgressBar bar = bar();
        add(button("Cancel", false, v -> { stopRecording(); showPeople(); }), 32);
        record(state, bar, i == 0 ? 2500 : 1500, sound -> work.execute(() -> {
            float[] speech = VoiceLock.speechOnly(sound);
            float seconds = speech.length / (float) VoiceTap.RATE;
            float[] print = null;
            String error = "";
            try { if (seconds >= 0.8f) print = VoiceLock.print(this, speech); } catch (Throwable e) { error = e.toString(); }
            final float[] done = print;
            final String err = error;
            main.post(() -> {
                if (!recording) return;
                if (!err.isEmpty()) { stopRecording(); note = "Voice matching failed: " + err; showPeople(); return; }
                if (done == null) { line(i, "I didn't hear enough. Read it again, a little louder."); return; }
                prints.add(done);
                if (i + 1 < LINES.length) line(i + 1, ""); else finishVoice();
            });
        }));
    }

    private void finishVoice() {
        stopRecording();
        float agree = VoiceLock.agreement(prints);
        android.util.Log.i(TalkService.TAG, "voice added, agreement " + agree);
        if (agree < 0.45f) {
            note = "The recordings didn't sound like one person, usually because of noise or another voice. "
                    + "Nothing was saved. Try again somewhere quieter.";
            showPeople();
            return;
        }
        try {
            VoiceLock.add(this, new VoiceLock.Person(newName, VoiceLock.average(prints, -1)));
            note = newName + "'s voice is added. Test it below"
                    + (VoiceLock.isOn(this) ? "." : ", then switch the voice lock on.");
        } catch (java.io.IOException e) { note = "Couldn't save the voice: " + e.getMessage(); }
        showPeople();
    }

    private void test() {
        note = "";
        if (!startRecording()) return;
        newPage("Test a voice");
        TextView state = text("Get ready…", 22, INK, true);
        add(state, 24);
        ProgressBar bar = bar();
        record(state, bar, 1200, sound -> work.execute(() -> {
            VoiceLock.Match m = null;
            String error = "";
            try { m = VoiceLock.match(this, sound); } catch (Throwable e) { error = e.toString(); }
            final VoiceLock.Match r = m;
            final String err = error;
            main.post(() -> {
                if (!recording) return;
                stopRecording();
                android.util.Log.i(TalkService.TAG, "voice test: " + (r != null ? r : err));
                if (r != null && r.seconds >= VoiceLock.MIN_SECONDS) VoiceLock.note(this, r);
                if (r == null) note = "Voice matching failed: " + err;
                else if (r.seconds < VoiceLock.MIN_SECONDS) note = "I didn't hear anyone. Try again, a little louder.";
                else note = (r.ok ? "That's " + r.name + "." : "Not recognized, so it would be ignored.")
                            + " Match " + Math.round(Math.max(0, r.score) * 100) + ", needs " + Math.round(r.needed * 100) + ".";
                showPeople();
            });
        }));
    }

    // ------------------------------------------------------------------ tuning for a room

    private static final String[] COMMANDS = { "Talkpoint, open WhatsApp", "Talkpoint, go home", "Talkpoint, what time is it" };
    private float room;
    private final List<Float> mine = new ArrayList<>();

    private void tuneRoom() {
        note = "";
        mine.clear();
        room = -1;
        if (!startRecording()) return;
        newPage("Tune for this room");
        add(text("Stay quiet", 30, INK, true), 20);
        add(text("Let the room talk as it usually does. This takes 4 seconds.", 16, GRAPHITE, false), 8);
        TextView state = text("Get ready…", 18, GRAPHITE, false);
        add(state, 24);
        ProgressBar bar = bar();
        add(button("Cancel", false, v -> { stopRecording(); showPeople(); }), 32);
        record(state, bar, 2500, sound -> check(sound, m -> { room = m == null ? -1 : VoiceLock.margin(m); command(0, ""); }));
    }

    private void command(int i, String problem) {
        newPage("Say this");
        add(text((i + 1) + " of " + COMMANDS.length, 16, GRAPHITE, false), 8);
        if (!problem.isEmpty()) add(text(problem, 16, INK, true), 8);
        add(text(COMMANDS[i], 30, INK, true), 20);
        TextView state = text("Get ready…", 18, GRAPHITE, false);
        add(state, 24);
        ProgressBar bar = bar();
        add(button("Cancel", false, v -> { stopRecording(); showPeople(); }), 32);
        record(state, bar, 1500, sound -> check(sound, m -> {
            if (m == null) { command(i, "I didn't hear you. Say it again, a little louder."); return; }
            mine.add(VoiceLock.margin(m));
            if (i + 1 < COMMANDS.length) { command(i + 1, ""); return; }
            stopRecording();
            float[] all = new float[mine.size()];
            for (int k = 0; k < all.length; k++) all[k] = mine.get(k);
            VoiceLock.Tuning t = VoiceLock.tune(all, room);
            if (t.ok) VoiceLock.setTuned(this, t.move);
            android.util.Log.i(TalkService.TAG, "voice tuned: mine=" + mine + " room=" + room + " move=" + t.move + " ok=" + t.ok);
            note = t.say;
            showPeople();
        }));
    }

    private interface Checked { void done(VoiceLock.Match m); }

    /** Scores a recording. Gives null when nobody spoke. */
    private void check(float[] sound, Checked then) {
        work.execute(() -> {
            VoiceLock.Match m = null;
            String error = "";
            try { m = VoiceLock.match(this, sound); } catch (Throwable e) { error = e.toString(); }
            final VoiceLock.Match r = m == null || m.seconds < VoiceLock.MIN_SECONDS ? null : m;
            final String err = error;
            main.post(() -> {
                if (!recording) return;
                if (!err.isEmpty()) { stopRecording(); note = "Voice matching failed: " + err; showPeople(); return; }
                then.done(r);
            });
        });
    }

    private interface Sound { void ready(float[] sound); }

    private void record(TextView state, ProgressBar bar, long waitMs, Sound then) {
        main.postDelayed(() -> {
            state.setText("Speak now");
            state.setTextColor(INK);
            final long from = SystemClock.uptimeMillis();
            main.post(new Runnable() {
                @Override public void run() {
                    long t = SystemClock.uptimeMillis() - from;
                    bar.setProgress((int) (1000 * t / RECORD_MS));
                    if (t < RECORD_MS) { main.postDelayed(this, 40); return; }
                    state.setText("Checking…");
                    then.ready(tap.since(from));
                }
            });
        }, waitMs);
    }

    // ------------------------------------------------------------------ building blocks

    private int px(float v) { return Math.round(v * dp); }

    private void newPage(String title) {
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(PAPER);
        s.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(24), px(28), px(24), px(48));
        page.addView(text(title, 28, INK, true));
        s.addView(page);
        setContentView(s);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private ProgressBar bar() {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        b.setMax(1000);
        add(b, 12);
        return b;
    }

    private View button(String label, boolean filled, View.OnClickListener go) {
        TextView b = text(label, 17, filled ? PAPER : INK, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(px(52));
        b.setPadding(px(24), 0, px(24), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(26));
        if (filled) bg.setColor(INK); else { bg.setColor(PAPER); bg.setStroke(px(1.5f), INK); }
        b.setBackground(bg);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(go);
        return b;
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(topDp);
        page.addView(v, lp);
    }
}
