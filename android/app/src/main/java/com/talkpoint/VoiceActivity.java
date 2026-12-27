package com.talkpoint;

import android.Manifest;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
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
public class VoiceActivity extends Page {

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
    private boolean unlocked, asking, recording;
    private String newName = "";
    private String note = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        showLocked();
        unlock();
    }

    @Override void fill() {}                              // what it shows depends on who's there, see newPage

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

        Switch on = toggle("Only these voices can use Talkpoint", VoiceLock.isOn(this), c -> { VoiceLock.setOn(this, c); note = ""; showPeople(); });
        on.setEnabled(!people.isEmpty());
        add(on, 16);
        add(text(people.isEmpty() ? "Add a voice first."
                : VoiceLock.isOn(this) ? "On. Everyone else, and the TV, is ignored."
                : "Off. Talkpoint obeys any voice.", 15, GRAPHITE, false), 4);

        heading("Voices", "Voices");
        for (VoiceLock.Person p : people) {
            add(row(p.name, "", "Remove", v -> new AlertDialog.Builder(this)
                    .setMessage("Remove " + p.name + "'s voice? Talkpoint will stop obeying it."
                            + (people.size() == 1 ? " It's the only one, so the voice lock turns off." : ""))
                    .setPositiveButton("Remove", (d, w) -> {
                        try { VoiceLock.remove(this, p.name); note = ""; }
                        catch (java.io.IOException e) { note = "Couldn't remove it: " + e.getMessage(); }
                        showPeople();
                    })
                    .setNegativeButton("Keep", null).show()), 12);
        }
        add(button("Add a voice", true, v -> askName()), 16);

        if (people.isEmpty()) return;
        heading("Test", "Test");
        add(text("Say any command and see who Talkpoint thinks it is. Try other people too.", 15, GRAPHITE, false), 4);
        add(button("Test a voice", false, v -> test()), 12);

        heading("Tune for this room", "Tune for this room");
        float moved = VoiceLock.tuned(this);
        add(text("For a noisy place like a classroom. First stay quiet while others talk, then say three short commands."
                + (moved == 0 ? "" : " Now " + Math.round(Math.abs(moved) * 100) + (moved > 0 ? " stricter" : " easier") + " than usual."), 15, GRAPHITE, false), 4);
        add(button("Tune now", false, v -> tuneRoom()), 12);
        if (moved != 0) add(button("Back to the usual level", false, v -> { VoiceLock.setTuned(this, 0); note = "Back to the usual level."; showPeople(); }), 12);

        heading("How strict", "How strict");
        RadioGroup g = new RadioGroup(this);
        String[] names = { "Easier: rarely ignores you, others may get through",
                "Normal", "Strict: others rarely get through, you may need to repeat" };
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(100 + i);
            rb.setText(names[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            rb.setTextColor(INK);
            rb.setTypeface(Letters.page(this, 17, false));
            rb.setButtonTintList(android.content.res.ColorStateList.valueOf(INK));
            rb.setMinHeight(px(48));
            g.addView(rb);
        }
        g.check(101 + VoiceLock.strictness(this));
        g.setOnCheckedChangeListener((gr, id) -> VoiceLock.setStrictness(this, id - 101));
        add(g, 4);
        List<String> log = VoiceLock.log(this, 12);
        if (!log.isEmpty()) {
            heading("Recent checks", "Recent checks");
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
        EditText name = field(new EditText(this), 20);
        name.setHint("Name");
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        add(name, 10);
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

    private void newPage(String title) {
        blank();
        title(title);
        setContentView(scroll);
    }

    private ProgressBar bar() {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        b.setMax(1000);
        b.setProgressTintList(android.content.res.ColorStateList.valueOf(INK));
        add(b, 12);
        return b;
    }

}
