package com.talkpoint;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.HandlerThread;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.telecom.TelecomManager;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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
    static final String PREF_SEGMENTED = "segmented_listening";
    static final String PREF_READY_BEEP = "ready_beep";

    /** A short soft beep when Talkpoint is ready for the next command (not on silent restarts). */
    private ToneGenerator tone;
    private boolean beepWhenReady = true;

    final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    Overlay overlay;
    private final Writer writer = new Writer(this);        // keyboard commands and typing
    private final Asker asker = new Asker(this);           // who was meant, and "Are you sure?" before calls
    private final Follow follow = new Follow();            // what the last request was about
    private Pocket pocket;
    private RingTouch touch;

    OneShot.World world() { return world; }
    boolean isSimpleCommand(String said) { return isCommand(clean(said)) || isShutdown(clean(said)); }
    void askBeep() { if (!TestRun.active(this)) beep(ToneGenerator.TONE_PROP_BEEP, 70); }
    private SpeechRecognizer rec;
    private boolean usingOnDevice;   // rec is the on-device recognizer
    private boolean onDeviceFailed;  // stop trying the on-device recognizer
    private boolean offlineFailed;   // stop asking the online recognizer to prefer offline
    private boolean sleeping;
    private boolean busy;            // a recognition session is open
    private int errorsInARow;
    private long lastCallbackAt;     // last time the recognizer told us anything
    private String partial = "";     // newest live words in this session
    private long partialAt;          // when they last changed
    private long partialSettle = 1000; // how long those words must stay unchanged before acting
    private String ignoredPrefix = "";
    private boolean segmentedNow;        // this round uses Android 13+ segmented listening
    private boolean skipNextSegment;     // we already acted on this phrase from its live words
    private boolean segmentedBroken;     // this phone's recognizer doesn't do segmented sessions
    private long sessionStartedAt;
    private int quickEnds;               // segmented sessions that ended almost at once   // noise at the start of this round ("En", "La") to skip
    private float loudest;           // loudest level in this session, to spot a silent microphone
    private int silentRuns;          // sessions in a row that heard pure silence
    private boolean everHeardSound;

    /** Read by the setup screen so it can show what is really happening. */
    static volatile String lastHeard = "";
    static volatile String lastProblem = "";
    static volatile long lastSoundAt;
    static final String TAG = "Talkpoint";

    // ---------------------------------------------------------------- on-device AI helper
    /** Where the downloaded model lives (app-private storage, no permission needed). */
    static File modelFile(Context c) { return new File(c.getExternalFilesDir(null), "functiongemma.litertlm"); }
    /** The model trained on Talkpoint's own actions (put there by install-ai-model.bat). Preferred when present. */
    static File trainedModelFile(Context c) {
        File two = new File(c.getExternalFilesDir(null), "talkpoint-actions-2.litertlm");          // [feature: ultra mode] the one that can plan too
        return two.length() > TRAINED_MIN_BYTES ? two : new File(c.getExternalFilesDir(null), "talkpoint-actions.litertlm");
    }
    static final long TRAINED_MIN_BYTES = 100_000_000L;
    static final String PREF_TRAINED_BROKEN = "trained_model_broken";

    /** The model to use: the trained one unless it failed to load, else the standard one, else null. */
    static File bestModel(Context c) {
        File pick = Models.chosen(c);
        if (pick != null) return pick;
        File t = trainedModelFile(c);
        if (t.exists() && t.length() > TRAINED_MIN_BYTES) {
            String broken = c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_TRAINED_BROKEN, "");
            if (!broken.equals(stamp(t))) return t;
        }
        File f = modelFile(c);
        return f.exists() && f.length() > MODEL_MIN_BYTES ? f : null;
    }

    private static String stamp(File f) { return f.length() + ":" + f.lastModified(); }
    static final long MODEL_MIN_BYTES = 250_000_000L;
    static volatile String brainState = "not downloaded";

    private Brain brain;
    private String brainPath = "";
    private boolean brainLoading;
    private HandlerThread brainThread;
    private Handler brainHandler;
    private boolean inSteps;          // running a list of steps: don't ask the AI again

    /**
     * Test hook: "adb shell am broadcast -a com.talkpoint.SAY --es text 'go home'" runs a command
     * as if spoken. Only senders holding DUMP (the adb shell, the system) can reach it, so other
     * apps cannot use it to control the phone.
     */
    private TextToSpeech tts;

    private long roomIgnoredUntil;
    private long holdUntil;            // tests: write messages and open calls, but never send or call
    static final String PREF_PAUSED = "mic_paused";
    static final String ACTION_PAUSE = "com.talkpoint.voice.PAUSE", ACTION_SILENCE = "com.talkpoint.voice.SILENCE";

    static boolean paused(Context c) { SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE); return p.getBoolean(PREF_PAUSED, false) || p.contains(PREF_PANIC); }

    /** Why the microphone is off right now, or "" when it isn't. The same words go in the microphone log. */
    private String offBecause() {
        if (TestRun.active(this)) return "test";
        if (panicked(this)) return "everything silenced";
        if (classEnds(this) > 0) return (examOn(this) ? "exam" : "class") + " until " + clockText(classEnds(this));
        if (paused(this)) return "paused";
        if (waitsForButton(this)) return "button only";             // [feature: button only]
        return screenOff && !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SCREEN_OFF, false) ? "screen off" : "";
    }

    /** The microphone is off: paused by the person, or for a test. No beeps or spoken answers either. */
    private boolean micIsOff() { 
        return TestRun.active(this) || resting(this)
                || screenOff && !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SCREEN_OFF, false);
    }

    /** Pauses or resumes listening, from the notification, the app or by voice. */
    static void setPaused(Context c, boolean on) {
        c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_PAUSED, on).apply();
        if (!on) endPanic(c);
        MicService.refresh(c);
        restCheckedAt = 0;
        final TalkService t = self;
        if (t != null) t.main.post(() -> {
            Log.i(TAG, on ? "microphone paused" : "microphone resumed");
            t.wasResting = resting(t);
            t.micChanged(on ? "Microphone paused. Resume from the notification" : "Listening again");
        });
    }

    private final BroadcastReceiver pauseReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) {
            if (ACTION_SILENCE.equals(in.getAction())) panic("notification");
            else if (buttonOnly(TalkService.this) && !paused(TalkService.this) && classEnds(TalkService.this) == 0) setUltra(TalkService.this, true);        // [feature: button only]
            else if (resting(TalkService.this)) endRest(TalkService.this); else setPaused(TalkService.this, true);
        }
    };

    /** Starts or ends a test run. While one is on, the microphone is off and nothing leaves the phone. */
    private void testMic(boolean off, String run) {
        main.removeCallbacks(leaseOver);
        String was = TestRun.id(this);
        if (off) {
            if (!was.isEmpty() && !was.equals(run)) cleanUpTest("replaced by " + run);
            if (was.equals(run)) TestRun.renew(this);
            else { dropFlows(); TestRun.begin(this, run); copyNotes(pages(), notesBeforeTest()); writer.clearTestCopies(); Contacts.forgetTests(this); LearnedWords.forgetTests(this); }
            if (savedUndo == null) { savedUndo = undoStack; undoStack = new UndoStack(); }
            main.postDelayed(leaseOver, TestRun.LEASE_MS + 500);
        } else if (run.isEmpty() || was.isEmpty() || was.equals(run)) cleanUpTest("finished");
        Log.i(TAG, off ? "microphone off for testing" : "test over");
        micChanged(off ? "Testing. The microphone is off" : paused(this) ? "Microphone paused. Resume from the notification" : "Listening again");
    }

    /** The cable came out or the script stopped: end the run anyway. */
    private final Runnable leaseOver = new Runnable() {
        @Override public void run() { if (!TestRun.id(TalkService.this).isEmpty()) testMic(false, ""); }
    };

    /** Removes only what this run scheduled or switched on. */
    /** Forgets everything under way: waiting steps, lists, countdowns and answers from the AI. */
    private void dropFlows() {
        ultra.stop("stopped");                      // [feature: ultra mode]
        actions.stopReplay("");                     // [feature: record action]
        picker.stop();                              // [feature: select several]
        remote.stop();                              // [feature: tv and fan remote]
        below.stop();                               // [feature: further down]
        flowGeneration++;
        listGeneration++;
        flows = 0;
        brainWaiting = null;
        listRunning = false;
        callReadyUntil = 0;
        pending = null;
        asker.close();
        main.removeCallbacks(tick);
    }

    /** A recording that a computer put into Talkpoint's own folder. It's shown with everything it would do, and only kept after a yes on the phone. [feature: record action] */
    private void recordingFile(String file) {
        File f = new File(getExternalFilesDir(null), "recordings/" + new File(file).getName());
        try {
            Recording r = RecordMode.fromFile(f);
            if (TestRun.active(this)) { RecordMode.put(this, r); Log.i(TAG, "REC added, " + r.steps.size() + " steps"); return; }
            startActivity(new Intent(this, RecordingsActivity.class).putExtra("file", f.getName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (java.io.IOException | IllegalArgumentException e) { Log.i(TAG, "REC not added: " + e.getMessage()); }
    }

    private String modelBeforeTest;
    private static final String COPIED = "copied before a test";
    private SharedPreferences notesBeforeTest() { return getSharedPreferences("notes_before_test", MODE_PRIVATE); }

    /** Notes and lists as they were, so whatever a test adds or removes is gone afterwards. */
    private static void copyNotes(SharedPreferences from, SharedPreferences to) {
        SharedPreferences.Editor e = to.edit().clear();
        for (java.util.Map.Entry<String, ?> n : from.getAll().entrySet()) if (!n.getKey().equals(COPIED)) e.putString(n.getKey(), String.valueOf(n.getValue()));
        if (!from.contains(COPIED)) e.putString(COPIED, "");
        e.commit();
    }

    private void cleanUpTest(String why) {
        int n = 0;
        SharedPreferences q = getSharedPreferences(PREF_TEST_QUEUE, MODE_PRIVATE);
        for (String k : new ArrayList<>(q.getAll().keySet())) { cancelTestLater(Long.parseLong(k)); n++; }
        q.edit().clear().apply();
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (p.contains(PREF_CLASS_TEST)) {
            String[] old = p.getString(PREF_CLASS_TEST, "0\n0\n").split("\n", 3);
            p.edit().putLong(PREF_CLASS_UNTIL, Long.parseLong(old[0])).putLong(PREF_CLASS_SKIP, Long.parseLong(old[1])).putString(PREF_CLASS_WEEK, old[2]).remove(PREF_CLASS_TEST).apply();
            restCheckedAt = 0;
            scheduleClassEdge();
        }
        if (notesBeforeTest().contains(COPIED)) { copyNotes(notesBeforeTest(), pages()); notesBeforeTest().edit().clear().apply(); }
        writer.clearTestCopies();
        actions.close();
        RecordMode.forgetTests(this);
        LearnedWords.forgetTests(this);              // [feature: learned words]
        Contacts.forgetTests(this);
        dropFlows();               // anything half done belongs to the test: it must not finish for real
        if (savedUndo != null) { undoStack = savedUndo; savedUndo = null; }
        if (p.contains(PREF_PANIC) && p.getString(PREF_PANIC, "").endsWith("|test")) endPanic(this);
        if (p.getString(PREF_EXAM, "").endsWith("|test")) endExam(this);
        follow.clear();
        if (modelBeforeTest != null) { Models.choose(this, modelBeforeTest.isEmpty() ? null : new File(modelBeforeTest)); modelBeforeTest = null; modelChanged(this); }
        Features.reload();
        Important.forgetTests(this);
        if (pocket != null) pocket.pretend = null;
        if (island != null) island.pretend(null, 0);
        TestRun.end(this, why + ", removed " + n + " scheduled");
        featuresChanged();
    }

    /** It was off for a test, a class, an exam or a pause: the person is told when it's on again. Not after every unlocking. */
    private boolean tellWhenBack;

    /** The microphone went off or came back. */
    private void micChanged(String say) {
        String off = offBecause();
        if (!off.isEmpty()) { MicLog.off(this, off); if (!off.equals("screen off") && !off.equals("button only")) tellWhenBack = true; }
        heardUntil = SystemClock.uptimeMillis();
        boolean back = off.isEmpty() && tellWhenBack;
        if (back) tellWhenBack = false;
        main.removeCallbacks(watchdog);
        partial = "";
        busy = false;
        stillOver();                                 // [feature: rests in silence]
        if (micIsOff()) {
            if (rec != null) { cancelRound(); try { rec.destroy(); } catch (RuntimeException ignored) {} rec = null; }
            tap.stop();
            overlay.setEar(Overlay.Ear.OFF);
        }
        if (back) { overlay.warn("The microphone is on again"); Buzz.micOn(this); }
        else overlay.say(say);
        listenSoon(300);
    }

    private static String readLine(File f, String fallback) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String l = r.readLine();
            return l == null || l.trim().isEmpty() || l.trim().equals("1") ? fallback : l.trim();
        } catch (java.io.IOException e) { return fallback; }
    }

    private void beep(int kind, int ms) { if (tone != null && !micIsOff()) tone.startTone(kind, ms); }

    private static volatile long testUntil;
    static boolean testing() { return SystemClock.uptimeMillis() < testUntil; }

    private final BroadcastReceiver testSay = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) {
            String t = in.getStringExtra("text");
            if ("com.talkpoint.SPEAK".equals(in.getAction())) { speak(String.valueOf(t)); return; }
            if ("com.talkpoint.GOLDEN".equals(in.getAction()) && TestRun.active(TalkService.this)) { golden(in.getBooleanExtra("ai", false)); return; }
            if ("com.talkpoint.TOUCH".equals(in.getAction()) && TestRun.active(TalkService.this)) { Rect a = overlay.touchAt(); Log.i(TAG, "TOUCH taking=" + (touch != null && touch.taking()) + " at=" + a.centerX() + "," + a.centerY()); if (in.getBooleanExtra("away", false)) swipedAway(); return; }
            if ("com.talkpoint.ISLAND".equals(in.getAction()) && TestRun.active(TalkService.this)) {
                if (island != null && in.hasExtra("mood")) island.pretend(in.getStringExtra("mood"), in.getFloatExtra("voice", 0));
                Log.i(TAG, "ISLAND " + (island == null ? "off" : island.state()));
                return;
            }       // [feature: glass island]
            if ("com.talkpoint.MODEL".equals(in.getAction()) && TestRun.active(TalkService.this)) {
                if (modelBeforeTest == null) { File m = Models.chosen(TalkService.this); modelBeforeTest = m == null ? "" : m.getPath(); }
                String path = String.valueOf(in.getStringExtra("path"));
                new Thread(() -> { for (Models.Found m : Models.find(TalkService.this)) Log.i(TAG, "MODEL found " + m.file + " " + Models.gb(m.file.length())); }).start();
                if (in.hasExtra("path")) { Models.choose(TalkService.this, path.isEmpty() ? null : new File(path)); modelChanged(TalkService.this); }
                return;
            }
            if ("com.talkpoint.EARTEST".equals(in.getAction()) && TestRun.active(TalkService.this)) { earTest(new File(getExternalFilesDir(null), "ear/" + new File(String.valueOf(in.getStringExtra("file"))).getName())); return; }
            if ("com.talkpoint.MEDIA".equals(in.getAction()) && TestRun.active(TalkService.this)) {
                File f = new File("/data/local/tmp/tp-media.pcm");
                if (in.getIntExtra("play", 0) > 0) MediaTest.play(f, in.getIntExtra("play", 0));
                else if (in.getBooleanExtra("say", false)) MediaTest.say(TalkService.this, new File("/data/local/tmp/tp-reel.pcm"), new String[] {"scroll down", "go back", "open camera", "volume up", "take a screenshot", "open settings"});
                else MediaTest.run(TalkService.this, f, new int[] {0, 14}, 7);
                return;
            }       // [feature: media filter]
            if ("com.talkpoint.TWICE".equals(in.getAction()) && TestRun.active(TalkService.this)) { twiceTest(in.getStringExtra("file"), in.getStringExtra("words")); return; }       // [feature: second listener]
            // [feature: record action]
            if ("com.talkpoint.REC".equals(in.getAction())) { if (in.hasExtra("add")) recordingFile(in.getStringExtra("add")); else if (TestRun.active(TalkService.this)) Log.i(TAG, "REC " + actions.test(in.getStringExtra("where"), in.getStringExtra("steps"))); return; }
            if ("com.talkpoint.PICK".equals(in.getAction()) && TestRun.active(TalkService.this)) { picker.test(String.valueOf(in.getStringExtra("what"))); return; }       // [feature: select several]
            if ("com.talkpoint.LOOK".equals(in.getAction()) && TestRun.active(TalkService.this)) { screenLook.test(String.valueOf(in.getStringExtra("what"))); return; }       // [feature: look at the screen]
            if ("com.talkpoint.PRESS".equals(in.getAction()) && TestRun.active(TalkService.this)) { below.test(String.valueOf(in.getStringExtra("name")), String.valueOf(in.getStringExtra("how"))); return; }       // [feature: further down]
            if ("com.talkpoint.TREE".equals(in.getAction()) && TestRun.active(TalkService.this)) { tree(); return; }
            if ("com.talkpoint.NAP".equals(in.getAction()) && TestRun.active(TalkService.this)) { if (needle != null) needle.stop("for a test"); return; }       // [feature: Needle]
            if ("com.talkpoint.PICTURE".equals(in.getAction()) && TestRun.active(TalkService.this)) { startActivity(new Intent(TalkService.this, PictureActivity.class).putExtra("page", in.getStringExtra("page")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)); return; }         // [feature: look at the screen] the page
            if ("com.talkpoint.KILLTAP".equals(in.getAction()) && TestRun.active(TalkService.this)) { Log.i(TAG, "KILLTAP " + (killButton == null ? "not there" : "at " + killButton.where())); return; }
            if ("com.talkpoint.TRIM".equals(in.getAction()) && TestRun.active(TalkService.this)) { onTrimMemory(TRIM_MEMORY_RUNNING_LOW); return; }
            if ("com.talkpoint.VOLPROBE".equals(in.getAction()) && TestRun.active(TalkService.this)) { volumeProbe(); return; }
            if ("com.talkpoint.HEAR".equals(in.getAction()) && TestRun.active(TalkService.this)) { new HearTest(TalkService.this).run(in.getStringExtra("dir"), in.getBooleanExtra("names", true)); return; }
            if ("com.talkpoint.CLICK".equals(in.getAction()) && TestRun.active(TalkService.this)) { if (in.getIntExtra("n", 2) == 1) oneClick(null); else writer.doubleClick(); return; }
            if ("com.talkpoint.PUT".equals(in.getAction()) && TestRun.active(TalkService.this)) { writer.fill(String.valueOf(t)); return; }
            if ("com.talkpoint.BOX".equals(in.getAction()) && TestRun.active(TalkService.this)) { Log.i(TAG, "BOX " + writer.inBox()); return; }
            if ("com.talkpoint.STATE".equals(in.getAction())) { Log.i(TAG, "STATE " + stateForTests()); return; }
            if ("com.talkpoint.VOICETEST".equals(in.getAction())) { voiceHandler.post(() -> VoiceLock.selfTest(TalkService.this)); return; }
            if ("com.talkpoint.MIC".equals(in.getAction())) {
                if (in.hasExtra("pause")) setPaused(TalkService.this, in.getBooleanExtra("pause", true));
                if (in.getBooleanExtra("loud", false) && TestRun.active(TalkService.this)) { endPanic(TalkService.this); restCheckedAt = 0; wasResting = resting(TalkService.this); return; }
                String run = in.getStringExtra("run") == null ? "" : in.getStringExtra("run");
                if (in.hasExtra("off")) testMic(in.getBooleanExtra("off", true), in.getBooleanExtra("off", true) && run.isEmpty() ? "manual" : run);
                // Pretends the phone delivered a test's alarm long after that test was over.
                if (in.getBooleanExtra("leak", false)) new LaterReceiver().onReceive(TalkService.this, new Intent(TalkService.this, LaterReceiver.class)
                        .putExtra("test", true).putExtra("run", "an-old-run").putExtra("expires", System.currentTimeMillis() - 45_000).putExtra("id", 1L));
                return;
            }
            // Without a run, this would be carried out for real.
            if (!TestRun.active(TalkService.this)) { Log.i(TAG, "refused a test command: no test run is on"); return; }
            inPassword = writer.secret();
            phraseStartedAt = SystemClock.uptimeMillis();
            Log.i(TAG, "test command: " + q(t));
            roomIgnoredUntil = SystemClock.uptimeMillis() + 8_000;
            // During a test run, the room is ignored and nothing that reaches other people or
            // rings later is carried out: those are only written to the log.
            if (in.getBooleanExtra("dry", false)) testUntil = SystemClock.uptimeMillis() + 15_000;
            else testUntil = 0;
            holdUntil = in.getBooleanExtra("hold", false) ? SystemClock.uptimeMillis() + 25_000 : 0;
            if (in.hasExtra("pocket") && pocket != null) pocket.pretend = in.getBooleanExtra("pocket", false);
            if (t != null && in.getBooleanExtra("room", false)) {
                Log.i(TAG, "as if heard in the room, would act after " + settleFor(t) + " ms");
                roomIgnoredUntil = 0;
                deliver(java.util.Collections.singletonList(t));
                return;
            }
            if (t != null && !t.trim().isEmpty()) {
                trustNext = true;
                deliver(java.util.Collections.singletonList(t));
            }
        }
    };

    /** Only for tests: how the screen is built, by the names its app gave the parts. No words from it, since those can be private. */
    private void tree() {
        int[] n = {0};
        walk((x, b) -> {
            String id = x.getViewIdResourceName();
            if (id == null && !x.isClickable() && !x.isLongClickable() || n[0]++ > 220) return;
            Log.i(TAG, "TREE " + (id == null ? "-" : id.replaceAll(".*/", "")) + " " + String.valueOf(x.getClassName()).replaceAll(".*\\.", "") + " " + b.toShortString() + (x.isClickable() ? " click" : "") + (x.isLongClickable() ? " hold" : "") + (x.isSelected() ? " selected" : "")
                    + (x.getText() == null ? "" : " text:" + x.getText().length()) + (x.getContentDescription() == null ? "" : " desc:" + x.getContentDescription().length()));
        });
        Log.i(TAG, "TREE end " + n[0]);
    }

    /** Which ways of changing the media volume this phone allows from the background. Only when nothing plays. */
    private void volumeProbe() {
        AudioManager am = getSystemService(AudioManager.class);
        if (am.isMusicActive()) return;
        int m = AudioManager.STREAM_MUSIC, a = am.getStreamVolume(m);
        am.adjustStreamVolume(m, AudioManager.ADJUST_RAISE, 0);
        int b = am.getStreamVolume(m);
        am.adjustStreamVolume(m, AudioManager.ADJUST_LOWER, 0);
        int c = am.getStreamVolume(m);
        am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, m, 0);
        int d = am.getStreamVolume(m);
        am.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER, m, 0);
        Log.i(TAG, "VOLPROBE start=" + a + " raise=" + b + " lower=" + c + " suggested raise=" + d + " lower=" + am.getStreamVolume(m) + " fixed=" + am.isVolumeFixed());
    }

    /** The person's own things as short fingerprints, so a test can check that it left them as they were. */
    private String stateForTests() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String later = p.getString(PREF_LATER, "");
        return "timetable=" + Integer.toHexString((p.getString(PREF_CLASS_WEEK, "") + p.getLong(PREF_CLASS_UNTIL, 0)).hashCode())
                + " scheduled=" + (later.trim().isEmpty() ? 0 : later.trim().split("\n").length)
                + " notes=" + Integer.toHexString(pages().getAll().hashCode()) + " shortcuts=" + shortcuts().getAll().size()
                + " details=" + Integer.toHexString((Writer.details(this).toString() + Writer.fixes(this)).hashCode())
                + " paused=" + paused(this) + " silenced=" + panicked(this) + " exam=" + examOn(this) + " mic=" + (MicLog.isOn() ? "on" : "off") + " canBrightness=" + Settings.System.canWrite(this) + " canSilent=" + silentAccess() + " canAlarms=" + canExact(this) + " needsName=" + wakeOn(this)
                + " playing=" + getSystemService(AudioManager.class).isMusicActive() + " ai=" + (brain == null ? "asleep" : "awake")
                + " media=" + (media == null ? "none" : media.state().replace(' ', '_')) + " ownmic=" + (ownMicWanted() ? ownWorked ? "works" : "ready" : !Features.on(this, Features.OWNMIC) ? "switched off" : ownFailed ? "failed" : onDeviceFailed ? "recognizer failed" : "not possible") + " worked before=" + workedBefore() + " asleep=" + sleeping;
    }

    // ---------------------------------------------------------------- turning off completely
    static final String ACTION_SHUTDOWN = "com.talkpoint.voice.SHUTDOWN";
    private boolean shuttingDown;

    private final BroadcastReceiver shutdownReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) { shutDown("notification"); }
    };

    /**
     * Turns Talkpoint off entirely: stops listening, lets go of the microphone and the AI model,
     * removes the notification and switches the accessibility service off. It stays off until
     * the person turns it on again in Accessibility settings (or from the Talkpoint app).
     */
    void shutDown(String why) {
        if (shuttingDown) return;
        shuttingDown = true;
        Log.i(TAG, "shutting down (" + why + ")");
        main.removeCallbacksAndMessages(null);
        try { if (rec != null) { rec.cancel(); rec.destroy(); rec = null; } } catch (RuntimeException ignored) {}
        tap.stop();
        MicService.stop(this);
        numbers.stop("Talkpoint is off");
        ultra.stop("Talkpoint is off");
        picker.stop();                               // [feature: select several]
        showKillButton();
        clearMarks();
        asker.close();
        overlay.setEar(Overlay.Ear.SLEEPING);
        MicLog.off(this, "Talkpoint was turned off");
        overlay.say("Talkpoint is off. Turn it on again in Accessibility settings");
        beep(ToneGenerator.TONE_PROP_ACK, 150);
        // Give the message a moment on screen, then switch the service off for good.
        new Handler(android.os.Looper.getMainLooper()).postDelayed(this::disableSelf, 1500);
    }

    // ---------------------------------------------------------------- voice lock
    /** True while someone is adding a voice: Talkpoint must not act on what they read out. */
    static volatile boolean enrolling;
    static volatile String lastVoice = "";
    private static volatile TalkService self;
    private final VoiceTap tap = new VoiceTap();
    // [feature: own microphone]
    private final OwnMic ownMic = new OwnMic(tap);
    private MediaFilter media;                          // [feature: media filter] null until Talkpoint is connected
    private long nameToldAt = -600_000L;                 // [feature: media filter]
    private boolean ownNow;            // this round, the recognizer gets its sound from here
    private boolean ownFailed;         // this phone's recognizer doesn't take it
    private long heardUntil;           // everything said before this moment has been dealt with
    private int ownErrors;
    private int ownDeaf;               // rounds with a voice in them that the recognizer didn't notice
    private boolean ownWorked;         // it has understood sound from here at least once
    private boolean deviceWorked;      // so has the on-device recognizer
    private boolean renewRecognizer;
    private int comebacks;
    private static final String PREF_OWN_WORKED = "own_mic_worked";

    /** It has worked on this phone some time before. Then a noisy minute right after a start says nothing about this phone. */
    private boolean workedBefore() { return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_OWN_WORKED, false); }

    /** The recognizer has understood something from here, so everything's fine with this way of listening. */
    private void ownWorks() {
        ownDeaf = comebacks = 0;
        if (ownWorked) return;
        ownWorked = true;
        if (!workedBefore()) getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_OWN_WORKED, true).apply();
    }

    /** What worked before and fails now is tried again after five minutes, instead of staying off until Talkpoint restarts. */
    private void backLater(Runnable back) {
        if (++comebacks > 6) return;
        main.postDelayed(() -> { back.run(); ownErrors = errorsInARow = 0; renewRecognizer = true; Log.i(TAG, "trying the better way of listening again"); }, 300_000);
    }
    private float ownLoudest;
    private HandlerThread voiceThread;
    private Handler voiceHandler;
    private long phraseStartedAt;      // when the first words of the current phrase showed up
    private boolean trustNext;         // a test command from adb, which has no voice

    /** Frees the microphone while the voice setup screen records. */
    static void setEnrolling(boolean on) {
        enrolling = on;
        final TalkService t = self;
        if (t == null || !on) return;
        t.main.post(() -> {
            t.main.removeCallbacks(t.watchdog);
            t.busy = false;
            t.partial = "";
            t.cancelRound();
            t.tap.stop();
            t.listenSoon(700);
        });
    }

    /** Checks that an added voice said this, then runs it. Anyone else is ignored. */
    private void checkVoice(final List<String> heard) {
        long now = SystemClock.uptimeMillis();
        // Words appear a little after they are spoken, so start a second earlier.
        long from = phraseStartedAt > 0 ? phraseStartedAt - 1000 : now - 2500;
        final float[] sound = tap.since(Math.max(from, now - 5000));
        final long was = calledWas;
        phraseStartedAt = 0;
        voiceHandler.post(() -> {
            long t0 = SystemClock.uptimeMillis();
            VoiceLock.Match m = null;
            String err = null;
            try { m = VoiceLock.match(this, sound); } catch (Throwable e) { err = e.toString(); }
            final VoiceLock.Match match = m;
            final String error = err;
            final long ms = SystemClock.uptimeMillis() - t0;
            main.post(() -> {
                if (shuttingDown) return;
                Log.i(TAG, "voice check " + ms + " ms for " + l(heard) + ": " + (match != null ? match : error));
                if (run != null) run.voice = ms;
                if (match != null) VoiceLock.note(TalkService.this, match);
                if (match != null && match.ok) {
                    lastVoice = match.name;
                    handleHeardNow(heard);
                    return;
                }
                overlay.setEar(earNow());
                // Not checked means not allowed, but say why, so it never just looks broken.
                if (match == null) problem("Voice lock isn't working. Open Talkpoint to turn it off");
                else if (match.seconds == 0) problem("Voice lock can't hear you. Open Talkpoint");
                else {
                    lastVoice = "not recognized";
                    calledUntil = Math.max(calledUntil, was);              // "Say it again" is still for this phone
                    if (!sleeping) overlay.say(match.seconds < VoiceLock.MIN_SECONDS
                            ? "Too short to know your voice. Say it again" : "Voice not recognized");
                }
            });
        });
    }

    /** What each number on screen points at, in NUMBERS or CHOICES mode. */
    private final List<Target> shown = new ArrayList<>();

    // [feature: number mode]
    private final NumberMode numbers = new NumberMode(this, main, new NumberMode.Screen() {
        @Override public List<Target> tappable() { return TalkService.this.tappable(); }
        @Override public void draw(List<Target> t) { drawNumbers(t); }
        @Override public boolean busyDrawing() { return overlay.mode == Overlay.Mode.CHOICES || overlay.mode == Overlay.Mode.GRID || overlay.mode == Overlay.Mode.WORDS || asker.open(); }
        @Override public boolean hearing() { return !partial.isEmpty() && partialSettle != NOT_FOR_US; }
    });

    // [feature: numbers heard better]
    private long numbersAt;            // when new numbers appeared or one was picked: a number is what comes next
    private int maybeNumber;           // "Did you mean 6?"
    private long maybeUntil;

    private boolean numbersShown() { return (overlay.mode == Overlay.Mode.NUMBERS || overlay.mode == Overlay.Mode.CHOICES) && !shown.isEmpty(); }
    private boolean numberExpected() { return SystemClock.uptimeMillis() - numbersAt < 8000; }

    /** Which number on the screen this must have been, from what the recognizer made of it. */
    private NumberSounds.Guess numberMeant(List<String> heard) { return numbersShown() ? NumberSounds.of(heard, shown.size(), numberExpected()) : null; }

    /** "five", "tap five". Words that only sound like numbers ("for", "to") count alone only when a number is expected. */
    private int numberIn(String t) {
        Matcher m = NUM_ACTION.matcher(t);
        if (!m.matches()) return -1;
        int n = Fuzzy.number(m.group(2));
        return n >= 0 && m.group(1) == null && m.group(2).matches("to|too|for|fore|won|ate|tree|free") && !numberExpected() ? -1 : n;
    }

    /** Presses the number that was meant, or asks. True if there was one. */
    private boolean numberHeard(List<String> heard, boolean onlySure) {
        NumberSounds.Guess g = numberMeant(heard);
        if (g == null || onlySure && !g.sure) return false;
        String t = clean(heard.get(0)), name = t.contains(" ") ? t.substring(t.indexOf(' ') + 1) : t;
        if (Math.max(quickScore(name), quickScore(t)) >= 0.9) return false;           // there's something with that very name
        Log.i(TAG, "number " + g + " from " + l(heard));
        keepWindow();
        if (g.sure) { pickNumber(g.number, "tap"); return true; }
        maybeNumber = g.number;
        maybeUntil = SystemClock.uptimeMillis() + 6000;
        overlay.point(g.number, 6000);
        overlay.say("Did you mean " + g.number + "? Say yes");
        return true;
    }

    private static final Pattern YES_NUMBER = Pattern.compile("(?:yes|yeah|yep|yup|ya|haan|han|ha|correct|right|ok|okay|sure|that one|tap it|press it|do it)(?: (?:yes|yeah|please|that one|tap it|press it|do it))?");

    /** The answer to "Did you mean 6?". [feature: numbers heard better] */
    private boolean numberAnswer(String said) {
        if (maybeNumber == 0) return false;
        int n = maybeNumber;
        boolean open = SystemClock.uptimeMillis() < maybeUntil && n <= numbersUp();              // [feature: second listener] the grid's numbers as well
        String t = Fuzzy.normalize(said);
        if (!open || !YES_NUMBER.matcher(t).matches() && !t.matches("no|nope|nahi|wrong")) { if (!open) maybeNumber = 0; return false; }
        maybeNumber = 0;
        overlay.point(0, 0);
        if (YES_NUMBER.matcher(t).matches()) pickNumber(n, overlay.mode == Overlay.Mode.GRID && !maybeTap ? null : "tap"); else overlay.say("OK. Which number?");       // [feature: second listener] only it asks about the grid
        keepWindow();
        return true;
    }

    // [feature: second listener] ---------------------------------------------------------------

    private Whistle ear;                   // the small second listener. It has nothing to run until the person has fetched its file
    private long saidFrom, saidUntil;      // when the words being dealt with were spoken. 0: nobody spoke them just now, they come from a test, the AI or a list
    private long roundFrom;                // where the sound of this listening round begins
    private long saidBefore;               // the last word of what was said before
    private boolean heardTwice;            // these words have been given to it already
    private boolean listeningTwice;        // it's still working on them
    private boolean onceMore;              // it was no help, so the same words are being dealt with once more
    private int phrase;                    // which words are being dealt with, so an answer about earlier ones is dropped

    /** Its file isn't in the app, so using it for the first time means fetching that. */
    private void fetchEar() {
        final Models.Offer o = Whistle.offer(this);
        String going = o == null ? "" : Models.progress(this, o);
        if (o == null) overlay.say("This version has no second listener to get");
        else if (Whistle.there(this)) overlay.say("The second listener is on this phone already");
        else if (!going.isEmpty()) overlay.say("Second listener: " + going);
        else asker.confirm("Get the second listener?", Models.gb(o.size) + ", once. When a number, a name or an app wasn't heard clearly, it listens to the same words again", "Get it", () -> {
            if (TestRun.held(this, "download", o.file)) return;
            Whistle.get(this, true);
            overlay.say("Getting it, " + Models.gb(o.size) + ". How far it is stands in your notifications");
        }, null, "Nothing was fetched");
    }

    /** Only for tests: how long it takes on this phone, and what it makes of a recording in Talkpoint's folder when it's told these words. */
    private void twiceTest(String file, String words) {
        File f = new File(getExternalFilesDir(null), "ear/" + new File(String.valueOf(file)).getName());
        float[] sound;
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
            byte[] b = new byte[(int) Math.min(f.length(), 16 * SecondEar.RATE)];
            in.readFully(b);
            sound = new float[b.length / 2];
            for (int i = 0; i < sound.length; i++) sound[i] = (short) (b[2 * i] & 255 | b[2 * i + 1] << 8) / 32768f;
        } catch (java.io.IOException e) { Log.i(TAG, "TWICE no " + f.getName() + ": " + e.getMessage()); return; }
        List<String> all = java.util.Arrays.asList(String.valueOf(words).split("\\|"));
        if (!ear.ask(sound, all, s -> Log.i(TAG, "TWICE " + ear.lastMs + " ms for " + sound.length * 1000L / SecondEar.RATE + " ms of sound and " + all.size() + " words: " + (s == null ? ear.lastProblem : s + " " + s.sure))))
            Log.i(TAG, "TWICE not possible: file " + Whistle.there(this) + ", program " + Needle.program(this).canExecute());
    }

    /** Words have come in, spoken just now or from somewhere else. */
    private void justSaid(List<String> heard, boolean spoken) {
        long now = SystemClock.uptimeMillis();
        boolean live = phraseStartedAt >= roundFrom && partialAt >= phraseStartedAt;           // it came in word by word, so it's known when
        long from = !spoken || !tap.running() ? 0 : Math.max(Math.max(roundFrom, saidBefore - 100), live ? phraseStartedAt - 1500 : now - 4000);
        if (spoken) saidBefore = live ? partialAt : now;
        // While the second listener works, people in the room may go on talking. That doesn't end it, a new command does.
        String x = heard.get(0), t = clean(x);
        if (listeningTwice && spoken && !isCommand(t) && !isShutdown(t) && !OneShot.everyday(x) && OneShot.parse(x, world) == null) return;
        phrase++;
        heardTwice = false;
        if (listeningTwice) { listeningTwice = thinking = false; aiRun = null; ear.stop(); }
        saidFrom = from;
        saidUntil = live ? Math.min(now, partialAt + 400) : now;
    }

    /**
     * What was heard isn't clear. The second listener gets the same sound, and the words that can be meant right now. then gets what
     * it heard, or null, and goes on from there. False when it can't be asked: then everything goes on as if there were none.
     */
    boolean hearTwice(java.util.Collection<String> words, java.util.function.Consumer<SecondEar.Said> then) {
        if (!canHearTwice()) return false;
        final float[] sound = tap.between(saidFrom, saidUntil);
        if (sound.length < SecondEar.RATE / 3) return false;
        final int flow = flowGeneration, which = phrase;
        if (!ear.ask(sound, words, s -> {
            if (which != phrase) return;                                  // something else has been said since
            listeningTwice = thinking = false;
            run = aiRun;
            aiRun = null;
            if (run != null) run.ear = ear.lastMs;
            Log.i(TAG, "second listener " + ear.lastMs + " ms for " + sound.length * 1000L / SecondEar.RATE + " ms: " + (s == null ? Private.of(ear.lastProblem) : l(s)));
            if (flow != flowGeneration || shuttingDown) { overlay.setEar(earNow()); return; }
            missedNow = false;
            long t0 = SystemClock.uptimeMillis();
            try { then.accept(s); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
            felt(SystemClock.uptimeMillis() - t0, false);
            overlay.setEar(earNow());
        })) return false;
        heardTwice = listeningTwice = thinking = true;
        overlay.setEar(Overlay.Ear.WORKING);
        return true;
    }

    /** Only for words someone has just said, once, and not where they're none of its business. */
    private boolean canHearTwice() {
        if (fromAi) return false;
        if (guarded()) return false;
        if (TestRun.active(this) && earTest == null) return false;           // tests hold things back, except those that are about hearing
        return saidFrom > 0 && SystemClock.uptimeMillis() - saidUntil < 3000 && !heardTwice && !inSteps && !inList && !sleeping && !inPassword && !writer.typing() && ear != null && Features.on(this, Features.EAR) && tap.running()
                && !inCall() && !lowMemory() && ear.ready();
    }

    /** The highest number that can be said now, those of the grid too. 0 when there are none. */
    private int numbersUp() { return numbersShown() ? shown.size() : overlay.mode == Overlay.Mode.GRID ? 9 : 0; }

    private boolean maybeTap;              // "tap 5" taps in the middle of that part of the grid, "5" alone only looks closer

    /** The same question as for a number that only sounded like one. [feature: second listener] */
    private void askNumber(int n, boolean tap) {
        maybeNumber = n;
        maybeTap = tap;
        maybeUntil = SystemClock.uptimeMillis() + 6000;
        overlay.point(n, 6000);
        overlay.say("Did you mean " + n + "? Say yes");
    }

    /** Numbers are on the screen, and what was heard is no clear one. Nor is it the name of something there, or nearly a command. */
    private boolean numberTwice(List<String> said) {
        if (numbersUp() == 0 || !SecondEar.brief(said.get(0), 4) || !canHearTwice()) return false;
        String t = clean(said.get(0));
        if (near(t) != null) return false;
        return Math.max(quickScore(t), quickScore(t.substring(t.indexOf(' ') + 1))) < 0.9 && meantTwice(said, () -> handle(said));
    }

    /**
     * Nothing here has that name, or no rule fits what was written. When the second listener makes it clear, that's done or asked about.
     * Otherwise again goes on as if there were none: it comes past here once more, but the same words are never listened to a third time.
     */
    private boolean meantTwice(List<String> said, Runnable again) {
        final String raw = said.get(0);
        if (!SecondEar.brief(raw, 6) || asker.open() || pending != null || !canHearTwice()) return false;
        final int most = numbersUp();
        final long since = numbersAt;
        final boolean steady = since < phraseStartedAt;                               // they were there when the words began
        // "Call" and "use" are said in every lecture, so a word like that isn't enough here: it only counts when Talkpoint was named.
        final boolean addressed = byNameOnly() || SystemClock.uptimeMillis() < windowUntil, expected = numberExpected() || overlay.mode == Overlay.Mode.CHOICES;
        final List<String> words = wordsNow(raw, most > 0 ? 15 : 40);
        if (actions.recording()) words.clear();                                      // while an action is being recorded only numbers press something
        if (!SecondEar.worth(raw, words, most, addressed, expected)) return false;
        if (most > 0) words.addAll(SecondEar.numbers(most));
        return hearTwice(words, s -> {
            boolean same = numbersUp() == most && numbersAt == since;                  // other numbers can have come up while it listened
            SecondEar.Meant m = most > 0 && same ? SecondEar.number(said, s, most, expected || addressed) : null;
            if (m == null) m = SecondEar.command(raw, s, words, addressed);
            if (m == null) { onceMore = true; try { again.run(); } finally { onceMore = false; } return; }
            learner.solved(raw);                                                          // [feature: learned words] it's known what that was, so what comes next is no correction of it
            Log.i(TAG, "second listener: " + l(raw) + " -> " + l(m));
            keepWindow();
            if (m.number > 0) {
                boolean tap = overlay.mode != Overlay.Mode.GRID || SecondEar.tap(raw) || SecondEar.tap(s.text);
                if (m.sure && steady) pickNumber(m.number, tap ? "tap" : null); else askNumber(m.number, tap);
                return;
            }
            final String todo = m.sentence;
            final Runnable go = () -> { heardTwice = true; handle(java.util.Collections.singletonList(SecondEar.asRule(todo))); };
            // Its own question has the number in it, and the others it could be.
            if (todo.startsWith("call ")) { asker.alwaysAsk(true); try { go.run(); } finally { asker.alwaysAsk(false); } }
            else if (m.sure) go.run();
            else asker.confirm(Character.toUpperCase(todo.charAt(0)) + todo.substring(1) + "?", "Heard “" + q(raw) + "”", "Yes", go, null, "Nothing done");
        });
    }

    /**
     * What can be meant right now, the max that sound most like what was written: the everyday commands, the apps on this phone, what's
     * on the screen and the people in the contacts.
     */
    private List<String> wordsNow(String written, int max) {
        if (apps.isEmpty()) loadApps();
        final List<String> labels = new ArrayList<>(), all = SecondEar.commands();
        walk((n, b) -> { String x = labels.size() < 200 ? ownLabel(n) : ""; if (!x.isEmpty()) labels.add(x); });
        all.addAll(SecondEar.named("open", apps.keySet()));
        all.addAll(SecondEar.named("tap", labels));
        all.addAll(SecondEar.people(Contacts.entries(), "call"));
        return SecondEar.likely(written, all, max);
    }

    /** Nobody in the contacts sounds like this name. then gets who it can have been after all, or nothing found. */
    boolean whoTwice(String name, java.util.function.Consumer<Contacts.Found> then) {
        if (!canHearTwice() || !Contacts.ready()) return false;
        final String front = SecondEar.before(name, lastHeard);
        final List<String> near = new ArrayList<>();
        for (String x : SecondEar.likely(name, SecondEar.people(Contacts.entries(), ""), 30)) near.add((front + " " + x).trim());
        return hearTwice(near, s -> then.accept(Contacts.find(SecondEar.nameIn(s, near))));
    }

    // [feature: kill button]
    private KillButton killButton;

    /** Puts the button there or takes it away, whichever its switch says. */
    private void showKillButton() {
        boolean want = Features.on(this, Features.KILL) && !shuttingDown;
        if (want && killButton == null) {
            try { killButton = new KillButton(this, wm, () -> { if (!TestRun.held(this, "kill", "kill button")) shutDown("kill button"); }); }
            catch (RuntimeException e) { Log.w(TAG, "kill button: " + e); }
        } else if (!want && killButton != null) { killButton.remove(); killButton = null; }
    }

    // [feature: record action] ---------------------------------------------------------------

    final RecordMode actions = new RecordMode(this, main, new RecordMode.Host() {
        @Override public void say(String words) { overlay.say(words); }
        @Override public void turn() { overlay.turn(); }
        @Override public boolean launch(String app, boolean fresh) { return startApp(app, fresh); }
        @Override public String appOf(String label) {
            if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
            String l = Spot.plain(label, true);
            for (Map.Entry<String, ComponentName> e : apps.entrySet()) {
                String n = Spot.plain(e.getKey(), true);
                if (!n.isEmpty() && (l.equals(n) || l.matches(Pattern.quote(n) + "(?: app)?(?: (?:has |with )?\\d+ .{0,40}| .{0,30}notifications?)"))) return e.getValue().getPackageName();
            }
            return null;
        }
        @Override public String called(String app) {
            try { return app.isEmpty() ? "" : getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(app, 0)).toString(); }
            catch (PackageManager.NameNotFoundException e) { return ""; }
        }
        @Override public void through(long ms, Runnable gesture) { TalkService.this.through(ms, gesture); }
        @Override public void command(String said) { inList = true; try { handle(java.util.Collections.singletonList(said)); } finally { inList = false; } }
        @Override public boolean idle() { if (ultra.busy()) return false; return flows <= 0 && pending == null && !asker.open() && !listRunning && !thinking && brainWaiting == null; }
        @Override public void raise() { if (touch != null) touch.raise(); if (killButton != null) killButton.raise(); }
        @Override public void ask(String title, String detail, String yes, Runnable go, Runnable no, String saidNo) { asker.confirm(title, detail, yes, go, no, saidNo); }
        @Override public boolean busyCalling() { return inCall(); }
        @Override public OneShot.World world() { return world; }
        @Override public boolean plain(String said) { String t = clean(said); return isCommand(t) || SCROLL_END.matcher(t).matches(); }
        @Override public boolean typing(String said) { return writer.typing() || TYPE.matcher(clean(said)).matches(); }
        @Override public Rect mark() {
            if (overlay.words()) return new Rect();
            Rect r = new Rect(overlay.touchAt());
            int half = Math.round(75 * getResources().getDisplayMetrics().density);
            return new Rect(Math.max(r.left, r.centerX() - half), r.top, Math.min(r.right, r.centerX() + half), r.bottom);
        }
        @Override public void window(long ms) { windowUntil = Math.max(windowUntil, SystemClock.uptimeMillis() + ms); }
        @Override public void changed() {
            boolean over = !actions.recording();
            if (over) numbers.stop("recording ended");
            if (over) clearMarks();
            overlay.recording(actions.label());
            touchable(overlay.words());
        }
        @Override public void shows(String label) { overlay.recording(label); }
        @Override public void stopOthers() {
            numbers.stop("something else begins");
            ultra.stop("something else begins");
            writer.stopTyping("");
            clearMarks();
        }
        @Override public void undo(String what, Runnable how) { undoWith(what, how); }
    });

    /** From the screen with the recordings. False when Talkpoint isn't on. */
    static boolean replay(String name) { final TalkService t = self; if (t == null) return false; t.main.post(() -> t.actions.play(name)); return true; }
    static boolean record() { final TalkService t = self; if (t == null) return false; t.main.postDelayed(() -> t.actions.start(""), 900); return true; }

    private static final java.util.Set<OneShot.Kind> RECORDING = java.util.EnumSet.of(OneShot.Kind.RECORD, OneShot.Kind.RECORD_STOP, OneShot.Kind.REPLAY, OneShot.Kind.RECORDINGS, OneShot.Kind.RECORD_FORGET, OneShot.Kind.RECORD_NAME, OneShot.Kind.CLOSE_APP);

    /** Its own words come first. Of the few ways a sentence was heard, the one with a recording's name in it counts. */
    private boolean recordingSaid(List<String> heard) {
        if (!Features.on(this, Features.RECORD) || asker.open() || pending != null) return false;
        if (writer.typing() && !byName && !Fuzzy.normalize(heard.get(0)).matches(".*\\brecord(?:ing)?\\b.*")) return false;
        if (actions.said(heard.get(0), world)) return true;
        if (byName) OneShot.forget();                                       // "the usual" alone means nothing, but "Talkpoint, the usual" does
        for (String h : heard) {
            OneShot o = OneShot.parse(h, world);
            if (o != null && RECORDING.contains(o.kind) && !o.app.equals("none")) return oneShot(h);
        }
        return false;
    }

    /** These words count without "Talkpoint" in front while something is being recorded or done again. */
    private boolean forRecording(String said) {
        String t = Fuzzy.normalize(said);
        return actions.recording() && t.matches("(?:okay |ok |please )*(?:stop|end|finish|done|cancel|discard|pause|resume|save|complete)\\b.*\\brecord(?:ing)?\\b.*") || actions.replaying() && OneShot.STOP.matcher(t).matches();
    }

    private void recording(OneShot o) {
        switch (o.kind) {
            case RECORD: actions.start(o.text); break;
            case RECORD_STOP:
                switch (o.app) {
                    case "drop": actions.drop(); break;
                    case "step": actions.undoStep(); break;
                    case "pause": case "resume": actions.pause(o.app.equals("pause")); break;
                    default: actions.stop(o.text);
                }
                break;
            case REPLAY: if (o.app.equals("none")) overlay.say("There's no recording called “" + o.text + "”. You have " + String.join(", ", RecordMode.names(this))); else actions.play(o.text); break;
            case RECORDINGS: {
                List<String> all = RecordMode.names(this);
                startActivity(new Intent(this, RecordingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                overlay.say(all.isEmpty() ? "No recordings yet. Say “record action”, do it once, then “stop recording”" : "Recordings: " + String.join(", ", all));
                break;
            }
            case RECORD_FORGET: {
                final Recording r = RecordMode.get(this, o.text);
                if (r == null) { overlay.say("There's no recording called “" + o.text + "”"); break; }
                RecordMode.remove(this, r.name);
                undoWith("deleting “" + r.name + "”", () -> RecordMode.put(this, r));
                overlay.say("Deleted “" + r.name + "”. Say “undo” to get it back");
                break;
            }
            case RECORD_NAME: {
                final Recording r = RecordMode.get(this, o.who);
                final String was = o.who, is = o.text;
                if (r == null) { overlay.say("There's no recording called “" + was + "”"); break; }
                if (RecordMode.get(this, is) != null) { overlay.say("There's one called “" + is + "” already"); break; }
                RecordMode.remove(this, was);
                r.name = is;
                RecordMode.put(this, r);
                undoWith("the new name", () -> { RecordMode.remove(this, is); r.name = was; RecordMode.put(this, r); });
                overlay.say("“" + was + "” is called “" + is + "” now");
                break;
            }
            case CLOSE_APP: {
                String app = o.app.equals("this") ? front() : apps.containsKey(o.app) ? apps.get(o.app).getPackageName() : "";
                if (app.isEmpty() || app.equals(getPackageName())) { overlay.say("There's nothing to close"); break; }
                final String name = o.app.equals("this") ? "the app" : o.app;
                overlay.say("Closing " + name);
                actions.closes(app, () -> overlay.say("Closed " + name));
                break;
            }
            default:
        }
    }

    // [feature: digital assistant] -----------------------------------------------------------

    /** The phone's digital assistant is wanted, because the power button was held for example. False when Talkpoint isn't on. */
    static boolean assist() {
        final TalkService t = self;
        if (t == null) return false;
        t.main.post(t::assistCalled);
        return true;
    }

    /** The same as hearing "Talkpoint". Another app could ask for this too, so a microphone that's off is only turned on after a yes. */
    private void assistCalled() {
        Log.i(TAG, "called with the button");
        overlay.turn();
        if (TestRun.active(this)) { overlay.say("Yes?"); return; }
        if (buttonOnly(this) && !paused(this) && classEnds(this) == 0) buttonOpen();             // [feature: button only]
        if (resting(this)) { asker.confirm("Turn the microphone on?", "It's off (" + offBecause() + ")", "Turn on", () -> endRest(this), null, "It stays off"); return; }
        if (SystemClock.uptimeMillis() < speakingUntil) stopSpeaking();
        sleeping = false;
        calledUntil = windowUntil = SystemClock.uptimeMillis() + WINDOW_MS;
        overlay.setEar(Overlay.Ear.LISTENING);
        overlay.say("Yes?");
        beepWhenReady = true;
        if (busy) dropRound(); else listenSoon(0);
    }

    // [feature: glass island] ----------------------------------------------------------------

    private Island island;
    private boolean liveMine;              // what's being said right now is surely for Talkpoint

    /** The glass at the top: with the dynamic island on it opens into a panel, and otherwise it stays a small circle and a small capsule. */
    private void showIsland() {
        boolean little = !Features.on(this, Features.ISLAND), soft = Features.on(this, Features.GLASS), clear = Features.on(this, Features.CLEAR), moves = Features.on(this, Features.MOVES);
        if (island != null) { island.little(little); island.glass(soft, clear, moves); }
        else try {
            island = new Island(this, wm, overlay, little, soft, clear, moves, new Island.Host() {
                @Override public boolean underWay() { return TalkService.this.underWay(); }
                @Override public boolean room() { return overlay.mode == Overlay.Mode.NONE && !asker.open() && !(writer.typing() && island != null && writer.under(island.whole())); }
                @Override public boolean task() { return ultra.steps() || actions.replaying() && !actions.replayWaits(); }
                @Override public boolean busy() { return thinking || brainWaiting != null || ultra.busy(); }
                @Override public boolean attentive() { return !sleeping && (byNameOnly() && SystemClock.uptimeMillis() < windowUntil || writer.typing() || asker.open() || pending != null || ultra.waiting() || remote.pairing() || actions.naming() || actions.replayWaits()); }
                @Override public void words(boolean on, Rect at) { touchable(on); }
                @Override public void failed() { main.post(() -> { if (island == null) return; noIsland(); overlay.say("The glass had a problem, so the plain capsule is back"); }); }
            });
            overlay.island(island);
            overlay.recording(actions.label());
        } catch (RuntimeException e) { Log.w(TAG, "island: " + e); island = null; }
    }

    /** "Make the glass clearer": one step, or to the end of it. False when it's about something else. [feature: glass island] */
    private boolean glassSaid(String said) {
        final int was = island != null ? island.clearness() : Island.clearness(this), now = IslandPlan.clearness(Fuzzy.normalize(said), was);
        if (now < 0) return false;
        keepWindow();
        if (!Features.on(this, Features.CLEAR)) { overlay.say("The glass is frosted. Say “switch to clear glass” first"); return true; }
        if (now == was) { overlay.say(was == 0 ? "It can't get softer than that. Say “switch to frosted glass” for that" : was == 100 ? "It can't get any clearer" : "The glass is " + IslandPlan.clear(was) + " already"); return true; }
        clearness(now);
        undoWith("changing the glass", () -> clearness(was));
        overlay.say("The glass is " + IslandPlan.clear(now) + " now");
        return true;
    }

    private void clearness(int c) {
        if (!TestRun.active(this)) getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(Island.PREF_CLEAR, c).apply();
        if (island != null) island.clearness(c);
    }

    /** From the slider on the Controls screen. */
    static void clearnessChanged() { final TalkService t = self; if (t != null) t.main.post(() -> { if (t.island != null) t.island.clearness(Island.clearness(t)); }); }

    private void noIsland() {
        if (island == null) return;
        overlay.island(null);
        island.remove();
        island = null;
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (island != null) island.configure();
    }

    /** These words are surely meant for Talkpoint. When it listens without its name, it also hears everyone else in the room. */
    private boolean mine(String said) {
        if (byNameOnly() || writer.typing() || asker.open() || pending != null || numbersShown() || OneShot.afterWake(said) != null) return true;
        if (ultra.busy() || ultra.waiting() || actions.naming() || actions.replaying()) return true;
        if (picker.asksWho()) return true;           // [feature: select several]
        if (remote.settle(said) >= 0) return true;   // [feature: tv and fan remote] while the right remote is being looked for
        String t = clean(said);
        return isCommand(t) || isShutdown(t) || REQUEST.matcher(Fuzzy.normalize(said)).find() || OneShot.everyday(said) || OneShot.parse(said, world) != null;
    }

    /** What the microphone and Talkpoint are doing right now. */
    private Overlay.Ear earNow() {
        return micIsOff() ? Overlay.Ear.OFF : sleeping ? Overlay.Ear.SLEEPING : thinking || brainWaiting != null ? Overlay.Ear.WORKING : Overlay.Ear.LISTENING;
    }

    // [feature: lock guard] ------------------------------------------------------------------

    /** Locked, and whoever speaks may not be its owner. */
    private boolean guarded() { return Features.on(this, Features.LOCK) && !VoiceLock.isOn(this) && getSystemService(android.app.KeyguardManager.class).isDeviceLocked(); }

    /** Moving about on the screen, and what the phone's own buttons do. That gets nobody further than the lock screen. */
    private boolean onlyTheScreen(String said) {
        String t = clean(said);
        if (maybeNumber > 0 && SystemClock.uptimeMillis() < maybeUntil && YES_NUMBER.matcher(Fuzzy.normalize(said)).matches()) return true;      // "Did you mean 6?"
        return isShutdown(t) || isWake(t) || t.equals("go to sleep") || isCommand(t) && !OPEN.matcher(t).matches() && !t.startsWith("go to ");
    }

    /** True when this has to wait until the phone is unlocked. People talking near it aren't told so. */
    private boolean waitsForUnlock(String said) {
        if (sleeping || !guarded() || Locked.fine(said, lastDone, this::onlyTheScreen, world)) return false;
        Log.i(TAG, "the phone is locked, so this waits: " + l(said));
        if (mine(said)) { overlay.turn(); overlay.say("Unlock the phone first"); missedNow = false; } else overlay.hideWords();
        return true;
    }

    /** The app in front, as Android knows it, without anything of Talkpoint's on top. */
    AccessibilityWindowInfo frontWindow() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        int id = r == null ? -1 : r.getWindowId();
        AccessibilityWindowInfo best = null;
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            if (w.getId() == id || best == null && w.isActive()) best = w;
            if (w.getId() == id) break;
        }
        return best;
    }

    // [feature: ultra mode] ------------------------------------------------------------------

    final Ultra ultra = new Ultra(this, new Ultra.Hands() {
        @Override public void say(String t) { overlay.say(t); }
        @Override public AccessibilityNodeInfo node(String id, String label) { return TalkService.this.node(id, label); }
        @Override public boolean press(AccessibilityNodeInfo n) { return TalkService.this.press(n); }
        @Override public String front() { return TalkService.this.front(); }
        @Override public boolean fresh(String pkg) { return launchFresh(pkg, true); }
        @Override public boolean isChatOf(Contacts.Person p) { return rightChat(p); }
        @Override public boolean chatOf(Contacts.Person p) {
            Intent i = new Intent(Intent.ACTION_VIEW).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (p.whatsappRow > 0) i.setDataAndType(android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Data.CONTENT_URI, p.whatsappRow), "vnd.android.cursor.item/vnd.com.whatsapp.profile");
            else i.setData(Uri.parse("whatsapp://send?phone=" + p.whatsapp));
            try { startActivity(i); return true; } catch (RuntimeException e) { return false; }
        }
        @Override public void confirm(String title, String detail, String yes, Runnable go, Runnable no) { asker.confirm(title, detail, yes, go, no, "Not done"); }
        @Override public void note(String text) { List<String> l = page("note"); l.add(0, text.replace('\n', ' ')); savePage("note", l, "that note"); }
        @Override public void aloud(String text) { speak(text); }
        @Override public void command(String said) { inList = true; try { handle(java.util.Collections.singletonList(said)); } finally { inList = false; } }
        @Override public boolean known(String said) { return OneShot.parse(said, world) != null || isCommand(clean(said)) || OneShot.everyday(said); }
        @Override public void open(String app) { TalkService.this.open(app, true); }
        @Override public String appName(String said) {
            if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
            String best = null;
            double top = 0.72;
            for (String l : apps.keySet()) { double v = Fuzzy.score(said, l); if (v >= top) { top = v + 0.001; best = l; } }
            return best;
        }
        @Override public void search(String app, String words) { searchIn(app, words, false); }
        @Override public void type(String text) { typeText(text); }
        @Override public boolean tapNamed(String label) { return tapByName(label, Action.TAP, false); }
        @Override public boolean lookFor(String label, Runnable ok, java.util.function.Consumer<String> no) { return notListed("tap " + label, label, Action.TAP, ok, no); }
        @Override public AccessibilityNodeInfo named(String label) {
            Target best = null;
            for (Target t : quickFind(label)) if (t.score >= 0.8 && (best == null || t.score > best.score)) best = t;
            return best == null ? null : best.node;
        }
        @Override public void tapFirstResult(String words) { firstResult(TalkService.this.front(), words); }
        @Override public void hold(AccessibilityNodeInfo n) {
            AccessibilityNodeInfo t = n;
            for (int up = 0; up < 8 && t != null && !t.isLongClickable(); up++) t = t.getParent();
            if (t != null && t.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            gestureTap(b.centerX(), b.centerY(), Action.LONG);
        }
        @Override public void scroll(String way) { TalkService.this.scroll("scroll", way, null); }
        @Override public void back() { performGlobalAction(GLOBAL_ACTION_BACK); }
        @Override public void home() { performGlobalAction(GLOBAL_ACTION_HOME); }
        @Override public boolean idle() { return flows <= 0 && pending == null && !asker.open() && !listRunning && !thinking && brainWaiting == null; }
        @Override public void finished(boolean ok) { if (ok) Buzz.done(TalkService.this); else Buzz.missed(TalkService.this); touchable(overlay.words()); keepWindow(); }
    });

    /** "Ultra, find the latest message in…", the task after "ultra mode", or a whole task the rules know. True when it was for ultra mode. */
    private boolean ultraSaid(List<String> heard) {
        if (!Features.on(this, Features.ULTRA)) return false;
        String said = heard.get(0), t = clean(said);
        if (isShutdown(t)) return false;
        boolean stop = OneShot.STOP.matcher(Fuzzy.normalize(said)).matches() || t.matches("(stop|cancel|end|quit|exit|leave|turn off)( the)?( task| ultra| ultra mode| it| that)?|enough|never mind|ultra( mode)? off");
        if (ultra.busy()) {
            if (asker.open()) return false;                  // yes and no are for the question
            if (stop) { ultra.stop("asked"); dropFlows(); overlay.say("Stopped"); } else overlay.say("Still on it. Say “stop” to end it");
            return true;
        }
        for (String h : heard) { String task = Planner.task(h); if (task != null) { remember(said); ultra.start(task); return true; } }
        if (Planner.opens(said)) { ultra.listen(); windowUntil = SystemClock.uptimeMillis() + 25_000; return true; }
        if (ultra.waiting()) { if (stop) { ultra.stop("asked"); overlay.say("No task then"); } else { remember(said); ultra.start(said); } return true; }
        // Said without "ultra", but the rules know it as a whole task.
        if (picksThem(said)) return false;           // [feature: select several]
        Script p = Planner.rules(said);
        if (p != null && (p.steps.get(p.steps.size() - 1).kind != Script.Kind.SAY || OneShot.parse(said, world) == null)) { remember(said); ultra.start(said); return true; }
        return false;
    }

    /** From ultra mode's screen. */
    static boolean ultraTask(String task) {
        final TalkService t = self;
        if (t == null) return false;
        t.main.post(() -> t.ultra.start(task));
        return true;
    }

    static void ultraStop() { final TalkService t = self; if (t != null) t.main.post(() -> { t.ultra.stop("asked"); t.dropFlows(); t.overlay.say("Stopped"); }); }
    static boolean ultraBusy() { final TalkService t = self; return t != null && t.ultra.busy(); }

    private final List<java.util.function.Consumer<Brain>> brainReady = new ArrayList<>();       // who waits for the model to wake up

    /** Lets the model on this phone write something. Blocks, so only from ultra mode's own thread. */
    static String writeWithAi(String system, String text) throws java.io.IOException {
        final TalkService t = self;
        if (t == null) throw new java.io.IOException("Turn on Talkpoint first");
        if (bestModel(t) == null) throw new java.io.IOException("There's no AI model on this phone");
        final java.util.concurrent.CompletableFuture<String> answer = new java.util.concurrent.CompletableFuture<>();
        t.main.post(() -> {
            java.util.function.Consumer<Brain> go = b -> {
                if (b == null) { answer.completeExceptionally(new java.io.IOException("The AI model couldn't start")); return; }
                t.main.removeCallbacks(t.aiIdle);
                t.main.postDelayed(t.aiIdle, AI_IDLE_MS);
                t.brainHandler.post(() -> {
                    try { answer.complete(b.write(system, text, 60_000)); } catch (Throwable e) { answer.completeExceptionally(e); }
                    try { b.warmUp(); } catch (Throwable ignored) {}
                });
            };
            if (t.brain != null) { go.accept(t.brain); return; }
            if (t.lowMemory()) { answer.completeExceptionally(new java.io.IOException("The phone is short of memory, so the AI can't wake up")); return; }
            t.brainReady.add(go);
            t.loadBrainSoon();
        });
        try { return answer.get(100, java.util.concurrent.TimeUnit.SECONDS); }
        catch (java.util.concurrent.TimeoutException | InterruptedException e) { throw new java.io.IOException("The AI took too long"); }
        catch (java.util.concurrent.ExecutionException e) { throw new java.io.IOException(e.getCause() == null || e.getCause().getMessage() == null ? "The AI couldn't answer" : e.getCause().getMessage()); }
    }

    // ------------------------------------------------------------------ end of ultra mode's part

    /** A switch in Controls was moved: whatever is on show for it appears or goes. */
    static void featuresChanged() {
        final TalkService t = self;
        if (t != null) t.main.post(() -> { t.showKillButton(); t.showIsland(); if (!Features.on(t, Features.NUMBERS) && t.numbers.on()) { t.numbers.stop("switched off"); t.clearMarks(); } });
    }

    private final Map<String, ComponentName> apps = new HashMap<>();
    private long appsLoadedAt;

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onServiceConnected() {
        running = true;
        Private.load(this);
        freeRingtone();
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
        pocket = new Pocket(this, main);
        media = new MediaFilter(this, main, tap, new MediaFilter.Host() {                           // [feature: media filter]
            @Override public boolean free() { return ownMicWanted() && usingOnDevice && !inCall() && earTest == null; }
            @Override public boolean speaks() { return SystemClock.uptimeMillis() < speakingUntil; }
            @Override public boolean talking(long before) { return busy && !partial.isEmpty() && phraseStartedAt < before && SystemClock.uptimeMillis() - phraseStartedAt < 8000; }
            @Override public void anew(long in) {
                if (micIsOff() || earTest != null || sleeping && !busy) return;
                heardUntil = SystemClock.uptimeMillis() + Math.max(0, in - 60);
                stillOver();                                                                         // [feature: rests in silence] or the song itself would wake it
                cancelRound();
                busy = false;
                partial = "";
                listenSoon(in);
            }
        });
        try {
            touch = new RingTouch(this, wm, new RingTouch.Actions() {
                @Override public void away() { swipedAway(); }
                @Override public void tapped() { if (!underWay()) overlay.hideWords(); }
                @Override public void silence() { panic("held the words at the top"); }
                @Override public void lift(float dy) { overlay.setLift(dy); }
                @Override public void finger(boolean down) { overlay.finger(down); }
                @Override public boolean own() { return swallowed(); }
            });
        } catch (RuntimeException e) { Log.w(TAG, "touch window: " + e); touch = null; }
        overlay.showing = on -> {
            touchable(on);
        };
        showIsland();
        showKillButton();
        if (examOn(this) && classEnds(this) == 0) endExam(this);        // it ended while Talkpoint wasn't running
        Log.i(TAG, "service connected, sdk " + Build.VERSION.SDK_INT);
        try { tone = new ToneGenerator(AudioManager.STREAM_ACCESSIBILITY, 55); } catch (RuntimeException e) { tone = null; }
        beepWhenReady = true;
        brainThread = new HandlerThread("talkpoint-ai");
        brainThread.start();
        brainHandler = new Handler(brainThread.getLooper());
        needle = new Needle(this);
        ear = new Whistle(this);                     // [feature: second listener]
        String crashed = Models.afterCrash(this);
        if (crashed != null) { Log.w(TAG, "model " + crashed + " stopped Talkpoint last time"); main.postDelayed(() -> overlay.say(crashed + " made Talkpoint stop, so its own AI model is back"), 4000); }
        brainState = bestModel(this) == null ? "not downloaded" : "asleep, wakes when a rule doesn't fit";
        self = this;
        // Not needed for a week: give its working copy's space back. It's rebuilt if it's needed again.
        SharedPreferences ai = getSharedPreferences(PREFS, MODE_PRIVATE);
        long used = ai.getLong(PREF_AI_USED, 0);
        if (used == 0) ai.edit().putLong(PREF_AI_USED, System.currentTimeMillis()).apply();
        else if (System.currentTimeMillis() - used > 7 * 24 * 3600_000L) clearAiCache(this);
        voiceThread = new HandlerThread("talkpoint-voice");
        voiceThread.start();
        voiceHandler = new Handler(voiceThread.getLooper());
        if (VoiceLock.isOn(this)) voiceHandler.post(() -> {
            try { VoiceLock.load(this); } catch (Throwable e) { Log.w(TAG, "voice model: " + e); }
        });
        // Makes the patterns ready now, in the background, so the first command is as quick as the rest.
        voiceHandler.postDelayed(() -> {
            long t0 = SystemClock.uptimeMillis();
            for (String x : new String[] {"the weather is nice and we should go home", "open settings and scroll down", "text dad hello", "brightness 30% and set a timer for 5 minutes", "what is 5 plus 5", "tell him i'm late"}) {
                OneShot.parse(x, Golden.WORLD);
                OneShot.unfinished(x, Golden.WORLD);
                new Follow().full(x, 0, () -> false);
            }
            Log.i(TAG, "rules ready in " + (SystemClock.uptimeMillis() - t0) + " ms");
        }, 1500);
        // After an update Android starts this service again, but the microphone needs Talkpoint on screen once.
        if (Updater.justUpdated(this) && !paused(this) && getSystemService(android.os.PowerManager.class).isInteractive()) main.postDelayed(() -> {
            if (!MicService.running) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }, 1500);
        IntentFilter f = new IntentFilter("com.talkpoint.SAY");
        f.addAction("com.talkpoint.SPEAK");
        f.addAction("com.talkpoint.MIC");
        f.addAction("com.talkpoint.VOICETEST");
        f.addAction("com.talkpoint.STATE");
        f.addAction("com.talkpoint.VOLPROBE");
        f.addAction("com.talkpoint.HEAR");
        f.addAction("com.talkpoint.CLICK");
        f.addAction("com.talkpoint.BOX");
        f.addAction("com.talkpoint.PUT");
        f.addAction("com.talkpoint.GOLDEN");
        f.addAction("com.talkpoint.TOUCH");
        f.addAction("com.talkpoint.ISLAND");
        f.addAction("com.talkpoint.TRIM");
        f.addAction("com.talkpoint.MODEL");
        f.addAction("com.talkpoint.EARTEST");
        f.addAction("com.talkpoint.KILLTAP");
        f.addAction("com.talkpoint.TREE");
        f.addAction("com.talkpoint.NAP");
        f.addAction("com.talkpoint.PICTURE");
        f.addAction("com.talkpoint.PRESS");                             // [feature: further down]
        f.addAction("com.talkpoint.REC");
        f.addAction("com.talkpoint.LOOK");              // [feature: look at the screen]
        f.addAction("com.talkpoint.PICK");              // [feature: select several]
        f.addAction("com.talkpoint.TWICE");             // [feature: second listener]
        f.addAction("com.talkpoint.MEDIA");             // [feature: media filter]
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(testSay, f, Manifest.permission.DUMP, main, RECEIVER_EXPORTED);
        else registerReceiver(testSay, f, Manifest.permission.DUMP, main);
        // The notification's "Turn off" button. Only Talkpoint itself can send this.
        IntentFilter off = new IntentFilter(ACTION_SHUTDOWN);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(shutdownReceiver, off, null, main, RECEIVER_NOT_EXPORTED);
        else registerReceiver(shutdownReceiver, off, getPackageName() + ".permission.SHUTDOWN", main);
        IntentFilter sc = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        sc.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, sc);
        screenOff = !getSystemService(android.os.PowerManager.class).isInteractive();
        // Someone changed the clock or landed in another time zone: work out the timetable again.
        IntentFilter ck = new IntentFilter(Intent.ACTION_TIME_CHANGED);
        ck.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        ck.addAction(Intent.ACTION_DATE_CHANGED);
        registerReceiver(clockReceiver, ck);
        IntentFilter noisy = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        registerReceiver(unplugged, noisy);
        scheduleClassEdge();
        IntentFilter pz = new IntentFilter(ACTION_PAUSE);
        pz.addAction(ACTION_SILENCE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pauseReceiver, pz, null, main, RECEIVER_NOT_EXPORTED);
        else registerReceiver(pauseReceiver, pz, getPackageName() + ".permission.SHUTDOWN", main);
        // Left by a test about to run: start silent, before anything is heard.
        File quietFile = new File(getExternalFilesDir(null), "test-quiet");
        if (Build.VERSION.SDK_INT >= 30 && quietFile.exists() && System.currentTimeMillis() - quietFile.lastModified() < 15 * 60_000) testMic(true, readLine(quietFile, "install"));
        else if (TestRun.expired(this)) cleanUpTest("lease ran out");
        else if (TestRun.active(this)) main.postDelayed(leaseOver, Math.max(0, TestRun.until(this) - System.currentTimeMillis()) + 500);
        restoreLater();
        // Don't show "listening" until the recognizer actually says it is ready.
        overlay.setEar(Overlay.Ear.WORKING);
        if (MicService.start(this)) {
            overlay.say("Talkpoint is starting…");
        } else {
            lastProblem = "Open Talkpoint once so it may use the microphone";
            overlay.say(lastProblem);
        }
        listenSoon(600);
        main.postDelayed(() -> { if (Features.on(this, Features.EYES) && usesNeedle() && Needle.knowsEyes(this)) Eyes.prepare(this); }, 20_000);       // [feature: text reader]
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (overlay == null) return;
        if (island != null) {
            if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) island.behindChanged();
            else if (e.getEventType() == AccessibilityEvent.TYPE_VIEW_SCROLLED || e.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) island.behindMoved();
        }
        if (actions.recording()) actions.event(e);                     // [feature: record action]
        if (onlyForNow && e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !getPackageName().contentEquals(String.valueOf(e.getPackageName()))) enoughNumbers();      // [feature: look at the screen]
        // [feature: number mode] It looks after its own numbers.
        if (numbers.on()) { numbers.event(e); if (overlay.mode == Overlay.Mode.NUMBERS || overlay.mode == Overlay.Mode.NONE) return; }
        // A new screen makes old numbers point at the wrong things.
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && (overlay.mode == Overlay.Mode.NUMBERS || overlay.mode == Overlay.Mode.CHOICES || overlay.mode == Overlay.Mode.WORDS)) {
            main.postDelayed(() -> {
                if (overlay.mode == Overlay.Mode.NUMBERS) showNumbers(false);
                else if (overlay.mode != Overlay.Mode.WORDS || !writer.active()) { shown.clear(); overlay.clearMarks(); }
            }, 350);
        }
    }

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        running = false;
        cable.shutdownNow();                       // [feature: laptop]
        main.removeCallbacksAndMessages(null);
        MicLog.off(this, "Talkpoint stopped");
        if (media != null) media.set(false);                                                        // [feature: media filter]
        if (pocket != null) pocket.stop();
        if (touch != null) touch.remove();
        numbers.stop("Talkpoint stopped");
        ultra.close();
        actions.close();
        if (killButton != null) { killButton.remove(); killButton = null; }
        noIsland();
        if (rec != null) rec.destroy();
        try { unregisterReceiver(testSay); } catch (RuntimeException ignored) {}
        try { unregisterReceiver(clockReceiver); unregisterReceiver(unplugged); } catch (RuntimeException ignored) {}
        try { unregisterReceiver(screenReceiver); } catch (RuntimeException ignored) {}
        try { unregisterReceiver(pauseReceiver); } catch (RuntimeException ignored) {}
        try { unregisterReceiver(shutdownReceiver); } catch (RuntimeException ignored) {}
        self = null;
        if (languageChecker != null) languageChecker.destroy();
        if (voiceThread != null) voiceThread.quitSafely();
        tap.stop();
        if (tts != null) tts.shutdown();
        if (tone != null) tone.release();
        if (needle != null) needle.stop("Talkpoint stopped");
        if (brainHandler != null) {
            final Brain b = brain;
            brain = null;
            brainHandler.post(() -> { if (b != null) b.close(); });
            brainThread.quitSafely();
        }
        MicService.stop(this);
        asker.close();
        if (overlay != null) wm.removeView(overlay);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ listening

    private void listenSoon(long delayMs) {
        main.removeCallbacks(listenTask);
        main.postDelayed(listenTask, delayMs);
    }

    private final Runnable listenTask = this::listen;

    // ---------------------------------------------------------------- speech language
    static final String PREF_INDIAN = "indian_english";
    static final String INDIAN = "en-IN";
    /** What the setup screen shows about Indian English. */
    static volatile String languageState = "";
    private boolean indianReady;
    private boolean indianFailed;
    private long languageCheckedAt;
    private SpeechRecognizer languageChecker;

    /** Indian English unless switched off, when the phone is in India. */
    static boolean wantsIndian(Context c) {
        String zone = java.util.TimeZone.getDefault().getID();
        return c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_INDIAN,
                zone.equals("Asia/Kolkata") || zone.equals("Asia/Calcutta"));
    }

    private String speechLanguage() {
        return wantsIndian(this) && indianReady ? INDIAN : Locale.getDefault().toLanguageTag();
    }

    /**
     * The on-device recognizer needs the Indian English pack. Asks the phone whether it's there,
     * starts the download if not, and keeps using the phone's own language until it is ready.
     */
    private void prepareLanguage() {
        if (!wantsIndian(this) || indianReady || indianFailed) return;
        long now = SystemClock.uptimeMillis();
        if (languageCheckedAt > 0 && now - languageCheckedAt < 30_000) return;
        languageCheckedAt = now;
        if (Build.VERSION.SDK_INT < 33 || onDeviceFailed || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            indianReady = true;          // the ordinary recognizer fetches what it needs
            languageState = "on";
            return;
        }
        final Intent want = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, INDIAN);
        try {
            if (languageChecker == null) languageChecker = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
            languageChecker.checkRecognitionSupport(want, getMainExecutor(), new android.speech.RecognitionSupportCallback() {
                @Override public void onSupportResult(android.speech.RecognitionSupport r) {
                    Log.i(TAG, "speech languages installed=" + r.getInstalledOnDeviceLanguages()
                            + " pending=" + r.getPendingOnDeviceLanguages() + " supported=" + r.getSupportedOnDeviceLanguages());
                    if (has(r.getInstalledOnDeviceLanguages())) {
                        indianReady = true;
                        languageState = "on";
                        Log.i(TAG, "using Indian English");
                        if (languageChecker != null) { languageChecker.destroy(); languageChecker = null; }
                    } else if (has(r.getPendingOnDeviceLanguages())) {
                        languageState = "downloading";
                    } else if (has(r.getSupportedOnDeviceLanguages())) {
                        // Ask again every few minutes: the phone may drop a request, or wait for Wi-Fi.
                        if (languageAskedAt == 0 || SystemClock.uptimeMillis() - languageAskedAt > 180_000) {
                            languageAskedAt = SystemClock.uptimeMillis();
                            askForIndian(want);
                        }
                    } else {
                        indianFailed = true;
                        languageState = "not available for offline speech on this phone";
                    }
                }
                @Override public void onError(int error) {
                    Log.i(TAG, "language check failed: " + errorName(error));
                    languageState = "couldn't check (" + errorName(error) + ")";
                }
            });
        } catch (RuntimeException e) {
            Log.i(TAG, "language check: " + e);
            indianFailed = true;
            languageState = "not available for offline speech on this phone";
        }
    }

    private long languageAskedAt;

    private void askForIndian(Intent want) {
        Log.i(TAG, "asking for the Indian English download");
        languageState = "waiting for the download";
        if (Build.VERSION.SDK_INT < 34) { languageChecker.triggerModelDownload(want); return; }
        languageChecker.triggerModelDownload(want, getMainExecutor(), new android.speech.ModelDownloadListener() {
            @Override public void onProgress(int percent) {
                languageState = "downloading, " + percent + "%";
                Log.i(TAG, "Indian English download " + percent + "%");
            }
            @Override public void onSuccess() {
                Log.i(TAG, "Indian English downloaded");
                languageState = "downloaded";
                languageCheckedAt = 0;      // check again at the next round and switch over
            }
            @Override public void onScheduled() {
                Log.i(TAG, "Indian English download scheduled");
                languageState = "waiting: the phone will download it later, usually on Wi-Fi";
            }
            @Override public void onError(int error) {
                Log.i(TAG, "Indian English download error " + errorName(error));
                languageState = "download failed (" + errorName(error) + ")";
            }
        });
    }

    private static boolean has(List<String> languages) {
        for (String l : languages) if (l.replace('_', '-').equalsIgnoreCase(INDIAN)) return true;
        return false;
    }

    private void listen() {
        if (busy || shuttingDown) return;
        if (stillOver()) tap.level();                // [feature: rests in silence] how loud it was meanwhile doesn't belong to this round
        if (enrolling) { MicLog.on(this, "adding a voice"); listenSoon(700); return; }
        if (Contacts.stale() && Contacts.allowed(this)) voiceHandler.post(() -> { if (Contacts.stale()) Contacts.load(this); });
        restChanged();
        // Screen, class and pause changes all start listening again themselves; this is only a safety net.
        if (micIsOff() && earTest == null) { MicLog.off(this, offBecause()); listenSoon(screenOff ? 60_000 : 5_000); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            overlay.setEar(Overlay.Ear.SLEEPING);
            lastProblem = "Open Talkpoint and allow the microphone";
            overlay.say(lastProblem);
            listenSoon(5000);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            lastProblem = "No speech recognizer found. Install or update the Google app";
            overlay.say(lastProblem);
            listenSoon(10000);
            return;
        }
        inPassword = writer.secret();
        prepareLanguage();
        // Keep the microphone service up; it may have been refused earlier while in the background.
        if (!MicService.running) MicService.start(this);
        setClicks();
        boolean clicks = tap.clicks != null;
        boolean own = ownMicWanted();
        tap.turnUp(own);
        tap.watch(own && Features.on(this, Features.REST));                      // [feature: rests in silence]
        if (media != null) { media.set(Features.on(this, Features.MEDIA)); media.ready(); }          // [feature: media filter]
        if (VoiceLock.isOn(this) || clicks || own) tap.start(); else tap.stop();
        if (renewRecognizer) { renewRecognizer = false; resetRecognizer(); }
        if (rec == null) {
            usingOnDevice = Build.VERSION.SDK_INT >= 31 && !onDeviceFailed
                    && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
            Log.i(TAG, "new recognizer, onDevice=" + usingOnDevice + " offlineFailed=" + offlineFailed);
            rec = usingOnDevice ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                    : SpeechRecognizer.createSpeechRecognizer(this);
            rec.setRecognitionListener(listener);
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLanguage());
        if (Build.VERSION.SDK_INT >= 33) {
            // Tells the recognizer which names to expect. Recognizers that can't use it ignore it.
            ArrayList<String> expect = Contacts.names(300);
            expect.add(0, "Talkpoint");
            i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, expect);
        }
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        // Asking for offline when no offline pack is installed makes some phones fail every
        // time with "language unavailable", so stop asking once that happens.
        if (!offlineFailed) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        // [feature: keep typing] While typing, a recognizer that can set commas, full stops and capitals does so.
        formatted = Build.VERSION.SDK_INT >= 33 && writer.typing() && !formattingFails && Features.on(this, Features.KEEP);
        if (formatted) i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY).putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true);
        // Setting this puts Google's on-device recognizer in its continuous mode, which hears
        // far better than its one-shot mode. Too short a value ends every session after a
        // moment of quiet, so give it a few seconds.
        segmentedNow = Build.VERSION.SDK_INT >= 33 && !segmentedBroken
                && getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SEGMENTED, false);
        sessionStartedAt = SystemClock.uptimeMillis();
        skipNextSegment = false;
        if (segmentedNow) {
            // Android 13+: one long listening session that hands over each phrase as soon as
            // there is a short pause, without stopping the microphone between commands.
            i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SEGMENT_SILENCE_MS);
        } else {
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS);
        }
        // [feature: own microphone] It begins where the last command ended, so nothing said since then is lost. Not
        // earlier than Talkpoint's own voice, which it shouldn't answer.
        ownLoudest = 0;
        long now = SystemClock.uptimeMillis();
        long start = againFrom > 0 ? againFrom : Math.max(heardUntil, now - 2500);
        boolean again = againFrom > 0;
        againFrom = 0;
        if (!again) againUntil = 0;
        if (!again) start = still.round(now, start, heardUntil);                 // [feature: rests in silence]
        roundFrom = Math.max(start, Math.min(now, speakingUntil));                       // [feature: second listener]
        ownNow = own && usingOnDevice && tap.running() && ownMic.into(i, Math.max(start, Math.min(now, speakingUntil)));
        if (earTest != null && !ownNow) { endEarTest("the recognizer would have used the microphone"); return; }
        Log.i(TAG, "listening, segmented=" + segmentedNow + (still.woken > 0 ? ", woken by a voice" : still.looksIn ? ", looking in" : "") + (ownNow ? ", own microphone from " + (now - start) + " ms ago, turned up " + Math.round(tap.gain()) + " times" : ""));
        quietChime(true);
        busy = true;
        loudest = -100;
        partial = talkBefore = "";
        partialAt = talkEndedAt = 0;
        partialSettle = STALE_MS;
        ignoredPrefix = "";
        lastCallbackAt = SystemClock.uptimeMillis();
        try {
            rec.startListening(i);
            if (earTest == null) MicLog.on(this, "listening");
        } catch (RuntimeException e) {
            busy = false;
            resetRecognizer();
            listenSoon(1000);
            return;
        }
        if (ownNow) { main.removeCallbacks(levels); main.postDelayed(levels, 100); }
        main.postDelayed(() -> quietChime(false), 700);
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 250);
    }

    // [feature: keep typing] the tongue clicks it listens for at the moment, and the words there were when the last one began
    private String clicksFor = "", atKnock = "";
    private boolean formatted, formattingFails;            // this round asked for commas and full stops. The recognizer can't take that question

    /** Two clicks clear the text box, one ends typing. Each is only listened for while it means something. */
    void setClicks() {
        boolean two = writer.wantsClicks() && !writer.learningClick(), one = writer.wantsClick();
        if (!two && !one) { tap.clicks = null; clicksFor = ""; return; }
        String own = writer.learningClick() ? "" : writer.myClick(), want = two + " " + one + " " + writer.learningClick() + " " + own;
        if (tap.clicks != null && want.equals(clicksFor)) return;
        clicksFor = want;
        tap.onClicks = () -> main.post(() -> { if (!sleeping && (!micIsOff() || TestRun.active(this))) writer.doubleClick(); });
        tap.onKnock = () -> main.post(() -> atKnock = partial);
        tap.onClick = c -> main.post(() -> oneClick(c));
        tap.clicks = new ClickFinder(writer.learningClick() ? 1 : 0, two, one, ClickFinder.Click.from(own));
    }

    /** Another click was taught, or the old one forgotten, on the Writing screen. */
    static void clicksChanged() { final TalkService t = self; if (t != null) t.main.post(t::setClicks); }

    /** Whether tongue clicks can be heard at all: only through Talkpoint's own microphone. */
    boolean hearsClicks() { return tap.running() || TestRun.active(this) && earTest == null; }

    private void oneClick(ClickFinder.Click c) {
        if (sleeping || micIsOff() && !TestRun.active(this) || !writer.wantsClick()) return;
        String rest = Dictation.withoutClick(partial, atKnock);
        atKnock = "";
        dropRound();                                      // what's said from here on is a command
        if (writer.typing()) Log.i(TAG, "tongue click, still to be typed: " + l(rest));
        inPassword = writer.secret();
        writer.click(c, rest);
        overlay.setEar(earNow());
    }

    boolean hasApp(String name) { String a = world.app(name); return a != null && Fuzzy.normalize(a).equals(Fuzzy.normalize(name)); }
    boolean showsExactly(String name) { return quickScore(name) >= 0.999; }

    // [feature: own microphone]
    private long againFrom, againUntil;       // these words are being listened to for the second time

    /** Something was said so quietly that the recognizer didn't react. The same words once more, turned up. */
    private void listenAgain(long from) {
        long now = SystemClock.uptimeMillis();
        Log.i(TAG, "said too quietly, listening once more from " + (now - from) + " ms ago, turned up " + Math.round(tap.gain()) + " times now");
        main.removeCallbacks(watchdog);
        busy = false;
        cancelRound();
        againFrom = from;
        againUntil = now;
        listenSoon(60);
    }

    private boolean ownMicWanted() {
        return Build.VERSION.SDK_INT >= 33 && !ownFailed && !onDeviceFailed && Features.on(this, Features.OWNMIC) && SpeechRecognizer.isOnDeviceRecognitionAvailable(this);
    }

    /** With its own microphone Talkpoint measures the loudness itself, for the ring and for noticing a silent microphone. */
    private final Runnable levels = new Runnable() {
        @Override public void run() {
            if (!busy || !ownNow) return;
            float peak = tap.level();
            ownLoudest = Math.max(ownLoudest, peak);
            float db = peak <= 0 ? -2 : Math.max(-2, Math.min(10, (float) (20 * Math.log10(peak * tap.gain())) * 0.3f + 9));   // on the recognizer's scale: -2 silence, 10 loud
            loudest = Math.max(loudest, db);
            if (peak > 0.002f && db > 3) { lastSoundAt = SystemClock.uptimeMillis(); everHeardSound = true; }
            if (!sleeping) overlay.setLevel(db);
            if (!partial.isEmpty()) tap.understood();
            else if (SystemClock.uptimeMillis() - sessionStartedAt > 900 && !tap.callNow()) {                 // [feature: media filter] what's quiet then is what's left of a song
                long from = Math.max(tap.again(), 0);
                if (from > 0) { listenAgain(Math.max(from, heardUntil)); return; }
            }
            main.postDelayed(this, 100);
        }
    };

    /**
     * Only for tests: everything from the microphone to the finished command, with a recording in the microphone's place.
     * The microphone stays off. If anything opens it all the same, the test ends at once.
     */
    private File earTest;
    private final AudioManager.AudioRecordingCallback earWatch = new AudioManager.AudioRecordingCallback() {
        @Override public void onRecordingConfigChanged(List<android.media.AudioRecordingConfiguration> c) { if (!c.isEmpty()) endEarTest("something opened the microphone"); }
    };

    private void earTest(File f) {
        AudioManager am = getSystemService(AudioManager.class);
        if (earTest != null || !f.canRead() || !am.getActiveRecordingConfigurations().isEmpty() || !ownMicWanted()) { Log.i(TAG, "EARTEST not started: file=" + f.canRead() + " own=" + ownMicWanted()); return; }
        earTest = f;
        am.registerAudioRecordingCallback(earWatch, main);
        roomIgnoredUntil = testUntil = 0;
        heardUntil = SystemClock.uptimeMillis();
        busy = false;
        partial = "";
        tap.turnUp(true);
        tap.pretend(f, () -> main.post(() -> { if (earTest == f) endEarTest("done"); }));
        Log.i(TAG, "EARTEST begin " + f.getName());
        listenSoon(50);
    }

    private void endEarTest(String why) {
        if (earTest == null) return;
        earTest = null;
        getSystemService(AudioManager.class).unregisterAudioRecordingCallback(earWatch);
        Log.i(TAG, "EARTEST end: " + why);
        micChanged("");
    }

    /** Nothing was understood in this round. If that keeps happening although someone speaks, this recognizer doesn't take our sound, and may record by itself again. */
    private void deafRound() {
        if (media != null && media.sounds()) return;                                                // [feature: media filter] a song without words
        if (!ownNow || ownWorked || ownLoudest * tap.gain() < 0.25f || ++ownDeaf < (workedBefore() ? 15 : 5)) return;
        ownFailed = true;
        ownDeaf = 0;
        // It may only have been a noisy room, or talk in another language. So it's tried again: once on a phone where it has never worked, and more often where it has.
        if (workedBefore() || comebacks < 1) backLater(() -> ownFailed = false);
        Log.w(TAG, "own microphone off: the recognizer doesn't react to it");
    }

    /** A round is over: what was said until then is dealt with, the rest is for the next one. */
    private void roundOver(long until) {
        if (ownNow) still.over(SystemClock.uptimeMillis() - sessionStartedAt);                      // [feature: rests in silence]
        heardUntil = Math.max(heardUntil, until);
        ownMic.close();
        ownNow = false;
    }

    // [feature: rests in silence] ------------------------------------------------------------
    // After a round in which nobody said anything, the next one only begins when someone may be beginning to speak. Talkpoint's own
    // microphone stays on and keeps the last seconds, so that round begins before the first sound. Stillness says when, VoiceStart notices.
    // ("Resting" further down is something else: a class, an exam or a pause, with the microphone off.)

    private final Stillness still = new Stillness();
    private final Runnable voiceBegins = this::voiceBegins, ring = () -> main.post(voiceBegins);          // the second one runs on the microphone's own thread

    /** Nothing is waited for, and Talkpoint's own microphone and the recognizer have shown that they work together. [feature: rests in silence] */
    private boolean mayBeStill() {
        if (!Features.on(this, Features.REST) || !ownWorked || !usingOnDevice || segmentedNow || silentRuns > 0 || !ownMicWanted() || !tap.watches()) return false;
        if (wantsIndian(this) && !indianReady && !indianFailed) return false;                      // it still asks for that language before each round
        if (shuttingDown || micIsOff() && earTest == null || enrolling || teacher != null) return false;
        if (earTest != null && !earTest.getName().startsWith("still")) return false;               // the other recordings are one command after the other
        if (underWay() || writer.typing() || overlay.mode != Overlay.Mode.NONE || SystemClock.uptimeMillis() <= windowUntil) return false;
        if (numbers.on()) return false;              // [feature: number mode]
        if (ultra.waiting()) return false;           // [feature: ultra mode]
        if (actions.recording() || actions.naming()) return false;                   // [feature: record action]
        return true;
    }

    /** Nobody said anything in this round. The recognizer rests from now on, or the next round begins after the usual pause. [feature: rests in silence] */
    private void stillOr(long delay) {
        tap.wake(ring);                              // first this, so that nothing slips through between the two
        long now = SystemClock.uptimeMillis();
        if (!still.begin(now, mayBeStill(), tap.voiceSince(heardUntil))) { tap.wake(null); listenSoon(delay); return; }
        beepWhenReady = false;                       // nobody is waiting for it, and it would beep into the next words
        main.removeCallbacks(listenTask);
        main.removeCallbacks(stillCheck);
        main.postDelayed(stillCheck, 1000);
        String report = still.report(now);
        Log.i(TAG, report != null ? report : "nobody speaks, so the recognizer rests");
    }

    /** Something may be the beginning of a voice, or the microphone gives nothing at all. [feature: rests in silence] */
    private void voiceBegins() {
        long now = SystemClock.uptimeMillis(), began = tap.voiceBegan(), wait = still.voice(now, began);
        if (wait < 0) return;
        Log.i(TAG, now - began < 5000 ? "a voice may be beginning, noticed after " + (now - began) + " ms" : "the microphone gives nothing at all");
        listenSoon(wait);
    }

    /** While it rests: a class may have started, a question may be open, and now and then it looks in. [feature: rests in silence] */
    private final Runnable stillCheck = new Runnable() {
        @Override public void run() {
            if (!still.on) return;
            if (resting(TalkService.this) != wasResting) restChanged();                       // that ends it
            if (!still.on) return;
            if (still.look(SystemClock.uptimeMillis(), mayBeStill())) listen(); else main.postDelayed(this, 1000);
        }
    };

    /** Whether it was resting. Now it isn't any more. [feature: rests in silence] */
    private boolean stillOver() {
        if (!still.on) return false;
        still.end(SystemClock.uptimeMillis());
        tap.wake(null);
        main.removeCallbacks(stillCheck);
        return true;
    }

    /** The recognizer has words. If nothing had stood out until then, a voice like this one would have been missed while resting. [feature: rests in silence] */
    private void compareWords(String p) {
        if (!ownNow || !tap.watches()) return;
        long now = SystemClock.uptimeMillis();
        if (still.words(p, tap.voiceSince(still.from()), tap.voiceBegan(), now) <= 0) return;
        tap.ease(still.missed());
        Log.w(TAG, "a voice wasn't noticed (" + still.missed() + "), so " + still.state());
    }

    private static final int SILENCE_MS = 3000;   // an int, as the original 700 was
    private static final int SEGMENT_SILENCE_MS = 600;

    /** How long the live words must stay unchanged before we act on them, if nothing says sooner. */
    private static final long STALE_MS = 1000;
    /** Room talk while waiting for "Talkpoint": keep listening, do nothing. */
    private static final long NOT_FOR_US = 60_000;

    // ---------------------------------------------------------------- only after "Talkpoint"
    static final String PREF_WAKE = "wake_word";
    static final String PREF_SCREEN_OFF = "listen_screen_off";
    private static final long WINDOW_MS = 8_000;   // after a command, the next one needs no "Talkpoint"
    private long windowUntil;
    private int roomPhrases;                       // ignored since the last command, for the log

    static boolean wakeOn(Context c) { return c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_WAKE, true); }

    /** Something plays, and Talkpoint hears with the microphone of a call: some sounds of a voice get lost there. [feature: media filter] */
    private boolean overMusic() { return tap.callNow(); }

    /** The command that was meant, or null. "Play" alone only counts for a while after "pause": in a lecture it must not start any music. [feature: nearly a command] */
    private String near(String t) {
        return t.equals("play") && SystemClock.uptimeMillis() - pausedAt < 5 * 60_000L ? "play music" : Nearly.command(t, overMusic());
    }
    private long pausedAt = Long.MIN_VALUE / 2;             // when "pause" was said last

    /** True when words only count after "Talkpoint". */
    private boolean needsWake() {
        return (byNameOnly() || media != null && media.nameOnly()) && !sleeping && !writer.typing() && pending == null && SystemClock.uptimeMillis() > Math.max(windowUntil, calledUntil)
                && !asker.open() && teacher == null && SystemClock.uptimeMillis() > speakingUntil && !remote.pairing();
    }

    // [feature: laptop] "Talkpoint, open Instagram" is for this phone, "open Instagram" for the laptop. Only a paired one, and only the short
    // list in Where. No AI decides, and what isn't on the list isn't sent anywhere. Everything else is as it is without a laptop: right after a
    // command "yes", "send it" or "5" need no name.
    static final String PREF_NAME_DECIDES = "laptop_name_decides";
    /** In front of a sentence for the laptop once that's decided. Nobody can say it, and nothing later can take the sentence for the phone. FREE: no device was named. */
    private static final String FREE = "\u2060free ", NAMED = "\u2060named ";
    private static final long PAUSE_MS = 1_200, LATE_MS = 5_000;
    private long calledUntil, calledWas;           // "Talkpoint" and nothing after it: the next sentence is for this phone, whatever it is
    private String talkBefore = "";                // said in this round, then a pause: what comes after it is a sentence of its own
    private long talkEndedAt;
    private String alsoThere = "";                 // "open Chrome. Talkpoint, open Instagram" in one breath: the first part
    /** "Please do not… open that": the sentence wasn't over. */
    private static final Pattern UNFINISHED = Pattern.compile(".*\\b(?:not|don't|dont|never|phone|mobile|said|says|say|and|or|to|the|a|if|when|that|you|we|they|will|would|i|he|she|should|must|can)$");

    static boolean nameDecides(Context c) {
        return Features.on(c, Features.LAPTOP) && c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_NAME_DECIDES, true) && LaptopActivity.paired(c) != null;
    }

    private boolean nameDecides() { return nameDecides(this); }

    /** What's said to this phone needs its name: that was chosen, or what's said without it is the laptop's. */
    private boolean byNameOnly() { return wakeOn(this) || nameDecides(); }

    private String afterPause(String said) {
        return talkBefore.isEmpty() || !said.toLowerCase().startsWith(talkBefore.toLowerCase()) ? said : said.substring(talkBefore.length()).trim();
    }

    /** Said without "Talkpoint", and on the laptop's list or "…on my phone". Null: it's the phone's to judge, as ever. */
    private Where unnamed(String said) {
        long now = SystemClock.uptimeMillis();
        if (!nameDecides() || sleeping || writer.typing() || teacher != null || now <= calledUntil || remote.pairing() || ultra.waiting() || actions.naming() || inCall()) return null;
        if (now <= windowUntil && overlay.offers(said)) return null;                         // the phone just said: Say “pause”
        String name = LaptopActivity.paired(this), after = afterPause(said);
        Where w = Where.unnamed(said, name);                                                 // "open…" and a breath and "Instagram" is one sentence
        if (w == null && !after.equals(said) && !UNFINISHED.matcher(Fuzzy.normalize(talkBefore)).matches()) w = Where.unnamed(after, name);
        return w != null && w.bare && media != null && media.nameOnly() ? null : w;          // [feature: media filter] it may be the reel that said it
    }

    private static String marked(Where w) { return (w.bare ? FREE : NAMED) + w.text; }

    /**
     * Takes "Talkpoint" off the front. Returns null when this was only talk in the room, which is
     * then dropped before the voice check, the rules or the AI spend any time on it.
     */
    private boolean byName;                        // said with "Talkpoint" in front, so in typing mode it's not something to type

    private List<String> forUs(List<String> heard) {
        List<String> out = new ArrayList<>();
        for (String h : heard) { String a = OneShot.afterWake(h); if (a != null) out.add(a); }
        String first = heard.get(0), t = clean(first);
        byName = !out.isEmpty();
        calledWas = calledUntil;
        alsoThere = "";
        if (out.isEmpty()) {
            Where w = unnamed(first);                                                        // [feature: laptop]
            if (w != null) {
                if (talkEndedAt > phraseStartedAt && Where.unnamed(first, LaptopActivity.paired(this)) == null) phraseStartedAt = talkEndedAt;      // the voice check is for who said this
                if (w.device == Where.Device.PHONE) { byName = true; return java.util.Collections.singletonList(w.text); }
                if (!writer.secret()) return java.util.Collections.singletonList(marked(w));
                return null;                                                                 // the cursor is in a password box: nothing goes anywhere
            }
            boolean open = !needsWake();
            if (open && (first.trim().indexOf(' ') > 0 || isCommand(t) || OneShot.everyday(first) || OneShot.parse(first, world) != null)) calledUntil = 0;       // that was the one it waited for
            if (open || isShutdown(t) || forRecording(first)) return heard;
            if (inCall() && callWords(first)) return heard;
            if (!byNameOnly() && meant(first) && SystemClock.uptimeMillis() - nameToldAt > 600_000L) {        // [feature: media filter]
                nameToldAt = SystemClock.uptimeMillis();
                overlay.say("While something plays, say “Talkpoint” first");
            }
            roomPhrases++;
            errorsInARow = 0;
            silentRuns = 0;
            return null;
        }
        if (nameDecides() && !out.get(0).isEmpty() && !VoiceLock.isOn(this)) {               // [feature: laptop]
            String before = OneShot.beforeWake(first);
            Where w = before.isEmpty() ? null : unnamed(before);
            if (w != null && w.device == Where.Device.COMPUTER && !writer.secret()) alsoThere = marked(w);
        }
        windowUntil = SystemClock.uptimeMillis() + WINDOW_MS;
        calledUntil = 0;
        calledWas = windowUntil;
        Log.i(TAG, "heard its name, after ignoring " + roomPhrases);
        roomPhrases = 0;
        while (out.size() > 1 && out.get(0).isEmpty()) out.remove(0);
        if (out.get(0).isEmpty() && UPDATE.matcher(Fuzzy.normalize(first)).matches()) return heard;      // "update Talkpoint"
        if (out.get(0).isEmpty()) {
            calledUntil = windowUntil;
            overlay.setEar(Overlay.Ear.LISTENING);
            overlay.turn();
            overlay.say("Yes?");
            beepWhenReady = true;
            return null;
        }
        return out;
    }

    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) { classEdge(TalkService.this); }
    };

    /** Headphones came out in the middle of a sentence: stop before the speaker takes over. */
    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) {
            if (SystemClock.uptimeMillis() < speakingUntil && !speakerAllowed()) { Log.i(TAG, "headphones out, stopped speaking"); stopSpeaking(); }
        }
    };

    private boolean screenOff;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent in) {
            boolean off = Intent.ACTION_SCREEN_OFF.equals(in.getAction());
            if (off == screenOff) return;
            screenOff = off;
            if (island != null) island.dark(off);
            actions.screen(off);
            if (off) picker.stop();                         // [feature: select several]
            if (off) remote.stop();                         // [feature: tv and fan remote]
            if (off) { ultra.stop("screen off"); numbers.stop("screen off"); clearMarks(); asker.close(); unloadBrain("screen off"); writer.stopTyping("The screen went off, so typing mode is off"); }
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SCREEN_OFF, false)) return;
            Log.i(TAG, off ? "screen off, microphone off" : "screen on, listening");
            micChanged(paused(TalkService.this) ? "Microphone paused. Resume from the notification" : "");
        }
    };

    /** Complete commands that no longer command starts with: act on them the moment they're heard. */
    private static final java.util.Set<String> INSTANT = new java.util.HashSet<>(java.util.Arrays.asList(
            "go home", "go back", "recent apps", "switch apps", "notifications", "quick settings",
            "power menu", "lock phone", "lock screen", "take screenshot", "screenshot",
            "show numbers", "show labels", "hide numbers", "show grid", "hide grid", "show cursor",
            "hide cursor", "cancel", "never mind", "help", "what can i say", "go to sleep",
            "stop listening", "send it", "volume up", "volume down", "answer call", "answer the call",
            "pick up", "hang up", "end call", "reject call", "wake up", "start listening"));

    private static final java.util.Set<String> NOT_A_NAME = new java.util.HashSet<>(java.util.Arrays.asList(
            "on", "the", "a", "an", "to", "at", "in", "of", "app", "and"));

    /**
     * How long these live words must stay unchanged before acting. 0 when they are already a
     * complete command; short when they clearly name one thing on screen; otherwise STALE_MS.
     */
    private boolean partialThere;                  // [feature: laptop] the live words are for the laptop so far

    private long settleFor(String said) {
        if (said.length() > OneShot.LONGEST) return NOT_FOR_US;
        String raw = said;
        Where w = OneShot.afterWake(said) == null ? unnamed(said) : null;                    // [feature: laptop]
        partialThere = w != null;
        if (w != null) return w.settle();
        if (needsWake()) {
            raw = OneShot.afterWake(said);
            if (raw == null && forRecording(said)) raw = said;
            if (raw == null) return NOT_FOR_US;
            if (raw.isEmpty()) return 1500;           // "Talkpoint…": the command is still coming
        } else if (OneShot.afterWake(said) != null) {
            raw = OneShot.afterWake(said);
            if (raw.isEmpty()) return 1500;
        }
        String whole = short_(raw);             // "tell him…": the message is still coming
        if (whole != null) raw = whole;
        String t = clean(raw);
        if (t.isEmpty()) return STALE_MS;
        if (isShutdown(t)) return 0;
        if (sleeping) return isWake(t) ? 0 : STALE_MS;
        if (teacher != null) return 900;
        if (actions.naming()) return 1300;            // [feature: record action] a name can be a few words
        if (actions.replaying() && !asker.open() && pending == null && OneShot.STOP.matcher(t).matches()) return 150;
        if (picker.busy() && !asker.open() && pending == null && OneShot.STOP.matcher(t).matches()) return 150;           // [feature: select several]
        if (below.busy() && !asker.open() && pending == null && OneShot.STOP.matcher(t).matches()) return 150;            // [feature: further down]
        if (pending == null) {
            long answer = asker.settle(raw);
            if (answer >= 0) return answer;
            answer = remote.settle(raw);              // [feature: tv and fan remote]
            if (answer >= 0) return answer;
        }
        if (pending == null) {
            long keys = writer.settle(raw, OneShot.afterWake(said) != null);
            if (keys >= 0) return keys;
        }
        if (pending == null && Features.on(this, Features.LAPTOP)) {                                  // [feature: laptop] "volume up…" may go on: "…on my laptop"
            long there = Where.settle(raw, LaptopActivity.paired(this));
            if (there >= 0) return there;
        }
        if (INSTANT.contains(t)) return 0;
        // [feature: ultra mode] Whole tasks are said with pauses for thought.
        if (Features.on(this, Features.ULTRA) && (ultra.waiting() || Planner.task(raw) != null || t.matches(".*\\b(latest|last|newest|most recent)\\b.*\\b(in|from)\\b.*"))) return 2200;
        if (Features.on(this, Features.ULTRA) && Planner.opens(raw)) return 1200;
        if (NumberMode.asked(t) != 0) return 450;             // "number mode…" may go on: "…off"
        if (pending != null && OneShot.GO.matcher(t).matches()) return 0;
        if (overlay.mode != Overlay.Mode.NONE && overlay.mode != Overlay.Mode.WORDS) {
            int n = numberIn(t);
            if (n >= 0) {
                int max = overlay.mode == Overlay.Mode.GRID ? 9 : shown.size();
                // "2" might still become "twenty-something" if there are that many.
                return n >= 10 || n * 10 > max ? 0 : 450;
            }
            // [feature: numbers heard better]
            if (maybeNumber > 0 && SystemClock.uptimeMillis() < maybeUntil && YES_NUMBER.matcher(Fuzzy.normalize(raw)).matches()) return 0;
            NumberSounds.Guess g = numberMeant(java.util.Collections.singletonList(raw));
            if (g != null) return g.sure ? 450 : 900;
        }
        Matcher m = SCROLL.matcher(t);
        if (m.matches()) return m.group(3) != null ? 0 : 450;   // "a lot" etc. already said
        m = MOVE.matcher(t);
        if (m.matches()) return m.group(2) != null ? 0 : 450;
        String name = null;
        boolean opening = false;
        m = TAP_NAME.matcher(t);
        if (m.matches()) name = m.group(2);
        else if ((m = OPEN.matcher(t)).matches()) { name = m.group(2); opening = true; }
        if (OneShot.unfinished(raw, world)) return 2400;      // "text Gokul…": the message is still coming
        long ms = OneShot.settle(raw, world);
        if (ms > 0) return ms;
        if (TORCH.matcher(t).find() && t.matches(".*\\b(on|off|chalu|band|bandh)( karo| kar do)?")) return 450;
        if (HINDI_OPEN.matcher(t).matches()) return 450;
        if (name == null) {                                  // [feature: nearly a command] "roll down"
            String near = near(t);
            if (near != null) return near.startsWith("scroll") || near.startsWith("swipe") || INSTANT.contains(near) ? 450 : t.equals("play") ? 1100 : 600;      // "play…" a song may follow
        }
        if (name == null || NOT_A_NAME.contains(name)) return STALE_MS;
        double s = quickScore(name);
        if (opening && (s >= 0.9 || world.app(name) != null)) return 700;    // "open YouTube…" may go on: "and search for…"
        if (s >= 0.999) return 300;     // the exact name of something on screen
        if (s >= 0.9) return 600;
        return STALE_MS;
    }

    /** One or two letters that aren't a command or a number: almost always a stray sound. */
    private boolean isNoise(String raw) {
        if (writer.typing() || asker.open() || remote.pairing()) return false;      // "no", "1"
        String t = clean(raw);
        if (t.length() > 2) return false;
        if (INSTANT.contains(t)) return false;
        return Fuzzy.number(t) < 0 && numberMeant(java.util.Collections.singletonList(raw)) == null;
    }

    /** Best match for this name among on-screen items found by Android's own text search. Cheap. */
    private double quickScore(String name) {
        double best = 0;
        for (Target t : quickFind(name)) best = Math.max(best, t.score);
        return best;
    }

    /** Android searches the screen for text itself, which is much faster than walking every node. */
    private List<Target> quickFind(String name) {
        List<Target> out = new ArrayList<>();
        Rect scr = screen();
        for (AccessibilityNodeInfo r : roots()) {
            List<AccessibilityNodeInfo> hits;
            try { hits = r.findAccessibilityNodeInfosByText(name); } catch (RuntimeException e) { continue; }
            if (hits == null) continue;
            for (AccessibilityNodeInfo n : hits) {
                if (!n.isVisibleToUser()) continue;
                if (n.isEditable() && n.isFocused()) continue;   // the box we're typing in, not a target
                String label = ownLabel(n);
                if (label.isEmpty()) continue;
                double sc = named(name, label);
                if (sc < 0.7) continue;
                AccessibilityNodeInfo target = n;
                for (int up = 0; up < 6 && target != null && !actionable(target); up++) target = target.getParent();
                if (target == null) target = n;
                Rect tb = new Rect();
                target.getBoundsInScreen(tb);
                if (tb.isEmpty() || !Rect.intersects(tb, scr) || wholeScreen(tb, scr)) continue;
                Target t = new Target(target, tb, label).at(n);
                t.score = sc;
                out.add(t);
            }
        }
        WebTap.onlyInner(out);                                                                       // [feature: web taps]
        return out;
    }

    /**
     * Some recognizers go quiet after startListening and never call back. Without this, "busy"
     * stays true forever and the ring says listening while nothing is heard.
     */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!busy) return;
            if (resting(TalkService.this) != wasResting) { restChanged(); return; }    // class just started
            long now = SystemClock.uptimeMillis();
            // Words came in, then stopped changing, but no final result: some recognizers never
            // send one. Act on the live words instead of waiting forever.
            if (!partial.isEmpty() && partialSettle != NOT_FOR_US && now - partialAt >= partialSettle && isNoise(partial)) {
                // A stray sound turned into a tiny word. Don't act or restart (that would cut off
                // whatever the user says next); just ignore it within this round.
                Log.i(TAG, "ignoring noise: " + l(partial));
                ignoredPrefix = (ignoredPrefix + " " + partial).trim();
                partial = "";
                main.postDelayed(this, 250);
                return;
            }
            if (!partial.isEmpty() && now - partialAt >= partialSettle) {
                String words = partial;
                Log.i(TAG, "acting on live words after " + (now - partialAt) + " ms: " + l(words));
                actOnLiveWords(words);
                return;
            }
            if (partialSettle == NOT_FOR_US && !partial.isEmpty() && now - lastCallbackAt < 12000) {
                main.postDelayed(this, 500);
                return;
            }
            if (now - lastCallbackAt < 12000) {
                main.postDelayed(this, partial.isEmpty() ? 250 : 50);
                return;
            }
            busy = false;
            if (ownNow) {                       // [feature: own microphone] It says nothing while it hears nothing. If someone did speak, it isn't taking our sound.
                deafRound();
                boolean nothing = !tap.voiceSince(still.from());                // [feature: rests in silence] then there was nothing it could have answered
                roundOver(SystemClock.uptimeMillis() - 700);
                if (nothing && mayBeStill()) { cancelRound(); stillOr(60); return; }        // [feature: rests in silence]
                resetRecognizer();
                listenSoon(60);
                return;
            }
            if (usingOnDevice) { onDeviceFailed = true; if (deviceWorked || workedBefore()) backLater(() -> onDeviceFailed = false); }   // try the other recognizer next
            resetRecognizer();
            problem("Speech recognizer stopped answering. Restarting it");
            listenSoon(500);
        }
    };

    private void problem(String s) {
        lastProblem = s;
        overlay.say(s);
    }

    private boolean chimeMuted;

    /**
     * Optional: hush the beep some phones play every time listening restarts. The recognizer on the phone itself has no beep,
     * so nothing is hushed for that one: on many phones the ringtone hangs on the same volume, and a call would ring with gaps.
     */
    private void quietChime(boolean mute) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (mute == chimeMuted || mute && !p.getBoolean(PREF_QUIET, false)) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (mute && (usingOnDevice || am.getMode() != AudioManager.MODE_NORMAL)) return;
        int dir = mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0);
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0);
        } catch (SecurityException ignored) {
            // Some phones tie notification volume to Do Not Disturb. Leave the chime on.
        }
        chimeMuted = mute;
    }

    /** Until version 0.30 the ringtone was hushed along with that beep. If Talkpoint was stopped in that very moment, it stayed silent. */
    private void freeRingtone() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_QUIET, false) || am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL || !am.isStreamMute(AudioManager.STREAM_RING)) return;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0);
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0);
            Log.i(TAG, "the ringtone was still hushed, now it isn't");
        } catch (SecurityException ignored) {}
    }

    private static String errorName(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "network timeout";
            case SpeechRecognizer.ERROR_NETWORK: return "network";
            case SpeechRecognizer.ERROR_AUDIO: return "microphone";
            case SpeechRecognizer.ERROR_SERVER: return "server";
            case SpeechRecognizer.ERROR_CLIENT: return "client";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "no speech";
            case SpeechRecognizer.ERROR_NO_MATCH: return "no match";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "recognizer busy";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "permission";
            case 10: return "too many requests";
            case 11: return "server disconnected";
            case 12: return "language not supported";
            case 13: return "language not downloaded";
            default: return "code " + e;
        }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) {
            lastCallbackAt = SystemClock.uptimeMillis();
            if (beepWhenReady && !sleeping) {
                beepWhenReady = false;
                if (tone != null && getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_READY_BEEP, true)) {
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 70);
                }
            }
            overlay.setEar(earNow());
        }
        @Override public void onBeginningOfSpeech() { lastCallbackAt = SystemClock.uptimeMillis(); }
        @Override public void onRmsChanged(float db) {
            lastCallbackAt = SystemClock.uptimeMillis();
            loudest = Math.max(loudest, db);
            if (db > 0.5f) { lastSoundAt = lastCallbackAt; everHeardSound = true; }
            if (!sleeping) overlay.setLevel(db);
        }
        @Override public void onBufferReceived(byte[] buffer) { lastCallbackAt = SystemClock.uptimeMillis(); }
        @Override public void onEndOfSpeech() {
            lastCallbackAt = SystemClock.uptimeMillis();
            // Working out what was said only counts as thinking when it's for Talkpoint, not after every word in the room.
            if (!sleeping && (island == null || !partial.isEmpty() && partialSettle != NOT_FOR_US && liveMine)) overlay.setEar(Overlay.Ear.WORKING);
        }
        @Override public void onPartialResults(Bundle b) {
            lastCallbackAt = SystemClock.uptimeMillis();
            List<String> part = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            // Show words as they come in, so it's obvious the phone is hearing you.
            if (part != null && !part.isEmpty() && !part.get(0).trim().isEmpty()) {
                String p = part.get(0).trim();
                if (!ignoredPrefix.isEmpty() && p.toLowerCase().startsWith(ignoredPrefix.toLowerCase())) {
                    p = p.substring(ignoredPrefix.length()).trim();
                    if (p.isEmpty()) return;
                }
                if (!p.equals(partial)) {
                    // For the voice check: from "Talkpoint" on, not whoever was talking before it.
                    if (partial.isEmpty() || OneShot.afterWake(p) != null && OneShot.afterWake(partial) == null) phraseStartedAt = againUntil > 0 ? Math.min(lastCallbackAt, againUntil - 500) : lastCallbackAt;
                    if (partial.isEmpty()) { pocket.look(); if (ownNow) ownWorks(); if (usingOnDevice) deviceWorked = true; }
                    // [feature: rests in silence] It got the beginning a little late, so the voice check goes by when the voice began.
                    if (partial.isEmpty() && still.woken > 0 && tap.voiceBegan() > still.woken) phraseStartedAt = Math.min(phraseStartedAt, tap.voiceBegan() + 700);
                    compareWords(p);                                             // [feature: rests in silence]
                    // [feature: laptop] After a pause it's a new sentence, unless the words before it were the beginning of this one.
                    if (partial.isEmpty()) talkBefore = "";
                    else if (lastCallbackAt - partialAt >= PAUSE_MS && p.toLowerCase().startsWith(partial.toLowerCase())) { talkBefore = partial; talkEndedAt = lastCallbackAt; }
                    if (lastCallbackAt <= calledUntil) calledUntil = Math.max(calledUntil, lastCallbackAt + 3_000);         // still answering "Yes?"
                    else if (nameDecides() && "".equals(OneShot.afterWake(partial)) && lastCallbackAt - partialAt >= 500 && OneShot.afterWake(p) == null
                            && !p.toLowerCase().startsWith(partial.toLowerCase().split(" ")[0])) calledUntil = lastCallbackAt + WINDOW_MS;       // "Talkpoint", then the live words began again without it
                    partial = p;
                    partialAt = lastCallbackAt;
                    partialSettle = settleFor(p);
                    liveMine = partialSettle != NOT_FOR_US && mine(p);
                    // "Stop" must work at once, from any voice, before a message or call goes out.
                    if (OneShot.STOP.matcher(Fuzzy.normalize(p)).matches() || pending != null && (overMusic() && Nearly.stop(clean(p)) || OneShot.STOP.matcher(Fuzzy.normalize(afterPause(p))).matches())) {
                        if (pending != null) {
                            stopPending("live words");
                            // "No…" may go on: "no, Katin". Keep listening to this same sentence.
                            if (!asker.insteadOf(p)) { dropRound(); return; }
                            partialSettle = asker.settle(p);
                        }
                        if (SystemClock.uptimeMillis() < speakingUntil) { stopSpeaking(); dropRound(); return; }
                    }
                    Log.i(TAG, "partial: " + l(p) + " (act after " + partialSettle + " ms)");
                    if (partialSettle == 0 && busy) { actOnLiveWords(p); return; }
                    main.removeCallbacks(watchdog);
                    main.postDelayed(watchdog, Math.max(20, Math.min(1000, partialSettle)));
                    main.removeCallbacks(wakeAhead);
                    if (needle != null && !needle.awake()) main.postDelayed(wakeAhead, 180);      // [feature: Needle]
                }
                if (!sleeping && pending == null && partialSettle != NOT_FOR_US) {
                    String named = OneShot.afterWake(p), as = named == null || named.isEmpty() ? p : named, near = writer.typing() || asker.open() || partialSettle > 600 ? null : near(clean(as));
                    overlay.hear(q(near != null ? near : as), true, liveMine);        // [feature: nearly a command] what it's taken for
                }
                writer.stay();                      // still talking: typing mode doesn't time out
            }
        }
        @Override public void onEvent(int type, Bundle b) {}

        @Override public void onSegmentResults(Bundle b) {
            lastCallbackAt = SystemClock.uptimeMillis();
            List<String> seg = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            Log.i(TAG, "onSegmentResults busy=" + busy + " skip=" + skipNextSegment + " " + l(seg));
            boolean already = skipNextSegment;
            // A new phrase starts after each segment.
            skipNextSegment = false;
            partial = "";
            ignoredPrefix = "";
            if (!busy || already || seg == null || seg.isEmpty() || seg.get(0).trim().isEmpty()) return;
            if (segmentedNow) handleHeard(seg);   // keep listening: no restart
            else { busy = false; cancelRound(); deliver(seg); }
        }

        @Override public void onEndOfSegmentedSession() {
            long len = SystemClock.uptimeMillis() - sessionStartedAt;
            Log.i(TAG, "end of segmented session after " + len + " ms");
            // A session that keeps ending at once means this recognizer doesn't really support
            // segments. Go back to the ordinary way for as long as the service runs.
            if (len < 1500 && ++quickEnds >= 3) { segmentedBroken = true; Log.i(TAG, "segmented listening off"); }
            else if (len >= 1500) quickEnds = 0;
            main.removeCallbacks(watchdog);
            busy = false;
            roundOver(SystemClock.uptimeMillis() - 300);
            listenSoon(60);
        }

        @Override public void onResults(Bundle b) {
            Log.i(TAG, "onResults busy=" + busy + " " + l(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)) + " partial=" + l(partial));
            if (!busy) return;   // this session was already handled (or cancelled)
            main.removeCallbacks(watchdog);
            busy = false;
            roundOver(partialAt > 0 ? partialAt - 100 : SystemClock.uptimeMillis() - 300);
            List<String> heard = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            // Some recognizers end with an empty result even though live words came in.
            if ((heard == null || heard.isEmpty() || heard.get(0).trim().isEmpty()) && !partial.isEmpty()) {
                heard = java.util.Collections.singletonList(partial);
            }
            deliver(heard);
        }

        @Override public void onError(int error) {
            Log.i(TAG, "onError " + errorName(error) + " busy=" + busy + " partial=" + l(partial) + " loudest=" + loudest);
            // The echo of a round we cancelled ourselves can arrive after the next round started.
            if (error == SpeechRecognizer.ERROR_CLIENT && SystemClock.uptimeMillis() - cancelledAt < 800) return;
            if (!busy) return;   // this session was already handled (or cancelled)
            main.removeCallbacks(watchdog);
            busy = false;
            boolean wasOwn = ownNow;
            if (partial.isEmpty()) deafRound();
            // Someone may have begun to speak just as it gave up.
            roundOver(partial.isEmpty() ? SystemClock.uptimeMillis() - 700 : partialAt - 100);
            // Google's recognizer often says "no match" right after showing the words. Use them.
            if (!partial.isEmpty() && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                quietChime(false);
                deliver(java.util.Collections.singletonList(partial));
                return;
            }
            quietChime(false);
            overlay.setEar(earNow());
            // [feature: own microphone] With sound from Talkpoint, "nobody spoke for three seconds" comes as a client error.
            if (wasOwn && error == SpeechRecognizer.ERROR_CLIENT && partial.isEmpty() && SystemClock.uptimeMillis() - sessionStartedAt > 2000) error = SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            boolean quietError = error == SpeechRecognizer.ERROR_NO_MATCH
                    || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
            if (quietError) ownErrors = 0;             // it listened to the end, so it works
            // [feature: keep typing] Before anything else is blamed: this recognizer may not like being asked for commas and full stops.
            if (formatted && !quietError && error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                formattingFails = true;
                Log.i(TAG, "no more asking for commas and full stops after error " + errorName(error));
                resetRecognizer();
                listenSoon(300);
                return;
            }
            // Two errors with hours of listening in between aren't "in a row". On his OnePlus that had put Talkpoint back to the ordinary recognizer again and again.
            if (quietError && SystemClock.uptimeMillis() - sessionStartedAt > 1500) errorsInARow = 0;
            // [feature: rests in silence] After a long rest, Android may have put the recognizer away. What was said while it came back isn't lost.
            long same = wasOwn && !quietError && partial.isEmpty() && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ? still.again(SystemClock.uptimeMillis()) : 0;
            if (same > 0) {
                Log.i(TAG, "the recognizer didn't wake up, once more from the same words on");
                heardUntil = same;
                resetRecognizer();
                listenSoon(100);
                return;
            }
            if (wasOwn && !quietError && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && ++ownErrors >= 2) {
                // [feature: own microphone] Before blaming the recognizer, let it record by itself again.
                ownFailed = true;
                if (ownWorked || workedBefore()) backLater(() -> ownFailed = false);
                errorsInARow = 0;
                Log.w(TAG, "own microphone off after error " + errorName(error));
                resetRecognizer();
                listenSoon(300);
                return;
            }
            long delay;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    // Restarting too fast makes Google's recognizer answer "busy". With its own microphone nothing is lost in between.
                    delay = 300;
                    // A blocked microphone gives perfect silence (about -2) every time.
                    // With its own microphone Talkpoint knows the real level: a quiet room isn't a blocked microphone.
                    if (wasOwn ? ownLoudest < 0.00003f : loudest < 0f) silentRuns++; else silentRuns = 0;
                    if (silentRuns == 4 && !sleeping) {
                        if (!MicService.running) MicService.start(TalkService.this);
                        problem(everHeardSound
                                ? "Can't hear anything. Speak up, or open Talkpoint"
                                : "The microphone gives silence. Open Talkpoint, then try again");
                    }
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    problem("Open Talkpoint and allow the microphone");
                    MicService.start(TalkService.this);
                    delay = 5000;
                    break;
                case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
                case 13: // ERROR_LANGUAGE_UNAVAILABLE: offline pack not downloaded
                    if (INDIAN.equals(speechLanguage())) {      // go back to the phone's own language
                        indianReady = false;
                        indianFailed = true;
                        languageState = "refused by this phone's recognizer";
                    } else if (usingOnDevice) onDeviceFailed = true; else offlineFailed = true;
                    resetRecognizer();
                    delay = 300;
                    break;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    problem("No internet for speech. Download offline speech in Settings");
                    delay = 3000;
                    break;
                default: // busy, client, audio, disconnected: start over with a fresh recognizer
                    resetRecognizer();
                    delay = 800;
            }
            if (!quietError && segmentedNow && !segmentedBroken) {
                segmentedBroken = true;
                Log.i(TAG, "segmented listening off after error " + errorName(error));
            }
            if (!quietError) {
                errorsInARow++;
                // The on-device recognizer fails this way on many phones. Fall back to the normal one.
                if (usingOnDevice && errorsInARow >= 2) { onDeviceFailed = true; if (deviceWorked || workedBefore()) backLater(() -> onDeviceFailed = false); resetRecognizer(); }
                if (errorsInARow >= 3) problem("Speech error: " + errorName(error) + ". Retrying");
                if (errorsInARow > 6) delay = Math.max(delay, 4000);
            }
            if (wasOwn && quietError) stillOr(delay); else listenSoon(delay);           // [feature: rests in silence]
        }
    };

    private boolean inPassword;            // the text box in use is for a password or PIN

    /** What was said, for the screen: hidden while a password is being entered. */
    private String q(Object said) { return inPassword ? "•••" : String.valueOf(said); }

    /** The same for the phone's log, where it only belongs in a test. What's said in a call isn't meant for Talkpoint at all, so not even "Detailed log" writes it. */
    private String l(Object said) { return inPassword ? "•••" : said != null && Private.real() && inCall() ? Private.count(said) : Private.of(said); }

    /** Acts on what was said, then starts listening again. */
    private void deliver(List<String> heard) {
        inPassword = writer.secret();
        if (buttonOnly(this)) buttonUntil = Math.max(buttonUntil, SystemClock.uptimeMillis() + WINDOW_MS);          // [feature: button only]
        Log.i(TAG, "deliver " + l(heard) + " sleeping=" + sleeping + " busy=" + busy
                + (partialAt > 0 ? " wordsChanged=" + (SystemClock.uptimeMillis() - partialAt) + "ms ago" : ""));
        main.removeCallbacks(watchdog);
        // If a listening round is still open (a command arrived another way), end it cleanly,
        // otherwise it would carry on without the watchdog and never act on what it hears.
        if (busy) {
            busy = false;
            cancelRound();
        }
        ownErrors = 0;
        partial = "";
        // A film or a lecture without a pause. While typing it's cut, so nothing that long goes through all the rules.
        if (heard != null && !heard.isEmpty() && heard.get(0).length() > OneShot.LONGEST) { Log.i(TAG, "far too long for a command: " + heard.get(0).length() + " letters"); heard = writer.typing() ? java.util.Collections.singletonList(heard.get(0).substring(0, OneShot.LONGEST)) : null; }
        handleHeard(heard);
        if (heard == null || heard.isEmpty() || heard.get(0).trim().isEmpty()) stillOr(60);          // [feature: rests in silence] some recognizers end a silent round with an empty result
        else listenSoon(60);
    }

    /**
     * Acts on live words without waiting for the recognizer's final result. In segmented mode the
     * microphone keeps running; otherwise this round ends and a new one starts at once.
     */
    /** Ends this listening round without acting on it. */
    private void dropRound() {
        main.removeCallbacks(watchdog);
        partial = "";
        busy = false;
        roundOver(SystemClock.uptimeMillis() - 100);
        cancelRound();
        listenSoon(200);
    }

    private void actOnLiveWords(String words) {
        if (segmentedNow && busy) {
            skipNextSegment = true;                       // the segment for these words will follow
            ignoredPrefix = (ignoredPrefix + " " + words).trim();   // later live words repeat them
            partial = "";
            handleHeard(java.util.Collections.singletonList(words));
            main.removeCallbacks(watchdog);
            main.postDelayed(watchdog, 250);
            return;
        }
        busy = false;
        roundOver(partialAt - 100);                 // whatever comes after these words is the next command
        cancelRound();
        deliver(java.util.Collections.singletonList(words));
    }

    /** While a name is being taught on the Names screen, everything heard goes there instead. */
    static volatile java.util.function.Consumer<List<String>> teacher;
    static boolean isOn() { return self != null; }
    /** After "go to sleep". [feature: controls page] */
    static boolean asleep() { final TalkService t = self; return t != null && t.sleeping; }

    // ---- for the Controls screen

    /** {what it would do, how it was worked out, ms}. Nothing is carried out. */
    static String[] tryOut(Context c, String said) {
        final TalkService t = self;
        OneShot.World w = t != null ? t.world : Golden.WORLD;
        String s = OneShot.afterWake(said);
        if (s == null || s.isEmpty()) s = said;
        OneShot.forget();
        long n = System.nanoTime();
        String whole = t == null ? null : t.follow.full(s, SystemClock.elapsedRealtime(), () -> false);
        if (whole != null) s = whole;
        OneShot o = OneShot.parse(s, w);
        double ms = (System.nanoTime() - n) / 1e6;
        String x = clean(s), what, how = "By rule, no AI";
        String part = o == null ? null : Features.of(o.kind);
        WordLearner.Guess g = o != null || t == null || !Features.on(c, Features.LEARN) || t.fitsNow(s) ? null : t.learner.guess(s, t::fitsNow);        // [feature: learned words]
        if (o != null) what = Say.what(o);
        else if (OneShot.everyday(s)) { what = Character.toUpperCase(x.charAt(0)) + x.substring(1); part = x.contains("torch") || x.contains("flash") ? Features.SWITCHES : Features.CLOCK; }
        else if (t != null && t.writer.command(s)) what = "Change the text in the box you're in";
        else if (isShutdown(x)) what = "Turn Talkpoint off completely";
        else if (g != null) { what = "Take it as “" + g.sentence + "”" + (g.ask ? ", after asking" : ""); how = "Learned from your correction"; part = Features.LEARN; }        // [feature: learned words]
        else if (t != null && t.isCommand(x)) what = "Do this on screen: " + x;
        else if (REQUEST.matcher(Fuzzy.normalize(s)).find()) { what = "No rule fits. It would look for something with that name on screen, then ask the AI"; how = "Screen, then AI"; part = Features.AI; }
        else { what = "Nothing. It doesn't sound like a request"; how = "No rule fits"; }
        if (whole != null) what += "\nShort for “" + whole + "”";
        if (part != null && !Features.on(c, part)) what += "\nSwitched off: " + Features.name(part);
        return new String[] {what, how, String.format(Locale.ROOT, "%.1f", ms)};
    }

    /** The fixed sentences, checked on this phone. The AI's own few are asked one by one when wanted. */
    private void golden(boolean ai) {
        voiceHandler.post(() -> {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("golden.txt"), java.nio.charset.StandardCharsets.UTF_8))) {
                Golden.Result g = Golden.run(r);
                Log.i(TAG, "GOLDEN " + g.right + " of " + g.all + " right, " + g.micros() + " us each");
                for (String x : g.wrong) Log.i(TAG, "GOLDEN wrong: " + x.replace('\n', ' '));
            } catch (java.io.IOException e) { Log.i(TAG, "GOLDEN failed: " + e); }
            if (ai) main.post(() -> askGolden(s -> Log.i(TAG, "GOLDEN AI result: " + s)));
        });
    }

    /** The same check for the small AI: its sentences have a whole plan as the right answer. [feature: Needle] */
    private void askGoldenSmall(java.util.function.Consumer<String> after) {
        needleSoonIdle();
        brainHandler.post(() -> {
            int right = 0, all = 0;
            long ms = 0;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("golden-needle.txt"), java.nio.charset.StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) {
                    if (l.trim().isEmpty() || l.startsWith("#")) continue;
                    String[] w = l.split("\\s*=>\\s*", 2);
                    NeedleCalls.Answer a = needle.ask(w[0]);
                    ms += needle.lastMs;
                    all++;
                    String got = a.calls.isEmpty() ? "nothing" : NeedleCalls.script(a.calls).toString().replace("\n", " / ");
                    if (NeedleCalls.madeUp(a.calls, w[0]) != null) got = "nothing";
                    boolean ok = got.equalsIgnoreCase(w[1].trim());
                    if (ok) right++;
                    Log.i(TAG, "GOLDEN AI " + (ok ? "right" : "WRONG") + ": " + w[0] + " -> " + got + (ok ? "" : ", should be " + w[1]) + " (" + needle.lastMs + " ms, sure " + Math.round(a.sure * 100) + "%)");
                }
            } catch (java.io.IOException | RuntimeException e) { Log.i(TAG, "GOLDEN AI failed: " + e); }
            Log.i(TAG, "GOLDEN AI " + right + " of " + all + " right, " + (all == 0 ? 0 : ms / all) + " ms each");
            final String say = all == 0 ? "It didn't answer: " + needle.state : "Right on " + right + " of " + all + ", " + String.format(Locale.ROOT, "%.1f", ms / 1000.0 / all) + " s each";
            if (all > 0) Models.smallScore(this, say);
            main.post(() -> after.accept(say));
        });
    }

    /** "asleep, …", "ready …", "not downloaded": for the person, whichever AI is in use. */
    static String aiState(Context c) {
        if (!PhoneMind.needle(c)) return brainState;
        final TalkService t = self;
        String s = t == null || t.needle == null ? "asleep" : t.needle.state;
        return s.equals("asleep") ? "asleep, wakes when a rule doesn't fit" : s;
    }

    /** How the microphone is used, for Controls. [feature: own microphone] */
    static String earState(Context c) {
        final TalkService t = self;
        if (!Features.on(c, Features.OWNMIC)) return "Own microphone is switched off, so the phone's recognizer records by itself. Quiet speech and the first word after a command can get lost.";
        if (Build.VERSION.SDK_INT < 33) return "This phone's Android is too old for Talkpoint's own microphone, so its recognizer records by itself.";
        if (t == null) return "";
        if (t.ownFailed || t.onDeviceFailed) return "This phone's recognizer doesn't take sound from Talkpoint, so it records by itself.";
        long x = Math.round(t.tap.gain());
        return t.tap.running() && (t.ownNow || t.still.on) ? "Own microphone: on" + (x > 1 ? ", your voice is being turned up " + x + " times" : ", your voice is loud enough as it is") + "." : "Own microphone: ready.";
    }

    /** How much the recognizer could rest, for Controls. "" when there's nothing to tell. [feature: rests in silence] */
    static String stillState(Context c) { final TalkService t = self; return t == null || !Features.on(c, Features.REST) ? "" : t.still.tell(); }

    static boolean smallAiAwake() { final TalkService t = self; return t != null && t.needle != null && t.needle.awake(); }

    private void askGolden(java.util.function.Consumer<String> after) {
        if (usesNeedle()) { askGoldenSmall(after); return; }
        if (bestModel(this) == null) { after.accept("No model on this phone yet"); return; }
        loadBrainSoon();
        // Not one of the waits that "stop" or a new command ends: whoever asked is waiting for the result.
        final long end = SystemClock.uptimeMillis() + 90_000;
        final Runnable[] look = {null};
        look[0] = () -> {
            if (brain == null) {
                if (SystemClock.uptimeMillis() < end && !shuttingDown) { loadBrainSoon(); main.postDelayed(look[0], 400); return; }
                Log.i(TAG, "GOLDEN AI: it didn't wake up, " + brainState);
                after.accept("It didn't wake up: " + brainState);
                return;
            }
            final Brain b = brain;
            final File f = new File(brainPath);
            main.removeCallbacks(aiIdle);
            main.postDelayed(aiIdle, 2 * AI_IDLE_MS);
            thinking = true;
            brainHandler.post(() -> {
                int right = 0, all = 0;
                long ms = 0;
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(getAssets().open("golden-ai.txt"), java.nio.charset.StandardCharsets.UTF_8))) {
                    for (String l; (l = r.readLine()) != null; ) {
                        if (l.trim().isEmpty() || l.startsWith("#")) continue;
                        String[] w = l.split("\\s*=>\\s*", 2);
                        long t0 = SystemClock.uptimeMillis();
                        Brain.Call c = null;
                        try { c = b.ask(w[0]); b.warmUp(); } catch (Throwable e) { Log.i(TAG, "GOLDEN AI: " + e); }
                        ms += SystemClock.uptimeMillis() - t0;
                        all++;
                        String got = c == null ? "nothing" : (c.name + " " + String.join(" ", stringsOf(c.args))).toLowerCase(Locale.ROOT).trim();
                        boolean ok = got.startsWith(w[1].toLowerCase(Locale.ROOT).trim()) && (c == null || unsupported(c, w[0]) == null);
                        if (ok) right++;
                        Log.i(TAG, "GOLDEN AI " + (ok ? "right" : "WRONG") + ": " + w[0] + " -> " + got + (c == null ? "" : unsupported(c, w[0]) == null ? "" : " (refused: " + unsupported(c, w[0]) + ")"));
                    }
                } catch (java.io.IOException e) { Log.i(TAG, "GOLDEN AI failed: " + e); }
                Log.i(TAG, "GOLDEN AI " + right + " of " + all + " right, " + (all == 0 ? 0 : ms / all) + " ms each");
                final String say = "Right on " + right + " of " + all + ", " + String.format(Locale.ROOT, "%.1f", all == 0 ? 0 : ms / 1000.0 / all) + " s each";
                if (all > 0) Models.score(this, f, say);
                main.post(() -> { thinking = false; after.accept(say); });
            });
        };
        main.post(look[0]);
    }

    private static List<String> stringsOf(Map<String, Object> args) {
        List<String> out = new ArrayList<>();
        for (Object v : args.values()) out.add(String.valueOf(v));
        return out;
    }

    /** Runs what was said. Does not touch the microphone. */
    private void handleHeard(List<String> heard) {
        boolean trusted = trustNext;
        trustNext = false;
        if (enrolling || (!trusted && (testing() || SystemClock.uptimeMillis() < roomIgnoredUntil))) return;
        boolean words = heard != null && !heard.isEmpty() && !heard.get(0).trim().isEmpty();
        if (words && teacher != null) { beepWhenReady = true; teacher.accept(heard); return; }
        if (words && !trusted) {
            heard = forUs(heard);
            if (heard == null) { overlay.setEar(earNow()); return; }
            if (pocket.covered() && !OneShot.STOP.matcher(Fuzzy.normalize(heard.get(0))).matches()) {
                Log.i(TAG, "in a pocket, so ignoring this (" + pocket + ")");
                windowUntil = 0;
                overlay.setEar(earNow());
                return;
            }
        }
        // [feature: laptop]
        if (words && !trusted && !alsoThere.isEmpty()) there(alsoThere);
        if (words && isThere(heard)) { if (VoiceLock.isOn(this)) checkVoice(heard); else there(heard.get(0)); return; }
        run = new Speed.Run();
        if (words) justSaid(heard, !trusted);           // [feature: second listener]
        if (words && !trusted && partialAt > 0) run.waited = SystemClock.uptimeMillis() - partialAt;
        if (words && !trusted && VoiceLock.isOn(this)) {
            beepWhenReady = true;
            errorsInARow = 0;
            silentRuns = 0;
            checkVoice(heard);
        } else handleHeardNow(heard);
    }

    // ---- what the person feels, and how long it took

    private Speed.Run run;                 // the command being handled
    private boolean missedNow;             // it wasn't understood

    /** After a request: one tick when it was understood, two when it wasn't. A question or countdown has its own. */
    private void felt(long ms, boolean quiet) {
        Speed.Run r = run;
        run = null;
        if (missedNow) { if (meant(lastHeard)) Buzz.missed(this); return; }
        if (brainWaiting != null || thinking) { aiRun = r; return; }          // felt once the AI has answered
        if (r != null) { r.carriedOut = ms; timed(r); }
        if (!quiet && pending == null && !asker.open()) Buzz.done(this);
    }

    private Speed.Run aiRun;
    private boolean thinking;              // the AI is working on an answer

    private void timed(Speed.Run r) {
        if (r.route.isEmpty()) return;
        if (!TestRun.active(this)) Speed.add(r);
        Log.i(TAG, "speed: " + r);
        if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(Speed.PREF_SHOW, false)) overlay.setSpeed(r.toString());
    }

    /** It wasn't understood: say so, and keep it for the list of missed sentences. */
    private void miss(String said, String say) {
        overlay.say(say);
        missedNow = true;
        if (!inPassword && !writer.typing() && meant(said)) Missed.add(this, said, "");
    }

    /** When Talkpoint listens without its name, most of what it can't follow is people talking. Only a request is worth a buzz. */
    private boolean meant(String said) { return byNameOnly() || REQUEST.matcher(Fuzzy.normalize(said)).find(); }

    /** "tell him I'm late" as the whole sentence, with the name in it. Null when it doesn't lean on the last request. */
    private String short_(String raw) {
        if (sleeping || writer.typing() || asker.open() || pending != null || !Features.on(this, Features.FOLLOW)) return null;
        return follow.full(raw, SystemClock.elapsedRealtime(), () -> front().equals("com.whatsapp") && chatBox() != null);
    }

    /** Ringing, or talking on a phone, WhatsApp or video call. */
    private boolean inCall() {
        int m = ((AudioManager) getSystemService(AUDIO_SERVICE)).getMode();
        return m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION;
    }

    private boolean isVolume(String said) {
        OneShot o = OneShot.parse(said, world);
        return o != null && o.kind == OneShot.Kind.VOLUME;
    }

    /** During a call you're talking to someone else, so only these count (or say "Talkpoint" first). */
    private static boolean callWords(String said) {
        String t = Fuzzy.normalize(said);
        return t.startsWith("talkpoint ") || isShutdown(clean(said))
                || t.matches("(answer|answer (the )?call|pick up|hang up|end (the )?call|cut (the )?call|reject (the )?call|decline|volume up|volume down|"
                + "(turn )?(on )?(the )?speaker( on| off)?|mute me|unmute me|go home|stop|cancel)");
    }

    private void handleHeardNow(List<String> heard) {
        if (isThere(heard)) { there(heard.get(0)); return; }               // [feature: laptop]
        beepWhenReady = true;   // tell the user when they can speak again
        errorsInARow = 0;
        silentRuns = 0;
        lastProblem = "";
        if (heard != null && !heard.isEmpty() && !heard.get(0).trim().isEmpty()) {
            if (inCall() && !callWords(heard.get(0)) && !isVolume(heard.get(0))) {
                Log.i(TAG, "in a call, so ignoring what's said");
                overlay.setEar(earNow());
                return;
            }
            inPassword = writer.secret();
            lastHeard = inPassword ? "(in a password box)" : heard.get(0);
            if (!sleeping && pending == null) overlay.hear(q(heard.get(0)), false, mine(heard.get(0)));   // commands below replace this
            missedNow = false;
            nothingFits = false; tookItFor = null; thoughtBefore = thinking || brainWaiting != null; if (!asker.open()) askedAs = null;       // [feature: learned words]
            boolean dictating = writer.typing(), quiet = sleeping;
            long t0 = SystemClock.uptimeMillis();
            if (waitsForUnlock(heard.get(0))) quiet = true;
            else {
                if (guarded()) heard = java.util.Collections.singletonList(heard.get(0));          // only what was looked at, not the other guesses
                actions.before();                                      // [feature: record action]
                try { handle(heard); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
                if (tookItFor != null || askedAs != null) heard = java.util.Collections.singletonList(tookItFor != null ? tookItFor : "");        // [feature: learned words] a recording gets what it was taken for, and no step for a question
                actions.after(heard.get(0), !missedNow, dictating);    // [feature: record action]
            }
            felt(SystemClock.uptimeMillis() - t0, dictating || quiet);
            if (!quiet && !dictating) learnFrom(heard);                // [feature: learned words]
        }
        overlay.setEar(earNow());
    }

    // ---------------------------------------------------------------- AI helper

    /** Starts downloading the model with Android's download manager. Safe to call twice. */
    static void downloadModel(Context c) {
        Models.Offer o = Models.small(c);
        if (o == null || Needle.newest(c) || !Models.progress(c, o).isEmpty()) return;
        Models.download(c, o, true);         // its size is on the button, and it's no more than a few minutes of video
        if (!Needle.ready(c)) brainState = "downloading";
    }

    /** The AI engine keeps a prepared copy of each model it has run. Copies of models no longer used are just taking up space. */
    private void clearOldCaches(File model) {
        File[] all = getCacheDir().listFiles();
        if (all == null) return;
        long kept = 0, freed = 0;
        for (File c : all) {
            if (!c.isFile() || !c.getName().contains(".litertlm.")) continue;
            boolean current = c.getName().startsWith(model.getName() + ".");
            Log.i(TAG, "AI cache file " + c.getName() + " " + c.length() / 1_000_000 + " MB");
            long size = c.length();
            if (current || !c.delete()) kept += size; else freed += size;
        }
        Log.i(TAG, "AI cache kept " + kept / 1_000_000 + " MB, freed " + freed / 1_000_000 + " MB");
    }

    /** Loads the model in the background if it has been downloaded. Takes a few seconds. */
    private void loadBrainSoon() {
        if (brain != null || brainLoading || brainHandler == null) return;
        final File f = bestModel(this);
        if (f == null) {
            if (!"downloading".equals(brainState)) brainState = "not downloaded";
            return;
        }
        brainLoading = true;
        brainState = "loading";
        brainHandler.post(() -> {
            long t0 = SystemClock.uptimeMillis();
            Brain b = null;
            String err = null;
            final boolean own = Models.own(this, f), damaged = !Models.whole(this, f, Models.print(this, f));
            if (damaged) { Log.w(TAG, "AI model " + f.getName() + " isn't the file it should be. Removed: " + f.delete()); err = "damaged"; }
            if (!own && !damaged) Models.trying(this, f, true);         // if this takes Talkpoint down, it's not tried again by itself
            if (!damaged) try {
                b = new Brain(f.getPath(), Models.cache(this, f), own ? Actions.SYSTEM : Actions.GENERAL, Actions.ALL, own, Models.limitMs(this, f));
                Log.i(TAG, "AI engine up in " + (SystemClock.uptimeMillis() - t0) + " ms");
                b.warmUp();
                clearOldCaches(f);
            }
            catch (Throwable e) { err = e.toString(); if (b != null) { try { b.close(); } catch (Throwable ignored) {} b = null; } }
            if (!own) Models.trying(this, f, false);
            final Brain loaded = b;
            final String error = err;
            final long ms = SystemClock.uptimeMillis() - t0;
            main.post(() -> {
                brainLoading = false;
                brain = loaded;
                brainPath = loaded != null ? f.getPath() : "";
                brainState = loaded != null ? "ready" + (f.equals(trainedModelFile(this)) ? " (trained for Talkpoint)" : " (" + Models.name(this, f) + ")")
                        : "failed: " + error;
                Log.i(TAG, "AI model " + f.getName() + " " + (loaded != null ? "loaded on " + loaded.backendName + " in " + ms + " ms" : "failed: " + error));
                if (damaged) {
                    overlay.say(Models.name(this, f) + " was damaged on the way here. Get it again under AI model");
                    if (bestModel(this) != null) { loadBrainSoon(); return; }
                }
                if (loaded == null && f.equals(Models.chosen(this))) {          // the person's own choice: say so, and go back to Talkpoint's
                    Models.setBroken(this, f, true);
                    overlay.say(Models.name(this, f) + " doesn't work here. Using Talkpoint's own model");
                    loadBrainSoon();
                    return;
                }
                if (loaded == null && f.equals(trainedModelFile(this))) {
                    // Don't try this file again; fall back to the standard model.
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_TRAINED_BROKEN, stamp(f)).apply();
                    loadBrainSoon();
                    return;
                }
                if (loaded != null && !f.equals(bestModel(this))) {       // another one was chosen while this one was loading
                    unloadBrain("another model was chosen");
                    if (brainWaiting != null) loadBrainSoon();
                    return;
                }
                for (java.util.function.Consumer<Brain> c : new ArrayList<>(brainReady)) c.accept(brain);      // [feature: ultra mode]
                boolean forUltra = !brainReady.isEmpty();
                brainReady.clear();
                String said = brainWaiting;
                brainWaiting = null;
                if (said == null) { if (screenOff && !forUltra) unloadBrain("screen off"); return; }
                if (loaded != null) { main.removeCallbacks(memoryWatch); main.postDelayed(memoryWatch, 10_000); }
                if (brain == null || !askBrain(said)) { overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING); aiMissed(said); }
            });
        });
    }

    /**
     * Asks the on-device model what to do with words no rule understood. Returns false when the
     * model isn't available, so the caller can say it didn't understand.
     */
    /** Another model was chosen: the one in memory goes, and the next request that needs the AI wakes the new one. */
    static void modelChanged(Context c) {
        final TalkService t = self;
        if (t == null) return;
        t.main.post(() -> {
            t.unloadBrain("another model was chosen");
            if (t.needle != null) t.needle.stop("another model was chosen");
            File f = bestModel(c);
            brainState = f == null ? "not downloaded" : "asleep, wakes when a rule doesn't fit";
        });
    }

    /** Asks the model in use the fixed sentences and keeps the result, for the Models screen. */
    static void checkModel(java.util.function.Consumer<String> then) {
        final TalkService t = self;
        if (t == null) { then.accept("Turn on Talkpoint first"); return; }
        t.main.post(() -> t.askGolden(then));
    }

    private static final String PREF_AI_USED = "ai_last_used";
    private static final long AI_IDLE_MS = 3 * 60_000;
    private String brainWaiting;             // what was said while the AI was still waking up
    private final Runnable aiIdle = () -> unloadBrain("idle");

    /** Lets go of the AI's memory (about 200 MB). The next request that needs it wakes it again. */
    private void unloadBrain(String why) {
        main.removeCallbacks(aiIdle);
        main.removeCallbacks(memoryWatch);
        if (brain == null || brainLoading) return;
        final Brain b = brain;
        brain = null;
        brainPath = "";
        brainState = "asleep, wakes when a rule doesn't fit";
        brainHandler.post(b::close);         // after any answer it is still working on
        Log.i(TAG, "AI put to sleep (" + why + ")");
    }

    // ---- when the phone runs short of memory, the AI goes first, so Android doesn't stop all of Talkpoint

    private boolean lowMemory() {
        android.app.ActivityManager.MemoryInfo m = new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(m);
        return m.lowMemory || m.availMem < m.threshold + m.threshold / 4;
    }

    /** Android 14 and later no longer say when memory gets low, so look every 10 seconds, only while the AI is awake. */
    private final Runnable memoryWatch = new Runnable() {
        @Override public void run() {
            if (brain == null) return;
            if (lowMemory() && !thinking) { unloadBrain("phone low on memory"); return; }
            main.postDelayed(this, 10_000);
        }
    };

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level == TRIM_MEMORY_UI_HIDDEN || level < TRIM_MEMORY_RUNNING_LOW) return;
        Log.i(TAG, "Android is short of memory, level " + level);
        unloadBrain("phone low on memory");
        if (needle != null && !thinking) needle.stop("phone low on memory");
    }

    @Override public void onLowMemory() { super.onLowMemory(); unloadBrain("phone low on memory"); if (needle != null && !thinking) needle.stop("phone low on memory"); }

    private void aiMissed(String said) {
        overlay.say("Not sure what to do with “" + said + "”");
        if (learns()) learner.missed(said, SystemClock.uptimeMillis());        // [feature: learned words] the time to correct it begins now
        if (meant(said)) { Missed.add(this, said, ""); Buzz.missed(this); }
        aiRun = null;
    }

    /** The files the AI engine prepares from the model, so it starts faster. Safe to delete. */
    static long aiCacheBytes(Context c) {
        long n = 0;
        File[] all = c.getCacheDir().listFiles();
        if (all != null) for (File f : all) if (f.isFile() && f.getName().contains(".litertlm.")) n += f.length();
        return n;
    }

    static void clearAiCache(Context c) {
        final TalkService t = self;
        Runnable go = () -> {
            long n = 0;
            File[] all = c.getCacheDir().listFiles();
            if (all != null) for (File f : all) if (f.isFile() && f.getName().contains(".litertlm.")) { long size = f.length(); if (f.delete()) n += size; }
            Log.i(TAG, "AI cache cleared, " + n / 1_000_000 + " MB");
        };
        if (t == null || t.brainHandler == null) { go.run(); return; }
        t.unloadBrain("clearing its cache");
        t.brainHandler.post(go);             // after it has let go of the files
    }

    // [feature: Needle] The small AI, which runs as its own program and is asked before the big one.
    private Needle needle;
    private boolean fromAi;            // this command comes from the AI, so it doesn't go there again

    private boolean usesNeedle() { return needle != null && PhoneMind.needle(this); }

    /** For ultra mode's own thread. Blocks. */
    static NeedleCalls.Answer askSmallAi(String said) throws java.io.IOException {
        final TalkService t = self;
        if (t == null || t.needle == null) throw new java.io.IOException("Turn on Talkpoint first");
        t.main.post(t::needleSoonIdle);
        return t.needle.ask(said);
    }

    private final Runnable needleIdle = new Runnable() {
        @Override public void run() { if (needle != null && needle.restIfIdle()) main.postDelayed(this, 30_000); }
    };

    private void needleSoonIdle() { main.removeCallbacks(needleIdle); main.postDelayed(needleIdle, 30_000); }

    /**
     * Someone is still speaking, and it looks like something only the small AI will understand. It sleeps when it isn't used,
     * and waking it takes a second, so that happens now instead of after the last word. [feature: Needle]
     */
    private void wakeSmallAi() {
        if (!busy || partial.isEmpty() || thinking || partialThere || partialSettle == NOT_FOR_US || needle == null || needle.awake() || !Features.on(this, Features.AI) || !usesNeedle() || lowMemory()) return;
        String said = OneShot.afterWake(partial);
        if (said == null) { if (sleeping) return; said = partial; }
        String t = clean(said);
        Matcher m = TAP_NAME.matcher(t);
        boolean needed = false;
        if (m.matches()) {
            needed = Features.on(this, Features.EYES) && Needle.knowsEyes(this);
            if (needed) for (Target x : quickFind(m.group(2).replaceFirst("^(the|a|an) ", ""))) if (x.score >= 0.8) needed = false;
        } else needed = t.split(" ").length > 3 && REQUEST.matcher(Fuzzy.normalize(said)).find() && !OPEN.matcher(t).matches() && !TYPE.matcher(t).matches() && !OneShot.everyday(said) && OneShot.parse(said, world) == null;
        if (!needed) return;
        Log.i(TAG, "waking the small AI while “" + l(partial) + "” is still being said");
        needleSoonIdle();
        brainHandler.post(() -> { try { needle.wake(); } catch (Throwable e) { Log.i(TAG, "it didn't wake up: " + e.getMessage()); } });
    }

    private final Runnable wakeAhead = this::wakeSmallAi;

    /** The small AI thinks about it, and what it answers is carried out. [feature: Needle] */
    private boolean askNeedle(final String said) {
        final int mine = flowGeneration;
        overlay.setEar(Overlay.Ear.WORKING);
        overlay.say("Thinking about “" + said + "”…");
        thinking = true;
        needleSoonIdle();
        brainHandler.post(() -> {
            NeedleCalls.Answer a = null;
            String err = null;
            try { a = needle.ask(said); } catch (Throwable e) { err = e.toString(); }
            final NeedleCalls.Answer got = a;
            final String error = err;
            main.post(() -> {
                Log.i(TAG, "small AI " + needle.lastMs + " ms for '" + Private.of(said) + "' -> " + (got == null ? error : Private.of(got)));
                overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
                thinking = false;
                Speed.Run r = aiRun;
                aiRun = null;
                if (mine != flowGeneration) { Log.i(TAG, "AI answer dropped: cancelled meanwhile"); return; }
                String made = got == null ? null : NeedleCalls.madeUp(got.calls, said);
                String why = got == null ? error : !got.problem.isEmpty() ? got.problem : got.calls.isEmpty() ? "no action" : made != null ? "“" + made + "” wasn't said" : null;
                if (why != null) { Log.i(TAG, "AI answer rejected: " + Private.of(why)); aiMissed(said); return; }
                long t1 = SystemClock.uptimeMillis();
                learner.solved(said);                    // [feature: learned words]
                try { doCalls(got.calls, said); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
                if (r != null) { r.route = "ai"; r.ai = needle.lastMs; r.carriedOut = SystemClock.uptimeMillis() - t1; timed(r); }
                if (pending == null && !asker.open()) Buzz.done(this);
            });
        });
        return true;
    }

    // ---------------------------------------------------------------- [feature: text reader]

    /**
     * What was to be tapped isn't in Android's list of what's on the screen. The small AI decides what that calls for: the
     * text reader, which looks at the picture of the screen, or nothing, when it's a drawing without words. So the reader
     * only runs when it's needed, and everything that is listed is tapped as fast as ever. False when this isn't possible.
     * [feature: text reader]
     */
    private boolean notListed(String said, String name, Action action, Runnable ok, java.util.function.Consumer<String> no) {
        if (!Features.on(this, Features.EYES) || !Features.on(this, Features.AI) || !Eyes.possible() || !usesNeedle() || !Needle.knowsEyes(this)) return false;
        final int mine = flowGeneration;
        final String ask = said.trim().replaceAll("[.!?]+$", "") + NeedleCalls.NOT_LISTED;
        lateSaid = ok == null ? said : null;             // [feature: learned words]
        thinking = true;
        overlay.setEar(Overlay.Ear.WORKING);
        overlay.say("“" + name + "” isn't in the list of buttons. Thinking…");
        needleSoonIdle();
        brainHandler.post(() -> {
            NeedleCalls.Answer a = null;
            String err = null;
            try { a = needle.ask(ask); } catch (Throwable e) { err = e.toString(); }
            final NeedleCalls.Answer got = a;
            final String words = NeedleCalls.looksFor(a), error = err;
            main.post(() -> {
                Log.i(TAG, "small AI " + needle.lastMs + " ms for '" + Private.of(ask) + "' -> " + (got == null ? error : Private.of(got)));
                if (mine != flowGeneration) { thinking = false; return; }
                if (words == null) { looked(no, "Couldn't find “" + name + "”, and it has no words to look for. Try “show numbers”"); return; }
                look(words, action, ok, no);
            });
        });
        return true;
    }

    /** Has the text reader look for these words, and taps them. [feature: text reader] */
    private void look(String words, Action action, Runnable ok, java.util.function.Consumer<String> no) {
        final int mine = flowGeneration;
        overlay.say("Looking for “" + words + "”…");
        see((lines, problem) -> main.post(() -> {
            if (mine != flowGeneration) { thinking = false; return; }
            List<SeenText.Hit> h = problem == null ? SeenText.find(words, lines) : new ArrayList<>();
            Log.i(TAG, "text reader: " + (problem != null ? problem : lines.size() + " lines in " + Eyes.lastMs + " ms, picture " + Eyes.pictureMs + " ms, '" + Private.of(words) + "' -> " + (Private.open() ? h : h.size() + " places")));
            if (h.isEmpty()) { looked(no, problem != null ? problem : "I can't see “" + words + "” on the screen either. " + (furtherOn() ? "Say “look further down”, or “show numbers”" : "Try “show numbers”")); return; }         // [feature: further down]
            looked(null, null);
            List<Target> all = new ArrayList<>();
            for (SeenText.Hit x : h) all.add(new Target(null, new Rect(x.l, x.t, x.r, x.b), x.text));
            if (ok == null) foundLate();                 // [feature: learned words]
            if (all.size() > 1 && ok == null) { showChoices(all); return; }
            act(all.get(0), action);
            if (ok != null) ok.run();
        }));
    }

    /** Looks at the screen. Before Android 14, Talkpoint's own words get into the picture, so the panel goes out of the way first. [feature: text reader] */
    private void see(Eyes.Then then) { see(null, then); }                                                // [feature: look at the screen]
    private void see(Eyes.Small small, Eyes.Then then) {                                                 // [feature: look at the screen]
        Runnable look = () -> Eyes.look(this, overlay.wordsAt(), small, then);                           // [feature: look at the screen]
        if (island == null || Build.VERSION.SDK_INT >= 34) { look.run(); return; }
        overlay.hideWords();
        overlay.turn();
        main.postDelayed(look, 350);
    }

    private void looked(java.util.function.Consumer<String> no, String say) {
        thinking = false;
        overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
        if (say == null) return;
        if (no != null) no.accept(say); else overlay.say(say);
    }

    /** "What does this picture say?" [feature: text reader] */
    private void readPicture() {
        if (!Features.on(this, Features.EYES)) { overlay.say("The text reader is switched off. Say “turn on text reader”"); return; }
        if (!Eyes.possible()) { overlay.say("Reading pictures needs Android 11 or later"); return; }
        final int mine = flowGeneration;
        thinking = true;
        overlay.setEar(Overlay.Ear.WORKING);
        overlay.say("Reading the picture…");
        see((lines, problem) -> main.post(() -> {
            if (mine != flowGeneration) { thinking = false; return; }
            String s = problem == null ? SeenText.all(lines, 700) : "";
            Log.i(TAG, "text reader: " + (problem != null ? problem : lines.size() + " lines, " + s.length() + " letters in " + Eyes.lastMs + " ms, picture " + Eyes.pictureMs + " ms"));
            if (TestRun.active(this)) Log.i(TAG, "text reader read: " + s);
            looked(null, problem != null ? problem : s.isEmpty() ? "I can't see any words in it" : "It says: " + s);
            if (s.isEmpty()) return;
            // More than fits beside the ring at the top: on a card, where it can be copied.
            if (s.length() > 40) asker.confirm("It says", s, "Copy it", () -> {
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("From the picture", s));
                overlay.say("Copied");
            }, () -> {}, "OK");
            speak(s);
        }));
    }

    // [feature: look at the screen] ----------------------------------------------------------

    /** "Look at the screen", "scan the screen and tap play". Everything about it is in ScreenLook. [feature: look at the screen] */
    private final ScreenLook screenLook = new ScreenLook(this, new ScreenLook.Hands() {
        @Override public String front() { return TalkService.this.front(); }
        @Override public String appName(String pkg) {
            try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString(); } catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; }
        }
        @Override public void see(Eyes.Small small, Eyes.Then then) { TalkService.this.see(small, then); }
        @Override public List<Target> tappable() { lookingAgain = true; try { return TalkService.this.tappable(); } finally { lookingAgain = false; } }
        @Override public void numbers(List<Target> t) {
            if (numbers.on()) { numbers.soon(0); return; }
            if (!Features.on(TalkService.this, Features.NUMBERS)) { drawNumbers(t); return; }
            numbers.start();                       // so that they follow when the page moves, but only until one is said
            onlyForNow = true;
            main.postDelayed(enough, 60_000);
        }
        @Override public void choose(List<Target> t) { showChoices(t); }
        @Override public List<Target> shown() { return new ArrayList<>(shown); }
        @Override public void act(Target t, Action a) { TalkService.this.act(t, a); }
        @Override public void command(String said) {
            OneShot o = OneShot.parse(said, world);
            boolean was = inList;
            inList = o == null || o.kind != OneShot.Kind.STEPS;       // "again" does the whole thing again, not only its end
            try { handle(java.util.Collections.singletonList(said)); } finally { inList = was; }
        }
        @Override public int begin(String say) { thinking = true; flows++; overlay.setEar(Overlay.Ear.WORKING); overlay.say(say); return flowGeneration; }
        @Override public boolean still(int begun) { if (begun == flowGeneration) return true; thinking = false; return false; }
        @Override public void done(int begun) { if (begun == flowGeneration) flows--; looked(null, null); }
        @Override public void say(String s) { if (numbers.on() && overlay.mode == Overlay.Mode.NUMBERS) clearMarks(); overlay.turn(); overlay.say(s); }          // the panel needs room; the numbers come back
        @Override public void aloud(String s) { speak(s); }
        @Override public int room() { return island == null ? 60 : island.little() ? 90 : 260; }
    });
    private boolean lookingAgain;          // Android's list is wanted without what the last look added
    private boolean onlyForNow;            // number mode is on because of a look, and goes with the first number that's said
    private final Runnable enough = this::enoughNumbers;
    private void enoughNumbers() { main.removeCallbacks(enough); if (!onlyForNow) return; onlyForNow = false; numbers.stop("the look is over"); clearMarks(); }

    /**
     * For other parts: where the pictures on the screen are, from the top down and from left to right, for pages where Android lists none.
     * Call it on the main thread, which is also where the answer comes. It's empty when there are none or the screen may not be looked at. [feature: look at the screen]
     */
    void findPictures(java.util.function.Consumer<List<Rect>> then) { screenLook.pictures(then); }

    // [feature: select several] --------------------------------------------------------------

    /** "Select the latest 5 images", "two more", "forward them to Dad". Everything about it is in Picker. [feature: select several] */
    private final Picker picker = new Picker(this, main, new Picker.Host() {
        private int begun;
        @Override public Scene scene() { return actions.scene(); }
        @Override public boolean home(String app) { return actions.launcher(app); }
        @Override public void say(String words) { overlay.turn(); overlay.say(words); }
        @Override public void through(long ms, Runnable gesture) { TalkService.this.through(ms, gesture); }
        @Override public boolean press(AccessibilityNodeInfo n) { return TalkService.this.press(n); }
        @Override public boolean write(AccessibilityNodeInfo box, String text) { return setText(box, text); }
        @Override public boolean launch(String app, boolean fresh) { return startApp(app, fresh); }
        @Override public boolean chatOf(Contacts.Person p) {
            Intent i = new Intent(Intent.ACTION_VIEW).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (p.whatsappRow > 0) i.setDataAndType(android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Data.CONTENT_URI, p.whatsappRow), "vnd.android.cursor.item/vnd.com.whatsapp.profile");
            else i.setData(Uri.parse("whatsapp://send?phone=" + p.whatsapp));
            try { startActivity(i); return true; } catch (RuntimeException e) { return false; }
        }
        @Override public void pictures(java.util.function.Consumer<List<Rect>> then) { findPictures(then); }
        @Override public void ask(String title, String detail, String yes, Runnable go, Runnable no) { asker.confirm(title, detail, yes, go, no, "Not done"); }
        @Override public void busy(boolean on) {
            if (on) { clearMarks(); begun = flowGeneration; flows++; } else if (begun == flowGeneration) flows--;
            thinking = on;
            overlay.setEar(earNow());
        }
        @Override public void window(long ms) { if (byNameOnly()) windowUntil = Math.max(windowUntil, SystemClock.uptimeMillis() + ms); }
    });

    /** "Choose photo" may well be the name of a button on this page. Only the very same words count, a number or "latest" is never a button, and the box that says "Message" isn't one either. [feature: select several] */
    private boolean pressedByName(OneShot o, String said) {
        if (!o.app.equals("select") || !o.end.equals("here") && (!o.end.isEmpty() || o.n != 1) || !o.from.isEmpty()) return false;
        String all = Fuzzy.normalize(said), rest = all.replaceFirst("^(?:select|choose|pick|mark|tick)(?: out)?(?: the)? ", "");
        for (String x : new String[] {all, rest}) for (Target t : quickFind(x)) if (!t.node.isEditable() && Fuzzy.normalize(t.label).equals(x)) { act(t, Action.TAP); return true; }
        return false;
    }

    /** "Forward the last message to Dad" is about the chat that's open. Ultra mode has an older rule for sentences like that, and takes "the" for a name. [feature: select several] */
    private boolean picksThem(String said) {
        OneShot o = OneShot.parse(said, world);
        return o != null && o.kind == OneShot.Kind.PICK && (o.from.isEmpty() || o.n != 1);
    }

    /** Something was said while things are being selected, or who gets them after "Who should get them?". True when that's what it was about. [feature: select several] */
    private boolean pickSaid(List<String> heard) {
        if (asker.open() || pending != null) return false;
        String said = heard.get(0), t = Fuzzy.normalize(said);
        boolean stop = OneShot.STOP.matcher(t).matches() || t.matches("(?:no ?one|nobody|never ?mind|forget it|leave it|don't send|do not send)(?: it| them)?");
        if (picker.busy()) {
            if (isShutdown(clean(said))) return false;
            // A list, a recording or ultra mode that it's a part of ends as well.
            if (stop) { dropFlows(); thinking = false; overlay.setEar(earNow()); overlay.say("Stopped"); } else if (mine(said)) overlay.say("Still selecting. Say “stop” to end it"); else overlay.hideWords();
            return true;
        }
        if (!picker.asksWho()) return false;
        if (stop) { picker.stop(); overlay.say("Not sent"); return true; }
        // A name, and not a command or a sentence that somebody in the room has said.
        if (t.split(" ").length > 6 || isCommand(clean(said)) || OneShot.everyday(said) || OneShot.parse(said, world) != null) return false;
        picker.who(said);
        return true;
    }

    /** One action goes the way the same words from the person would; several become a plan. [feature: Needle] */
    private void doCalls(List<NeedleCalls.Call> calls, String said) {
        if (calls.size() == 1) {
            NeedleCalls.Call c = calls.get(0);
            Map<String, Object> a = new HashMap<>();
            if (c.name.equals("message")) { a.put("contact", c.get("name")); a.put("message", c.get("text")); doAction(new Brain.Call("send_whatsapp", a), true); return; }
            if (c.name.equals("call") && !c.get("with").equals("video")) { a.put("contact", c.get("name")); a.put("app", c.get("with").equals("whatsapp") ? "whatsapp" : "phone"); doAction(new Brain.Call("call_contact", a), true); return; }
            if (c.name.equals("read_picture")) { readPicture(); return; }
            if (c.name.equals("open_app")) { a.put("app", c.get("app")); doAction(new Brain.Call("open_app", a), true); return; }
            String s = NeedleCalls.sentence(c);
            if (s.isEmpty()) { aiMissed(said); return; }
            fromAi = true;
            try { handle(java.util.Collections.singletonList(s)); } finally { fromAi = false; }
            return;
        }
        Script p = NeedleCalls.script(calls);
        String wrong = p.steps.isEmpty() ? p.no : p.wrong(said);
        if (wrong != null) { Log.i(TAG, "AI plan rejected: " + Private.of(wrong)); aiMissed(said); return; }
        if (!Features.on(this, Features.ULTRA)) { overlay.say("That's more than one thing. Turn on task mode in Controls, or say them one by one"); return; }
        ultra.carryOut(said, p, "Talkpoint's own AI");
    }

    private boolean askBrain(final String said) {
        if (inSteps || fromAi || !Features.on(this, Features.AI)) return false;
        if (usesNeedle()) return askNeedle(said);
        if (brain == null) {
            if (bestModel(this) == null) return false;
            if (lowMemory()) { miss(said, "The phone is short of memory, so the AI can't wake up. Say it another way"); return true; }
            brainWaiting = said;
            overlay.setEar(Overlay.Ear.WORKING);
            overlay.say("Waking the AI for “" + said + "”…");
            Log.i(TAG, "route=ai, waking it");
            loadBrainSoon();
            return true;
        }
        main.removeCallbacks(aiIdle);
        main.postDelayed(aiIdle, AI_IDLE_MS);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putLong(PREF_AI_USED, System.currentTimeMillis()).apply();
        final Brain b = brain;
        final int mine = flowGeneration;
        overlay.setEar(Overlay.Ear.WORKING);
        overlay.say("Thinking about “" + said + "”…");
        thinking = true;
        brainHandler.post(() -> {
            long t0 = SystemClock.uptimeMillis();
            Brain.Call call = null;
            String err = null;
            try { call = b.ask(said); }
            catch (Throwable e) { err = e.toString(); }
            try { b.warmUp(); } catch (Throwable ignored) {}   // ready for next time, off the clock
            final Brain.Call c = call;
            final String error = err;
            final long ms = SystemClock.uptimeMillis() - t0;
            main.post(() -> {
                Log.i(TAG, "AI " + ms + " ms for '" + Private.of(said) + "' -> "
                        + (c != null ? c.name + " " + Private.of(c.args) : "no action (" + (error != null ? error : Private.of(b.lastText)) + ")"));
                overlay.setEar(sleeping ? Overlay.Ear.SLEEPING : Overlay.Ear.LISTENING);
                thinking = false;
                Speed.Run r = aiRun;
                aiRun = null;
                if (mine != flowGeneration) { Log.i(TAG, "AI answer dropped: cancelled meanwhile"); return; }
                String why = ms > b.limit() + 1000 ? "too slow (" + ms + " ms)" : c == null ? "no action" : unsupported(c, said);
                if (why != null) {
                    Log.i(TAG, "AI answer rejected: " + Private.of(why));
                    aiMissed(said);
                    return;
                }
                long t1 = SystemClock.uptimeMillis();
                learner.solved(said);                    // [feature: learned words]
                try { doAction(c, true); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
                if (r != null) { r.route = "ai"; r.ai = ms; r.carriedOut = SystemClock.uptimeMillis() - t1; timed(r); }
                if (pending == null && !asker.open()) Buzz.done(this);
            });
        });
        return true;
    }

    // Everyday requests understood by plain rules: instant and exact, no AI needed.

    private static final Pattern TORCH = Pattern.compile("\\b(torch|flash ?light|flash)\\b");
    private static final Pattern SETTING = Pattern.compile(
            "\\b(wi ?fi|bluetooth|mobile data|airplane mode|flight mode|brightness|sound settings|battery|location|gps)\\b");
    private static final Pattern TIMER = Pattern.compile("\\btimer\\b.*?\\b(\\d+|[a-z]+) (minutes?|mins?|hours?|seconds?)\\b"
            + "|\\b(\\d+|[a-z]+) (minutes?|mins?|hours?|seconds?) timer\\b");
    private static final Pattern MESSAGE = Pattern.compile(
            "^(?:send |write )?(?:a |an )?(?:whatsapp )?(?:message|text|msg|whatsapp)(?: to)? (.+?)(?: on whatsapp)?"
            + "(?:(?: saying| that says| that| say)[ ,]+(.+))?$");
    /** "Open Dad's chat", "chat with Kavya". */
    private static final Pattern CHAT = Pattern.compile("^(?:open |show |go to )?(?:my |the )?(?:whatsapp )?chat (?:with|of) (.+?)(?: on whatsapp)?$"
            + "|^(?:open|show|go to) (.+?)(?:'s)? (?:whatsapp )?chat$");
    /** Words that make a sentence a request. Without one, it is just people talking. */
    private static final Pattern REQUEST = Pattern.compile("\\b(open|launch|start|fire up|use|switch|turn|call|ring|dial|phone|"
            + "message|msg|text|send|write|tell|ping|whatsapp|set|alarm|timer|countdown|wake|torch|flashlight|flash|light|wi ?fi|"
            + "bluetooth|mobile data|brightness|volume|silent|battery|location|gps|flight mode|airplane|aeroplane|tap|click|press|"
            + "scroll|type|search|go to|go back|take me|get me|bring up|pull up|show|kholo|karo|chalu|band|lagao)\\b"
            // [feature: Needle] What the small AI can do and the first one couldn't.
            + "|\\b(find|grab|forward|share|look up|note down|save|play|photo|picture|selfie|(?:last|latest|newest) (?:message|text|post)|read (?:me|out|the)|let \\w+ know|pass (?:it|that|this|them))\\b"
            // Ways to ask for a message, a note or a reply. On 4,000 pieces of lectures these let through two more.
            + "|\\b(?:last|latest|newest|recent|new) (?:announcement|update|msg|thing|one|note from)\\b|\\bwhatever\\b.* (?:sent|posted|said|wrote)\\b|\\bwhatever's (?:new|newest|latest)\\b|\\b(?:sent|say|said|wrote|posted) (?:last|just now|most recently)\\b"
            + "|\\bwhat (?:did|has|have|is|are) (?!we\\b|you\\b|this\\b|it\\b|that\\b|the\\b)(?:\\w+ ){1,5}(?:say|said|saying|send|sent|write|wrote|written|text|texted)\\b|\\bwhat did (?:sir|\\w+ sir|ma'am) say\\b"
            + "|\\b(?:has|have|did|if) (?!we\\b|you\\b|this\\b|it\\b|that\\b|the\\b)(?:\\w+ ){1,3}(?:has )?(?:texted|text|replied|reply|messaged)\\b|\\b(?:in|to|into|under) (?:my )?notes\\b"
            + "|\\b(?:make|take|add|new) (?:a )?note\\b|\\bnote (?:this|it) down\\b|\\bjot (?:this |it )?down\\b|\\b(?:reply|respond) (?:to )?\\w+|\\bask (?!yourself|the|a|for|me|why|what|how|if|that|this|them|us|you|questions?\\b)\\w+ "
            + "|\\blet (?:my )?(?!us\\b|me\\b|you\\b)(?:\\w+ ){1,4}know\\b|\\bmake sure (?:my )?(?:\\w+ ){1,4}knows\\b|\\b(?:catch|fill|brief|update|bring) me (?:up|in|on)\\b|\\bup to speed\\b|\\bwhat's (?:new|happening) in\\b"
            + "|\\b(?:what|read|tell me)\\b.*\\b(?:picture|photo|image|screenshot|poster|meme|notice|caption)\\b"          // [feature: text reader]
            + "|\\bhunt (?:for|down)\\b|\\bdig up\\b|\\b(?:shoot|drop|hand|relay|buzz) (?:it|that|(?:my )?\\w+ (?:a|that)) |\\b\\w+ settings\\b");
/** An opening word near the start ("could you fire up X"), or the Hindi way round ("X kholo"). */
    private static final String OPENING = " ((please|can|could|would|will|you|hey|ok|okay|i|really|want|need|to|just|now|let's|lets|quickly) )*"
            + "(open|launch|start|fire up|use|go to|take me|get me|bring up|pull up|show|switch to|run|play|check|order|the|my) .*"
            + "|.* (kholo|open karo|chalu karo|kholna|open) ";
    private static final String STEP = "(?i)(open|launch|start|tap|click|press|select|choose|scroll|swipe|type|write|go|search|turn|switch|show|hide|take|volume|long press|double tap)\\b.+";
    private static final Pattern HINDI_OPEN = Pattern.compile("^(.+?) (?:app )?(?:kholo|khol do|kholna|open karo|open kar do|open karna|chalu karo|start karo)$");
    private static final Pattern HINDI_CALL = Pattern.compile("^(.+?) ko ((?:whatsapp |video )?)(?:call|phone|fone) (?:karo|kar do|lagao|laga do|karna)$");
    private static final Pattern HINDI_MESSAGE = Pattern.compile("^(.+?) ko (?:whatsapp )?(?:message|msg|whatsapp) (?:karo|kar do|bhejo|bhej do|karna)$");
    private static final Pattern CALL = Pattern.compile("^(video )?(?:call|ring|phone) (.+?)( on whatsapp)?$");

    /** Handles the common requests with rules. Returns false if this isn't one of them. */
    private boolean everydayRequest(String said) {
        final String raw = OneShot.upBy(said);
        String t = Fuzzy.normalize(raw).replaceAll("^(please |can you |could you |would you |i want to |i'd like to |ok |okay )+", "")
                .replaceAll("( please| for me| right now| now)+$", "").trim()
                .replaceFirst("^(open|go to) whatsapp (and|then) ", "")
                .replaceFirst("^give (?:my )?(.+?) an? (?:phone )?(?:call|ring)(?: on (?:the |his |her )?phone)?$", "call $1");
        Matcher m;
        Map<String, Object> a = new HashMap<>();
        // A message can mention anything ("message dad my battery is low"), so check for one first.
        boolean toPerson = MESSAGE.matcher(t).matches() || CHAT.matcher(t).matches();
        if (!toPerson && TORCH.matcher(t).find() && t.matches(".*\\b(on|off|turn|switch|light|use|chalu|jalao|band|bandh|bujhao)\\b.*")) {
            a.put("setting", t.matches(".*\\b(off|stop|out|band|bandh|bujhao)\\b.*") ? "flashlight off" : "flashlight on");
            return rule("phone_setting", a, raw);
        }
        if (!toPerson && (m = SETTING.matcher(t)).find()) {
            String k = m.group(1).replace(" ", "");
            String setting = k.startsWith("wi") ? "wifi" : k.equals("flightmode") ? "airplane mode" : k.equals("gps") ? "location"
                    : k.equals("soundsettings") ? "sound" : k.equals("mobiledata") ? "mobile data" : k.equals("airplanemode") ? "airplane mode" : k;
            a.put("setting", setting);
            return rule("phone_setting", a, raw);
        }
        if (!toPerson && (m = TIMER.matcher(t)).find()) {
            String n = m.group(1) != null ? m.group(1) : m.group(3);
            String unit = m.group(2) != null ? m.group(2) : m.group(4);
            int v = Fuzzy.number(n);
            if (v > 0) {
                a.put("minutes", unit.startsWith("h") ? v * 60 : unit.startsWith("s") ? Math.max(1, v / 60) : v);
                return rule("set_timer", a, raw);
            }
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (!toPerson && t.matches(".*\\b(alarm|wake me)\\b.*") && (m = Pattern.compile("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(a\\.? ?m\\.?|p\\.? ?m\\.?)?").matcher(OneShot.clockWords(lower))).find()) {
            int h = Integer.parseInt(m.group(1));
            int min = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
            String ap = m.group(3) == null ? "" : m.group(3).replaceAll("[^ap]", "");
            if (ap.equals("p") && h < 12) h += 12;
            if (ap.equals("a") && h == 12) h = 0;
            a.put("hour", h);
            a.put("minute", min);
            return rule("set_alarm", a, raw);
        }
        if ((m = HINDI_CALL.matcher(t)).matches()) {
            a.put("contact", m.group(1));
            a.put("app", m.group(2).startsWith("whatsapp") || m.group(2).startsWith("video") ? "whatsapp" : "phone");
            return rule("call_contact", a, raw);
        }
        if ((m = HINDI_MESSAGE.matcher(t)).matches()) {
            a.put("contact", m.group(1));
            a.put("message", "");
            return rule("send_whatsapp", a, raw);
        }
        if ((m = CALL.matcher(t)).matches() && !m.group(2).matches("(it|that|this|me|him|her|them|back|you|us|off|for)( .*)?") && !t.matches("call (it|that|this)")
                && !m.group(2).matches(".*\\b(settings?|app|number|log|history)\\b.*")) {
            a.put("contact", m.group(2));
            a.put("app", m.group(1) != null || m.group(3) != null ? "whatsapp" : "phone");
            return rule("call_contact", a, raw);
        }
        if ((m = CHAT.matcher(t)).matches()) {
            a.put("contact", m.group(1) != null ? m.group(1) : m.group(2));
            a.put("message", "");
            return rule("send_whatsapp", a, raw);
        }
        if ((m = MESSAGE.matcher(t)).matches()) {
            String who = m.group(1);
            // Keep the user's own capitals and punctuation for the message text.
            String msg = m.group(2) == null ? "" : m.group(2);
            // "Message dad I'm late": the name ends where a contact's name ends.
            String[] w = who.split(" ");
            if (msg.isEmpty() && w.length > 1 && Contacts.ready() && Contacts.find(who).score < 0.9) {
                for (int k = Math.min(3, w.length - 1); k >= 1; k--) {
                    String name = String.join(" ", java.util.Arrays.copyOf(w, k));
                    if (Contacts.find(name).score < 0.9) continue;
                    String[] r = raw.trim().replaceAll("(?i)[ ,]+on whatsapp[.!]?$", "").split("\\s+");
                    int tail = w.length - k;
                    a.put("contact", name);
                    a.put("message", String.join(" ", java.util.Arrays.copyOfRange(r, Math.max(0, r.length - tail), r.length)));
                    return rule("send_whatsapp", a, raw);
                }
            }
            a.put("contact", who);
            if (!msg.isEmpty()) {
                Matcher r = Pattern.compile("(?i)(?:saying|that says|that|say)[ ,:]+(.+)$").matcher(raw.trim());
                if (r.find()) msg = r.group(1);
            }
            a.put("message", msg);
            return rule("send_whatsapp", a, raw);
        }
        if ((m = HINDI_OPEN.matcher(t)).matches()
                && !m.group(1).matches(".*\\b(torch|flash|flashlight|light|wi ?fi|bluetooth|data|hotspot|location|gps|alarm|timer|mode)\\b.*")) { a.put("app", m.group(1)); return rule("open_app", a, raw); }
        if (t.matches(".*\\b(open|launch|start|show|need|want|go to|use|bring up|take me (?:in)?to|get me (?:in)?to|run|play)\\b.*")) {
            if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
            String best = null;
            for (String label : apps.keySet()) {
                String l = Fuzzy.normalize(label);
                if (l.length() < 3) continue;
                // At the end only: "I need the calculator" is a request, "the camera I want is…" isn't.
                if ((" " + t).replaceAll(" app$", "").endsWith(" " + l) && (best == null || l.length() > best.length())) best = label;
            }
            if (best != null) { a.put("app", best); return rule("open_app", a, raw); }
        }
        return false;
    }

    private boolean rule(String name, Map<String, Object> args, String raw) {
        Brain.Call c = new Brain.Call(name, args);
        Log.i(TAG, "rule '" + Private.of(raw) + "' -> " + name + " " + Private.of(args));
        doAction(c, false);
        return true;
    }

    /**
     * Checks an action the AI proposed against what was actually said. A small model sometimes
     * picks the wrong action or invents a message; anything that doesn't come from the user's
     * own words is refused. Returns the reason to refuse, or null if it's fine.
     */
    private String unsupported(Brain.Call c, String said) {
        String s = " " + Fuzzy.normalize(said) + " ";
        switch (c.name) {
            case "open_app":
                if (!s.matches(OPENING)) return "no opening words";
                return mostlySaid(arg(c, "app"), s) ? null : "app not in what was said";
            case "send_whatsapp":
                if (!s.contains("whatsapp") && !s.matches(".* (message|text|msg|send|write|tell|ping) .*")) return "no messaging words";
                if (!mostlySaid(arg(c, "contact"), s)) return "contact not in what was said";
                return arg(c, "message").isEmpty() || mostlySaid(arg(c, "message"), s) ? null : "message not in what was said";
            case "call_contact":
                if (!s.matches(".* (call|ring|phone|dial) .*")) return "no calling words";
                return mostlySaid(arg(c, "contact"), s) ? null : "contact not in what was said";
            case "phone_setting": {
                String set = arg(c, "setting").toLowerCase(Locale.ROOT);
                String key = set.startsWith("flashlight") ? "(torch|flash\\w*|\\w*light)" : set.equals("wifi") ? "(wifi|wi fi|internet)"
                        : set.equals("mobile data") ? "(data|internet)" : set.equals("airplane mode") ? "(airplane|flight|aeroplane)"
                        : set.equals("brightness") ? "(bright\\w*|dim|dark)" : set.equals("sound") ? "(sound|volume|ringtone|silent|vibrate)"
                        : set.equals("battery") ? "(battery|power saver|power saving)" : set.equals("location") ? "(location|gps)"
                        : "(" + Pattern.quote(set) + ")";
                return s.matches(".*\\b" + key + "\\b.*") ? null : "setting not in what was said";
            }
            case "set_alarm": return s.matches(".* (alarm|wake) .*") && s.matches(".*\\d.*") ? null : "no alarm and time";
            case "set_timer": return s.matches(".* (timer|countdown) .*") && s.matches(".*(\\d| one | two | three | four | five | ten | twenty ).*") ? null : "no timer and length";
            case "do_steps": {
                for (String st : arg(c, "steps").split("(?i)\\s*(?:,|;|\\band then\\b|\\bthen\\b)\\s*")) {
                    if (!st.trim().isEmpty() && !st.trim().matches(STEP)) return "step '" + st + "' isn't a command";
                    if (!st.trim().isEmpty() && !mostlySaid(st, s)) return "step '" + st + "' not in what was said";
                }
                return null;
            }
            default: return "unknown action";
        }
    }

    /** True if most of the words in value appear (roughly) in what was said. */
    private static boolean mostlySaid(String value, String said) {
        String[] words = Fuzzy.normalize(value).split(" ");
        int total = 0, found = 0;
        for (String w : words) {
            if (w.isEmpty() || w.matches("(the|a|an|to|on|of|and|app|please)")) continue;
            total++;
            if (said.contains(" " + w + " ")) { found++; continue; }
            for (String h : said.trim().split(" ")) if (Fuzzy.score(w, h) >= 0.85) { found++; break; }
        }
        return total > 0 && found * 10 >= total * 7;
    }

    private static String arg(Brain.Call c, String key) {
        Object v = c.args.get(key);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static int intArg(Brain.Call c, String key, int fallback) {
        String v = arg(c, key);
        try { return (int) Math.round(Double.parseDouble(v)); } catch (NumberFormatException e) { return fallback; }
    }

    /**
     * For groups, which aren't in the contacts: WhatsApp's own search, with the message written but
     * never sent. Only when the person asked for that. done is shown at the end, with %s for the name.
     */
    private void searchChat(String who, String msg, String done) {
        if (!launchFresh("com.whatsapp", true)) return;
        final String name = who.trim().replaceFirst("(?i)^(?:the |my )", "").replaceFirst("(?i)^group (?=.)| group$", "");
        later(1500, () -> {
            step("type " + name);
            later(1800, () -> {
                if (tapChatRow(name)) afterChatOpens(5, name, msg, done);
                else { Log.i(TAG, "no chat called " + Private.of(name)); overlay.say("No chat called “" + name + "”"); }
            });
        });
    }

    /** Waits for the chat to be on screen, then writes the message if it isn't there yet. */
    private void afterChatOpens(int tries, String name, String msg, String done) {
        later(700, () -> {
            final boolean[] open = {false};
            walk((n, b) -> {
                String id = n.getViewIdResourceName();
                if (id != null && id.equals("com.whatsapp:id/entry")) open[0] = true;
            });
            if (open[0]) {
                Log.i(TAG, "chat open: " + Private.of(name));
                if (!msg.isEmpty()) step("type " + msg);
                overlay.say(done.replace("%s", name));
            } else if (tries > 1) afterChatOpens(tries - 1, name, msg, done);
            else {
                Log.i(TAG, "chat did not open: " + Private.of(name));
                overlay.say(msg.isEmpty() ? "Couldn't open that chat. Say “tap” and the name"
                        : "Couldn't open that chat, so nothing was written");
            }
        });
    }

    /** Taps the first matching chat in WhatsApp's search results. */
    private boolean tapChatRow(String name) {
        final Target[] best = {null};
        walk((n, b) -> {
            String id = n.getViewIdResourceName();
            if (id == null || !id.matches("com\\.whatsapp:id/.*(contact_name|row_name|contactpicker_row_name)")) return;
            Target t = new Target(n, new Rect(b), ownLabel(n));
            t.score = Math.max(Fuzzy.score(name, t.label), bySound(name, t.label));
            // "and" is inside "Artistic and…", but that isn't the chat's name.
            if (Fuzzy.normalize(name).length() * 5 < Fuzzy.normalize(t.label).length() * 2) return;
            if (t.score >= 0.75 && (best[0] == null || t.score > best[0].score + 0.05)) best[0] = t;
        });
        if (best[0] == null) return false;
        act(best[0], Action.TAP);
        return true;
    }

    // ---------------------------------------------------------------- one sentence, all the steps

    static final String PREF_AUTO_SEND = "send_without_asking";
    private static final String PREF_SHORTCUTS = "spoken_shortcuts";
    private static final int COUNTDOWN = 4;       // seconds to say "stop" before a message or call goes

    private int flows;                 // things still in progress, so the next step of a list waits
    private boolean inList;            // running a list of steps: no lists inside lists
    String lastDone;           // for "do that again"
    private int flowGeneration;        // goes up when the person cancels what's under way

    /** "cancel" in the middle of opening, searching or a list of steps. */
    private boolean cancelFlow(String said) {
        if (flows <= 0 && !listRunning && brainWaiting == null || pending != null || asker.open() || !Fuzzy.normalize(said).matches("(no )?(cancel|stop|never mind|wait|ruko|leave it)( it| that)?")) return false;
        ultra.stop("cancelled");                    // [feature: ultra mode]
        flowGeneration++;
        listGeneration++;
        flows = 0;
        brainWaiting = null;
        listRunning = false;
        Log.i(TAG, "cancelled what was under way");
        overlay.say("Stopped");
        return true;
    }

    private final RemoteControl remote = new RemoteControl(this);                                        // [feature: tv and fan remote]

    /** An answer while the right remote is being looked for: "yes", "no", "again", "stop". [feature: tv and fan remote] */
    private boolean remoteSaid(List<String> heard) {
        if (!remote.pairing() || asker.open() || pending != null || isShutdown(clean(heard.get(0)))) return false;
        return remote.heard(heard, isCommand(clean(heard.get(0))) || OneShot.parse(heard.get(0), world) != null);
    }

    /** From the Controls screen: "tv" or "fan". False when Talkpoint is off. [feature: tv and fan remote] */
    static boolean pair(String kind) { final TalkService t = self; if (t != null) t.main.post(() -> t.remote.pair(kind, "")); return t != null; }

    private final OneShot.World world = new OneShot.World() {
        @Override public double person(String name) { return Contacts.ready() ? Contacts.find(name).score : 0; }
        @Override public String app(String name) {
            if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
            String n = Fuzzy.normalize(name);
            for (String l : apps.keySet()) if (Fuzzy.normalize(l).equals(n)) return l;
            if (n.length() >= 5) for (String l : apps.keySet()) if (Fuzzy.ratio(Fuzzy.normalize(l), n) >= 0.87) return l;
            return null;
        }
        @Override public boolean command(String s) { return isCommand(clean(s)) || writer.command(s); }
        @Override public List<String> shortcut(String s) {
            if (inList) return null;
            String v = shortcuts().getString(s, null);
            return v == null ? null : java.util.Arrays.asList(v.split("\n"));
        }
        // [feature: record action]
        @Override public boolean recording() { return actions.recording(); }
        @Override public boolean called() { return byName; }
        @Override public boolean picks() { return Features.on(TalkService.this, Features.PICK); }       // [feature: select several]
        @Override public boolean picked() { return picks() && picker.anything(); }                      // [feature: select several]
        @Override public boolean infrared() { return Features.on(TalkService.this, Features.REMOTE) && RemoteControl.there(TalkService.this); }       // [feature: tv and fan remote]
        @Override public String remotes() { return remote.paired(); }                                   // [feature: tv and fan remote]
        @Override public String recorded(String name, boolean sure) {
            if (inList || !Features.on(TalkService.this, Features.RECORD)) return null;
            List<String> all = RecordMode.names(TalkService.this);
            return name == null ? all.isEmpty() ? null : all.get(0) : Recording.which(name, all, sure);
        }
    };

    // [feature: learned words] ---------------------------------------------------------------

    private final WordLearner learner = new WordLearner(world, new LearnedWords(this));
    private boolean nothingFits;           // no rule fitted the sentence being handled
    private boolean asMeant;               // something learned is being carried out
    private boolean thoughtBefore;         // the AI was still busy with the sentence before this one
    private String tookItFor;              // what this sentence was taken for
    private String lateSaid;               // what the text reader is looking for
    private WordLearner.Guess askedAs;         // "Did you mean “open youtube”?"

    /** Only commands said out in the open: not a list of steps, a password, typing mode, a payment app, or what the AI made of something. */
    private boolean learns() {
        if (fromAi) return false;
        return Features.on(this, Features.LEARN) && !asMeant && !inSteps && !inList && !sleeping && !inPassword && !writer.typing() && !testing() && Guard.app(front()) == null;
    }

    /** Nothing fits this sentence. Earlier corrections may say what was meant: then that's carried out, or asked about, and it's true. */
    private boolean elseMeant(String said) {
        nothingFits = true;
        if (!learns()) return false;
        learner.missed(said, SystemClock.uptimeMillis());
        final WordLearner.Guess g = learner.guess(said, this::fitsNow);
        if (g == null) return false;
        if (waitsForUnlock(g.sentence)) return true;
        Log.i(TAG, "a learned word fits" + (g.ask ? ", asking first" : "") + ", used " + g.word.used + " times");
        if (!g.ask) { takeAs(g); return true; }
        final long at = SystemClock.uptimeMillis();
        askedAs = g;
        asker.confirm("Did you mean “" + g.sentence + "”?", "Heard “" + said + "”", "Yes", () -> { askedAs = null; learner.yes(g); takeAs(g); }, () -> {
            askedAs = null;
            // Only "no" counts, said or tapped. Not answering, or asking for something else, says nothing about these words.
            if (SystemClock.uptimeMillis() - at > 14_500 || run != null && !WordLearner.isNo(lastHeard)) return;
            nothingFits = true;
            learner.no(g);
            learner.missed(said, SystemClock.uptimeMillis());          // and now they'll say what they did mean
        }, "Not done. Say it another way");
        return true;
    }

    /** Carries out what was meant, and shows what it was taken for. */
    private void takeAs(WordLearner.Guess g) {
        overlay.hear(q(g.sentence), false, true);
        asMeant = true;
        nothingFits = missedNow = false;
        try { handle(java.util.Collections.singletonList(g.sentence)); } finally { asMeant = false; }
        tookItFor = g.sentence;
        if (!missedNow && (!nothingFits || thinking)) learner.used(g, SystemClock.uptimeMillis());        // thinking: the text reader is looking for it
    }

    /** This sentence was dealt with. If it was carried out, it may correct one from a moment ago. */
    private void learnFrom(List<String> heard) {
        if (!learner.waiting() || nothingFits || missedNow || tookItFor != null || (thinking || brainWaiting != null) && !thoughtBefore || pending != null || asker.open() || !learns()) return;
        String said = heard.contains(lastDone) ? lastDone : heard.get(0);         // the recognizer's second guess, when that was the command
        if (learner.done(said, SystemClock.uptimeMillis()) != null) Log.i(TAG, "learned from a correction, " + LearnedWords.list(this).size() + " learned words now");
    }

    /** The text reader found what was to be tapped, so that sentence was heard rightly. It may correct one before it. */
    private void foundLate() {
        String said = lateSaid;
        lateSaid = null;
        if (said == null || !learns()) return;
        learner.solved(said);
        learner.done(said, SystemClock.uptimeMillis());
    }

    /** A rule understands this, and what it's about is there: the app, or something with that name on the screen. [feature: learned words] */
    private boolean fitsNow(String said) {
        if (OneShot.parse(said, world) != null || OneShot.everyday(said)) return true;
        String t = clean(said);
        Matcher m = OPEN.matcher(t);
        if (m.matches()) {
            if (world.app(m.group(2)) != null || m.group(2).matches("calendar|gallery|photos|music|e?mail|maps|browser|internet|calculator|contacts")) return true;
            for (String l : apps.keySet()) if (Fuzzy.score(m.group(2), l) >= 0.72) return true;
            return false;
        }
        m = TAP_NAME.matcher(t);
        if (m.matches() && quickScore(m.group(2)) >= 0.8) return true;
        if (m.matches() && Features.on(this, Features.EYES) && Features.on(this, Features.AI) && Eyes.possible() && usesNeedle() && Needle.knowsEyes(this)) return true;      // the text reader may find it
        if (m.matches()) return false;
        return isCommand(t) || SCROLL_END.matcher(t).matches();
    }

    private static final Pattern LEARNED_LIST = Pattern.compile("(?:open |show |show me |go to |what are )?(?:my |the |your )?(?:learned|learnt) words(?: screen| page| list)?");
    private static final Pattern LEARNED_ALL = Pattern.compile("(?:forget|delete|remove|clear|erase) (?:all |all of |every one of )?(?:(?:my |the |your )?(?:learned|learnt) words|(?:what|everything|all|all that|everything that) you(?:'ve| have)? learn(?:ed|t)(?: from me)?)");

    /** About what was learned: the list, forgetting all of it, a command said again instead of "yes", and "no" right after it was used. */
    private boolean learnedSaid(String said) {
        if (asMeant || !Features.on(this, Features.LEARN) || writer.typing() || inPassword) return false;
        if (asker.open()) {
            final WordLearner.Guess g = askedAs;
            if (g == null || !WordLearner.again(said, g)) return false;
            askedAs = null;
            asker.close();
            learner.yes(g);
            takeAs(g);
            return true;
        }
        if (pending != null) return false;
        if (learner.tookBack(said, SystemClock.uptimeMillis())) { nothingFits = true; overlay.say("Forgotten. Say it another way"); return true; }
        String t = Fuzzy.normalize(said);
        if (LEARNED_LIST.matcher(t).matches()) {
            startActivity(new Intent(this, NamesActivity.class).putExtra("at", "words").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            overlay.say("Learned words");
            return true;
        }
        if (!LEARNED_ALL.matcher(t).matches()) return false;
        final int n = LearnedWords.list(this).size();
        if (n == 0) { overlay.say("There are no learned words yet"); return true; }
        asker.confirm("Forget all learned words?", (n == 1 ? "1 word" : n + " words") + ". Names you taught me stay", "Forget", () -> {
            final LearnedWords all = new LearnedWords(this);
            final Map<String, String> was = all.all();
            LearnedWords.clear(this);
            undoWith("forgetting the learned words", () -> { for (Map.Entry<String, String> e : was.entrySet()) all.put(e.getKey(), e.getValue()); });
            overlay.say("Forgotten. Say “undo” to get them back");
        }, null, "Nothing forgotten");
        return true;
    }

    private boolean waitedForContacts;

    /** Just after starting, names aren't loaded yet. A request with a name in it waits for them, instead of guessing. */
    private boolean waitForContacts(List<String> said) {
        if (Contacts.ready() || waitedForContacts || !Contacts.allowed(this)) return false;
        if (!Fuzzy.normalize(said.get(0)).matches(".*\\b(text|message|msg|sms|whatsapp|tell|call|ring|dial|chat|say|ko|send)\\b.*")) return false;
        overlay.say("Loading your contacts…");
        voiceHandler.post(() -> { if (!Contacts.ready()) Contacts.load(this); });
        when(Contacts::ready, 6000, () -> handle(said), () -> { waitedForContacts = true; handle(said); });
        return true;
    }

    /** Follow-ups ("scroll down… again… tap that") don't need "Talkpoint" each time. */
    void keepWindow() { if (byNameOnly() || media != null && media.nameOnly()) windowUntil = Math.max(windowUntil, SystemClock.uptimeMillis() + WINDOW_MS); }

    private SharedPreferences shortcuts() { return getSharedPreferences(PREF_SHORTCUTS, MODE_PRIVATE); }

    /** Runs a one-sentence request if this is one. */
    private boolean oneShot(String said) {
        OneShot o = OneShot.parse(said, world);
        if (run != null) run.understood = OneShot.tookNanos / 1e6;
        if (o == null) return false;
        if (inList && (o.kind == OneShot.Kind.STEPS || o.kind == OneShot.Kind.TEACH || o.kind == OneShot.Kind.AGAIN)) return false;
        Log.i(TAG, "one-shot " + (Private.open() ? o : o.kind) + " route=rule");
        keepWindow();
        if (o.kind == OneShot.Kind.NOTHING) { notThat(); return true; }
        actions.sentence();                          // [feature: record action] it's one step, whatever it takes
        final Rect zoomAt = o.kind == OneShot.Kind.ZOOM ? zoomPlace(o.text) : null;              // [feature: zoom] while the numbers are still there
        clearMarks();
        if (off(Features.of(o.kind)) || o.kind == OneShot.Kind.STEPS && world.shortcut(Fuzzy.normalize(said)) == null && off(Features.JOINED)) return true;
        follow.did(o, SystemClock.elapsedRealtime());
        if (o.kind != OneShot.Kind.AGAIN && o.kind != OneShot.Kind.UNDO && o.kind != OneShot.Kind.HISTORY && o.kind != OneShot.Kind.WRONG && o.kind != OneShot.Kind.CONTROLS) {
            lastDone = said;
            lastMeant = Say.what(o);
            remember(said);
            switch (o.kind) {
                case SEARCH: case PLAY: case NAVIGATE: case NEARBY: case RIDE: case SITE: case CHAT: undoScreen("opening that"); break;
                default:
            }
        }
        if (testing()) {
            switch (o.kind) {
                case MESSAGE: case SMS: case CHAT: case CALL: case REMIND: case TYPE_SEND: case SWITCH: case PHOTO:
                case CLASS: case LATER: case LAST_MESSAGE: case BRIGHTNESS:
                case CLOSE_APPS: case CLEAR_NOTIFICATIONS: {
                    Contacts.Found f = o.who.isEmpty() ? null : Contacts.find(o.who);
                    Log.i(TAG, "DRY " + o + (f == null ? "" : " contact=" + (f.person != null ? "found" : !f.several.isEmpty() ? "several" : "none")));
                    return true;
                }
                default:
            }
        }
        switch (o.kind) {
            case MESSAGE: case CHAT: person(o.who, "message", p -> messagePerson(p, o.who, o.text)); break;
            case SMS: person(o.who, "text", p -> smsPerson(p, o.who, o.text)); break;
            case CALL: startCall(o.who, o.app); break;
            case SEARCH:
                // In WhatsApp, a search is nearly always for a person: look in the contacts first.
                if ((o.app.equals("whatsapp") || o.app.isEmpty() && front().equals("com.whatsapp")) && o.text.split(" ").length <= 3) { person(o.text, "message", p -> messagePerson(p, o.text, "")); break; }
                searchIn(o.app, o.text, false); break;
            case PLAY: if (!TestRun.held(this, "sound", "play " + o.text + " on " + o.app)) searchIn(o.app, o.text, true); break;
            case NAVIGATE:
                if (TestRun.held(this, "sound", "spoken directions to " + o.text)) break;
                view("google.navigation:q=" + Uri.encode(o.text) + "&mode=" + o.app, "com.google.android.apps.maps", "Directions to " + o.text); break;
            case NEARBY:
                view("geo:0,0?q=" + Uri.encode(o.text), "com.google.android.apps.maps", "Looking for " + o.text + " nearby"); break;
            case RIDE: ride(o.app, o.text); break;
            case MEDIA: media(o.app, !o.text.isEmpty() || !said.matches("(?i).*\\b(songs?|tracks?|music|episode|gaana)\\b.*") && reels()); break;
            case SEEK: seek(o.app.equals("back") ? -o.n : o.n); break;
            case PANIC: panic("voice"); break;
            case IMPORTANT: person(o.who, "mark", p -> markImportant(p, o.who, o.on)); break;
            case FEATURE: feature(o.text, o.on); break;
            case WRONG:
                if (lastDone == null) { overlay.say("Nothing to mark yet"); break; }
                Missed.add(this, lastDone, lastMeant);
                overlay.say("Saved “" + lastDone + "” as wrong. Say “undo” to take it back, or say it another way");
                break;
            // [feature: digital assistant]
            case ASSISTANT: AssistActivity.choose(this); overlay.say(AssistActivity.chosen(this) ? "Talkpoint is the digital assistant. Hold the power button to call it" : "Choose Talkpoint here. Then hold the power button to call it"); break;
            case CONTROLS: startActivity(new Intent(this, o.app.equals("model") ? ModelsActivity.class : o.app.isEmpty() ? ControlsActivity.class : ToolsActivity.class).putExtra("at", o.app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)); overlay.say(o.app.equals("model") ? "AI model" : "Controls"); break;
            case VOLUME: setVolume(o); break;
            case RINGER: ringer(o.app); break;
            case INFO: info(o); break;
            case REMIND: remind(o); break;
            case PHOTO: photo(o.app); break;
            case CLASS: classMode(o); break;
            case UNDO: undoLast(o.n); break;
            case HISTORY: {
                List<String> h = history(this, 4);
                String say = h.isEmpty() ? "Nothing yet" : "Last: " + String.join("; ", h).replaceAll("\\d+ \\w{3} (\\d+:\\d+ [AP]M)  ", "$1 ");
                overlay.say(say);
                break;
            }
            case LATER: sendLater(o); break;
            case LATER_CLEAR: clearLater(); break;
            case NOTE: case NOTES: notes(o); break;
            case LIST_ADD: case LIST_REMOVE: case LIST_READ: case LIST_CLEAR: lists(o); break;
            case BRIGHTNESS: brightness(o); break;
            case LAST_MESSAGE: person(o.who, "read", p -> lastMessage(p, o.who)); break;
            case SITE: view("https://" + o.text, null, "Opening " + o.text); break;
            case CLOSE_APPS: global(GLOBAL_ACTION_RECENTS, "Closing all apps"); tapSoon("(close|clear) all.*|clear", "Couldn't find the close all button", "All apps closed"); break;
            case CLEAR_NOTIFICATIONS: if (TestRun.held(this, "delete", "all notifications")) break; global(GLOBAL_ACTION_NOTIFICATIONS, "Clearing notifications"); tapSoon("clear( all)?( notifications?)?|dismiss all.*", "Nothing to clear", "Notifications cleared"); break;
            case SWITCH: flip(o.app, o.on); break;
            case TYPE_SEND: typeAndSend(o.text); break;
            case READ: read(o.app); break;
            case LOOK: screenLook.start(o); break;                                                   // [feature: look at the screen]
            case ZOOM: zoom(o, zoomAt); break;                                                       // [feature: zoom]
            case BELOW: further(o, said); break;                                                     // [feature: further down]
            case REMOTE: remote.go(o); break;                                                        // [feature: tv and fan remote]
            case PICK: if (!pressedByName(o, said)) picker.start(o); break;                          // [feature: select several]
            case STEPS: runList(o.steps, 0); break;
            case TEACH:
                undoWith("that shortcut", () -> shortcuts().edit().remove(o.text).apply());
                shortcuts().edit().putString(o.text, String.join("\n", o.steps)).apply();
                overlay.say("Learned. Say “" + o.text + "” to do it"); break;
            case FORGET:
                if (shortcuts().contains(o.text)) { shortcuts().edit().remove(o.text).apply(); overlay.say("Forgot “" + o.text + "”"); }
                else overlay.say("No shortcut called “" + o.text + "”");
                break;
            case LIST: {
                java.util.Set<String> all = shortcuts().getAll().keySet();
                overlay.say(all.isEmpty() ? "No shortcuts yet. Say “when I say good night, turn off the torch then go home”" : "Shortcuts: " + String.join(", ", all));
                break;
            }
            // [feature: record action]
            case RECORD: case RECORD_STOP: case REPLAY: case RECORDINGS: case RECORD_FORGET: case RECORD_NAME: case CLOSE_APP: recording(o); break;
            case AGAIN:
                if (lastDone == null) overlay.say("Nothing to repeat yet");
                else handle(java.util.Collections.singletonList(lastDone));
                break;
        }
        return true;
    }

    private String lastMeant = "";

    /** True, and says so, when that part of Talkpoint is switched off. */
    private boolean off(String feature) {
        if (feature == null || Features.on(this, feature)) return false;
        Log.i(TAG, "switched off: " + feature);
        overlay.say(Features.name(feature) + ": switched off. Say “turn on the " + feature + " feature”");
        return true;
    }

    private void feature(String said, boolean on) {
        String id = Features.named(said);
        if (id == null) { overlay.say("No switch called “" + said + "”. Say “open controls” to see them"); return; }
        if (on && id.equals(Features.EAR) && !Whistle.there(this)) { fetchEar(); return; }       // [feature: second listener]
        if (!on && id.equals(Features.PICK)) picker.stop();                                      // [feature: select several]
        final boolean was = Features.on(this, id);
        Features.set(this, id, on);
        if (id.equals(Features.MEDIA) && on && media != null) media.forget();                        // [feature: media filter]
        if (was != on) undoWith("switching " + Features.name(id).toLowerCase(Locale.ROOT) + (on ? " on" : " off"), () -> Features.set(this, id, was));
        Log.i(TAG, "feature " + id + " " + (on ? "on" : "off"));
        if (id.equals(Features.CLEAR)) { overlay.say((on ? "Clear glass" : "Frosted glass") + (was == on ? " already" : "")); return; }       // [feature: glass island]
        if (id.equals(Features.ISLAND)) { overlay.say(on ? "Dynamic island" + (was ? " is on already" : "") : "Back to the small capsule"); return; }       // [feature: glass island]
        overlay.say(Features.name(id) + (was == on ? " was already " : ": ") + (on ? "on" : "off"));
    }

    /** "Don't send that", "that wasn't for you": stops what's under way and starts nothing. */
    private void notThat() {
        boolean something = underWay();
        dropFlows();
        String back = undoStack.newest(SystemClock.elapsedRealtime(), 15_000);
        Log.i(TAG, "told not to" + (something ? ", stopped what was under way" : ", nothing done"));
        overlay.say(something ? "Okay, stopped" : back != null ? "Okay. Say “undo” to take back " + back : "Okay, nothing done");
    }

    private void markImportant(Contacts.Person p, String who, boolean on) {
        if (p == null) { overlay.say("No contact called “" + who + "”"); return; }
        final boolean was = Important.is(this, p.name);
        Important.set(this, p.name, on);
        if (was != on) undoWith("that change for " + p.name, () -> Important.set(this, p.name, was));
        Log.i(TAG, "important " + Private.of(p.name) + " " + on);
        overlay.say(on ? "I'll always ask before anything goes to " + p.name : p.name + " is treated like anyone else now");
    }

    // ---------------------------------------------------------------- the words at the top, and stopping everything

    private boolean underWay() {
        if (actions.replaying()) return true;        // [feature: record action]
        return pending != null || flows > 0 || listRunning || brainWaiting != null || thinking || asker.open() || ultra.busy() || SystemClock.uptimeMillis() < speakingUntil;
    }

    private long handsOff;                 // until then, one of Talkpoint's own gestures is going to the app

    /** Touches are taken while words are showing or something can still be stopped. */
    private void touchable(boolean words) {
        if (touch == null) return;
        long wait = handsOff - SystemClock.uptimeMillis();
        boolean take = Features.on(this, Features.TOUCH) && (words || underWay());
        touch.take(take && wait <= 0, overlay.touchAt());
        main.removeCallbacks(touchCheck);
        if (take && (wait > 0 || !words)) main.postDelayed(touchCheck, wait > 0 ? wait + 10 : 1500);
    }

    private final Runnable touchCheck = () -> touchable(overlay.words());

    /** The words were flicked away: stop everything that hasn't happened yet, and be quiet until called again. */
    private void swipedAway() {
        calledUntil = 0;
        String was = pending != null ? pendingWhat : "";
        boolean something = underWay();
        dropFlows();
        thinking = false;
        if (SystemClock.uptimeMillis() < speakingUntil) stopSpeaking();
        clearMarks();
        windowUntil = 0;
        if (busy && !partial.isEmpty()) dropRound();
        overlay.setEar(earNow());
        overlay.hideWords();
        Log.i(TAG, "swiped away" + (something ? ", stopped what was under way" : ""));
        if (was.startsWith("Sending")) overlay.say("Cancelled. Nothing was sent");
        else if (was.startsWith("Calling")) overlay.say("Cancelled. No call was made");
        Buzz.done(this);
    }

    /** Our own taps must reach the app, not the window under our words, which keeps out of it for as long as they take. */
    private void through(long ms, Runnable gesture) {
        long wait = touch != null && touch.taking() ? 80 : 0;
        wait = Math.max(wait, actions.aside(ms));    // [feature: record action]
        handsOff = SystemClock.uptimeMillis() + wait + ms + 150;
        touchable(overlay.words());
        onItsWay = gesture;
        itsLength = ms;
        if (wait > 0) main.postDelayed(gesture, wait); else gesture.run();
    }

    private Runnable onItsWay;             // the last gesture, until it's clear that it reached the app
    private long itsLength;

    /** The phone was too slow to let our own tap through, so it landed on the words at the top. The app has noticed nothing of it, so it's done once more. False when it was somebody's finger. */
    private boolean swallowed() {
        final Runnable g = onItsWay;
        if (g == null || SystemClock.uptimeMillis() >= handsOff) return false;
        onItsWay = null;
        Log.i(TAG, "touch: our own tap landed on the words at the top, so once more");
        handsOff = SystemClock.uptimeMillis() + 2 * itsLength + 600;
        touchable(overlay.words());
        main.postDelayed(g, itsLength + 250);
        return true;
    }

    // ---------------------------------------------------------------- everything silent at once

    private static final String PREF_PANIC = "silenced";       // what to put back: media volume|ringer|"test"

    static boolean panicked(Context c) { return c.getSharedPreferences(PREFS, MODE_PRIVATE).contains(PREF_PANIC); }

    /** From the notification or the Controls screen. */
    static void silence(boolean on) {
        final TalkService t = self;
        if (t != null) t.main.post(() -> { if (on) t.panic("button"); else setPaused(t, false); });
    }

    /** Media, ringer, speech and microphone off, and nothing half done goes out. One button puts it all back. */
    void panic(String how) {
        if (panicked(this)) return;
        long t0 = SystemClock.uptimeMillis();
        AudioManager am = getSystemService(AudioManager.class);
        final int m = AudioManager.STREAM_MUSIC, media = am.getStreamVolume(m), ringer = am.getRingerMode();
        dropFlows();
        thinking = false;
        if (tts != null) tts.stop();
        speakingUntil = 0;
        writer.stopTyping("");
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_PANIC, media + "|" + ringer + "|" + (TestRun.active(this) ? "test" : "")).commit();
        if (am.isMusicActive()) mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE);
        try { am.adjustStreamVolume(m, AudioManager.ADJUST_MUTE, 0); } catch (SecurityException e) { Log.i(TAG, "mute: " + e.getMessage()); }
        try { am.setRingerMode(AudioManager.RINGER_MODE_SILENT); }
        catch (SecurityException e) { try { am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE); } catch (SecurityException ignored) {} }
        wasResting = resting(this);
        MicService.refresh(this);
        micChanged("Everything is silent. Undo it from the notification");
        Log.i(TAG, "silenced (" + how + ") in " + (SystemClock.uptimeMillis() - t0) + " ms: media " + media + " -> " + am.getStreamVolume(m) + ", ringer " + ringer + " -> " + am.getRingerMode());
        // Some phones ignore this from behind another app. Then do it from the front.
        main.postDelayed(() -> {
            if (!panicked(this) || am.getStreamVolume(m) == 0 || am.isStreamMute(m)) return;
            FrontActivity.run(this, () -> { am.setStreamVolume(m, 0, 0); return am.getStreamVolume(m) == 0; }, () -> Log.i(TAG, "media silenced from the front: " + am.getStreamVolume(m)));
        }, 300);
    }

    /** Puts the volumes back as they were. The microphone follows by itself. */
    private static void endPanic(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        String was = p.getString(PREF_PANIC, null);
        if (was == null) return;
        p.edit().remove(PREF_PANIC).commit();
        String[] w = was.split("\\|", -1);
        final int m = AudioManager.STREAM_MUSIC, media = Integer.parseInt(w[0]), ringer = Integer.parseInt(w[1]);
        AudioManager am = c.getSystemService(AudioManager.class);
        try { am.adjustStreamVolume(m, AudioManager.ADJUST_UNMUTE, 0); } catch (SecurityException ignored) {}
        try { if (am.getRingerMode() != ringer) am.setRingerMode(ringer); } catch (SecurityException e) { Log.i(TAG, "ringer: " + e.getMessage()); }
        Log.i(TAG, "sound back: media " + am.getStreamVolume(m) + " (was " + media + "), ringer " + am.getRingerMode());
        if (am.getStreamVolume(m) != media)
            FrontActivity.run(c, () -> { am.setStreamVolume(m, media, 0); return am.getStreamVolume(m) == media; }, () -> Log.i(TAG, "media put back from the front: " + am.getStreamVolume(m)));
    }

    // ---------------------------------------------------------------- exams: no microphone and no sound at all

    private static final String PREF_EXAM = "exam_was";        // what to put back: do-not-disturb setting|ringer|"test"

    static boolean examOn(Context c) { return c.getSharedPreferences(PREFS, MODE_PRIVATE).contains(PREF_EXAM); }

    private void exam(OneShot o) {
        if (!allowed("silent mode", silentAccess(), new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS), "Allow Talkpoint here, so it can silence calls and alarms", this::silentAccess, () -> exam(o))) return;
        long now = System.currentTimeMillis(), end = o.n > 0 ? now + o.n * 60_000L : nextTime(o.hour, o.minute, o.on);
        if (end - now > 6 * 3600_000L) { overlay.say("That's more than 6 hours. Say a shorter time"); return; }
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        String was = p.getString(PREF_EXAM, nm.getCurrentInterruptionFilter() + "|" + getSystemService(AudioManager.class).getRingerMode() + "|" + (TestRun.active(this) ? "test" : ""));
        p.edit().putLong(PREF_CLASS_UNTIL, end).putString(PREF_EXAM, was).commit();
        dropFlows();
        if (tts != null) tts.stop();
        speakingUntil = 0;
        nm.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_NONE);
        restCheckedAt = 0;
        scheduleClassEdge();
        overlay.say("Exam mode until " + clockText(end) + ". No calls, alarms or sounds");
        Log.i(TAG, "exam mode until " + clockText(end) + ", do not disturb " + nm.getCurrentInterruptionFilter());
        main.postDelayed(this::restChanged, 1500);
    }

    /** Lets sounds through again. Also runs from the alarm and when the app opens, in case Talkpoint isn't running. */
    static void endExam(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        String was = p.getString(PREF_EXAM, null);
        if (was == null) return;
        p.edit().remove(PREF_EXAM).commit();
        String[] w = was.split("\\|", -1);
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        AudioManager am = c.getSystemService(AudioManager.class);
        try {
            nm.setInterruptionFilter(Integer.parseInt(w[0]));
            if (am.getRingerMode() != Integer.parseInt(w[1])) am.setRingerMode(Integer.parseInt(w[1]));
        } catch (RuntimeException e) { Log.w(TAG, "after the exam: " + e); }
        Log.i(TAG, "exam mode over, do not disturb " + nm.getCurrentInterruptionFilter());
    }

    static void endExamIfOver(Context c) { if (examOn(c)) { restCheckedAt = 0; if (classEnds(c) == 0) endExam(c); } }

    // ---------------------------------------------------------------- class mode

    private static final String PREF_CLASS_UNTIL = "class_until", PREF_CLASS_WEEK = "class_week", PREF_CLASS_SKIP = "class_skip";
    private boolean wasResting;
    private static long restCheckedAt;
    private static long restUntil;

    /** When the current class ends (clock time in ms), or 0 when there is none. */
    static long classEnds(Context c) {
        long up = SystemClock.uptimeMillis();
        if (restCheckedAt > 0 && up - restCheckedAt < 5_000) return restUntil > System.currentTimeMillis() ? restUntil : 0;
        restCheckedAt = up;
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        long now = System.currentTimeMillis(), end = p.getLong(PREF_CLASS_UNTIL, 0);
        if (end <= now) end = 0;
        java.util.Calendar k = java.util.Calendar.getInstance();
        int day = k.get(java.util.Calendar.DAY_OF_WEEK), min = k.get(java.util.Calendar.HOUR_OF_DAY) * 60 + k.get(java.util.Calendar.MINUTE);
        for (String line : p.getString(PREF_CLASS_WEEK, "").split("\n")) {
            String[] w = line.split("\\|");         // days|start minute|end minute
            if (w.length != 3 || !w[0].contains(String.valueOf(day))) continue;
            int a = Integer.parseInt(w[1]), b = Integer.parseInt(w[2]);
            if (min < a || min >= b) continue;
            java.util.Calendar e = (java.util.Calendar) k.clone();
            e.set(java.util.Calendar.HOUR_OF_DAY, b / 60); e.set(java.util.Calendar.MINUTE, b % 60); e.set(java.util.Calendar.SECOND, 0); e.set(java.util.Calendar.MILLISECOND, 0);
            if (e.getTimeInMillis() > p.getLong(PREF_CLASS_SKIP, 0)) end = Math.max(end, e.getTimeInMillis());
        }
        restUntil = end;
        return end;
    }

    /** Paused by hand or for class. */
    static boolean resting(Context c) { return paused(c) || classEnds(c) > 0 || waitsForButton(c); }

    // [feature: button only] ----------------------------------------------------------------
    // "Ultra mode" is always listening. Off, the microphone only opens for a moment when the phone's assistant is called (power button held).
    static final String PREF_ULTRA = "ultra_always";
    private static volatile long buttonUntil;
    private static final Pattern ULTRA_SWITCH = Pattern.compile("^(?:please )?(turn on|switch on|enable|start|turn off|switch off|disable|stop|end|exit|leave) (?:the )?(?:ultra|altra|ulta|alter|outra) ?(?:mode|mood|mod)(?: please)?$|^(?:the )?ultra ?mode (on|off)$");

    static boolean buttonOnly(Context c) { return !c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_ULTRA, true); }
    static boolean waitsForButton(Context c) { return buttonOnly(c) && SystemClock.uptimeMillis() >= buttonUntil; }

    static void setUltra(Context c, boolean on) {
        c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(PREF_ULTRA, on).apply();
        buttonUntil = 0;
        restCheckedAt = 0;
        MicService.refresh(c);
        final TalkService t = self;
        if (t != null) t.main.post(() -> { Log.i(TAG, "ultra mode " + (on ? "on: always listening" : "off: only with the button")); t.restChanged(); });
    }

    /** The button was held: it listens until a command is done and nothing has been said for a few seconds. */
    private void buttonOpen() {
        buttonUntil = SystemClock.uptimeMillis() + 12_000;
        restCheckedAt = 0;
        restChanged();
        main.removeCallbacks(buttonOver);
        main.postDelayed(buttonOver, 1000);
    }

    private final Runnable buttonOver = new Runnable() {
        @Override public void run() {
            if (!buttonOnly(TalkService.this)) return;
            long now = SystemClock.uptimeMillis();
            if (underWay() || writer.typing() || actions.naming() || ultra.waiting() || !partial.isEmpty() || now < windowUntil) buttonUntil = Math.max(buttonUntil, now + 4_000);
            if (now < buttonUntil) { main.postDelayed(this, 1000); return; }
            Log.i(TAG, "button: the microphone is off again");
            MicService.refresh(TalkService.this);
            restChanged();
        }
    };

    private boolean ultraSwitch(List<String> heard) {
        if (ultra.busy() || ultra.waiting()) return false;
        for (String h : heard) {
            Matcher m = ULTRA_SWITCH.matcher(Fuzzy.normalize(h));
            if (!m.matches()) continue;
            String w = m.group(1) != null ? m.group(1) : m.group(2);
            ultraMode(w.matches("turn on|switch on|enable|start|on"));
            return true;
        }
        return false;
    }

    private void ultraMode(boolean on) {
        if (!on && !AssistActivity.chosen(this)) { overlay.say("First choose Talkpoint as the digital assistant here, so the power button can call it"); AssistActivity.choose(this); return; }
        if (on == !buttonOnly(this)) { overlay.say(on ? "Ultra mode is on already: always listening" : "Ultra mode is off already. Hold the power button to talk"); return; }
        if (on) { setUltra(this, true); overlay.say("Ultra mode: always listening"); return; }
        overlay.say("Ultra mode is off. Hold the power button to talk");
        main.postDelayed(() -> setUltra(this, false), 2500);
    }
    // ------------------------------------------------------------------ end of button only


    static String clockText(long at) { return new java.text.SimpleDateFormat("h:mm a", Locale.ENGLISH).format(new java.util.Date(at)); }

    static String timetable(Context c) {
        StringBuilder b = new StringBuilder();
        String[] names = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        for (String line : c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_CLASS_WEEK, "").split("\n")) {
            String[] w = line.split("\\|");
            if (w.length != 3) continue;
            StringBuilder d = new StringBuilder();
            if (w[0].equals("1234567")) d.append("Every day"); else if (w[0].equals("23456")) d.append("Weekdays");
            else for (char ch : w[0].toCharArray()) d.append(d.length() > 0 ? ", " : "").append(names[ch - '1']);
            int a = Integer.parseInt(w[1]), e = Integer.parseInt(w[2]);
            b.append(b.length() > 0 ? "\n" : "").append(d).append(String.format(Locale.ROOT, "  %d:%02d to %d:%02d", a / 60, a % 60, e / 60, e % 60));
        }
        return b.toString();
    }

    private boolean wasClass;
    private final Runnable edgeSoon = () -> classEdge(this);

    private static android.app.PendingIntent edgeIntent(Context c) {
        return android.app.PendingIntent.getBroadcast(c, 7, new Intent(c, LaterReceiver.class).setAction("edge").putExtra("edge", true),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** A class starts or ends now, or the clock was changed. */
    static void classEdge(Context c) {
        final TalkService t = self;
        if (t == null) { endExamIfOver(c); return; }
        t.main.post(() -> { restCheckedAt = 0; t.restChanged(); t.scheduleClassEdge(); });
    }

    /** Wakes at the next start or end of a class: with its own timer while running, and an alarm in case it sleeps. */
    private void scheduleClassEdge() {
        main.removeCallbacks(edgeSoon);
        android.app.AlarmManager am = getSystemService(android.app.AlarmManager.class);
        am.cancel(edgeIntent(this));
        long now = System.currentTimeMillis(), next = nextEdge(getSharedPreferences(PREFS, MODE_PRIVATE), now);
        if (next == 0) return;
        next += 200;                       // just past the minute, so the check sees the new state
        main.postDelayed(edgeSoon, next - now);
        try {
            if (canExact(this)) am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, edgeIntent(this));
            else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, next, edgeIntent(this));
        } catch (SecurityException e) { Log.i(TAG, "no alarm for class: " + e.getMessage()); }
        Log.i(TAG, "next class change at " + new java.text.SimpleDateFormat("EEE HH:mm:ss", Locale.ROOT).format(new java.util.Date(next)));
    }

    private static long nextEdge(SharedPreferences p, long now) {
        long best = p.getLong(PREF_CLASS_UNTIL, 0) > now ? p.getLong(PREF_CLASS_UNTIL, 0) : Long.MAX_VALUE;
        for (String line : p.getString(PREF_CLASS_WEEK, "").split("\n")) {
            String[] w = line.split("\\|");
            if (w.length != 3) continue;
            for (int d = 0; d < 8; d++) {
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.setTimeInMillis(now);
                c.add(java.util.Calendar.DAY_OF_YEAR, d);
                if (!w[0].contains(String.valueOf(c.get(java.util.Calendar.DAY_OF_WEEK)))) continue;
                for (int k = 1; k < 3; k++) {
                    int m = Integer.parseInt(w[k]);
                    c.set(java.util.Calendar.HOUR_OF_DAY, m / 60); c.set(java.util.Calendar.MINUTE, m % 60); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
                    if (c.getTimeInMillis() > now) best = Math.min(best, c.getTimeInMillis());
                }
            }
        }
        return best == Long.MAX_VALUE ? 0 : best;
    }

    private void classMode(OneShot o) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!o.app.equals("off") && !o.app.equals("clear") && !exactAlarms(() -> classMode(o))) return;
        // A test puts the person's own timetable back afterwards.
        if (TestRun.active(this) && !p.contains(PREF_CLASS_TEST))
            p.edit().putString(PREF_CLASS_TEST, p.getLong(PREF_CLASS_UNTIL, 0) + "\n" + p.getLong(PREF_CLASS_SKIP, 0) + "\n" + p.getString(PREF_CLASS_WEEK, "")).apply();
        if (o.app.equals("exam")) { exam(o); return; }
        if (o.app.equals("clear")) {
            final String old = p.getString(PREF_CLASS_WEEK, "");
            p.edit().remove(PREF_CLASS_WEEK).apply();
            undoWith("clearing your timetable", () -> { p.edit().putString(PREF_CLASS_WEEK, old).apply(); classEdge(this); });
            classEdge(this);
            overlay.say("Timetable cleared");
            return;
        }
        if (o.app.equals("off")) { if (TestRun.active(this)) endClass(this); else endRest(this); classEdge(this); overlay.say("Class mode is off"); return; }
        if (o.app.equals("weekly")) {
            final String old = p.getString(PREF_CLASS_WEEK, "");
            String line = o.text + "|" + (o.hour * 60 + o.minute) + "|" + (o.endHour * 60 + o.endMinute);
            if (!("\n" + old + "\n").contains("\n" + line + "\n")) p.edit().putString(PREF_CLASS_WEEK, old.isEmpty() ? line : old + "\n" + line).apply();
            undoWith("adding that class", () -> { p.edit().putString(PREF_CLASS_WEEK, old).apply(); classEdge(this); });
            classEdge(this);
            overlay.say("Added to your timetable: " + timetable(this).replaceAll("(?s).*\n", ""));
            return;
        }
        long now = System.currentTimeMillis(), end = o.n > 0 ? now + o.n * 60_000L : nextTime(o.hour, o.minute, o.on);
        if (end - now > 12 * 3600_000L) { overlay.say("That's more than 12 hours. Say a shorter time"); return; }
        p.edit().putLong(PREF_CLASS_UNTIL, end).apply();
        undoWith("class mode", () -> { p.edit().remove(PREF_CLASS_UNTIL).apply(); classEdge(this); });
        restCheckedAt = 0;
        scheduleClassEdge();
        overlay.say("Quiet until " + clockText(end) + ". Resume sooner from the notification");
        main.postDelayed(this::restChanged, 1500);
    }

    /** The next time the clock shows this. Without am or pm, "2:30" is whichever comes first. */
    static long nextTime(int hour, int minute, boolean sure) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, hour); c.set(java.util.Calendar.MINUTE, minute); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0);
        long at = c.getTimeInMillis(), now = System.currentTimeMillis(), step = !sure && hour <= 12 ? 12 * 3600_000L : 24 * 3600_000L;
        while (at <= now) at += step;
        return at;
    }

    /** Ends a pause or a class early. */
    static void endRest(Context c) {
        endClass(c);
        setPaused(c, false);
    }

    private static void endClass(Context c) {
        long end = classEnds(c);
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_CLASS_UNTIL);
        if (end > 0) e.putLong(PREF_CLASS_SKIP, end);
        e.apply();
        restCheckedAt = 0;
        endExam(c);
    }

    /** Lets go of the microphone when class starts and takes it back when it ends. */
    private void restChanged() {
        long until = classEnds(this);
        if (until == 0 && examOn(this)) endExam(this);
        if (until > 0 != wasClass) {
            wasClass = until > 0;
            Log.i(TAG, wasClass ? "class started, until " + clockText(until) : "class over");
            if (TestRun.active(this)) TestRun.ledger(this, wasClass ? "class started" : "class over", "at " + new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new java.util.Date()));
            MicService.refresh(this);
        }
        boolean now = resting(this);
        if (now && !TestRun.active(this)) writer.stopTyping("Typing mode is off");
        if (now == wasResting) return;
        wasResting = now;
        MicService.refresh(this);
        long end = classEnds(this);
        Log.i(TAG, now ? "resting until " + (end > 0 ? clockText(end) : "resumed") : "rest is over");
        micChanged(now ? (end > 0 ? (examOn(this) ? "Exam" : "Class") + " mode until " + clockText(end) : buttonOnly(this) ? "" : "Microphone paused. Resume from the notification") : buttonOnly(this) ? "" : "Listening again");
    }

    // ---------------------------------------------------------------- undo and history

    private UndoStack undoStack = new UndoStack();
    private UndoStack savedUndo;          // the person's own, set aside during a test
    private static final String PREF_HISTORY = "history";

    void undoWith(String what, Runnable how) { undoStack.add(what, how, SystemClock.elapsedRealtime()); }
    private void undoScreen(String what) { undoStack.addScreen(what, () -> performGlobalAction(GLOBAL_ACTION_BACK), SystemClock.elapsedRealtime()); }
    private void doneForGood(String what) { undoStack.addFinal(what, SystemClock.elapsedRealtime()); }

    private void undoLast(int n) {
        String r = undoStack.undo(Math.max(1, n), SystemClock.elapsedRealtime());
        overlay.say(r);
        Log.i(TAG, "undo x" + Math.max(1, n) + ": " + Private.of(r) + ", " + undoStack.size() + " left");
    }

    /** Remembers what was asked, on this phone only, so the person can see what Talkpoint did. */
    void remember(String said) {
        if (TestRun.active(this)) return;       // a test, not the person
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String line = new java.text.SimpleDateFormat("d MMM h:mm a", Locale.ENGLISH).format(new java.util.Date()) + "  " + said.replace('\n', ' ');
        String[] old = p.getString(PREF_HISTORY, "").split("\n");
        StringBuilder b = new StringBuilder(line);
        for (int i = 0; i < old.length && i < 49; i++) if (!old[i].isEmpty()) b.append('\n').append(old[i]);
        p.edit().putString(PREF_HISTORY, b.toString()).apply();
    }

    static List<String> history(Context c, int max) {
        List<String> out = new ArrayList<>();
        for (String l : c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_HISTORY, "").split("\n")) if (!l.isEmpty() && out.size() < max) out.add(l);
        return out;
    }

    static void clearHistory(Context c) { c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_HISTORY).apply(); }

    // ---------------------------------------------------------------- notes and lists

    private SharedPreferences pages() { return getSharedPreferences("notes", MODE_PRIVATE); }

    private List<String> page(String name) {
        List<String> out = new ArrayList<>();
        for (String l : pages().getString(name, "").split("\n")) if (!l.isEmpty()) out.add(l);
        return out;
    }

    private void savePage(String name, List<String> lines, String what) {
        final String old = pages().getString(name, "");
        pages().edit().putString(name, String.join("\n", lines)).apply();
        undoWith(what, () -> pages().edit().putString(name, old).apply());
    }

    private void readPage(String name, String title) {
        List<String> l = page(name);
        String s = l.isEmpty() ? title + " is empty" : title + ": " + String.join(", ", l);
        overlay.say(s);
        speak(s);
        Log.i(TAG, Private.of(title) + " has " + l.size());
    }

    private void notes(OneShot o) {
        List<String> l = page("note");
        if (o.kind == OneShot.Kind.NOTE) {
            l.add(0, o.text.replace('\n', ' '));
            savePage("note", l, "that note");
            overlay.say("Noted: " + o.text);
        } else if (o.app.equals("clear")) { savePage("note", new ArrayList<>(), "clearing your notes"); overlay.say("Notes cleared. Say “undo” to bring them back"); }
        else if (o.app.equals("last")) {
            if (l.isEmpty()) { overlay.say("No notes yet"); return; }
            String gone = l.remove(0);
            savePage("note", l, "deleting that note");
            overlay.say("Deleted: " + gone);
        } else readPage("note", "Notes");
    }

    private void lists(OneShot o) {
        String key = "list " + o.app, title = Character.toUpperCase(o.app.charAt(0)) + o.app.substring(1) + " list";
        List<String> l = page(key);
        switch (o.kind) {
            case LIST_ADD: {
                List<String> add = new ArrayList<>();
                for (String x : o.text.split("(?i)\\s*(?:,|\\band\\b)\\s*")) if (!x.trim().isEmpty()) add.add(x.trim().replaceFirst("(?i)^(?:some|a|an) ", ""));
                l.addAll(add);
                savePage(key, l, "adding " + String.join(", ", add));
                overlay.say("Added " + String.join(", ", add) + " to your " + o.app + " list");
                return;
            }
            case LIST_REMOVE: {
                int best = -1;
                double top = 0.7;
                for (int i = 0; i < l.size(); i++) { double v = Fuzzy.score(o.text, l.get(i)); if (v > top) { top = v; best = i; } }
                if (best < 0) { overlay.say("“" + o.text + "” isn't on your " + o.app + " list"); return; }
                String gone = l.remove(best);
                savePage(key, l, "removing " + gone);
                overlay.say("Removed " + gone);
                return;
            }
            case LIST_CLEAR: savePage(key, new ArrayList<>(), "clearing your " + o.app + " list"); overlay.say(title + " cleared. Say “undo” to bring it back"); return;
            default: readPage(key, title);
        }
    }

    // ---------------------------------------------------------------- permissions first

    /**
     * Opens the exact settings page for something that's missing, then carries on by itself once
     * the person turns it on. Returns false if the request has to wait for that.
     */
    private boolean allowed(String what, boolean have, Intent page, String ask, Check now, Runnable again) {
        if (have) return true;
        if (TestRun.active(this)) TestRun.ledger(this, "needs permission", what); else Log.i(TAG, "needs permission: " + what);
        try { startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException e) { overlay.say("Allow this for Talkpoint in Settings: " + what); return false; }
        overlay.say(ask + ". I'll carry on once it's on");
        when(now, 60_000, () -> { Log.i(TAG, "allowed: " + what); performGlobalAction(GLOBAL_ACTION_BACK); again.run(); }, null);
        return false;
    }

    static boolean canExact(Context c) { return Build.VERSION.SDK_INT < 31 || c.getSystemService(android.app.AlarmManager.class).canScheduleExactAlarms(); }

    private boolean exactAlarms(Runnable again) {
        if (canExact(this)) return true;
        return allowed("exact alarms", false, new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName())),
                "Let Talkpoint set alarms, so this happens on time", () -> canExact(this), again);
    }

    // ---------------------------------------------------------------- brightness

    private void brightness(OneShot o) {
        if (!allowed("brightness", Settings.System.canWrite(this), new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName())),
                "Turn on “Allow modifying system settings”", () -> Settings.System.canWrite(this), () -> brightness(o))) return;
        int id = android.content.res.Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android");
        int max = id == 0 ? 255 : Math.max(255, android.content.res.Resources.getSystem().getInteger(id));
        final int was = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, max / 2);
        final int mode = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
        int by = o.text.isEmpty() ? 15 : Integer.parseInt(o.text) * (o.app.endsWith("steps") ? 5 : 1);
        int next = o.n >= 0 ? Math.round(max * o.n / 100f) : Math.round(was + (o.app.startsWith("up") ? 1 : -1) * max * by / 100f);
        next = Math.max(Math.max(1, max / 100), Math.min(max, next));       // never fully dark
        Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
        Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, next);
        undoWith("the brightness change", () -> {
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, was);
            Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, mode);
        });
        Log.i(TAG, "brightness " + was + " -> " + next + " of " + max);
        overlay.say("Brightness " + Math.round(100f * next / max) + "%");
    }

    // ---------------------------------------------------------------- someone's last message

    private void lastMessage(Contacts.Person p, String who) {
        if (p == null || !p.onWhatsApp()) { overlay.say("No WhatsApp chat with “" + who + "”"); return; }
        messagePerson(p, who, "");
        when(() -> chatBox() != null && rightChat(p), 9000, () -> later(900, () -> {
            final String[] text = {null};
            final int[] low = {0};
            final int[] newest = {0};
            walk((n, b) -> {
                String id = n.getViewIdResourceName();
                if (id == null) return;
                if (id.matches("com\\.whatsapp:id/(date|date_wrapper|status)")) newest[0] = Math.max(newest[0], b.bottom);
                // Their messages start at the left edge; yours are pushed to the right.
                if (!id.equals("com.whatsapp:id/message_text") || n.getText() == null || b.left > screen().width() * 0.16f || b.bottom <= low[0]) return;
                low[0] = b.bottom;
                text[0] = n.getText().toString();
            });
            Log.i(TAG, "last message " + (text[0] == null ? "not found" : text[0].length() + " letters"));
            if (text[0] == null) { overlay.say(p.name + "'s last message isn't text, or it's further up"); return; }
            String s = p.name + " said: " + text[0];
            overlay.say(s.length() > 140 ? s.substring(0, 140) + "…" : s);
            speak(s);
        }), null);
    }

    // ---------------------------------------------------------------- messages for later

    private static final String PREF_LATER = "later", PREF_TEST_QUEUE = "test_later", PREF_CLASS_TEST = "class_before_test";

    // A test's messages live in their own queue, so a test can neither send one for real nor
    // cancel one of the person's.

    private android.app.PendingIntent testLaterIntent(long id, String run) {
        return android.app.PendingIntent.getBroadcast(this, (int) (id % 1_000_000_007L) * 2, new Intent(this, LaterReceiver.class).setAction("test")
                .putExtra("test", true).putExtra("run", run).putExtra("expires", Math.min(TestRun.until(this), id + 120_000)).putExtra("id", id),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void scheduleTest(long id, String name, String text) {
        String run = TestRun.id(this);
        getSharedPreferences(PREF_TEST_QUEUE, MODE_PRIVATE).edit().putString(String.valueOf(id), name + "\t" + text.replace('\t', ' ')).apply();
        android.app.PendingIntent pi = testLaterIntent(id, run);
        getSystemService(android.app.AlarmManager.class).setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, id, pi);
        final long expires = Math.min(TestRun.until(this), id + 120_000);
        main.postDelayed(() -> testLaterDue(this, run, expires, id), Math.max(0, id - System.currentTimeMillis()));
        undoWith("that message for later", () -> cancelTestLater(id));
        TestRun.ledger(this, "scheduled later", "in " + (id - System.currentTimeMillis()) / 1000 + " s to " + name);
        overlay.say("Test: I'd message " + name + " at " + clockText(id));
    }

    private void cancelTestLater(long id) {
        getSharedPreferences(PREF_TEST_QUEUE, MODE_PRIVATE).edit().remove(String.valueOf(id)).apply();
        getSystemService(android.app.AlarmManager.class).cancel(testLaterIntent(id, TestRun.id(this)));
    }

    /** A test's message coming due. It is only ever written and held back, and only inside its own run. */
    static void testLaterDue(Context c, String run, long expires, long id) {
        final TalkService t = self;
        long now = System.currentTimeMillis();
        if (t == null || !TestRun.active(c) || !TestRun.id(c).equals(run) || now > expires) {
            TestRun.ledger(c, "DROPPED later", "from run " + run + ", " + Math.max(0, now - expires) / 1000 + " s after it expired");
            return;
        }
        SharedPreferences q = c.getSharedPreferences(PREF_TEST_QUEUE, MODE_PRIVATE);
        String[] m = q.getString(String.valueOf(id), "").split("\t", 2);
        if (m.length < 2) return;                   // the other timer got there first
        q.edit().remove(String.valueOf(id)).apply();
        TestRun.ledger(c, "later due", (now - id) / 1000 + " s late, to " + m[0]);
        t.main.post(() -> {
            t.holdUntil = SystemClock.uptimeMillis() + 60_000;      // still held if the run ends meanwhile
            t.person(m[0], "message", p -> t.messagePerson(p, m[0], m[1]));
        });
    }


    private void sendLater(OneShot o) {
        if (!exactAlarms(() -> sendLater(o))) return;
        person(o.who, "message", p -> {
            if (p == null || !p.onWhatsApp()) { overlay.say("“" + o.who + "” isn't on WhatsApp"); return; }
            long now = System.currentTimeMillis(), at = o.n > 0 ? now + o.n * 60_000L : nextTime(o.hour, o.minute, o.on || o.app.equals("tomorrow"));
            if (o.app.equals("tomorrow")) {
                java.util.Calendar c = java.util.Calendar.getInstance();
                int today = c.get(java.util.Calendar.DAY_OF_YEAR);
                c.setTimeInMillis(at);
                if (c.get(java.util.Calendar.DAY_OF_YEAR) == today) at += 24 * 3600_000L;
            }
            final long id = at / 1000 * 1000 + now % 1000;
            if (Important.is(this, p.name)) asker.confirm("Message " + p.name + " at " + clockText(id) + "?", "“" + o.text + "”", "Yes", () -> keepForLater(id, now, p, o.text), null, "Nothing was scheduled");
            else keepForLater(id, now, p, o.text);
        });
    }

    private void keepForLater(long id, long now, Contacts.Person p, String text) {
            if (TestRun.active(this)) { scheduleTest(id, p.name, text); return; }
            SharedPreferences pr = getSharedPreferences(PREFS, MODE_PRIVATE);
            String all = pr.getString(PREF_LATER, "");
            pr.edit().putString(PREF_LATER, (all.isEmpty() ? "" : all + "\n") + id + "\t" + p.name.replaceAll("[\\t\\n]", " ") + "\t" + text.replaceAll("[\\t\\n]", " ")).apply();
            schedule(this, id);
            undoWith("that message for later", () -> takeLater(this, id));
            Log.i(TAG, "message for later in " + (id - now) / 1000 + " s");
            overlay.say("I'll message " + p.name + " at " + clockText(id) + ": " + text);
    }

    private static android.app.PendingIntent laterIntent(Context c, long id, boolean tapped) {
        return android.app.PendingIntent.getBroadcast(c, (int) (id % 1_000_000_007L) * 2 + (tapped ? 1 : 0),
                new Intent(c, LaterReceiver.class).putExtra("id", id).putExtra("tapped", tapped),
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void schedule(Context c, long id) {
        android.app.AlarmManager am = c.getSystemService(android.app.AlarmManager.class);
        try { am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, id, laterIntent(c, id, false)); }
        catch (SecurityException e) { am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, id, laterIntent(c, id, false)); }
        // Some phones hold alarms back by a minute. While Talkpoint is running it keeps its own time too;
        // whichever comes first sends it, and the other finds nothing waiting.
        final TalkService t = self;
        if (t != null) t.main.postDelayed(() -> { if (peekLater(t, id) != null) laterDue(t, id, false); }, Math.max(0, id - System.currentTimeMillis()));
    }

    /** Removes a message from the waiting list and returns its {name, text}, or null if it's gone. */
    private static String[] takeLater(Context c, long id) {
        SharedPreferences pr = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        String[] found = null;
        StringBuilder rest = new StringBuilder();
        for (String l : pr.getString(PREF_LATER, "").split("\n")) {
            String[] w = l.split("\t", 3);
            if (w.length == 3 && w[0].equals(String.valueOf(id))) found = new String[] {w[1], w[2]};
            else if (w.length == 3) rest.append(rest.length() > 0 ? "\n" : "").append(l);
        }
        pr.edit().putString(PREF_LATER, rest.toString()).apply();
        c.getSystemService(android.app.AlarmManager.class).cancel(laterIntent(c, id, false));
        return found;
    }

    private static String[] peekLater(Context c, long id) {
        for (String l : c.getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_LATER, "").split("\n")) {
            String[] w = l.split("\t", 3);
            if (w.length == 3 && w[0].equals(String.valueOf(id))) return new String[] {w[1], w[2]};
        }
        return null;
    }

    private void clearLater() {
        int n = 0;
        if (TestRun.active(this)) {
            for (String k : new ArrayList<>(getSharedPreferences(PREF_TEST_QUEUE, MODE_PRIVATE).getAll().keySet())) { cancelTestLater(Long.parseLong(k)); n++; }
            TestRun.ledger(this, "cancelled later", n + " of this test's, none of the person's");
            return;
        }
        for (String l : getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_LATER, "").split("\n")) {
            String[] w = l.split("\t", 3);
            if (w.length == 3) { takeLater(this, Long.parseLong(w[0])); n++; }
        }
        overlay.say(n == 0 ? "No messages are waiting" : n == 1 ? "Cancelled the waiting message" : "Cancelled " + n + " waiting messages");
    }

    /** Sets the alarms again after a restart, and asks about any that were missed. */
    private void restoreLater() {
        long now = System.currentTimeMillis();
        for (String l : getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_LATER, "").split("\n")) {
            String[] w = l.split("\t", 3);
            if (w.length != 3) continue;
            long id = Long.parseLong(w[0]);
            if (id > now) schedule(this, id); else askAboutLater(this, id);
        }
    }

    /** The phone is locked, or this was missed: a notification to tap, never a message sent hours late by itself. */
    private static void askAboutLater(Context c, long id) {
        String[] m = peekLater(c, id);
        if (m == null) return;
        android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
        nm.createNotificationChannel(new android.app.NotificationChannel("later", "Messages for later", android.app.NotificationManager.IMPORTANCE_HIGH));
        nm.notify((int) (id % 1_000_000_007L), new android.app.Notification.Builder(c, "later").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("Message to " + m[0] + " is due").setContentText("Unlock and tap to send: " + m[1])
                .setAutoCancel(true).setContentIntent(laterIntent(c, id, true)).build());
        Log.i(TAG, "message for later: asked by notification");
    }

    static void laterDue(Context c, long id, boolean tapped) {
        final TalkService t = self;
        android.app.KeyguardManager k = c.getSystemService(android.app.KeyguardManager.class);
        boolean ready = t != null && !k.isKeyguardLocked() && c.getSystemService(android.os.PowerManager.class).isInteractive()
                && (tapped || System.currentTimeMillis() - id < 10 * 60_000);
        if (TestRun.active(c)) {                    // a real one during a test: wait until the test is over
            t.main.postDelayed(() -> { if (peekLater(c, id) != null) laterDue(c, id, tapped); }, 30_000);
            return;
        }
        if (!ready || examOn(c)) { askAboutLater(c, id); return; }
        String[] m = takeLater(c, id);
        if (m == null) return;
        Log.i(TAG, "message for later is due, " + (System.currentTimeMillis() - id) / 1000 + " s late");
        t.main.post(() -> {
            if (t.inCall()) { t.overlay.say("Your message to " + m[0] + " is due. Say “text " + m[0] + "” after the call"); return; }
            t.person(m[0], "message", p -> t.messagePerson(p, m[0], m[1]));
        });
    }

    // ---- waiting for screens instead of guessing how long they take

    interface Check { boolean ok(); }

    /** Looks every quarter second until ok, then runs then; after ms runs otherwise. */
    void when(Check ok, long ms, Runnable then, Runnable otherwise) {
        final int mine = flowGeneration;
        flows++;
        final long end = SystemClock.uptimeMillis() + ms;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (mine != flowGeneration) return;
                boolean yes = false;
                try { yes = ok.ok(); } catch (RuntimeException e) { Log.i(TAG, "check failed: " + e); }
                if (!yes && SystemClock.uptimeMillis() < end) { main.postDelayed(this, 250); return; }
                flows--;
                try { if (yes) then.run(); else if (otherwise != null) otherwise.run(); }
                catch (RuntimeException e) { Log.i(TAG, "step failed: " + e); overlay.say("That didn't work: " + e.getMessage()); }
            }
        }, 250);
    }

    void later(long ms, Runnable r) {
        final int mine = flowGeneration;
        flows++;
        main.postDelayed(() -> {
            if (mine != flowGeneration) return;
            flows--;
            try { r.run(); } catch (RuntimeException e) { Log.i(TAG, "step failed: " + e); }
        }, ms);
    }

    String front() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        return r == null || r.getPackageName() == null ? "" : r.getPackageName().toString();
    }

    private boolean installed(String pkg) { return getPackageManager().getLaunchIntentForPackage(pkg) != null; }

    /** The first visible thing whose id or label matches. */
    private AccessibilityNodeInfo node(String id, String label) {
        final AccessibilityNodeInfo[] out = {null};
        final java.util.regex.Pattern lp = label == null ? null : Pattern.compile(label, Pattern.CASE_INSENSITIVE);
        walk((n, b) -> {
            if (out[0] != null) return;
            String i = n.getViewIdResourceName();
            if (id != null && i != null && i.matches(id)) { out[0] = n; return; }
            if (lp == null) return;
            CharSequence d = n.getContentDescription(), x = n.getText();
            if (d != null && lp.matcher(d.toString().trim()).matches() || x != null && !n.isEditable() && lp.matcher(x.toString().trim()).matches()) out[0] = n;
        });
        return out[0];
    }

    private boolean press(AccessibilityNodeInfo n) {
        if (n == null) return false;
        AccessibilityNodeInfo t = n;
        for (int up = 0; up < 6 && t != null && !t.isClickable(); up++) t = t.getParent();
        final AccessibilityNodeInfo on = t == null ? n : t;
        if (webTap.press(on, n, Action.TAP, () -> on.performAction(AccessibilityNodeInfo.ACTION_CLICK))) return true;                 // [feature: web taps]
        if (t != null && t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (b.isEmpty()) return false;
        gestureTap(b.centerX(), b.centerY(), Action.TAP);
        return true;
    }

    private void tapSoon(String label, String missing, String done) {
        final AccessibilityNodeInfo[] hit = {null};
        when(() -> (hit[0] = node(null, label)) != null, 3000, () -> { press(hit[0]); overlay.say(done); }, () -> overlay.say(missing));
    }

    private boolean view(String uri, String pkg, String say) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (pkg != null) i.setPackage(pkg);
        try { startActivity(i); overlay.say(say); return true; }
        catch (RuntimeException e) {
            Log.i(TAG, "can't open " + uri + ": " + e.getClass().getSimpleName());
            overlay.say(pkg != null && !installed(pkg) ? "That app isn't installed" : "Couldn't open that");
            return false;
        }
    }

    // ---- which person

    /** Finds the person, asking when it isn't certain. go gets null only for a group, or when the contacts can't be read. */
    private void person(String who, String verb, Asker.Go go) {
        // "Tell him…": the very person from the last request, not another one with the same name.
        if (aboutPerson != null && who.equalsIgnoreCase(follow.who(SystemClock.elapsedRealtime()))) { Log.i(TAG, "the same person as before: " + Private.of(aboutPerson.name)); asker.known(aboutPerson, who, verb, go); return; }
        asker.person(who, verb, go);
    }

    private Contacts.Person aboutPerson;

    /** Someone was just called, messaged or read: "him" and "her" mean this person for the next minute. */
    void about(Contacts.Person p) {
        if (p == null || p.plain.isEmpty()) return;
        String[] w = p.plain.split(" ");
        follow.person(String.join(" ", java.util.Arrays.copyOf(w, Math.min(3, w.length))), SystemClock.elapsedRealtime());
        aboutPerson = p;
    }

    // ---- counting down before anything reaches another person

    private Runnable pending;
    private String pendingWhat = "";
    private long wentAt;
    private int pendingLeft;

    private boolean autoSend() { return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_AUTO_SEND, true); }

    /** Shows "Sending to Gokul in 4", and goes ahead unless the person says stop. */
    void countdown(String what, Runnable go) {
        if (TestRun.active(this) || SystemClock.uptimeMillis() < holdUntil) {
            String ready = what.contains("WhatsApp") ? " videoButton=" + (node(null, "video call") != null) + " voiceButton=" + (node(null, "voice call|audio call|call") != null)
                    : what.startsWith("Sending") ? " sendButton=" + (node(".*:id/(send|send_message_button|send_button).*", "send( sms| message| text)?( .*)?") != null) : "";
            TestRun.ledger(this, "held " + (what.startsWith("Calling") ? "call" : "send"), what + ready);
            if (what.startsWith("Sending")) { AccessibilityNodeInfo b = chatBox() != null ? chatBox() : editableField(); if (b != null) setText(b, ""); }
            overlay.say("Test: " + what + " was held back");
            return;
        }
        main.removeCallbacks(tick);
        // Somebody was talking when it began: "stop" after that is a sentence of its own.
        if (pending == null && busy && !partial.isEmpty() && partialSettle == NOT_FOR_US) talkBefore = partial;
        if (pending == null) flows++;
        pending = go;
        pendingWhat = what;
        pendingLeft = what.startsWith("Sending to") && asker.guessed() ? COUNTDOWN + 2 : COUNTDOWN;
        Log.i(TAG, "countdown: " + Private.of(what));
        beep(ToneGenerator.TONE_PROP_BEEP, 70);
        Buzz.waiting(this);
        overlay.turn();
        tick.run();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (pending == null) return;
            if (pendingLeft <= 0) { goNow(); return; }
            String how = ". Say “stop”, or “no” for someone else";
            if (actions.replaying()) how = ". Say “stop” to end it";       // [feature: record action]
            overlay.say(pendingWhat + " in " + pendingLeft + how);
            pendingLeft--;
            main.postDelayed(this, 1000);
        }
    };

    private void goNow() {
        Runnable r = pending;
        if (r == null) return;
        main.removeCallbacks(tick);
        pending = null;
        flows--;
        wentAt = SystemClock.uptimeMillis();
        Log.i(TAG, "going ahead: " + Private.of(pendingWhat));
        try { r.run(); } catch (RuntimeException e) { overlay.say("That didn't work: " + e.getMessage()); }
    }

    private void stopPending(String why) {
        if (pending == null) return;
        main.removeCallbacks(tick);
        pending = null;
        flows--;
        listRunning = false;
        listGeneration++;                 // the rest of a list stops too
        Log.i(TAG, "cancelled (" + why + "): " + Private.of(pendingWhat));
        overlay.say(pendingWhat.startsWith("Calling") ? "Cancelled. No call was made" : "Cancelled. Nothing was sent");
        actions.stopReplay("");           // [feature: record action]
        beep(ToneGenerator.TONE_PROP_ACK, 100);
    }

    /** While counting down, only "stop" and "send" mean anything. */
    private boolean answerPending(String said) {
        String t = Fuzzy.normalize(said);
        if (pending == null) {
            if (asker.open()) return false;             // "no" is for the question on screen, not the message before it
            if (!OneShot.STOP.matcher(t).matches() || SystemClock.uptimeMillis() - wentAt > 8_000 || wentAt == 0) return false;
            overlay.say(pendingWhat.startsWith("Calling") ? "It's already calling. Say “hang up”" : "Too late, it was already sent");
            return true;
        }
        if (actions.replaying() && (OneShot.STOP.matcher(t).matches() || t.matches("(wrong|not him|not her|someone else).*"))) { stopPending("voice"); return true; }       // [feature: record action] who it goes to is part of the recording
        if (OneShot.STOP.matcher(t).matches() || t.matches("(wrong|not him|not her|someone else).*")) { stopPending("voice"); asker.insteadOf(said); }
        else if (OneShot.GO.matcher(t).matches()) goNow();
        return true;
    }

    // ---- WhatsApp and SMS

    private static String letters(CharSequence s) { return s == null ? "" : s.toString().replaceAll("[\\s\\u200B-\\u200F\\u2060\\uFEFF]+", ""); }

    private AccessibilityNodeInfo chatBox() {
        AccessibilityNodeInfo n = node("com\\.whatsapp:id/entry", null);
        return n != null && n.isEditable() ? n : null;
    }

    private void messagePerson(Contacts.Person p, String who, String msg) { messagePerson(p, who, msg, autoSend()); }

    /** auto false: written but not sent, for requests the AI had to work out. */
    private void messagePerson(Contacts.Person p, String who, String msg, boolean auto) {
        if (p == null || !p.onWhatsApp()) {
            // Someone Talkpoint can see isn't on WhatsApp: never fall back to SMS by itself.
            if (p != null) { overlay.say(p.name + " isn't on WhatsApp. Say “SMS " + who + "” and your message to send an SMS"); return; }
            // Not a contact, so probably a group: use WhatsApp's own search, and don't send unasked.
            searchChat(who, msg, msg.isEmpty() ? "Chat with %s is open" : "Written to %s. Say “send” to send it");
            return;
        }
        overlay.say("Opening " + p.name + "'s chat…");
        // The contact's own entry opens the chat at once, even offline. The link first asks WhatsApp's servers about the number.
        openChat(p, msg, auto, p.whatsappRow <= 0, p.whatsappRow > 0 && !p.whatsapp.isEmpty());
    }

    private void openChat(Contacts.Person p, String msg, boolean auto, boolean link, boolean another) {
        Intent i = new Intent(Intent.ACTION_VIEW).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (link) i.setData(Uri.parse("whatsapp://send?phone=" + p.whatsapp + (msg.isEmpty() ? "" : "&text=" + Uri.encode(msg))));
        else i.setDataAndType(android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Data.CONTENT_URI, p.whatsappRow),
                "vnd.android.cursor.item/vnd.com.whatsapp.profile");
        try { startActivity(i); } catch (RuntimeException e) { overlay.say("Couldn't open WhatsApp"); return; }
        when(() -> chatBox() != null && rightChat(p), another ? 5000 : 9000, () -> {
            Log.i(TAG, "chat open: " + Private.of(p.name));
            if (msg.isEmpty()) { overlay.say(p.name + "'s chat is open. Say “reply” and your message"); return; }
            later(link ? 500 : 100, () -> {
                AccessibilityNodeInfo box = chatBox();
                if (box != null && !letters(box.getText()).equals(letters(msg))) setText(box, msg);   // replaces any old draft
                when(() -> { AccessibilityNodeInfo b = chatBox(); return b != null && letters(b.getText()).equals(letters(msg)); }, 3000,
                        () -> {
                            Log.i(TAG, "message written");
                            if (!auto) { overlay.say("Written to " + p.name + ". Say “send” to send it"); return; }
                            draft = msg;
                            if (Important.is(this, p.name)) askSend(p.name, msg, () -> pressSend(p, msg));
                            else countdown("Sending to " + p.name, () -> pressSend(p, msg));
                        },
                        () -> overlay.say("Couldn't write the message, so nothing was sent"));
            });
        }, () -> {
            if (another) { Log.i(TAG, "chat didn't open, trying the link"); openChat(p, msg, auto, true, false); return; }
            Log.i(TAG, "chat didn't open, front=" + front());
            overlay.say("Couldn't open " + p.name + "'s chat, so nothing was sent");
        });
    }

    /** For teachers and others marked as important: nothing goes until there's a clear yes. No answer means no. */
    private void askSend(String name, String msg, Runnable go) {
        Runnable not = () -> {
            // The text stays in the box so it can be changed, except in a test, which leaves nothing behind.
            if (TestRun.active(this)) { AccessibilityNodeInfo b = chatBox(); if (b != null) setText(b, ""); }
        };
        asker.confirm("Send to " + name + "?", "“" + msg + "”", "Send", () -> {
            if (TestRun.held(this, "send", "confirmed, to " + name)) { not.run(); overlay.say("Test: sending to " + name + " was held back"); return; }
            go.run();
        }, not, "Not sent. It's still written in the chat");
    }

    private String draft = "";         // what the countdown is about to send

    /** Takes a message out of the box again, because it was in the wrong person's chat. */
    void clearDraft() {
        AccessibilityNodeInfo b = chatBox();
        if (b != null && !draft.isEmpty() && letters(b.getText()).equals(letters(draft))) setText(b, "");
        draft = "";
    }

    /** The name at the top of the chat, checked so a message never goes to someone else's chat. */
    private boolean rightChat(Contacts.Person p) {
        AccessibilityNodeInfo t = node("com\\.whatsapp:id/conversation_contact_name", null);
        if (t == null || t.getText() == null) return true;       // this WhatsApp doesn't say; the link chose the number
        String name = t.getText().toString();
        String digits = name.replaceAll("\\D", "");
        if (digits.length() >= 8) return p.whatsapp.isEmpty() || p.whatsapp.endsWith(digits.substring(digits.length() - 8));
        return letters(name).equalsIgnoreCase(letters(p.name)) || Fuzzy.ratio(Fuzzy.normalize(Contacts.latin(name)), p.plain) >= 0.6
                || Fuzzy.normalize(Contacts.latin(name)).contains(p.plain.split(" ")[0]);
    }

    private void pressSend(Contacts.Person p, String msg) {
        if (TestRun.held(this, "send", "WhatsApp to " + p.name)) return;       // a test that began during the countdown
        AccessibilityNodeInfo box = chatBox();
        if (box == null || !rightChat(p) || !letters(box.getText()).equals(letters(msg))) {
            Log.i(TAG, "not sent: the chat or the text changed");
            overlay.say("Not sent, because the chat changed");
            return;
        }
        if (!press(node("com\\.whatsapp:id/send", "send"))) { overlay.say("Couldn't find the send button. Say “show numbers”"); return; }
        when(() -> { AccessibilityNodeInfo b = chatBox(); return b != null && !letters(b.getText()).equals(letters(msg)); }, 3000,
                () -> { doneForGood("a sent message. Hold it in the chat to delete it"); Log.i(TAG, "sent to " + Private.of(p.name)); overlay.say("Sent to " + p.name); },
                () -> { Log.i(TAG, "send pressed but text still there"); overlay.say("It may not have been sent. Check the chat"); });
    }

    static final String PREF_SMS = "sms_drafts";

    /** Shows the SMS as a draft. Talkpoint never sends one: the person does, in their own SMS app. */
    private void smsPerson(Contacts.Person p, String who, String msg) {
        if (!getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SMS, true)) { overlay.say("SMS is off. Say “text " + who + "” to use WhatsApp"); Log.i(TAG, "sms is switched off"); return; }
        if (p == null || p.phone.isEmpty()) { overlay.say("No phone number for “" + who + "”"); return; }
        startActivity(new Intent(this, DraftActivity.class).putExtra("name", p.name).putExtra("phone", p.phone).putExtra("text", msg).putExtra("whatsapp", p.whatsapp)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        undoScreen("the SMS draft");
        overlay.say("Draft to " + p.name + ". Not sent. Say “tap open in messages”");
        Log.i(TAG, "sms draft shown, nothing sent");
    }

    private AccessibilityNodeInfo smsBox(String msg) {
        final AccessibilityNodeInfo[] out = {null};
        walk((n, b) -> { if (n.isEditable() && letters(n.getText()).equals(letters(msg))) out[0] = n; });
        return out[0];
    }

    /** "reply I'm coming" or "type hello and send", in whatever chat is open. */
    private void typeAndSend(String msg) {
        AccessibilityNodeInfo box = chatBox() != null ? chatBox() : front().equals("com.whatsapp") ? null : editableField();
        if (box != null && (ownLabel(box) + " " + box.getViewIdResourceName()).toLowerCase(Locale.ROOT).contains("search")) box = null;
        if (box == null) { Log.i(TAG, "no chat open to reply in"); overlay.say("Open a chat first"); return; }
        setText(box, msg);
        when(() -> smsBox(msg) != null, 2500, () -> {
            Runnable go = () -> {
                if (TestRun.held(this, "send", "reply")) return;
                if (smsBox(msg) == null) { overlay.say("Not sent, because the screen changed"); return; }
                if (press(node(".*:id/(send|send_message_button|send_button)", "send"))) { doneForGood("a sent message. Hold it in the chat to delete it"); overlay.say("Sent"); } else enter();
            };
            AccessibilityNodeInfo top = node("com\\.whatsapp:id/conversation_contact_name", null);
            String name = top == null || top.getText() == null ? "" : top.getText().toString();
            if (!autoSend()) overlay.say("Written. Say “send” to send it");
            else if (Important.is(this, name)) askSend(name, msg, go);
            else countdown("Sending", go);
        }, () -> overlay.say("Couldn't write that here"));
    }

    // ---- calls

    private void startCall(String who, String how) {
        if (who.matches("\\+?\\d{3,15}")) {
            // A short number may be an emergency line. Apps may not dial those, so it waits in the phone app for "call now".
            if (who.replace("+", "").length() >= 8) asker.number(who); else if (Locked.help(who, false) == null || !helpWhileLocked(who)) dial(who, who, false);
            return;
        }
        // "one one two", and "an ambulance" as long as nobody in the contacts is called that. Nothing is called before "call now".
        String help = how.equals("phone") ? Locked.help(who, guarded() || Contacts.find(who).person == null) : null;
        if (help != null) { startCall(help, how); return; }
        asker.call(who, how);
    }

    /** On a locked phone the usual phone app is behind the lock, but Android's page for emergency calls isn't. False when it isn't locked or that page isn't there. [feature: lock guard] */
    private boolean helpWhileLocked(String number) {
        if (!getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()) return false;
        if (TestRun.held(this, "call", number)) return true;
        try { startActivity(new Intent("com.android.phone.EmergencyDialer.DIAL", Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (RuntimeException e) { Log.i(TAG, "no page for emergency calls: " + e.getClass().getSimpleName()); return false; }
        overlay.say("Ready to call " + number + ". Press the call button, or say “show numbers”");
        return true;
    }

    /** Makes the call. Whoever it is has been confirmed by now. */
    void place(String number, String name) {
        if (TestRun.held(this, "call", name)) { overlay.say("Test: calling " + name + " was held back"); return; }
        if (inCall()) { overlay.say("You're already in a call"); return; }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) { ring(number, name); return; }
        // Android asks once, or not at all when answering calls was already allowed.
        AllowActivity.ask(this, Manifest.permission.CALL_PHONE, ok -> { Log.i(TAG, "may call: " + ok); if (ok) ring(number, name); else dial(number, name, true); });
    }

    private void ring(String number, String name) {
        final TelecomManager tm = getSystemService(TelecomManager.class);
        try { tm.placeCall(Uri.fromParts("tel", number, null), new Bundle()); }
        catch (RuntimeException e) { Log.i(TAG, "can't call directly: " + e); dial(number, name, true); return; }
        overlay.say("Calling " + name + ". Say “hang up” to end it");
        doneForGood("a call");
        keepWindow();
        when(this::inCall, 6000, () -> Log.i(TAG, "call started"), () -> {
            Log.i(TAG, "call not started after 6 s, front=" + front());
            keepWindow();
            if (node(null, ".*\\bsim\\b.*") != null) overlay.say("Which SIM? Say “tap” and its name");
        });
    }

    void whatsappCall(Contacts.Person p, boolean video) {
        Intent i = new Intent(Intent.ACTION_VIEW).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .setDataAndType(android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Data.CONTENT_URI, p.whatsappRow), "vnd.android.cursor.item/vnd.com.whatsapp.profile");
        try { startActivity(i); } catch (RuntimeException e) { overlay.say("Couldn't open WhatsApp"); return; }
        when(() -> chatBox() != null && rightChat(p), 9000, () -> {
            if (TestRun.active(this)) TestRun.ledger(this, "ready", "videoButton=" + (node(null, "video call") != null) + " voiceButton=" + (node(null, "voice call|audio call|call") != null));
            if (TestRun.held(this, "call", p.name + " on WhatsApp")) { overlay.say("Test: calling " + p.name + " was held back"); return; }
            if (!press(node(null, video ? "video call" : "voice call|audio call|call"))) { overlay.say("Couldn't find the call button. Say “show numbers”"); return; }
            overlay.say("Calling " + p.name + ". Say “hang up” to end it");
            doneForGood("a call");
            when(this::inCall, 6000, () -> Log.i(TAG, "whatsapp call started"), () -> {
                Log.i(TAG, "whatsapp call did not start");
                overlay.say("The call didn't start. Say “show numbers” and pick the call button");
            });
            // Some versions ask "Start voice call?" or offer voice and video in a menu.
            later(900, () -> {
                AccessibilityNodeInfo ok = node("com\\.whatsapp:id/.*(voice_call|audio_call).*menu.*|android:id/button1", video ? "video call|start video call" : "call|start voice call");
                if (ok != null && chatBox() == null || node("android:id/button1", null) != null) press(ok);
            });
        }, () -> overlay.say("Couldn't open " + p.name + "'s chat, so no call was made"));
    }

    /** The long way round, for when Talkpoint may not call by itself: the phone app, then its call button. */
    private void dial(String number, String name, boolean press) {
        try { startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (RuntimeException e) { overlay.say("Can't open the phone app"); return; }
        callReadyUntil = SystemClock.uptimeMillis() + 60_000;
        if (!press) { overlay.say("Ready to call " + name + ". Say “call now”"); return; }
        final TelecomManager tm = getSystemService(TelecomManager.class);
        final String dialer = tm == null ? "" : String.valueOf(tm.getDefaultDialerPackage());
        when(() -> front().equals(dialer), 5000, () -> later(400, this::callNow), () -> overlay.say("Ready to call " + name + ". Say “call now”"));
    }

    // ---- searching inside apps

    private static final String[][] SEARCH_LINKS = {
            // app, package, link that opens its search results
            {"maps", "com.google.android.apps.maps", "geo:0,0?q="},
            {"play store", "com.android.vending", "market://search?c=apps&q="},
            {"spotify", "com.spotify.music", "spotify:search:"},
            {"youtube music", "com.google.android.apps.youtube.music", "https://music.youtube.com/search?q="},
            {"amazon", "in.amazon.mShop.android.shopping", "https://www.amazon.in/s?k="},
            {"flipkart", "com.flipkart.android", "https://www.flipkart.com/search?q="},
    };
    private static final String[][] PACKAGES = {
            {"youtube", "com.google.android.youtube"}, {"instagram", "com.instagram.android"}, {"swiggy", "in.swiggy.android"},
            {"zomato", "com.application.zomato"}, {"blinkit", "com.grofers.customerapp"}, {"zepto", "com.zeptoconsumerapp"},
            {"myntra", "com.myntra.android"}, {"telegram", "org.telegram.messenger"}, {"netflix", "com.netflix.mediaclient"},
            {"hotstar", "in.startv.hotstar"}, {"prime video", "com.amazon.avod.thirdpartyclient"}, {"facebook", "com.facebook.katana"},
            {"twitter", "com.twitter.android"}, {"linkedin", "com.linkedin.android"}, {"reddit", "com.reddit.frontpage"},
            {"pinterest", "com.pinterest"}, {"snapchat", "com.snapchat.android"}, {"gmail", "com.google.android.gm"}, {"whatsapp", "com.whatsapp"},
            {"settings", "com.android.settings"},
    };

    private void searchIn(String app, String q, boolean play) {
        if (app.equals("web")) {               // [feature: look up] in an app people search in, there. Otherwise on Google
            String here = front();
            boolean there = false;
            for (String[] l : SEARCH_LINKS) there |= l[1].equals(here);
            for (String[] p : PACKAGES) there |= p[1].equals(here) && !p[0].matches("settings|whatsapp|telegram|gmail|snapchat");
            app = there ? "" : "google";
        }
        if (app.isEmpty()) {
            // No app named: this app's own search if it has one, otherwise Google.
            String here = front();
            if (!here.isEmpty() && !here.equals("com.android.launcher") && !here.contains("systemui") && (searchBar() != null || searchBox() != null)) {
                typeSearch(5, here, q, null);
                return;
            }
            app = "google";
        }
        if (app.equals("google")) {
            try {
                startActivity(new Intent(Intent.ACTION_WEB_SEARCH).setPackage("com.google.android.googlequicksearchbox")
                        .putExtra(android.app.SearchManager.QUERY, q).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                overlay.say("Searching Google for " + q);
            } catch (RuntimeException e) { view("https://www.google.com/search?q=" + Uri.encode(q), null, "Searching Google for " + q); }
            return;
        }
        if (app.equals("youtube") && installed("com.google.android.youtube")) {
            try {
                startActivity(new Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
                overlay.say((play ? "Playing " : "Searching YouTube for ") + q);
                if (play) firstVideo(q);
                return;
            } catch (RuntimeException e) { Log.i(TAG, "youtube search link refused: " + e); }
        }
        for (String[] l : SEARCH_LINKS) {
            if (!l[0].equals(app)) continue;
            if (!installed(l[1])) { overlay.say(cap(app) + " isn't installed"); return; }
            if (play && app.equals("spotify") && playFromSearch(l[1], q)) return;
            if (view(l[2] + Uri.encode(q), l[1], (play ? "Playing " : "Searching " + cap(app) + " for ") + q)) {
                if (play) firstResult(l[1], q);
                return;
            }
        }
        // Everything else: open the app, find its search, type, press search.
        String pkg = null;
        for (String[] p : PACKAGES) if (p[0].equals(app)) pkg = p[1];
        if (pkg != null && !installed(pkg)) pkg = null;
        if (pkg == null) {
            String label = world.app(app);
            if (label != null) pkg = apps.get(label).getPackageName();
        }
        if (pkg == null) { overlay.say(cap(app) + " isn't installed"); return; }
        final String target = pkg, name = cap(app);
        if (!launchFresh(target, true)) return;
        overlay.say("Searching " + name + " for " + q);
        when(() -> front().equals(target) && (searchBar() != null || searchBox() != null), 9000,
                () -> later(400, () -> typeSearch(5, target, q, play ? () -> firstResult(target, q) : null)),
                () -> overlay.say(name + " is open, but I couldn't find its search"));
    }

    private static String cap(String s) { return s.isEmpty() ? s : s.equals("youtube") ? "YouTube" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    /** A text box that is for searching: focused, or labelled as search. */
    private AccessibilityNodeInfo searchBox() {
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f != null && f.isEditable()) return f;
        final AccessibilityNodeInfo[] out = {null};
        walk((n, b) -> {
            if (out[0] == null && n.isEditable() && (ownLabel(n) + " " + n.getViewIdResourceName()).toLowerCase(Locale.ROOT).contains("search")) out[0] = n;
        });
        return out[0];
    }

    private void typeSearch(int tries, String pkg, String q, Runnable then) {
        if (!front().equals(pkg)) { overlay.say("Stopped, because another app opened"); return; }
        AccessibilityNodeInfo box = searchBox();
        if (box == null) {
            AccessibilityNodeInfo bar = searchBar();
            Log.i(TAG, "search: " + (bar == null ? "no search button" : "tapping '" + ownLabel(bar) + "' " + bar.getViewIdResourceName()));
            if (tries <= 0) { overlay.say("Couldn't find where to search. Say “show numbers”"); return; }
            if (bar != null) press(bar);
            later(800, () -> typeSearch(tries - 1, pkg, q, then));
            return;
        }
        if (!box.isFocused()) { box.performAction(AccessibilityNodeInfo.ACTION_CLICK); box.performAction(AccessibilityNodeInfo.ACTION_FOCUS); }
        later(300, () -> {
            AccessibilityNodeInfo b = searchBox();
            if (b == null || !setText(b, q)) { overlay.say("That search box doesn't take typed text"); return; }
            Log.i(TAG, "search: typed in " + b.getViewIdResourceName());
            later(600, () -> {
                AccessibilityNodeInfo c = searchBox();
                boolean went = c != null && Build.VERSION.SDK_INT >= 30 && c.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                if (!went && Build.VERSION.SDK_INT >= 33 && imeConnection() != null) {
                    ((android.accessibilityservice.InputMethod.AccessibilityInputConnection) imeConnection()).performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
                    went = true;
                }
                Log.i(TAG, "search: submitted=" + went);
                overlay.say("Results for " + q);
                if (then != null) then.run();
            });
        });
    }

    /** Opens the first real video in YouTube's results: not an ad, not a channel, not a Short. */
    private void firstVideo(String q) {
        final AccessibilityNodeInfo[] hit = {null};
        final String[] what = {""};
        later(1200, () -> when(() -> {
            hit[0] = null;
            final int[] top = {Integer.MAX_VALUE};
            if (!front().equals("com.google.android.youtube")) return false;
            walk((n, b) -> {
                CharSequence d = n.getContentDescription();
                if (d == null || b.top >= top[0] || b.top < screen().height() / 14) return;
                String s = d.toString().toLowerCase(Locale.ROOT);
                if (!s.matches("(?s).*(\\d+ (second|minute|hour)s?\\b.*|play video).*") || s.length() < 20) return;
                if (s.matches("(?s).*(sponsored|\\bad\\b|play short|\\bmix\\b|playlist).*")) return;
                top[0] = b.top; hit[0] = n; what[0] = d.toString();
            });
            return hit[0] != null;
        }, 8000, () -> {
            Log.i(TAG, "first video: " + Private.of(what[0]));
            press(hit[0]);
            overlay.say("Playing " + what[0].replaceAll(" - .*", ""));
        }, () -> overlay.say("Results are up. Say “tap” and the video's name")));
    }

    private boolean playFromSearch(String pkg, String q) {
        try {
            startActivity(new Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(pkg)
                    .putExtra(android.app.SearchManager.QUERY, q).putExtra(android.provider.MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) { return false; }
        overlay.say("Playing " + q);
        later(3500, () -> {
            if (!((AudioManager) getSystemService(AUDIO_SERVICE)).isMusicActive()) firstResult(pkg, q);
        });
        return true;
    }

    /** Taps the first result that has the words in it. */
    private void firstResult(String pkg, String q) {
        final AccessibilityNodeInfo[] hit = {null};
        later(1200, () -> when(() -> {
            hit[0] = null;
            if (!front().equals(pkg)) return false;
            final int[] top = {Integer.MAX_VALUE};
            walk((n, b) -> {
                if (n.isEditable() || b.top >= top[0] || b.top < screen().height() / 8) return;
                String l = ownLabel(n);
                if (l.isEmpty() || Fuzzy.score(q, l) < 0.72) return;
                top[0] = b.top; hit[0] = n;
            });
            return hit[0] != null;
        }, 6000, () -> { Log.i(TAG, "first result: " + Private.of(ownLabel(hit[0]))); press(hit[0]); overlay.say("Opened " + ownLabel(hit[0])); },
                () -> overlay.say("Results are up. Say “tap” and its name")));
    }

    /** Fills in where to go. The person picks and pays for the ride themselves. */
    private void ride(String app, String place) {
        String pkg = app.equals("ola") ? "com.olacabs.customer" : app.equals("rapido") ? "com.rapido.passenger" : "com.ubercab";
        if (!installed(pkg)) { overlay.say(cap(app) + " isn't installed"); return; }
        if (app.equals("uber")) view("uber://?action=setPickup&pickup=my_location&dropoff[formatted_address]=" + Uri.encode(place), pkg,
                "Uber to " + place + ". You choose and confirm the ride");
        else { launchFresh(pkg, false); overlay.say(cap(app) + " is open. It doesn't let me fill in the place"); }
    }

    // ---- sound, answers, reminders, camera, settings

    /** reel: it's one of those that fill the screen, where the next one comes with a swipe and not with the music keys. */
    private void media(String what, boolean reel) {
        if (reel && what.matches("next|previous")) {                                                  // [feature: media filter]
            scroll("scroll", what.equals("next") ? "down" : "up", null);
            overlay.say(what.equals("next") ? "Next reel" : "Previous reel");
            return;
        }
        if (what.equals("pause")) pausedAt = SystemClock.uptimeMillis();
        else if (TestRun.held(this, "sound", "media key " + what)) return;
        Rect r = what.matches("pause|play") ? reelInFront() : null;
        if (r != null) { touchReel(r, what.equals("pause")); return; }
        int k = what.equals("pause") ? android.view.KeyEvent.KEYCODE_MEDIA_PAUSE : what.equals("play") ? android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                : what.equals("next") ? android.view.KeyEvent.KEYCODE_MEDIA_NEXT : android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        mediaKey(k);
        overlay.say(what.equals("pause") ? "Paused" : what.equals("play") ? "Playing" : what.equals("next") ? "Next" : "Previous");
    }

    /** Reels or Shorts are in front. Instagram has nothing that the music keys could do. [feature: media filter] */
    private boolean reels() {
        String app = front();
        if (app.equals("com.instagram.android")) return true;
        AccessibilityNodeInfo r = app.equals("com.google.android.youtube") ? getRootInActiveWindow() : null;
        if (r != null) for (String id : new String[] {"reel_recycler", "reel_player_page_container", "reel_watch_player"})
            for (AccessibilityNodeInfo n : r.findAccessibilityNodeInfosByViewId(app + ":id/" + id)) if (n != null && n.isVisibleToUser()) return true;
        return false;
    }

    /** Where the reel is that fills the screen in Instagram, or null. [feature: media filter] */
    private Rect reelInFront() {
        AccessibilityNodeInfo r = front().equals("com.instagram.android") ? getRootInActiveWindow() : null;
        if (r != null) for (AccessibilityNodeInfo n : r.findAccessibilityNodeInfosByViewId("com.instagram.android:id/clips_viewer_view_pager")) {
            Rect b = new Rect(), scr = screen();
            if (n == null || !n.isVisibleToUser()) continue;
            n.getBoundsInScreen(b);
            if (b.intersect(scr) && b.width() > 0.9 * scr.width() && b.height() > 0.6 * scr.height()) return b;
        }
        return null;
    }

    /** Instagram doesn't listen to the music keys. Since March 2026 one touch stops a reel, and the next one lets it go on. [feature: media filter] */
    private void touchReel(Rect r, boolean stop) {
        final AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        final boolean before = am.isMusicActive();
        if (!stop && before) { overlay.say("It's playing"); return; }
        gestureTap(r.centerX(), r.centerY(), Action.TAP);
        main.postDelayed(() -> {
            String say = MediaPlan.touched(stop, before, am.isMusicActive());
            if (say == null) gestureTap(r.centerX(), r.centerY(), Action.TAP);
            overlay.say(say == null ? "Paused" : say);
        }, 900);
    }

    private void mediaKey(int k) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k));
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, k));
    }

    /**
     * "Rewind 30 seconds". Exact when Android tells Talkpoint where the song is (SoundAccess). Without
     * that: the double tap at the side of a YouTube video, 10 seconds each, or the player's own keys.
     */
    private void seek(int seconds) {
        final String far = Say.span(Math.abs(seconds)), way = seconds < 0 ? "Back " : "Ahead ";
        final android.media.session.MediaController player = SoundAccess.player(this);
        if (player != null) {
            final long[] j = SoundAccess.jump(player, seconds * 1000L);
            Log.i(TAG, "jump in " + player.getPackageName() + (j == null ? ": can't" : ": " + SoundAccess.clock(j[0]) + " -> " + SoundAccess.clock(j[1])));
            if (j != null) {
                if (TestRun.held(this, "sound", way + far + ", exact")) return;
                player.getTransportControls().seekTo(j[1]);
                undoWith("that jump", () -> player.getTransportControls().seekTo(j[0]));
                overlay.say(way + far + ", to " + SoundAccess.clock(j[1]));
                return;
            }
        }
        if (TestRun.held(this, "sound", way + far + ", " + (front().equals("com.google.android.youtube") ? "double taps" : "keys"))) return;
        int times = Math.max(1, Math.min(30, Math.round(Math.abs(seconds) / 10f)));
        AccessibilityNodeInfo video = front().equals("com.google.android.youtube") ? node(".*:id/(watch_player|player_view|player_fragment_container|watch_while_time_bar_view_overlay)", null) : null;
        if (video != null) {
            Rect b = new Rect();
            video.getBoundsInScreen(b);
            final int x = seconds < 0 ? b.left + b.width() / 5 : b.right - b.width() / 5, y = b.centerY();
            through((times + 1) * 150L, () -> taps(x, y, times + 1));             // two taps are the first 10 seconds, each one after that 10 more
            overlay.say(way + Say.span(times * 10));
            return;
        }
        for (int i = 0; i < times; i++) main.postDelayed(() -> mediaKey(seconds < 0 ? android.view.KeyEvent.KEYCODE_MEDIA_REWIND : android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD), i * 120L);
        overlay.say(SoundAccess.allowed(this) ? "Asked the player to go " + way.trim().toLowerCase(Locale.ROOT) : "Asked the player. For exact jumps, turn on exact rewind in Controls");
    }

    private void taps(int x, int y, int n) {
        for (int from = 0; from < n; from += 8) {               // Android takes 10 strokes at most in one gesture
            GestureDescription.Builder g = new GestureDescription.Builder();
            for (int i = 0; i < Math.min(8, n - from); i++) { Path p = new Path(); p.moveTo(x, y); g.addStroke(new GestureDescription.StrokeDescription(p, i * 150L, 40)); }
            final GestureDescription one = g.build();
            main.postDelayed(() -> dispatchGesture(one, null, null), from * 150L);
        }
    }

    private static final Object[][] STREAMS = {
            {"media", AudioManager.STREAM_MUSIC, "Volume"}, {"ringtone", AudioManager.STREAM_RING, "Ringtone volume"},
            {"notification", AudioManager.STREAM_NOTIFICATION, "Notification volume"}, {"alarm", AudioManager.STREAM_ALARM, "Alarm volume"},
            {"call", AudioManager.STREAM_VOICE_CALL, "Call volume"},
    };

    /** Changes the main volume, or the one that was named: alarm, notification, ringtone, call, or all of them. */
    private void setVolume(OneShot o) {
        if (off(Features.SOUND)) return;
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am.isMusicActive() && TestRun.held(this, "volume", "something is playing")) return;
        String which = o.who;
        // During a call, plain "louder" means the call.
        if (which.isEmpty()) which = am.getMode() == AudioManager.MODE_IN_CALL || am.getMode() == AudioManager.MODE_IN_COMMUNICATION ? "call" : "media";
        // On silent, the ringtone and notification sliders are locked. Naming one means the person wants it heard.
        final int ringer = am.getRingerMode();
        boolean named = which.equals("ringtone") || which.equals("notification");
        boolean wantsSound = o.n > 0 || o.n < 0 && o.app.startsWith("up");
        if (named && ringer != AudioManager.RINGER_MODE_NORMAL) {
            if (!wantsSound) { overlay.say("Already off. Your phone is on " + (ringer == AudioManager.RINGER_MODE_SILENT ? "silent" : "vibrate")); return; }
            if (!silentAccess()) { askForSilentAccess(() -> setVolume(o)); return; }
            am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        }
        final List<Level> plan = new ArrayList<>();
        boolean silentKept = false;
        for (Object[] st : STREAMS) {
            // "All" is the four sliders the phone shows. The call volume only when it's asked for.
            if (!st[0].equals(which) && !(which.equals("all") && !st[0].equals("call"))) continue;
            int stream = (Integer) st[1];
            boolean locked = ringer != AudioManager.RINGER_MODE_NORMAL && (stream == AudioManager.STREAM_RING || stream == AudioManager.STREAM_NOTIFICATION);
            if (locked && which.equals("all")) { silentKept = true; continue; }
            plan.add(new Level(am, stream, (String) st[2], o));
        }
        final boolean kept = silentKept, all = which.equals("all");
        final Runnable done = () -> {
            StringBuilder say = new StringBuilder();
            final List<Level> changed = new ArrayList<>();
            for (Level l : plan) {
                if (l.now() != l.was) changed.add(l);
                Log.i(TAG, l.name + " " + l.was + " -> " + l.now() + " of " + l.max + (l.tries > 1 ? " after " + l.tries + " tries" : ""));
                say.append(say.length() > 0 ? ". " : "").append(l.result());
            }
            if (kept) say.append(say.length() > 0 ? ". " : "").append("Ringtone and notifications stay on silent");
            if (!changed.isEmpty()) undoWith("the volume change", () -> {
                move(changed, true, () -> { if (am.getRingerMode() != ringer) try { am.setRingerMode(ringer); } catch (SecurityException ignored) {} });
            });
            overlay.say(all ? say.toString().replace("Volume ", "Media ").replace(" volume", "") : say.toString());
        };
        move(plan, false, done);
    }

    /** Moves the sliders to where they should go, or back. If the phone drops the change, does it from the front. */
    private void move(List<Level> plan, boolean back, Runnable done) {
        for (Level l : plan) l.moved = false;
        if (moved(plan, back)) { done.run(); return; }
        flows++;                             // the next step of a list waits for this
        final int mine = flowGeneration;
        FrontActivity.run(this, () -> moved(plan, back), () -> { if (mine == flowGeneration) flows--; done.run(); });
    }

    private static boolean moved(List<Level> plan, boolean back) {
        boolean ok = true;
        for (Level l : plan) {
            int goal = back ? l.was : l.to, from = l.now();
            if (l.moved || l.refused || from == goal) continue;
            l.set(goal);
            // Plain "louder" works like the phone's own volume key, which it allows from behind another app.
            if (l.now() == from && l.key) pressKey(l, back);
            l.moved = l.now() != from;
            if (l.stream == AudioManager.STREAM_MUSIC) ok &= l.moved || l.refused;
        }
        return ok;
    }

    private static void pressKey(Level l, boolean back) {
        try { l.am.adjustStreamVolume(l.stream, l.up != back ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); } catch (SecurityException e) { l.refused = true; }
    }

    /** One slider: where it was and where it should go. */
    private static final class Level {
        final AudioManager am;
        final int stream, max, min, was, to;
        final boolean up, key;        // key: one step up or down, with no amount given
        final String name, note;
        boolean refused, moved;
        int tries;

        Level(AudioManager a, int s, String n, OneShot o) {
            am = a; stream = s; name = n;
            max = am.getStreamMaxVolume(stream);
            min = Build.VERSION.SDK_INT >= 28 ? am.getStreamMinVolume(stream) : 0;
            was = am.getStreamVolume(stream);
            up = o.app.startsWith("up");
            key = o.n < 0 && o.text.isEmpty();
            int next;
            String extra = "";
            if (o.n >= 0) next = Math.round(max * o.n / 100f);
            else if (o.text.isEmpty()) next = was + (up ? 1 : -1) * Math.max(1, Math.round(max / 15f));
            else {
                int by = Integer.parseInt(o.text);
                next = o.app.endsWith("steps") ? was + (up ? by : -by) : Math.round(was + (up ? 1 : -1) * max * by / 100f);
                // Asking for less than one of the phone's own steps still moves one.
                if (next == was) { next = was + (up ? 1 : -1); extra = ". The smallest step here is " + Math.round(100f / max) + "%"; }
            }
            to = Math.max(min, Math.min(max, next));
            note = extra;
        }

        int now() { return am.getStreamVolume(stream); }

        void set(int v) {
            tries++;
            try { am.setStreamVolume(stream, v, AudioManager.FLAG_SHOW_UI); } catch (SecurityException e) { refused = true; }
        }

        String result() {
            int now = now();
            if (refused) return "Do Not Disturb is stopping me from changing the " + name.toLowerCase(Locale.ROOT);
            if (now == was && was != to) return name + " can't be changed right now";
            if (now == was && now >= max) return name + " is already full";
            if (now == was && now <= min && !up) return name + " is already at its lowest";
            if (now == 0) return name.equals("Volume") ? "Muted" : name + " off";
            return name + " " + Math.round(100f * now / max) + "%" + note;
        }
    }

    private void ringer(String mode) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        final int was = am.getRingerMode();
        int next = mode.equals("vibrate") ? AudioManager.RINGER_MODE_VIBRATE : mode.equals("silent") ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
        try { am.setRingerMode(next); } catch (SecurityException e) { askForSilentAccess(() -> ringer(mode)); return; }
        if (was != next) undoWith("that", () -> am.setRingerMode(was));
        Log.i(TAG, "ringer " + was + " -> " + am.getRingerMode());
        overlay.say(next == AudioManager.RINGER_MODE_VIBRATE ? "Phone on vibrate" : next == AudioManager.RINGER_MODE_SILENT ? "Phone on silent" : "Phone will ring");
    }

    private boolean silentAccess() { return getSystemService(android.app.NotificationManager.class).isNotificationPolicyAccessGranted(); }

    /** Android only lets an app take the phone in or out of silent once the person allows it. */
    private void askForSilentAccess(Runnable again) {
        if (silentAccess()) { overlay.say("Your phone doesn't let me change that right now"); return; }
        allowed("silent mode", false, new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                "Allow Talkpoint here, so it can change silent mode", this::silentAccess, again);
    }

    private void info(OneShot o) {
        java.util.Date now = new java.util.Date();
        String s;
        switch (o.app) {
            case "time": s = "It's " + new java.text.SimpleDateFormat("h:mm a", Locale.ENGLISH).format(now); break;
            case "date": s = "It's " + new java.text.SimpleDateFormat("EEEE, d MMMM", Locale.ENGLISH).format(now); break;
            case "battery": {
                android.os.BatteryManager bm = getSystemService(android.os.BatteryManager.class);
                s = "Battery is at " + bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) + "%" + (bm.isCharging() ? ", charging" : "");
                break;
            }
            case "volume": {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                StringBuilder b = new StringBuilder();
                for (Object[] st : STREAMS) {
                    if (st[0].equals("call")) continue;
                    b.append(b.length() == 0 ? "Media " : ", " + st[0] + " ").append(Math.round(100f * am.getStreamVolume((Integer) st[1]) / am.getStreamMaxVolume((Integer) st[1]))).append("%");
                }
                s = b.toString();
                break;
            }
            default: s = o.text.startsWith("You") ? o.text : "That's " + o.text;
        }
        speak(s);
        overlay.say(s);
        Log.i(TAG, "answered: " + Private.of(s));
    }

    private long speakingUntil;

    static final String PREF_SPEAKER = "speak_on_speaker";

    private boolean speakerAllowed() { return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_SPEAKER, false); }

    /** Where sound would come out if it isn't the phone's own speaker, or "". */
    static String headphones(Context c) {
        for (android.media.AudioDeviceInfo d : ((AudioManager) c.getSystemService(AUDIO_SERVICE)).getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES: case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET: return "wired";
                case 22: return "usb";                 // TYPE_USB_HEADSET
                case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: case 26: return "bluetooth";      // and TYPE_BLE_HEADSET
                case 23: return "hearing aid";         // TYPE_HEARING_AID
                default:
            }
        }
        return "";
    }

    /** The engine takes 4000 letters at once, and says nothing at all when there are more. So a long note is read up to the end of a sentence before that. */
    private static final int SPOKEN = 3900;

    /** Says something aloud, but never over the phone's speaker unless the person turned that on. */
    private void speak(String all) {
        final String s = all.length() <= SPOKEN ? all : all.substring(0, SPOKEN).replaceFirst("(?s)^(.{1500,}[.!?]) .*$", "$1");
        if (!Features.on(this, Features.ALOUD) || examOn(this) || panicked(this)) { Log.i(TAG, "not spoken: switched off"); return; }
        String to = headphones(this);
        boolean may = !to.isEmpty() || speakerAllowed();
        if (TestRun.held(this, "speech", "headphones=" + (to.isEmpty() ? "none" : to) + " allowed=" + may + " letters=" + s.length())) return;
        if (!may) { Log.i(TAG, "not spoken: no headphones"); return; }
        if (micIsOff() && to.isEmpty()) { Log.i(TAG, "not spoken while the microphone is off"); return; }
        speakingUntil = SystemClock.uptimeMillis() + 1200 + s.length() * 75L;
        if (to.isEmpty()) roomIgnoredUntil = Math.max(roomIgnoredUntil, speakingUntil);         // it would hear itself. Out of headphones it can't
        if (tts == null) tts = new TextToSpeech(this, st -> { if (st == TextToSpeech.SUCCESS && tts != null) sayNow(s); });
        else sayNow(s);
    }

    private void sayNow(String s) {
        // The engine can take a second to start. Look again, in case the headphones came out meanwhile.
        if (headphones(this).isEmpty() && !speakerAllowed()) { Log.i(TAG, "not spoken: headphones came out"); speakingUntil = 0; return; }
        tts.setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build());
        if (tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "t") != TextToSpeech.SUCCESS) { Log.w(TAG, "not spoken: the engine didn't take it"); speakingUntil = 0; roomIgnoredUntil = Math.min(roomIgnoredUntil, SystemClock.uptimeMillis()); }
    }

    private void stopSpeaking() {
        if (tts != null) tts.stop();
        speakingUntil = 0;
        roomIgnoredUntil = 0;
        overlay.say("Stopped");
    }

    private void read(String what) {
        if (what.equals("notifications")) global(GLOBAL_ACTION_NOTIFICATIONS, "Reading notifications");
        later(what.equals("notifications") ? 1200 : 200, () -> {
            final java.util.LinkedHashSet<String> lines = new java.util.LinkedHashSet<>();
            walk((n, b) -> {
                CharSequence x = n.getText();
                if (x == null || n.isPassword() || x.toString().trim().length() < 2) return;
                lines.add(x.toString().trim());
            });
            StringBuilder b = new StringBuilder();
            for (String l : lines) { if (b.length() > 1500) break; b.append(l).append(". "); }
            if (b.length() == 0) { overlay.say("Nothing to read here. If it's a picture, say “read this picture”"); return; }
            speak(b.toString());
            overlay.say("Reading. Say “stop” to stop");
            Log.i(TAG, "reading " + lines.size() + " lines");
        });
    }

    private void remind(OneShot o) {
        Intent i;
        String when;
        if (o.n > 0) {
            if (o.n > 24 * 60) { overlay.say("I can only set reminders for the next 24 hours"); return; }
            i = new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, o.n * 60);
            when = "in " + (o.n % 60 == 0 ? o.n / 60 + (o.n == 60 ? " hour" : " hours") : o.n + (o.n == 1 ? " minute" : " minutes"));
        } else {
            java.util.Calendar c = java.util.Calendar.getInstance();
            int now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE), h = o.hour;
            // "at 6" with no am or pm: the next 6 o'clock.
            if (!o.on && h < 12 && !o.app.equals("tomorrow") && h * 60 + o.minute <= now && (h + 12) * 60 + o.minute > now) h += 12;
            // The clock app rings at the next such time, which may not be tomorrow.
            if (o.app.equals("tomorrow") && h * 60 + o.minute > now) { overlay.say("I can only set reminders for the next 24 hours"); return; }
            i = new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, o.minute);
            when = String.format(Locale.ROOT, "at %d:%02d %s", h % 12 == 0 ? 12 : h % 12, o.minute, h < 12 ? "am" : "pm");
        }
        if (TestRun.held(this, "reminder", when + ": " + o.text)) return;
        doneForGood("a reminder. Delete it in the Clock app");
        startActivity(i.putExtra(AlarmClock.EXTRA_MESSAGE, o.text).putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        overlay.say("Reminder " + when + ": " + o.text);
    }

    private void photo(String what) {
        boolean video = what.equals("video");
        if (TestRun.held(this, "camera", what)) return;
        try {
            startActivity(new Intent(video ? android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA : android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) { overlay.say("Couldn't open the camera"); return; }
        overlay.say(video ? "Starting a video" : "Taking a photo");
        final String shutter = "shutter.*|take (a )?(photo|picture).*|capture.*|(start )?record(ing)?.*|(photo|camera|video) (shutter|button|capture).*";
        when(() -> node(".*(shutter|capture_button).*", shutter) != null, 5000, () -> later(900, () -> {
            if (!what.equals("selfie")) { press(node(".*(shutter|capture_button).*", shutter)); overlay.say(video ? "Recording" : "Photo taken"); return; }
            press(node(".*(switch_camera|camera_switch|flip).*", ".*(switch|flip|front).*camera.*|.*camera (switch|flip).*"));
            later(1500, () -> { press(node(".*(shutter|capture_button).*", shutter)); overlay.say("Selfie taken"); });
        }), () -> overlay.say("Camera is open. I couldn't find its button, say “show numbers”"));
    }

    /** Opens the setting, flips its switch if needed, and comes back. */
    private void flip(String what, boolean on) {
        final String name = what.equals("wifi") ? "Wi-Fi" : "Bluetooth";
        startActivity(new Intent(what.equals("wifi") ? Settings.ACTION_WIFI_SETTINGS : Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        overlay.say("Turning " + name + (on ? " on" : " off"));
        final AccessibilityNodeInfo[] sw = {null};
        when(() -> {
            sw[0] = null;
            walk((n, b) -> { if (sw[0] == null && n.isCheckable()) sw[0] = n; });
            return sw[0] != null;
        }, 5000, () -> {
            boolean was = sw[0].isChecked();
            Log.i(TAG, name + " switch is " + (was ? "on" : "off"));
            if (was != on) { press(sw[0]); undoWith("turning " + name + (on ? " on" : " off"), () -> flip(what, !on)); }
            later(1000, () -> { performGlobalAction(GLOBAL_ACTION_BACK); overlay.say(name + (was == on ? " was already " : " is ") + (on ? "on" : "off")); });
        }, () -> overlay.say("Opened " + name + ". Say “show numbers” to flip it"));
    }

    // ---- lists of steps

    private int listGeneration;
    private boolean listRunning;

    private void runList(List<String> steps, int i) {
        if (i == 0) listGeneration++;
        final int mine = listGeneration;
        listRunning = i < steps.size();
        if (i >= steps.size()) { overlay.say("Done"); return; }
        Log.i(TAG, "list " + (i + 1) + "/" + steps.size() + ": " + Private.of(steps.get(i)));
        inList = true;
        try { handle(java.util.Collections.singletonList(steps.get(i))); }
        catch (RuntimeException e) { Log.i(TAG, "list step failed: " + e); }
        finally { inList = false; }
        // The next step waits until this one is finished and its screen has settled.
        final long started = SystemClock.uptimeMillis();
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (mine != listGeneration) return;
                if (picker.busy() && SystemClock.uptimeMillis() - started < 130_000) { main.postDelayed(this, 300); return; }       // [feature: select several] twenty messages take a while
                if (flows > 0 && SystemClock.uptimeMillis() - started < 40_000) { main.postDelayed(this, 300); return; }
                main.postDelayed(() -> { if (mine == listGeneration) runList(steps, i + 1); }, 700);
            }
        }, 900);
    }

    private void step(String command) {
        inSteps = true;
        try { handle(java.util.Collections.singletonList(command)); }
        catch (RuntimeException e) { Log.i(TAG, "step failed: " + e); }
        finally { inSteps = false; }
    }

    private void doAction(Brain.Call c, boolean ai) {
        if (testing() && c.name.matches("send_whatsapp|call_contact|set_alarm|set_timer|do_steps")) {
            String who = arg(c, "contact");
            Contacts.Found f = who.isEmpty() ? null : Contacts.find(who);
            Log.i(TAG, "DRY " + c.name + " " + c.args + (f == null ? "" : " contact=" + (f.person != null ? "found"
                    : !f.several.isEmpty() ? "several" : Contacts.ready() ? "none" : "no access") + String.format(Locale.ROOT, " %.2f", f.score)));
            return;
        }
        if (off(Features.of(c.name, arg(c, "setting")))) return;
        switch (c.name) {
            case "open_app": {
                String app = arg(c, "app");
                if (app.isEmpty()) break;
                if (app.matches("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+")) { launchFresh(app, false); return; }   // com.whatsapp
                inSteps = true;
                try { open(app, true); } finally { inSteps = false; }
                return;
            }
            case "send_whatsapp": {
                String who = arg(c, "contact"), msg = arg(c, "message");
                if (who.isEmpty()) break;
                person(who, "message", p -> messagePerson(p, who, msg, !ai && autoSend()));
                return;
            }
            case "call_contact": {
                String who = arg(c, "contact");
                if (who.isEmpty()) break;
                startCall(who, "whatsapp".equalsIgnoreCase(arg(c, "app")) ? "whatsapp" : "phone");
                return;
            }
            case "phone_setting": phoneSetting(arg(c, "setting").toLowerCase(Locale.ROOT)); return;
            case "set_alarm": {
                int h = intArg(c, "hour", -1), m = intArg(c, "minute", 0);
                if (h < 0 || h > 23 || m < 0 || m > 59) break;
                if (TestRun.held(this, "reminder", String.format(Locale.ROOT, "alarm %d:%02d", h, m))) return;
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                overlay.say(String.format(Locale.ROOT, "Alarm for %d:%02d", h, m));
                return;
            }
            case "set_timer": {
                int min = intArg(c, "minutes", -1);
                if (min <= 0 || min > 24 * 60) break;
                if (TestRun.held(this, "reminder", "timer " + min + " min")) return;
                Intent i = new Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, min * 60).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                overlay.say("Timer for " + min + (min == 1 ? " minute" : " minutes"));
                return;
            }
            case "do_steps": {
                List<String> steps = new ArrayList<>();
                for (String s : arg(c, "steps").split("(?i)\\s*(?:,|;|\\band then\\b|\\bthen\\b)\\s*")) {
                    String st = s.trim();
                    if (st.isEmpty()) continue;
                    // Never let the AI send, call or delete on its own: the user says those.
                    if (st.matches("(?i)(send|answer|call|hang up|delete|pay|buy|confirm).*")) {
                        overlay.say("Stopped before “" + st + "”. Say it yourself to do it");
                        break;
                    }
                    steps.add(st);
                }
                if (steps.isEmpty()) break;
                runSteps(steps, 1500, "Done");
                return;
            }
        }
        overlay.say("Not sure what to do with that");
    }

    /** Opens an app at its start screen (not in the middle of some old chat). */
    private boolean launchFresh(String pkg, boolean clearTask) { return actions.opens(pkg) || startApp(pkg, clearTask); }          // [feature: record action]

    private boolean startApp(String pkg, boolean clearTask) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) { overlay.say("That app isn't installed"); return false; }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | (clearTask ? Intent.FLAG_ACTIVITY_CLEAR_TASK : 0));
        clearMarks();
        startActivity(i);
        return true;
    }

    private void phoneSetting(String s) {
        if (s.startsWith("flashlight")) {
            try {
                CameraManager cm = getSystemService(CameraManager.class);
                String cam = null;
                for (String id : cm.getCameraIdList()) {
                    Boolean flash = cm.getCameraCharacteristics(id).get(
                            android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    if (Boolean.TRUE.equals(flash)) { cam = id; break; }
                }
                if (cam == null) { overlay.say("This phone has no flashlight"); return; }
                boolean on = !s.endsWith("off");
                cm.setTorchMode(cam, on);
                undoWith("the flashlight change", () -> phoneSetting(on ? "flashlight off" : "flashlight on"));
                overlay.say(on ? "Flashlight on" : "Flashlight off");
            } catch (Exception e) { overlay.say("Couldn't use the flashlight"); }
            return;
        }
        String action;
        switch (s) {
            case "wifi": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS; break;
            case "bluetooth": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "mobile data": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_INTERNET_CONNECTIVITY : Settings.ACTION_DATA_ROAMING_SETTINGS; break;
            case "airplane mode": action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
            case "brightness": action = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "sound": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_VOLUME : Settings.ACTION_SOUND_SETTINGS; break;
            case "battery": action = Intent.ACTION_POWER_USAGE_SUMMARY; break;
            case "location": action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
            default: overlay.say("Not sure which setting"); return;
        }
        clearMarks();
        startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        overlay.say("Opening " + s);
    }

    /** Runs Talkpoint commands one after another, giving each screen time to appear. */
    private void runSteps(List<String> steps, long gapMs, String doneMsg) {
        main.postDelayed(() -> runStep(steps, 0, gapMs, doneMsg), gapMs);
    }

    private void runStep(List<String> steps, int i, long gapMs, String doneMsg) {
        if (i >= steps.size()) { if (doneMsg != null) overlay.say(doneMsg); return; }
        String step = steps.get(i);
        Log.i(TAG, "step " + (i + 1) + "/" + steps.size() + ": " + Private.of(step));
        inSteps = true;
        try { handle(java.util.Collections.singletonList(step)); }
        catch (RuntimeException e) { Log.i(TAG, "step failed: " + e); }
        finally { inSteps = false; }
        main.postDelayed(() -> runStep(steps, i + 1, gapMs, doneMsg), gapMs);
    }

    private long cancelledAt;

    /** Ends the current listening round. Android then reports a "client" error for it, which we ignore. */
    private void cancelRound() {
        cancelledAt = SystemClock.uptimeMillis();
        ownMic.close();
        ownNow = false;
        if (rec != null) try { rec.cancel(); } catch (RuntimeException ignored) {}
    }

    private void resetRecognizer() {
        if (rec != null) {
            cancelRound();
            rec.destroy();
            rec = null;
        }
    }

    // ------------------------------------------------------------------ commands

    private static final Pattern MOVE = Pattern.compile(
            "^(?:move |go )?(?:cursor |pointer )?(up|down|left|right)( a bit| a little| a lot| more| slightly)?$");
    private static final Pattern SCROLL = Pattern.compile(
            "^(scroll|swipe|page|flick) (up|down|left|right)( a bit| a little| a lot| more)?$");
    private static final Pattern SCROLL_END = Pattern.compile(
            "^(?:scroll |swipe |go |jump )(?:all the way )?(?:up |down )?(?:to )?(?:the )?(?:very )?(top|start|bottom|end)(?: of (?:the |this )?(?:page|screen|list))?$");
    private static final Pattern TYPE = Pattern.compile("^(?:type|write|dictate|enter text) (.+)$");
    private static final Pattern OPEN = Pattern.compile("^(?:open|launch|start) (app |the app )?(.+)$");
    private static final Pattern TAP_NAME = Pattern.compile(
            "^(press and hold|long press|double tap|go to|tap|click|press|select|touch|hit|choose)(?: on)?(?: the)? (.+?)(?: button| icon)?$");
    private static final Pattern NUM_ACTION = Pattern.compile(
            "^(tap|click|press|select|choose|pick|long press|double tap|open)? ?(.+)$");

    /** After "call dad": the call is made only when the person says so. */
    private static final Pattern CALL_NOW = Pattern.compile("^(?:yes )?(?:please )?(?:call now|yes call|make the call|place the call|start the call|dial now)$");
    private long callReadyUntil;

    private void callNow() {
        if (SystemClock.uptimeMillis() > callReadyUntil) { overlay.say("Say “call” and a name first"); return; }
        if (TestRun.held(this, "call", "call now")) return;
        final Target[] best = {null};
        final StringBuilder seen = new StringBuilder();
        walk((n, b) -> {
            if (!n.isClickable() && !n.isFocusable()) return;
            String id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName().replaceAll(".*/", "");
            String label = Fuzzy.normalize(ownLabel(n));
            double v = label.matches("(call|dial|voice call|audio call|call now|place call)") ? 1
                    : id.matches(".*(dialpad_floating_action_button|dial_button|call_button|btn_call|voice_call).*") ? 0.95
                    : label.matches("(call|dial|voice call) .*") ? 0.8 : 0;
            if (v == 0) { if (label.matches(".*\\b(call|dial|sim)\\b.*")) seen.append(label).append(" #").append(id).append("; "); return; }
            Target t = new Target(n, new Rect(b), label.isEmpty() ? "call" : label);
            t.score = v;
            if (best[0] == null || v > best[0].score) best[0] = t;
        });
        if (best[0] == null) {
            Log.i(TAG, "no call button; saw " + Private.of(seen));
            overlay.say("Couldn't find the call button. Say “show numbers” and pick it");
            return;
        }
        callReadyUntil = 0;
        act(best[0], Action.TAP);
        doneForGood("a call");
        overlay.say("Calling. Say “hang up” to end it");
    }

    private static final Pattern NAMES_SCREEN = Pattern.compile("^(?:open |show |go to )?(?:(?:my |the )?(?:learned |learnt )names|names screen|names (?:page|settings))$|^(?:learn|teach(?: you)?|train|fix) (?:a |my |the |some )?(?:new )?(?:names?|contacts?)$");

    private static final Pattern UPDATE = Pattern.compile("^(?:check|look|search) for (?:an |any |a |the )?(?:new |latest |app |talkpoint )*(?:updates?|versions?)(?: (?:for|of) (?:talkpoint|the app|yourself))?$"
            + "|^(?:update|upgrade) (?:talkpoint|yourself|the app|this app|the talkpoint app)$|^(?:install|get|download) (?:the |your |an )?(?:new |latest |talkpoint |app )*(?:update|version)(?: of talkpoint)?$"
            + "|^(?:is there|do you have|any) (?:an |a |any )?(?:new )?(?:updates?|versions?)(?: (?:for|of) (?:talkpoint|yourself))?$");

    // ---------------------------------------------------------------- the laptop [feature: laptop]

    private final java.util.concurrent.ExecutorService cable = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final Pattern PAIR_LAPTOP = Pattern.compile("^(?:pair|connect|connect to|set up|add|link)(?: with| to)?(?: my| the| a)? (?:laptop|computer|pc)$|^(?:open )?laptop (?:page|settings)$");

    /**
     * "open WhatsApp on Blue PC" is for the laptop, and nothing here may act on it. "…on my phone" goes on without those words.
     * Returns what's left to do here, or null when it's been taken care of.
     */
    private List<String> laptopSaid(List<String> heard) {
        if (sleeping || inPassword || !Features.on(this, Features.LAPTOP) || writer.typing() && !byName) return heard;
        if (!inSteps && PAIR_LAPTOP.matcher(clean(heard.get(0))).matches()) {
            startActivity(new Intent(this, LaptopActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            overlay.say("Laptop");
            return null;
        }
        final String name = LaptopActivity.paired(this);
        Where best = null;
        String said = "";
        for (String h : heard) {
            Where w = Where.find(h, name == null ? "laptop" : name);
            if (w != null && (best == null || w.sure && !best.sure)) { best = w; said = h; }
        }
        if (best == null) return heard;
        if (best.device == Where.Device.PHONE) return java.util.Collections.singletonList(best.text);
        if (name == null && !best.sure) return heard;
        if (name == null) { overlay.say("No laptop is paired yet. Say “pair my laptop”"); return null; }
        if (guarded()) { overlay.say("Unlock the phone first"); return null; }
        final String text = best.text, whole = said;
        if (best.sure) { toLaptop(name, text, whole); return null; }
        if (inSteps) return heard;
        asker.confirm("On " + name + "?", "“" + q(text) + "”", "Yes", () -> toLaptop(name, text, whole), null, "Nothing done");
        return null;
    }

    private void toLaptop(String name, String text, String said) {
        if (!inSteps) brainWaiting = null;         // the newest request counts
        if (!inSteps && !inList) { keepWindow(); lastDone = said; lastMeant = clean(said); remember(said); }
        tell(name, text, false, false);
    }

    private static boolean isThere(List<String> heard) { return heard != null && !heard.isEmpty() && (heard.get(0).startsWith(FREE) || heard.get(0).startsWith(NAMED)); }

    /** Said without "Talkpoint", for the laptop. What this phone is doing, asking or remembering isn't touched by it. */
    private void there(String marked) {
        boolean free = marked.startsWith(FREE);
        String name = LaptopActivity.paired(this);
        errorsInARow = 0;
        silentRuns = 0;
        if (name != null && guarded()) overlay.say("Unlock the phone first");
        else if (name != null) tell(name, marked.substring((free ? FREE : NAMED).length()), free, true);
        overlay.setEar(earNow());
    }

    private volatile long goneAt;                  // when it last turned out that the laptop isn't there

    /** free: nobody named a device, so it may have been talk in the room. unnamed: "Talkpoint" wasn't said. */
    private void tell(String name, String text, boolean free, boolean unnamed) {
        Log.i(TAG, "for the laptop: " + l(text));
        if (TestRun.active(this)) { TestRun.ledger(this, "laptop", text); overlay.say("Test: not telling " + name + " to " + text); return; }
        if (!free) overlay.say(name + ": " + text + "…");
        final long at = SystemClock.uptimeMillis();
        cable.execute(() -> {
            long t0 = SystemClock.uptimeMillis();
            if (unnamed && at < goneAt) return;                          // it was said before that was known, and the phone has said so
            if (t0 - at > LATE_MS) { main.post(() -> overlay.say(name + " was busy, so it didn't “" + q(text) + "”")); return; }
            String s;
            boolean done = false, hide = false;
            Laptop laptop = LaptopActivity.laptop(this);
            try {
                Laptop.Answer a = laptop.run(text, free);
                done = a.done;
                s = name + ": " + a.say;
                hide = free && !done && !text.matches("(?:open|launch) (?!the |my ).+");      // "go to the doctor": nobody meant the laptop
                LaptopActivity.keep(this, laptop);
            } catch (java.io.IOException e) {
                if (laptop.absent(e)) goneAt = SystemClock.uptimeMillis();
                s = free && laptop.absent(e) ? name + " doesn't answer. For this phone, say “Talkpoint” first" : e.getMessage();
            }
            Log.i(TAG, "the laptop took " + (SystemClock.uptimeMillis() - t0) + " ms" + (laptop.via().isEmpty() ? ", no answer" : " over " + laptop.via()));
            final String r = s;
            final boolean felt = unnamed && done, away = hide;
            main.post(() -> { if (away) overlay.hideWords(); else overlay.say(r); if (felt) Buzz.done(this); });
        });
    }

    private void handle(List<String> alternatives) {
        // [feature: laptop] What's said while a question is open belongs to that question first.
        boolean asked = !inSteps && (asker.open() || pending != null || actions.naming() || ultra.waiting() || picker.asksWho());
        if (!asked && (alternatives = laptopSaid(alternatives)) == null) return;
        if (!sleeping && !inSteps && !inList && pickSaid(alternatives)) return;                      // [feature: select several]
        if (!sleeping && !inSteps && !inList && furtherStops(alternatives)) return;                  // [feature: further down]
        if (!sleeping && !inSteps && !inList && remoteSaid(alternatives)) return;                    // [feature: tv and fan remote]
        if (!sleeping && !inSteps && !inList && recordingSaid(alternatives)) return;                 // [feature: record action]
        if (!sleeping && !inSteps && !writer.typing() && UPDATE.matcher(Fuzzy.normalize(alternatives.get(0))).matches()) {
            if (TestRun.active(this)) { overlay.say("Test: not looking for updates"); return; }
            startActivity(new Intent(this, MainActivity.class).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            overlay.say("Looking for updates");
            return;
        }
        if (!sleeping && !inSteps && !writer.typing() && NAMES_SCREEN.matcher(Fuzzy.normalize(alternatives.get(0))).matches()) {
            startActivity(new Intent(this, NamesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            overlay.say("Names");
            return;
        }
        if (!sleeping && !inSteps && !inList && learnedSaid(alternatives.get(0))) return;       // [feature: learned words]
        if (!sleeping && !inSteps && !inList && pending == null && !writer.typing() && glassSaid(alternatives.get(0))) return;      // [feature: glass island]
        if (!inSteps && !inList && pending == null && !writer.typing() && ultraSwitch(alternatives)) return;          // [feature: button only]
        if (!sleeping && !inSteps && !inList && pending == null && !writer.typing() && ultraSaid(alternatives)) return;          // [feature: ultra mode]
        if (!sleeping && !inSteps && pending == null && CALL_NOW.matcher(Fuzzy.normalize(alternatives.get(0))).matches()) { callNow(); return; }
        if (!sleeping && !inSteps && SystemClock.uptimeMillis() < speakingUntil && OneShot.STOP.matcher(Fuzzy.normalize(alternatives.get(0))).matches()) { stopSpeaking(); return; }
        if (!sleeping && !inSteps && cancelFlow(alternatives.get(0))) return;
        if (!sleeping && !inSteps && numberAnswer(alternatives.get(0))) return;                  // [feature: numbers heard better]
        if (!inSteps) brainWaiting = null;         // the newest request counts, not one the AI was still waking up for
        if (!sleeping && !inSteps && (answerPending(alternatives.get(0)) || asker.answer(alternatives.get(0)))) return;
        if (asked && (alternatives = laptopSaid(alternatives)) == null) return;                  // [feature: laptop] a new request instead of an answer
        boolean named = byName;
        byName = false;
        if (!sleeping && !inSteps && writer.lessonHeard(alternatives.get(0))) return;                 // [feature: keep typing]
        if (!sleeping && !inSteps && !named && !isShutdown(clean(alternatives.get(0))) && writer.heard(alternatives.get(0))) return;
        if (named && !inSteps && writer.typing() && Features.on(this, Features.KEEP) && !writer.command(alternatives.get(0))) writer.stopTyping("");       // [feature: keep typing] said to Talkpoint by its name
        // Prefer the first guess that is a known command; otherwise use the top guess.
        for (String alt : bestNameFirst(alternatives)) {
            String whole = inSteps ? null : short_(alt);
            if (whole != null) { Log.i(TAG, "follow-up: " + l(alt) + " = " + l(whole)); alt = whole; }
            String t = clean(alt);
            if (whole == null && !sleeping && !isShutdown(t) && writer.run(alt)) return;
            int nums = sleeping || isShutdown(t) ? 0 : NumberMode.asked(t);          // [feature: number mode]
            if (nums > 0 && Features.on(this, Features.NUMBERS) || nums < 0 && (numbers.on() || t.contains("mode"))) { numberMode(nums > 0); keepWindow(); if (!inSteps && !inList) { lastDone = alt; lastMeant = t; remember(alt); } return; }
            if (!sleeping && !inSteps && !isShutdown(t) && waitForContacts(alternatives)) return;
            if (!sleeping && !inSteps && !isShutdown(t) && oneShot(alt)) return;
            // Torch, timers and alarms: no need to search the screen for something with that name first.
            if (!sleeping && !isShutdown(t) && OneShot.everyday(alt) && everydayRequest(alt)) {
                if (!inSteps) { keepWindow(); lastDone = alt; lastMeant = clean(alt); if (!inList) remember(alt); }
                return;
            }
            if (!sleeping && !inSteps && !isShutdown(t) && numbersShown() && numberIn(t) < 0 && !INSTANT.contains(t) && numberHeard(alternatives, true)) { lastDone = alt; lastMeant = t; return; }
            if (isShutdown(t) || (sleeping ? isWake(t) : isCommand(t))) { run(t, alt); return; }
            Log.i(TAG, "not a command: '" + l(t) + "'");
        }
        if (sleeping) return;
        if (!inSteps && numberTwice(alternatives)) return;                                       // [feature: second listener]
        if (!inSteps && numberHeard(alternatives, false)) return;                                // [feature: numbers heard better]
        // Not a known command: it is probably a name on screen. Keep words like "now" that
        // clean() strips, since they can be part of a button's name ("Boost now").
        String said = Fuzzy.normalize(alternatives.get(0));
        if (said.contains(" ") && !said.equals(clean(alternatives.get(0))) && tapByName(said, Action.TAP, false)) {
            lastHeard = alternatives.get(0);
            return;
        }
        run(clean(alternatives.get(0)), alternatives.get(0));
    }

    /** When a request names a person, the wording whose name fits the contacts best goes first. */
    private List<String> bestNameFirst(List<String> said) {
        if (said.size() < 2 || sleeping || inPassword) return said;
        OneShot first = OneShot.parse(said.get(0), world);
        if (first == null || first.who.isEmpty() || Contacts.find(first.who).score >= 0.93) return said;
        String best = said.get(0);
        double score = Contacts.find(first.who).score + 0.05;
        for (String o : said) {
            OneShot x = OneShot.parse(o, world);
            if (x == null || x.kind != first.kind) continue;
            double v = Contacts.find(x.who).score;
            if (v > score) { score = v; best = o; }
        }
        if (best.equals(said.get(0))) return said;
        Log.i(TAG, "better name in another guess: " + l(best));
        List<String> out = new ArrayList<>(said);
        out.remove(best);
        out.add(0, best);
        return out;
    }

    private static String clean(String s) {
        String t = Fuzzy.normalize(s);
        t = t.replaceAll("(?<!open |launch |start )\\bpoint ?talk\\b", "talkpoint");                  // the rules know it by its first name
        t = t.replaceAll("^(please |can you |could you |ok |okay |hey talkpoint |talkpoint )+", "");
        t = t.replaceAll("( please| now| for me)+$", "");
        t = t.trim();
        // "Go to home" and friends are system buttons, not names to tap on screen.
        t = t.replaceAll("^(go |take me )?(to )?(the )?home ?(screen|page)?$", "go home");
        t = t.replaceAll("^(go |move )?(to )?(the )?(back|backwards|previous( screen| page)?)$", "go back");
        t = t.replaceAll("^(go |open |show )?(to )?(the |my )?(recent apps|recents|recent)$", "recent apps");
        t = t.replaceAll("^(go |open |show |pull down )?(to )?(the |my )?notifications?( panel| shade)?$", "notifications");
        t = t.replaceAll("^(go |open |show )?(to )?(the )?quick settings$", "quick settings");
        t = t.replaceAll("^(turn|switch|shut) off (my |the )?(phone |mobile )?(screen|display)$|^(my |the )?screen off$|^(turn|switch) (my |the )?(screen|display) off$", "lock screen");
        // Android lets no app switch the phone off. This shows the buttons for it.
        t = t.replaceAll("^(turn|switch|power|shut) (off|down) (my |the |this )?(phone|mobile|mobile phone|device)$|^(restart|reboot) (my |the |this )?(phone|mobile|mobile phone|device)$|^power off$", "power menu");
        return t;
    }

    /** Phrases that turn Talkpoint off completely, microphone and all, until it is switched on again. */
    private static boolean isShutdown(String t) {
        return t.matches("(kill yourself|turn yourself off|switch yourself off|shut yourself down|"
                + "(turn|switch) off talkpoint|shut ?down talkpoint|stop talkpoint|exit talkpoint|quit talkpoint|"
                + "close talkpoint|talkpoint off|disable talkpoint)");
    }

    private static boolean isWake(String t) {
        return t.matches("(wake up|start listening|talkpoint wake up|resume|i'm back)");
    }

    private boolean isCommand(String t) {
        if (overlay.mode != Overlay.Mode.NONE && overlay.mode != Overlay.Mode.WORDS && numberIn(t) >= 0) return true;
        if (NumberMode.asked(t) != 0) return true;
        return t.matches("(back|go back|home|go home|recents|recent apps|switch apps|notifications|show notifications|"
                + "quick settings|lock|lock screen|lock phone|screenshot|take screenshot|power menu|"
                + "show numbers|numbers|show labels|hide numbers|show grid|grid|hide grid|cancel|never mind|done|"
                + "show cursor|cursor|hide cursor|tap|click|tap here|click here|long press|double tap|"
                + "help|what can i say|stop listening|go to sleep|sleep|send|send it|enter|press enter|"
                + "clear text|clear|delete word|delete last word|backspace|volume up|volume down|"
                + "answer|answer call|answer the call|pick up|hang up|end call|end the call|cut the call|cut call|reject call|reject the call|decline|"
                + "pause microphone|pause the microphone|microphone off|turn off the microphone|turn off microphone|pause talkpoint|"
                + "speaker|speaker on|speaker off|turn on speaker|turn on the speaker|mute me|unmute me)")
                || MOVE.matcher(t).matches() || SCROLL.matcher(t).matches() || TYPE.matcher(t).matches()
                || OPEN.matcher(t).matches() || TAP_NAME.matcher(t).matches();
    }

    private void run(String t, String raw) {
        Log.i(TAG, "run '" + l(t) + "' (raw '" + l(raw) + "') mode=" + overlay.mode);
        if (t.isEmpty()) return;
        if (isShutdown(t)) { shutDown("voice"); return; }
        if (sleeping) {
            if (isWake(t)) { sleeping = false; overlay.setEar(Overlay.Ear.LISTENING); overlay.say("Listening"); }
            return;
        }
        overlay.helpShown = false;
        if (!inSteps && !inList && isCommand(t) && !onceMore) { keepWindow(); if (!inPassword) { lastDone = raw; remember(raw); } }

        if (t.matches("download (the )?(ai|brain|ai model|ai helper|model)( model)?")) {
            Models.Offer o = Models.small(this);
            overlay.say(Needle.newest(this) ? "The AI is on this phone already" : o == null ? "This version has no AI to get" : "Getting the AI, " + Models.gb(o.size) + ". How far it is stands in your notifications");
            downloadModel(this);
            return;
        }
        if (t.matches("(download|get|fetch|install) (the |a )?second (listener|ear)")) { fetchEar(); return; }       // [feature: second listener]
        if (isWake(t)) { overlay.say("Already listening"); return; }
        if (!inSteps && CHAT.matcher(t).matches() && everydayRequest(raw)) return;

        if (testing() && t.matches("send|send it|enter|press enter|answer|answer call|answer the call|pick up|hang up|end call|reject call|decline|lock|lock screen|lock phone|power menu")) {
            Log.i(TAG, "DRY " + t);
            return;
        }
        switch (t) {
            case "stop listening": case "go to sleep": case "sleep":
                sleeping = true; writer.stopTyping("Typing mode is off"); numbers.stop("asleep"); clearMarks(); overlay.setEar(Overlay.Ear.SLEEPING);
                overlay.say("Asleep. Say wake up"); return;
            case "help": case "what can i say":
                overlay.helpShown = true; overlay.invalidate();
                main.postDelayed(() -> { overlay.helpShown = false; overlay.invalidate(); }, 12000);
                return;
            case "cancel": case "never mind": case "done": case "hide numbers": case "hide grid":
                if (!t.equals("hide grid")) numbers.stop(t);
                clearMarks(); overlay.cursorShown = false; overlay.say("Cleared"); return;
            case "back": case "go back": global(GLOBAL_ACTION_BACK, "Back"); return;
            case "home": case "go home": global(GLOBAL_ACTION_HOME, "Home"); return;
            case "recents": case "recent apps": case "switch apps": global(GLOBAL_ACTION_RECENTS, "Recent apps"); return;
            case "notifications": case "show notifications": global(GLOBAL_ACTION_NOTIFICATIONS, "Notifications"); return;
            case "quick settings": global(GLOBAL_ACTION_QUICK_SETTINGS, "Quick settings"); return;
            case "power menu": global(GLOBAL_ACTION_POWER_DIALOG, "Power menu"); return;
            case "lock": case "lock screen": case "lock phone":
                if (Build.VERSION.SDK_INT >= 28) global(GLOBAL_ACTION_LOCK_SCREEN, "Locked");
                else overlay.say("This phone doesn't allow that");
                return;
            case "screenshot": case "take screenshot":
                if (Build.VERSION.SDK_INT >= 28) global(GLOBAL_ACTION_TAKE_SCREENSHOT, "Screenshot taken");
                else overlay.say("This phone doesn't allow that");
                return;
            case "show numbers": case "numbers": case "show labels": showNumbers(true); return;
            case "show grid": case "grid": showGrid(); return;
            case "show cursor": case "cursor": showCursor(); return;
            case "hide cursor": overlay.cursorShown = false; overlay.invalidate(); return;
            case "tap": case "click": case "tap here": case "click here": tapCursor(Action.TAP); return;
            case "long press": tapCursor(Action.LONG); return;
            case "double tap": tapCursor(Action.DOUBLE); return;
            case "pause microphone": case "pause the microphone": case "microphone off": case "turn off the microphone": case "turn off microphone": case "pause talkpoint":
                setPaused(this, true); return;
            case "send": case "send it": send(); return;
            case "enter": case "press enter": enter(); return;
            case "clear": overlay.say("Clear what? Say “clear text” in a text box, or “clear notifications”"); return;
            case "volume up": case "volume down": { OneShot o = new OneShot(OneShot.Kind.VOLUME); o.app = t.endsWith("up") ? "up" : "down"; setVolume(o); return; }
            case "answer": case "answer call": case "answer the call": case "pick up": answerCall(); return;
            case "hang up": case "end call": case "end the call": case "cut the call": case "cut call": case "reject call": case "reject the call": case "decline": endCall(); return;
            case "speaker": case "speaker on": case "turn on speaker": case "turn on the speaker": case "speaker off":
                tapSoon("speaker(phone)?.*|.*speaker( ?phone)?", "Couldn't find the speaker button", "Speaker"); return;
            case "mute me": case "unmute me":
                tapSoon("(un)?mute( microphone)?.*|.*microphone.*", "Couldn't find the mute button", "Done"); return;
        }

        // A number picks a label, a choice, or a grid cell.
        Matcher nm = NUM_ACTION.matcher(t);
        if (nm.matches() && overlay.mode != Overlay.Mode.NONE && overlay.mode != Overlay.Mode.WORDS) {
            int n = numberIn(t);
            if (n >= 0) { pickNumber(n, nm.group(1)); return; }
        }

        Matcher m = MOVE.matcher(t);
        if (m.matches()) { moveCursor(m.group(1), m.group(2)); return; }
        m = SCROLL_END.matcher(t);
        if (m.matches()) { scrollToEnd(m.group(1).equals("top") || m.group(1).equals("start")); return; }
        m = SCROLL.matcher(t);
        if (m.matches()) { scroll(m.group(1), m.group(2), m.group(3)); return; }
        m = TYPE.matcher(t);
        if (m.matches()) { typeText(rawTail(raw, m.group(1)), 2, !inSteps && !inList && pending == null && !actions.recording() && !actions.replaying()); return; }
        m = OPEN.matcher(t);
        if (m.matches()) { open(m.group(2), m.group(1) != null); return; }
        m = TAP_NAME.matcher(t);
        if (m.matches()) {
            String verb = m.group(1);
            Action a = verb.startsWith("long") || verb.startsWith("press and") ? Action.LONG
                    : verb.equals("double tap") ? Action.DOUBLE : Action.TAP;
            if (verb.equals("go to") && !inSteps) {
                if (!tapByName(m.group(2), a, false)) open(m.group(2), true);
                return;
            }
            final boolean on = !onceMore && looksFurther();                // [feature: further down]
            quietly = on;                                                  // [feature: further down]
            boolean there;
            try { there = tapByName(m.group(2), a, true); } finally { quietly = false; }
            if (!there) {
                if (elseMeant(raw)) return;                // [feature: learned words]
                final String name = m.group(2);
                final Runnable others = () -> {
                    if (meantTwice(java.util.Collections.singletonList(raw), () -> run(t, raw))) return;       // [feature: second listener]
                    // The words as they were said: "tap play now" loses its "now" as a polite word on the way here.
                    String as = raw.trim().replaceAll("[.!?]+$", "");
                    if (notListed(as, as.replaceFirst("(?i)^(?:(?:please|can you|could you|now|hey|ok|okay) )*(?:press and hold|long press|double tap|go to|tap|click|press|select|touch|hit|choose)(?: on)?(?: the)? ", ""), a, null, null)) return;
                    overlay.say("Couldn't find “" + name + "”" + (furtherOn() ? " here. Say “look further down”, or “show numbers”" : ". Try show numbers"));       // [feature: further down]
                };
                if (on) further(name, a, raw, others); else others.run();              // [feature: further down]
            }
            return;
        }

        // [feature: nearly a command] "crawl down", "do home"
        String near = near(t);
        if (near != null && !inSteps) {
            Log.i(TAG, "nearly a command: '" + l(t) + "' -> " + near);
            handle(java.util.Collections.singletonList(near));
            return;
        }

        // Just a name on its own, like "Send": tap it only if it is clearly on screen.
        Log.i(TAG, "no command matched, trying as a name: '" + l(t) + "'");
        // One stray word must never press a button ("Like"). For that, say "tap like".
        boolean oneWord = !t.contains(" ");
        if (!oneWord && tapByName(t, Action.TAP, false)) return;
        if (!inSteps && OneShot.unfinished(raw, world)) {     // "text and…": never guess the rest
            miss(raw, "Heard only “" + q(raw) + "”. Say the whole thing");
            return;
        }
        if (everydayRequest(raw)) return;
        if (elseMeant(raw)) return;                        // [feature: learned words]
        if (meantTwice(java.util.Collections.singletonList(raw), () -> run(t, raw))) return;       // [feature: second listener]
        if (!oneWord && REQUEST.matcher(Fuzzy.normalize(raw)).find() && askBrain(raw)) return;
        miss(raw, "Heard “" + q(raw) + "”." + (oneWord ? " To press something, say “tap” first" : " Say help for commands"));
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
        AccessibilityNodeInfo name;                // where the label stands, when that's something in it [feature: web taps]
        Target(AccessibilityNodeInfo n, Rect b, String l) { node = n; bounds = b; label = l; }
        Target at(AccessibilityNodeInfo name) { this.name = name; return this; }                      // [feature: web taps]
    }

    Rect screen() {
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

    interface Visitor { void visit(AccessibilityNodeInfo n, Rect b); }

    /** So many things, and so long: each one is a question to the app in front, and meanwhile Talkpoint does nothing else. A page with thousands of buttons in one row kept it busy for 95 seconds on the emulator. */
    private static final int WALK_MOST = 4000;
    private static final long WALK_MS = 3000;

    void walk(Visitor v) {
        Rect scr = screen();
        int[] budget = {WALK_MOST};
        long end = SystemClock.uptimeMillis() + WALK_MS;
        for (AccessibilityNodeInfo r : roots()) walk(r, v, scr, 0, budget, end);
        if (budget[0] <= 0) Log.i(TAG, "too much on this page, so not all of it was looked at");
    }

    private void walk(AccessibilityNodeInfo n, Visitor v, Rect scr, int depth, int[] budget, long end) {
        if (n == null || depth > 60 || budget[0]-- <= 0) return;
        if ((budget[0] & 15) == 0 && SystemClock.uptimeMillis() > end) { budget[0] = 0; return; }
        if (!n.isVisibleToUser()) return;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (!b.isEmpty() && Rect.intersects(b, scr)) v.visit(n, b);
        for (int i = 0, all = n.getChildCount(); i < all && budget[0] > 0; i++) walk(n.getChild(i), v, scr, depth + 1, budget, end);
    }

    static String ownLabel(AccessibilityNodeInfo n) {
        CharSequence s = n.getText();
        if (s == null || s.length() == 0) s = n.getContentDescription();
        if ((s == null || s.length() == 0) && Build.VERSION.SDK_INT >= 26) s = n.getHintText();
        if ((s == null || s.length() == 0) && Build.VERSION.SDK_INT >= 28) s = n.getTooltipText();
        return s == null ? "" : s.length() > LONG_LABEL ? s.subSequence(0, LONG_LABEL).toString() : s.toString();
    }
    private static final int LONG_LABEL = 1000;                  // nobody says the name of something longer than that, and every command compares with all of them

    static boolean actionable(AccessibilityNodeInfo n) {
        return n.isClickable() || n.isLongClickable() || n.isEditable() || n.isCheckable();
    }

    void clearMarks() {
        shown.clear();
        overlay.clearMarks();
        numbers.soon(500);                 // [feature: number mode] they come back once this is done
    }

    private void showNumbers(boolean announce) {
        if (Features.on(this, Features.NUMBERS)) { numberMode(true); return; }
        clearMarks();
        List<Target> list = tappable();
        if (list.isEmpty()) { overlay.say("Nothing to tap here. Try show grid"); return; }
        drawNumbers(list);
        if (announce) overlay.say("Say a number");
    }

    // [feature: number mode]
    private void numberMode(boolean on) {
        onlyForNow = false;                                                                           // [feature: look at the screen]
        if (on) {
            clearMarks();
            numbers.start();
            overlay.say(numbers.count() == 0 ? "Nothing to tap here. Numbers come with the next screen" : "Say a number. They stay until you say “hide numbers”");
        } else {
            numbers.stop("asked");
            clearMarks();
            overlay.say("Numbers off");
        }
    }

    private void drawNumbers(List<Target> list) {
        boolean fresh = overlay.mode != Overlay.Mode.NUMBERS || list.size() != shown.size();
        for (int i = 0; !fresh && i < list.size(); i++) fresh = !list.get(i).bounds.equals(shown.get(i).bounds);
        if (fresh) { numbersAt = SystemClock.uptimeMillis(); maybeNumber = 0; }
        shown.clear();
        overlay.items.clear();
        overlay.names.clear();
        shown.addAll(list);
        for (Target t : list) overlay.items.add(t.bounds);
        overlay.mode = list.isEmpty() ? Overlay.Mode.NONE : Overlay.Mode.NUMBERS;
        overlay.invalidate();
    }

    /** Everything that can be tapped, in reading order. */
    private List<Target> tappable() {
        List<Target> list = new ArrayList<>();
        walk((n, b) -> {
            if (!actionable(n)) return;
            for (Target t : list) if (t.bounds.equals(b)) return;   // same thing nested twice
            list.add(new Target(n, b, ownLabel(n)));
        });
        WebTap.onlyInner(list);                                                                      // [feature: web taps]
        if (!lookingAgain) screenLook.add(list);                                                     // [feature: look at the screen]
        // Reading order: top to bottom, then left to right.
        inRows(list);
        return list.size() > 120 ? new ArrayList<>(list.subList(0, 120)) : list;
    }

    /** Row by row, and in each from left to right. Things in one row aren't always exactly level. */
    private static void inRows(List<Target> l) {
        l.sort((a, b) -> Integer.compare(a.bounds.top, b.bounds.top));
        for (int i = 0, k; i < l.size(); i = k) {
            for (k = i + 1; k < l.size() && l.get(k).bounds.top - l.get(i).bounds.top <= 12; ) k++;
            l.subList(i, k).sort((a, b) -> Integer.compare(a.bounds.left, b.bounds.left));
        }
    }

    private static final Pattern SENSES = Pattern.compile("\\b(voice|mic|microphone|camera|lens|image|photo|qr|scan|scanner)\\b");

    /**
     * How well a name fits a label. "Search" doesn't mean "Voice search": something that would turn
     * on the microphone or camera has to be asked for by that name.
     */
    static double named(String name, String label) {
        double s = Fuzzy.score(name, label);
        Matcher m = SENSES.matcher(Fuzzy.normalize(label));
        while (m.find()) if (!Fuzzy.normalize(name).contains(m.group(1))) return s - 0.35;
        return s;
    }

    /** A name in a list that sounds like what was said: "click on cutting" for Katin. 0 when it doesn't. */
    private static double bySound(String said, String label) {
        String l = Fuzzy.normalize(Contacts.latin(label));
        if (l.isEmpty() || l.length() > 40 || l.split(" ").length > 5) return 0;
        String s = Names.tidy(said);
        double v = Names.score(s, Names.sound(s), new Names.Entry(l));
        return v >= Names.SURE ? v : 0;
    }

    /** The one thing on screen that sounds like this, if nothing else comes close. */
    private List<Target> soundsLike(String said, Rect scr) {
        final Map<String, Target> all = new HashMap<>();
        walk((n, b) -> {
            if (n.isEditable()) return;
            double v = bySound(said, ownLabel(n));
            if (v == 0) return;
            AccessibilityNodeInfo target = n;
            for (int up = 0; up < 6 && target != null && !actionable(target); up++) target = target.getParent();
            if (target == null) return;
            Rect tb = new Rect();
            target.getBoundsInScreen(tb);
            if (wholeScreen(tb, scr)) return;
            Target t = new Target(target, tb, ownLabel(n)).at(n);
            t.score = v;
            Target prev = all.get(tb.flattenToString());
            if (prev == null || prev.score < v) all.put(tb.flattenToString(), t);
        });
        List<Target> out = new ArrayList<>(all.values());
        out.sort((a, b) -> Double.compare(b.score, a.score));
        if (!out.isEmpty()) Log.i(TAG, "by sound: '" + Private.of(said) + "' -> '" + Private.of(out.get(0).label) + "' of " + out.size());
        return out;
    }

    /** Buttons that are only a drawing: by what such a drawing is usually called, and by the app's own name for the button. [feature: icons by name] */
    private List<Target> drawn(String said, Rect scr) {
        final List<String> means = Icons.meanings(said);
        final Map<String, Target> best = new HashMap<>();
        walk((n, b) -> {
            if (n.isEditable() && n.isFocused()) return;
            String label = ownLabel(n);
            double s = 0;
            if (!label.isEmpty()) {
                for (int i = 0; i < means.size(); i++) s = Math.max(s, Icons.fits(means.get(i), label) - 0.02 * i);
                if (s > 0 && SENSES.matcher(Fuzzy.normalize(label)).find()) s -= 0.35;
            } else if (n.isClickable() && b.width() < 0.45 * scr.width()) {
                label = Icons.fromId(n.getViewIdResourceName());
                if (label.isEmpty() || !wordless(n, 0, new int[] {150})) return;
                s = named(said, label) - 0.03;
                for (int i = 0; i < means.size(); i++) s = Math.max(s, (SENSES.matcher(label).find() ? 0 : Icons.fits(means.get(i), label)) - 0.05 - 0.02 * i);
            }
            if (s < 0.8) return;
            AccessibilityNodeInfo target = n;
            for (int up = 0; up < 6 && target != null && !actionable(target); up++) target = target.getParent();
            if (target == null) return;
            Rect tb = new Rect();
            target.getBoundsInScreen(tb);
            if (wholeScreen(tb, scr)) return;
            Target t = new Target(target, tb, label).at(n);
            t.score = s;
            Target prev = best.get(tb.flattenToString());
            if (prev == null || prev.score < s) best.put(tb.flattenToString(), t);
        });
        List<Target> out = new ArrayList<>(best.values());
        out.sort((a, b) -> Double.compare(b.score, a.score));
        if (!out.isEmpty()) Log.i(TAG, "by its look: '" + Private.of(said) + "' -> '" + Private.of(out.get(0).label) + "' of " + out.size());
        return out;
    }

    /** No name on it or inside it. */
    private static boolean wordless(AccessibilityNodeInfo n, int depth, int[] left) {
        if (n == null || depth > 4) return true;
        if (left[0]-- <= 0 || !ownLabel(n).isEmpty()) return false;
        for (int i = 0; i < n.getChildCount(); i++) if (!wordless(n.getChild(i), depth + 1, left)) return false;
        return true;
    }

    /** Something as big as the screen is a page with that name, not a button. */
    static boolean wholeScreen(Rect b, Rect scr) { return (long) b.width() * b.height() > 0.6 * scr.width() * scr.height(); }

    /** Finds what the user named. Acts if one thing clearly matches, numbers the options if several do. */
    private boolean tapByName(String name, Action action, boolean explicit) {
        name = name.replaceFirst("^(the|a|an) ", "");
        // Fast path: Android's own text search. If one thing clearly matches, tap it now.
        List<Target> quick = quickFind(name);
        if (!quick.isEmpty()) {
            quick.sort((a, b) -> Double.compare(b.score, a.score));
            Target top = quick.get(0);
            boolean alone = true;
            for (int i = 1; i < quick.size(); i++) {
                Target o = quick.get(i);
                if (o.score >= top.score - 0.06 && !o.bounds.equals(top.bounds)) { alone = false; break; }
            }
            if (alone && top.score >= (explicit ? 0.8 : 0.9)) { act(top, action); return true; }
        }
        final String q = name;
        final Rect scr = screen();
        Map<String, Target> best = new HashMap<>();
        walk((n, b) -> {
            if (n.isEditable() && n.isFocused()) return;   // the box we're typing in, not a target
            String label = ownLabel(n);
            if (label.isEmpty()) return;
            double s = named(q, label);
            if (s < 0.7) return;
            AccessibilityNodeInfo target = n;
            for (int up = 0; up < 6 && target != null && !actionable(target); up++) target = target.getParent();
            if (target == null) target = n;
            Rect tb = new Rect();
            target.getBoundsInScreen(tb);
            if (wholeScreen(tb, scr)) return;
            String key = tb.flattenToString();
            Target prev = best.get(key);
            if (prev == null || prev.score < s) {
                Target t = new Target(target, tb, label).at(n);
                t.score = s;
                best.put(key, t);
            }
        });
        List<Target> found = new ArrayList<>(best.values());
        WebTap.onlyInner(found);                                                                     // [feature: web taps]
        found.sort((a, b) -> Double.compare(b.score, a.score));
        if (found.isEmpty() && explicit && q.length() >= 3) found = soundsLike(q, scr);
        // "the chat box", "search bar", "message field": a text box usually has no such words on it.
        if ((found.isEmpty() || found.get(0).score < 0.9) && name.matches(".*\\b(box|field|bar|input)$")) {
            List<Target> boxes = new ArrayList<>();
            walk((n, b) -> { if (n.isEditable() && boxes.size() < 9) boxes.add(new Target(n, b, ownLabel(n))); });
            if (boxes.size() == 1) { act(boxes.get(0), action); return true; }
            if (boxes.size() > 1) { showChoices(boxes); return true; }
        }
        double floor = explicit ? 0.72 : 0.9;
        // [feature: icons by name] "the three dots" is listed as "More options".
        if (explicit && (found.isEmpty() || found.get(0).score < 0.9)) { List<Target> d = drawn(name, scr); if (!d.isEmpty()) found = d; }
        if (explicit && screenLook.tap(name, action, found.isEmpty() ? 0 : found.get(0).score)) return true;          // [feature: look at the screen] known from a look a moment ago
        if (found.isEmpty() || found.get(0).score < floor) {
            if (explicit && !quietly) overlay.say("Couldn't find “" + name + "”. Try show numbers");
            return false;
        }
        Target top = found.get(0);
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
        numbersAt = SystemClock.uptimeMillis();
        maybeNumber = 0;
        Action a = verb == null ? Action.TAP : verb.startsWith("long") ? Action.LONG
                : verb.startsWith("double") ? Action.DOUBLE : Action.TAP;
        if (overlay.mode == Overlay.Mode.GRID) {
            if (n < 1 || n > 9) { overlay.say("Say 1 to 9"); return; }
            Rect cell = Overlay.cell(overlay.grid, n);
            if (verb != null) {                     // "tap 5": tap that cell straight away
                clearMarks();
                actions.acts(null, cell, a);         // [feature: record action]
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
        // [feature: number mode] When the numbers changed while this one was being said, the one the person saw counts.
        Target t = overlay.mode == Overlay.Mode.NUMBERS && numbers.on() ? numbers.pick(n, phraseStartedAt) : n < 1 || n > shown.size() ? null : shown.get(n - 1);
        if (t == null) { overlay.say("No number " + n + " on screen"); return; }
        clearMarks();
        act(t, a);
        enoughNumbers();                                                                             // [feature: look at the screen]
    }

    /** What's in a web page is touched like with a finger. [feature: web taps] */
    private final WebTap webTap = new WebTap(this, new WebTap.Host() {
        @Override public void touch(int x, int y, Action a) { gestureTap(x, y, a); }
        @Override public void later(long ms, Runnable r) { TalkService.this.later(ms, r); }
    });

    private void act(Target t, Action a) {
        actions.acts(t.node, t.bounds, a);           // [feature: record action]
        String name = t.label.isEmpty() ? "it" : t.label;
        if (name.length() > 40) name = name.substring(0, 40) + "…";
        boolean done = false;
        AccessibilityNodeInfo n = t.node;                 // none when the text reader found it
        if (n != null) n.refresh();
        done = webTap.press(n, t.name, a, () -> n.performAction(a == Action.LONG ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK));      // [feature: web taps]
        if (!done && n != null && a == Action.TAP && n.isClickable()) done = n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (!done && n != null && a == Action.LONG && n.isLongClickable()) done = n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
        Log.i(TAG, "act on '" + Private.of(t.label) + "' " + t.bounds + " click=" + done);
        if (!done) gestureTap(t.bounds.centerX(), t.bounds.centerY(), a);
        screenLook.tapped(t);                                                                        // [feature: look at the screen]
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
        actions.acts(null, new Rect(overlay.cursorX, overlay.cursorY, overlay.cursorX + 1, overlay.cursorY + 1), a);      // [feature: record action]
        gestureTap(overlay.cursorX, overlay.cursorY, a);
        overlay.say(a == Action.LONG ? "Long pressed" : a == Action.DOUBLE ? "Double tapped" : "Tapped");
    }

    // ------------------------------------------------------------------ gestures

    void gestureTap(int x, int y, Action a) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription.Builder g = new GestureDescription.Builder();
        if (a == Action.DOUBLE) {
            g.addStroke(new GestureDescription.StrokeDescription(p, 0, 40));
            g.addStroke(new GestureDescription.StrokeDescription(p, 140, 40));
        } else {
            g.addStroke(new GestureDescription.StrokeDescription(p, 0, a == Action.LONG ? 900 : 50));
        }
        final GestureDescription one = g.build();
        through(a == Action.LONG ? 900 : 200, () -> Log.i(TAG, "tap gesture at " + x + "," + y + " -> " + dispatchGesture(one, null, null)));
    }

    private void swipe(float x1, float y1, float x2, float y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription.Builder g = new GestureDescription.Builder();
        g.addStroke(new GestureDescription.StrokeDescription(p, 0, ms));
        final GestureDescription one = g.build();
        through(ms, () -> dispatchGesture(one, null, null));
    }

    /** "scroll down" moves the page down, so the finger moves up. "swipe left" moves the finger left. */
    /** Scrolls the biggest list on screen until it stops moving. */
    private void scrollToEnd(boolean top) {
        final AccessibilityNodeInfo[] list = {null};
        final int[] area = {0};
        walk((n, b) -> {
            if (n.isScrollable() && b.height() > b.width() / 3 && b.width() * b.height() > area[0]) {
                area[0] = b.width() * b.height();
                list[0] = n;
            }
        });
        if (list[0] == null) { flingToEnd(top); return; }
        overlay.say(top ? "Going to the top" : "Going to the bottom");
        final int act = top ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        main.post(new Runnable() {
            int left = 40;                     // endless feeds never end
            int still = 0;
            @Override public void run() {
                list[0].refresh();
                still = list[0].performAction(act) ? 0 : still + 1;
                if (--left > 0 && still < 3) main.postDelayed(this, 120);
                else { Log.i(TAG, "scrolled to the end, " + (40 - left) + " moves"); overlay.say(top ? "At the top" : "At the bottom"); }
            }
        });
    }

    /** For screens that don't say which part scrolls: flicks until the text on screen stops changing. */
    private void flingToEnd(boolean top) {
        overlay.say(top ? "Going to the top" : "Going to the bottom");
        final Rect s = screen();
        final float a = s.top + s.height() * 0.28f, b = s.top + s.height() * 0.74f, x = s.left + s.width() * 0.5f;
        main.post(new Runnable() {
            int left = 25;
            String last = textInMiddle(s);
            @Override public void run() {
                if (top) swipe(x, a, x, b, 110); else swipe(x, b, x, a, 110);
                main.postDelayed(() -> {
                    String now = textInMiddle(s);
                    boolean moved = !now.equals(last);
                    last = now;
                    if (moved && --left > 0) { run(); return; }
                    Log.i(TAG, "flicked to the end, " + (25 - left) + " moves");
                    overlay.say(left == 25 ? (top ? "Already at the top" : "Can't scroll any further") : top ? "At the top" : "At the bottom");
                }, 650);
            }
        });
    }

    private String textInMiddle(Rect s) {
        final StringBuilder sb = new StringBuilder();
        walk((n, r) -> {
            if (n.getText() != null && r.centerY() > s.top + s.height() * 0.15f && r.centerY() < s.bottom - s.height() * 0.1f)
                sb.append(n.getText()).append('@').append(r.top / 8).append('|');
        });
        return sb.toString();
    }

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
            actions.scrolls(cx, y0 - sign * d, cx, y0 + sign * d, ms);       // [feature: record action]
            swipe(cx, y0 - sign * d, cx, y0 + sign * d, ms);
        } else {
            float d = s.width() * reach;
            float x0 = Math.max(s.left + d, Math.min(s.right - d, cx));
            actions.scrolls(x0 - sign * d, cy, x0 + sign * d, cy, ms);       // [feature: record action]
            swipe(x0 - sign * d, cy, x0 + sign * d, cy, ms);
        }
        overlay.say((finger ? "Swiped " : "Scrolled ") + dir);
    }

    // ------------------------------------------------------------------ further down the page [feature: further down]

    private final BelowPage below = new BelowPage(this, main, new BelowPage.Host() {
        @Override public int begin() { flows++; return flowGeneration; }
        @Override public void done(int begun) { if (begun == flowGeneration) flows--; }
        @Override public void later(long ms, Runnable r) { TalkService.this.later(ms, r); }
        @Override public void say(String words) { overlay.turn(); overlay.say(words); }
        @Override public boolean asking() { return asker.open(); }
        @Override public void ask(String title, String detail, String yes, Runnable go) { asker.confirm(title, detail, yes, go, null, "Nothing pressed"); }
        @Override public void press(AccessibilityNodeInfo n, AccessibilityNodeInfo name, Rect at, String label, Action a) { act(new Target(n, at, label).at(name), a); }
        @Override public void found() { foundLate(); }                                                   // [feature: learned words]
        @Override public void outline(Rect at) { overlay.outline(at); }
    });
    private boolean quietly;                           // not on the screen isn't the end of it yet, so nothing is said about that
    private String missing = "";                       // the last name that wasn't on the screen, for "look further down"
    private Action missingFor = Action.TAP;
    private long missingAt;

    WindowManager windows() { return wm; }

    /** "Stop" while a page is being looked through. The page stays where it is then. */
    private boolean furtherStops(List<String> heard) {
        if (!below.busy() || asker.open() || pending != null || !OneShot.STOP.matcher(Fuzzy.normalize(heard.get(0))).matches()) return false;
        dropFlows();
        overlay.say("Stopped");
        return true;
    }

    private boolean looksFurther() { return Features.on(this, Features.BELOW) && !actions.launcher(front()); }

    /** What was to be tapped isn't on the screen, so the rest of the page is looked at. others: what's tried when it isn't there either. */
    private void further(String name, Action a, String said, Runnable others) {
        missing = name;
        missingFor = a;
        missingAt = SystemClock.elapsedRealtime();
        lateSaid = said;                               // [feature: learned words]
        below.begin(name, a, Below.How.USUAL, others);
    }

    /** The page goes on further down, and that may be said. */
    private boolean furtherOn() { return Features.on(this, Features.BELOW) && below.more(); }

    /** "Submit the form", "scroll down to contact us", "look further down". */
    private void further(OneShot o, String said) {
        boolean again = o.text.isEmpty(), tap = again || o.app.equals("tap"), alone = o.end.equals("alone");
        final String name = again ? SystemClock.elapsedRealtime() - missingAt < 90_000 ? missing : "" : o.text;
        if (name.isEmpty()) { overlay.say("Say what to look for, like “scroll down to submit”"); return; }
        if (tap && !again && !alone && tapByName(name, Action.TAP, false)) return;                 // it's there to be seen
        lateSaid = null;                               // [feature: learned words] a rule understood this, there's nothing to learn from it
        below.begin(name, tap ? again ? missingFor : Action.TAP : null, alone ? Below.How.LISTED : Below.How.ALWAYS,
                () -> miss(said, "Heard “" + q(said) + "”, but there's no such button on this page"));
    }

    // ------------------------------------------------------------------ zoom [feature: zoom]

    /** What's to be zoomed in on: a number that's showing, a corner, or something by its name. Empty for the middle, null when there's no such thing. */
    private Rect zoomPlace(String where) {
        if (where.isEmpty()) return new Rect();
        String t = Fuzzy.normalize(where).replaceFirst("^(?:the )?(?:number|no) ", "");
        int n = numberIn(t);
        if (n > 0 && overlay.mode != Overlay.Mode.NONE && overlay.mode != Overlay.Mode.WORDS && overlay.mode != Overlay.Mode.GRID && n <= shown.size()) return new Rect(shown.get(n - 1).bounds);
        float[] at = ZoomSay.place(Fuzzy.normalize(where));
        if (at != null) { Rect s = screen(); int x = Math.round(s.left + s.width() * at[0]), y = Math.round(s.top + s.height() * at[1]); return new Rect(x - 1, y - 1, x + 1, y + 1); }
        Target best = null;
        for (Target x : quickFind(Fuzzy.normalize(where).replaceFirst("^(?:the|my) ", ""))) if (best == null || x.score > best.score) best = x;
        return best != null && best.score >= 0.75 ? new Rect(best.bounds) : null;
    }

    private int zooming;                       // counts up, so that a new zoom ends the one before

    private void zoom(OneShot o, Rect at) {
        if (at == null) { overlay.say("I don't see “" + o.text + "” here"); return; }
        if (actions.launcher(front())) { overlay.say("There's nothing to zoom on the home screen"); return; }
        final float[] goes = Zoom.goes(o.app, o.end, o.n);
        overlay.say(o.app.equals("reset") ? "Zooming back out" : (o.app.equals("in") ? "Zooming in" : "Zooming out") + (o.text.isEmpty() ? "" : " on " + o.text));
        if (o.app.equals("in")) undoWith("zooming in", () -> { float[] back = goes.clone(); for (int i = 0; i < back.length; i++) back[i] = 1 / back[i]; pinches(back, 0, new Rect(), ++zooming); });
        else if (!o.app.equals("reset")) undoWith("zooming out", () -> { float[] back = goes.clone(); for (int i = 0; i < back.length; i++) back[i] = 1 / back[i]; pinches(back, 0, new Rect(), ++zooming); });
        pinches(goes, 0, at, ++zooming);
    }

    /** One after the other. Only the first one goes to a certain place, which is in the middle after that. */
    private void pinches(float[] goes, int i, Rect at, int mine) {
        if (i >= goes.length || mine != zooming || shuttingDown) return;
        float dp = getResources().getDisplayMetrics().density;
        Rect s = new Rect(screen());
        AccessibilityWindowInfo w = frontWindow();
        if (w != null) { Rect a = new Rect(); w.getBoundsInScreen(a); if (a.width() > 200 * dp && a.height() > 200 * dp) s.intersect(a); }
        int keys = keyboardTop();
        if (keys > s.top + 260 * dp) s.bottom = Math.min(s.bottom, keys);
        float side = Math.max(0, 34 * dp - (s.left - screen().left)), top = s.top <= 4 ? 60 * dp : 16 * dp, bottom = s.bottom >= screen().bottom - 4 ? 56 * dp : 16 * dp;
        float least = Build.VERSION.SDK_INT >= 29 ? android.view.ViewConfiguration.get(this).getScaledMinimumScalingSpan() : getResources().getDisplayMetrics().xdpi * 27 / 25.4f;
        boolean middle = at.isEmpty() && at.width() == 0 && at.left == 0 && at.top == 0;
        final Zoom.Pinch p = Zoom.pinch(s.left + side, s.top + top, s.right - side, s.bottom - bottom, least, middle ? s.exactCenterX() : at.exactCenterX(), middle ? s.exactCenterY() : at.exactCenterY(), goes[i]);
        final GestureDescription g = new GestureDescription.Builder().addStroke(finger(p.a, p.ms)).addStroke(finger(p.b, p.ms)).build();
        if (i == 0) Log.i(TAG, "zoom " + String.format(Locale.ROOT, "%.2f times, %d goes of %d ms, fingers at least %.0f px apart", p.by, goes.length, p.ms, least));
        through(p.ms, () -> {
            boolean ok = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { later(110, () -> pinches(goes, i + 1, new Rect(), mine)); }
                @Override public void onCancelled(GestureDescription d) { Log.i(TAG, "zoom: something else touched the screen"); }
            }, main);
            if (!ok) overlay.say("This phone didn't let me zoom");
        });
    }

    private static GestureDescription.StrokeDescription finger(float[] way, long ms) {
        Path p = new Path();
        p.moveTo(way[0], way[1]);
        p.lineTo(way[2], way[3]);
        return new GestureDescription.StrokeDescription(p, 0, ms);
    }

    /** Where the keyboard begins, or the very bottom when there's none. */
    private int keyboardTop() {
        try {
            for (AccessibilityWindowInfo w : getWindows()) if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { Rect r = new Rect(); w.getBoundsInScreen(r); if (r.height() > 100) return r.top; }
        } catch (RuntimeException ignored) {}
        return Integer.MAX_VALUE;
    }

    private void global(int action, String done) {
        clearMarks();
        overlay.cursorShown = false;
        actions.presses(action);                     // [feature: record action]
        boolean ok = performGlobalAction(action);
        Log.i(TAG, "global action " + action + " -> " + ok);
        if (ok) overlay.say(done);
        else overlay.say("This phone doesn't allow that");
    }

    // ------------------------------------------------------------------ typing

    AccessibilityNodeInfo editableField() {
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

    /** A tappable search bar or search button on screen, if there is exactly one obvious one. */
    private AccessibilityNodeInfo searchBar() {
        final AccessibilityNodeInfo[] found = {null};
        walk((n, b) -> {
            if (found[0] != null || !n.isClickable()) return;
            String id = n.getViewIdResourceName();
            String label = (ownLabel(n) + " " + (id == null ? "" : id)).toLowerCase(java.util.Locale.ROOT);
            if (label.contains("search") && !SENSES.matcher(label.replace('_', ' ')).find()) found[0] = n;
        });
        return found[0];
    }

    /** What Talkpoint last put in a text box, so we know that text is real, not a placeholder. */
    private String lastTypedText;

    /**
     * The real text in a box, without its grey placeholder. Many apps (WhatsApp's "Ask Meta AI or
     * Search" box, for one) report the placeholder as if it were typed text, and don't flag it.
     */
    String currentText(AccessibilityNodeInfo f) {
        CharSequence s = f.getText();
        String t = s == null ? "" : s.toString();
        CharSequence hint = Build.VERSION.SDK_INT >= 26 ? f.getHintText() : null;
        CharSequence cd = f.getContentDescription();
        int a = f.getTextSelectionStart(), b = f.getTextSelectionEnd();
        boolean showingHint = Build.VERSION.SDK_INT >= 26 && f.isShowingHintText();
        Log.i(TAG, "text box " + f.getClassName() + " id=" + f.getViewIdResourceName() + " letters=" + t.length() + " showingHint=" + showingHint + " sel=" + a + "," + b);
        if (showingHint || t.isEmpty()) return "";
        if (t.equals(lastTypedText)) return t;                       // we typed it ourselves
        if ((hint != null && t.contentEquals(hint)) || (cd != null && t.contentEquals(cd))) return "";
        // Placeholder text has no cursor in it (or the cursor sits before it); real text a person
        // typed leaves the cursor after it. Only trust this for short single-line text.
        if ((a < 0 || (a == 0 && b == 0)) && t.length() <= 80 && !t.contains("\n")) return "";
        return t;
    }

    private void typeText(String words) { typeText(words, 2, false); }

    /** on: what's said after that is typed as well. [feature: keep typing] */
    private void typeText(String words, int mayOpenSearch, boolean on) {
        AccessibilityNodeInfo f = editableField();
        if (f == null && mayOpenSearch > 0) {
            // Many apps show a search *button* that turns into a text box when tapped (WhatsApp's
            // "Ask Meta AI or Search"). Tap it, then type once the box has appeared.
            AccessibilityNodeInfo bar = searchBar();
            if (bar != null) {
                Log.i(TAG, "no text box; opening search bar first");
                press(bar);
                later(800, () -> typeText(words, mayOpenSearch - 1, on));
                return;
            }
        }
        if (f == null) { overlay.say("No text box here. Tap one first"); return; }
        writer.type(words, 5, on);
    }

    // ---------------------------------------------------------------- typing like a keyboard
    //
    // Android 13+ lets an accessibility service act as a keyboard for the focused text box
    // (flagInputMethodEditor). Text goes in at the cursor, like real typing, so placeholders
    // ("Ask Meta AI or Search") are never read or copied, and the app's own listeners fire.

    /** The input connection to the focused text box, or null (old Android, or nothing focused). */
    private Object imeConnection() {
        if (Build.VERSION.SDK_INT < 33) return null;
        android.accessibilityservice.InputMethod im = getInputMethod();
        return im == null ? null : im.getCurrentInputConnection();
    }

    boolean setText(AccessibilityNodeInfo f, String value) {
        lastTypedText = value;
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, value.length());
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, value.length());
        f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
        return ok;
    }

    private void send() {
        if (TestRun.held(this, "send", "send button")) return;
        if (tapByName("send", Action.TAP, false)) return;
        enter();
    }

    void enter() {
        if (TestRun.held(this, "send", "enter key")) return;       // enter sends, in many chats
        actions.enters();                            // [feature: record action]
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
        Log.i(TAG, "open '" + Private.of(name) + "'");
        if (!appOnly && tapByName(name, Action.TAP, false)) return;
        if (SystemClock.uptimeMillis() - appsLoadedAt > 60_000 || apps.isEmpty()) loadApps();
        String bestLabel = null;
        double best = 0;
        for (String label : apps.keySet()) {
            double s = Fuzzy.score(name, label);
            if (s > best) { best = s; bestLabel = label; }
        }
        if (bestLabel == null || best < 0.72) {
            if (openStandard(name)) return;
            if (tapByName(name, Action.TAP, true)) return;
            if (!SETTING.matcher(Fuzzy.normalize(name)).find() && elseMeant("open " + name)) return;         // [feature: learned words] "open wifi settings" is understood further down
            if (meantTwice(java.util.Collections.singletonList("open " + name), () -> open(name, appOnly))) return;       // [feature: second listener]
            // "open level three" in a game: no app and nothing listed by that name.
            if (name.split(" ").length <= 4 && !name.matches(".*\\b(and|then|message|text|call|send|search|chat|whatsapp)\\b.*") && notListed("open " + name, name, Action.TAP, null, null)) return;
            // "open WhatsApp and message Mum" isn't an app name: let the AI work out what's meant.
            if (name.split(" ").length >= 2 && (everydayRequest("open " + name) || askBrain("open " + name))) return;
            miss("open " + name, "No app called “" + name + "”");
            return;
        }
        if (actions.opens(apps.get(bestLabel).getPackageName())) { overlay.say("Opening " + bestLabel); return; }        // [feature: record action]
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        i.setComponent(apps.get(bestLabel));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        clearMarks();
        startActivity(i);
        undoScreen("opening " + bestLabel);
        overlay.say("Opening " + bestLabel);
    }

    /** "open calendar" when no app has that name: whichever app this phone uses for it. */
    private boolean openStandard(String name) {
        String n = Fuzzy.normalize(name), cat;
        switch (n) {
            case "calendar": cat = Intent.CATEGORY_APP_CALENDAR; break;
            case "gallery": case "photos": cat = Intent.CATEGORY_APP_GALLERY; break;
            case "music": cat = Intent.CATEGORY_APP_MUSIC; break;
            case "email": case "mail": cat = Intent.CATEGORY_APP_EMAIL; break;
            case "maps": cat = Intent.CATEGORY_APP_MAPS; break;
            case "browser": case "internet": cat = Intent.CATEGORY_APP_BROWSER; break;
            case "calculator": cat = Intent.CATEGORY_APP_CALCULATOR; break;
            case "contacts": cat = Intent.CATEGORY_APP_CONTACTS; break;
            default: return false;
        }
        try {
            clearMarks();
            startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, cat).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            overlay.say("Opening " + n);
            return true;
        } catch (RuntimeException e) { Log.i(TAG, "nothing for " + cat); return false; }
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

    @SuppressWarnings("deprecation")
    private void answerCall() {
        if (TestRun.held(this, "call", "answer")) return;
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
        when(() -> !inCall(), 4000, () -> Log.i(TAG, "call ended"), () -> { Log.i(TAG, "still in a call"); overlay.say("Still in the call. Say “hang up” again"); });
        if (Build.VERSION.SDK_INT >= 28
                && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            try {
                if (((TelecomManager) getSystemService(TELECOM_SERVICE)).endCall()) { overlay.say("Call ended"); return; }
            } catch (RuntimeException ignored) {}
        }
        final String end = "((end|leave|cancel) (the )?(call|voice call|video call)|hang up|decline|end)";
        if (press(node(".*(end_call|leave_call|decline).*", end))) { overlay.say("Call ended"); return; }
        // Call screens hide their buttons after a moment. Touch the screen, then look again.
        gestureTap(screen().centerX(), screen().height() * 2 / 5, Action.TAP);
        tapSoon(end, "Couldn't end the call", "Call ended");
    }
}
