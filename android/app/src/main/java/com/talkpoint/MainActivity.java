package com.talkpoint;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.net.ConnectivityManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * The setup screen. Someone with use of their hands (a carer, family member or therapist)
 * goes through it once; after that the phone is used by voice alone.
 */
public class MainActivity extends Activity {

    private static final int INK = 0xFF000000;
    private static final int PAPER = 0xFFFFFFFF;
    private static final int GRAPHITE = 0xFF4D4D4D;
    private static final int RULE = 0xFFE3E3E3;
    private static final int MIST = 0xFFF2F2F2;

    private LinearLayout page, updateBox;
    private AlertDialog updateQuestion;
    private float dp;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (b == null && getIntent().getBooleanExtra("update", false)) Updater.check(this, true);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra("update", false)) Updater.check(this, true);
    }

    @Override protected void onPause() {
        Updater.watcher = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (updateQuestion != null) updateQuestion.dismiss();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        TalkService.endExamIfOver(this);
        // Start the microphone service now, while Talkpoint is on screen: Android only allows
        // a microphone service to start from the foreground, and without it a background app
        // hears silence.
        if (granted(Manifest.permission.RECORD_AUDIO)) MicService.start(this);
        build();   // permissions may have changed while the user was in Settings
        Updater.watcher = this::updateChanged;
        Updater.cameBack();
        if (Updater.wanted(this) && !Updater.allowed(this)) {
            Updater.want(this, false);
            Updater.status = "Not updated. Talkpoint needs that switch to install its own updates";
        }
        Updater.check(this, false);
        updateChanged();
    }

    // ------------------------------------------------------------------ updates

    /** Something about updates changed: refresh the line at the top, and ask when there's a new version. */
    private void updateChanged() {
        if (isFinishing() || updateBox == null) return;
        showUpdate();
        if (Updater.ready == null || Updater.busy) return;
        if (Updater.wanted(this) && Updater.allowed(this)) { Updater.start(this); return; }    // back from allowing it
        if (Updater.shouldAsk(this) && updateQuestion == null) askUpdate(Updater.ready);
    }

    private static String megabytes(long bytes) { return Math.round(bytes / 1e6) + " MB"; }

    private boolean onMobileData() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        return cm != null && cm.isActiveNetworkMetered();
    }

    private void askUpdate(UpdateInfo u) {
        StringBuilder m = new StringBuilder();
        for (String c : u.changes) m.append("• ").append(c).append('\n');
        m.append(m.length() == 0 ? "" : "\n").append(megabytes(u.size)).append(onMobileData() ? ", and you're on mobile data." : ".")
                .append(" Your settings and learned names stay.");
        updateQuestion = new AlertDialog.Builder(this)
                .setTitle("Talkpoint " + u.name + " is ready")
                .setMessage(m)
                .setPositiveButton("Update", (d, w) -> startUpdate())
                .setNegativeButton("Later", (d, w) -> Updater.later(this))
                .setOnCancelListener(d -> Updater.later(this))
                .setOnDismissListener(d -> updateQuestion = null)
                .show();
    }

    private void startUpdate() {
        Updater.later(this);            // if it doesn't work out, the line at the top stays, without asking again and again
        if (Updater.allowed(this)) { Updater.start(this); return; }
        Updater.want(this, true);
        new AlertDialog.Builder(this)
                .setTitle("Allow Talkpoint to update itself")
                .setMessage("Android asks for this once. On the next screen, turn on “Allow from this source”, then go back.")
                .setPositiveButton("Open settings", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); }
                    catch (RuntimeException e) { Updater.want(this, false); }
                })
                .setNegativeButton("Cancel", (d, w) -> Updater.want(this, false))
                .setOnCancelListener(d -> Updater.want(this, false))
                .show();
    }

    private void showUpdate() {
        updateBox.removeAllViews();
        String notes = Updater.notes(this), status = Updater.status;
        UpdateInfo u = Updater.ready;
        if (!notes.isEmpty()) {
            String[] n = notes.split("\n");
            updateBox.addView(text("Updated to " + n[0], 17, INK, true));
            for (int i = 1; i < n.length; i++) if (!n[i].isEmpty()) updateBox.addView(text("• " + n[i], 16, GRAPHITE, false));
            updateBox.addView(link("Got it", v -> { Updater.notesSeen(this); showUpdate(); }));
        }
        if (u != null && !Updater.busy) updateBox.addView(text("Talkpoint " + u.name + " is ready, " + megabytes(u.size), 17, INK, true));
        if (!status.isEmpty()) updateBox.addView(text(status, 16, INK, false));
        if (Updater.busy) return;
        if (u != null) updateBox.addView(link("Update", v -> startUpdate()));
        else if (notes.isEmpty()) {
            if (status.isEmpty()) updateBox.addView(text("Version " + Updater.name(this), 15, GRAPHITE, false));
            updateBox.addView(link("Check for updates", v -> Updater.check(this, true)));
        }
    }

    private TextView link(String s, View.OnClickListener go) {
        TextView t = text(s, 16, INK, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(px(48));
        t.setPaintFlags(t.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(go);
        return t;
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (granted(Manifest.permission.RECORD_AUDIO)) MicService.start(this);
        build();
    }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = px(24);
        page.setPadding(pad, px(28), pad, px(48));
        scroll.addView(page);

        boolean mic = granted(Manifest.permission.RECORD_AUDIO);
        boolean calls = granted(Manifest.permission.ANSWER_PHONE_CALLS);
        boolean on = serviceOn();
        // "Listening" only when sound actually arrived recently, not just because the switches are on.
        boolean hearing = on && mic && SystemClock.uptimeMillis() - TalkService.lastSoundAt < 60_000
                && TalkService.lastSoundAt > 0;

        // Hero: the state of the thing, said plainly, with the same ring the overlay uses.
        LinearLayout hero = row();
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.addView(new Ring(on && mic), new LinearLayout.LayoutParams(px(56), px(56)));
        TextView state = text(!on ? "Off" : !mic ? "Needs the microphone"
                : TalkService.panicked(this) ? "Everything is silent" : TalkService.classEnds(this) > 0 ? TalkService.examOn(this) ? "Exam mode" : "Quiet during class" : TalkService.paused(this) ? "Microphone paused"
                : hearing ? "Listening" : "On, not hearing yet", 28, INK, true);
        state.setPadding(px(16), 0, 0, 0);
        hero.addView(state);
        page.addView(hero);

        add(text(on && mic
                ? "Say “help” at any time to see what you can say. Say “go to sleep” to pause."
                : "Talkpoint lets someone use this phone by voice alone. Ask a helper to do these steps once.",
                17, GRAPHITE, false), 12);

        // What it's doing, on one line, and the way to everything behind it.
        if (on) {
            long end = TalkService.classEnds(this), left = (TestRun.until(this) - System.currentTimeMillis()) / 60_000 + 1;
            add(text("Microphone " + (MicLog.isOn() ? "on" : "off" + (MicLog.why().isEmpty() ? "" : " (" + MicLog.why() + ")")) + "   AI " + (TalkService.aiState(this).startsWith("ready") ? "awake" : TalkService.aiState(this).startsWith("asleep") ? "asleep" : "not ready")
                    + (end > 0 && TalkService.examOn(this) ? "   Exam until " + TalkService.clockText(end) : end > 0 ? "   Class until " + TalkService.clockText(end) : "") + (TestRun.active(this) ? "   Test, " + left + " min left" : ""), 15, INK, false), 12);
        }
        TextView controls = text("Controls", 16, PAPER, true);
        controls.setGravity(Gravity.CENTER);
        controls.setMinHeight(px(48));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(INK);
        cbg.setCornerRadius(px(24));
        controls.setBackground(cbg);
        controls.setClickable(true);
        controls.setFocusable(true);
        controls.setOnClickListener(v -> startActivity(new Intent(this, ControlsActivity.class)));
        add(controls, 12);
        add(text("Silence everything, switch parts off, try a sentence, speed, microphone log and backup.", 15, GRAPHITE, false), 4);

        // [feature: glass island] It's only there for who asks for it, so the switch is on the first page.
        Switch dynamic = new Switch(this);
        dynamic.setText("Dynamic island");
        dynamic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        dynamic.setTextColor(INK);
        dynamic.setTypeface(Letters.page(this, 17, false));
        dynamic.setChecked(Features.on(this, Features.ISLAND));
        dynamic.setOnCheckedChangeListener((CompoundButton bt, boolean c) -> Features.set(this, Features.ISLAND, c));
        add(dynamic, 16);
        add(text("On: the small glass circle at the top opens into a big panel. Off: it stays small, with the words in a small glass capsule.", 15, GRAPHITE, false), 4);

        updateBox = new LinearLayout(this);
        updateBox.setOrientation(LinearLayout.VERTICAL);
        add(updateBox, 12);
        showUpdate();

        // What the service really saw, so problems are visible without a computer.
        if (on && mic) {
            String heard = TalkService.lastHeard;
            String problem = TalkService.lastProblem;
            add(text(heard.isEmpty() ? "Last heard: nothing yet" : "Last heard: “" + heard + "”", 16, INK, false), 12);
            if (!problem.isEmpty()) add(text("Problem: " + problem, 16, INK, true), 8);
            if (!MicService.running) add(text("Microphone service: not running. Close and reopen Talkpoint.", 16, INK, true), 8);
        }

        add(heading("Set up"), 36);
        step(1, "Allow the microphone", "So Talkpoint can hear commands.", mic, "Allow",
                v -> requestPermissions(Build.VERSION.SDK_INT >= 33
                        ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                        : new String[]{Manifest.permission.RECORD_AUDIO}, 1));
        step(2, "Allow phone calls", "So “call Dad” really calls, after asking you, and “answer call” and “hang up” work.",
                calls && checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED, "Allow",
                v -> requestPermissions(new String[]{Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.CALL_PHONE}, 2));
        step(3, "Allow restricted settings",
                "Android blocks this for apps installed from a file. In App info, tap ⋮ at the top, then Allow restricted settings. Skip this if step 4 works.",
                on, "Open App info",
                v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
        step(4, "Turn on Talkpoint", "In Accessibility, open Talkpoint and switch it on.", on, "Open Accessibility",
                v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        step(5, "Turn on offline speech",
                "Optional, but faster and works without internet. In Settings, search “offline speech” or “speech recognition” and download your language.",
                false, "Open Settings",
                v -> openSpeechSettings());
        if (!Whistle.there(this) && Whistle.offer(this) != null) add(link("Numbers or names misheard? Get the second listener, " + Models.gb(Whistle.offer(this).size), v -> startActivity(new Intent(this, ModelsActivity.class).putExtra("at", "ear"))), 0);       // [feature: second listener]
        // [feature: Needle]
        Models.Offer ai = Models.small(this);
        String going = ai == null ? "" : Models.progress(this, ai), much = ai == null ? "" : Models.gb(ai.size);
        boolean newestAi = Needle.newest(this);
        step(6, Needle.ready(this) && !newestAi ? "Get the newer AI helper" : "Get the AI helper",
                "Optional, " + much + ", once. A small AI model that runs on this phone, understands freer sentences and plans whole tasks. "
                        + "It only ever picks from Talkpoint's own actions, and never sends or calls without you."
                        + (going.isEmpty() ? newestAi ? "" : " You can also say “download AI model”." : " Now: " + going + "."),
                newestAi, going.isEmpty() ? "Get it (" + much + ")" : "See how far it is",
                v -> { TalkService.downloadModel(this); startActivity(new Intent(this, ModelsActivity.class)); });
        add(link("Choose another AI model", v -> startActivity(new Intent(this, ModelsActivity.class))), 0);

        boolean contacts = Contacts.allowed(this);
        step(7, "Allow contacts", "So “message Lakshmi” finds the right person and opens the chat directly. "
                        + "Names are read on this phone only and never sent anywhere.", contacts, "Allow",
                v -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 3));

        boolean bright = Settings.System.canWrite(this);
        step(8, "Allow brightness", "Optional. For “brightness 40%”. Turn on “Allow modifying system settings”.", bright, "Allow",
                v -> startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName()))));
        boolean silent = getSystemService(android.app.NotificationManager.class).isNotificationPolicyAccessGranted();
        step(9, "Allow silent mode", "Optional. For “silent mode”, and for changing the ringtone while the phone is on silent.", silent, "Allow",
                v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        if (!TalkService.canExact(this)) step(10, "Allow alarms", "So class mode and messages for later happen on time.", false, "Allow",
                v -> startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName()))));
        long cache = TalkService.aiCacheBytes(this);
        if (cache > 1_000_000) {
            add(text("The AI keeps a working copy of " + cache / 1_000_000 + " MB so it wakes faster. You can delete it. "
                    + "It comes back the next time the AI is needed, and goes by itself after a week without use.", 15, GRAPHITE, false), 16);
            TextView free = text("Free up " + cache / 1_000_000 + " MB", 16, INK, true);
            free.setGravity(Gravity.CENTER);
            free.setMinHeight(px(48));
            GradientDrawable fbg = new GradientDrawable();
            fbg.setColor(0xFFF1F1F1);
            fbg.setCornerRadius(px(24));
            free.setBackground(fbg);
            free.setClickable(true);
            free.setFocusable(true);
            free.setOnClickListener(v -> { TalkService.clearAiCache(this); free.setText("Freed. The AI wakes a little slower next time"); });
            add(free, 12);
        }

        add(heading("Names"), 36);
        int knows = Contacts.lessons(this).size();
        add(text("Teach Talkpoint how you say a name that it keeps getting wrong." + (knows == 0 ? "" : " Learned so far: " + knows + "."), 16, GRAPHITE, false), 4);
        TextView names = text("Open names", 16, PAPER, true);
        names.setGravity(Gravity.CENTER);
        names.setMinHeight(px(48));
        GradientDrawable nbg = new GradientDrawable();
        nbg.setColor(INK);
        nbg.setCornerRadius(px(24));
        names.setBackground(nbg);
        names.setClickable(true);
        names.setFocusable(true);
        names.setOnClickListener(v -> startActivity(new Intent(this, NamesActivity.class)));
        add(names, 12);

        add(heading("Writing"), 36);
        add(text("Practise keyboard commands, save details such as your roll number, and set up tongue clicks.", 16, GRAPHITE, false), 4);
        TextView writing = text("Open writing", 16, PAPER, true);
        writing.setGravity(Gravity.CENTER);
        writing.setMinHeight(px(48));
        GradientDrawable wbg = new GradientDrawable();
        wbg.setColor(INK);
        wbg.setCornerRadius(px(24));
        writing.setBackground(wbg);
        writing.setClickable(true);
        writing.setFocusable(true);
        writing.setOnClickListener(v -> startActivity(new Intent(this, WriteActivity.class)));
        add(writing, 12);

        add(heading("Voice lock"), 36);
        boolean lock = VoiceLock.isOn(this);
        add(text(lock ? "On. Only the voices you added can use Talkpoint."
                        + (TalkService.lastVoice.isEmpty() ? "" : " Last voice: " + TalkService.lastVoice + ".")
                : "Off. Talkpoint obeys anyone it hears. Add your voice so other people and the TV can't control the phone.",
                16, GRAPHITE, false), 4);
        TextView manage = text(lock ? "Manage voices" : "Set up voice lock", 16, PAPER, true);
        manage.setGravity(Gravity.CENTER);
        manage.setMinHeight(px(48));
        GradientDrawable mbg = new GradientDrawable();
        mbg.setColor(INK);
        mbg.setCornerRadius(px(24));
        manage.setBackground(mbg);
        manage.setClickable(true);
        manage.setFocusable(true);
        manage.setOnClickListener(v -> startActivity(new Intent(this, VoiceActivity.class)));
        add(manage, 12);

        add(heading("Options"), 36);
        SharedPreferences prefs = getSharedPreferences(TalkService.PREFS, MODE_PRIVATE);
        Switch quiet = new Switch(this);
        quiet.setText("Silence the listening beep");
        quiet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        quiet.setTextColor(INK);
        quiet.setTypeface(Letters.page(this, 17, false));
        quiet.setChecked(prefs.getBoolean(TalkService.PREF_QUIET, false));
        quiet.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_QUIET, c).apply());
        add(quiet, 12);
        add(text("Some phones beep each time listening restarts. This mutes system sounds for a moment at each restart. Only for phones without speech recognition of their own; the others don't beep.",
                15, GRAPHITE, false), 4);

        Switch indian = new Switch(this);
        indian.setText("Understand Indian English");
        indian.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        indian.setTextColor(INK);
        indian.setTypeface(Letters.page(this, 17, false));
        indian.setChecked(TalkService.wantsIndian(this));
        indian.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_INDIAN, c).apply());
        add(indian, 20);
        String language = TalkService.languageState;
        add(text("Better with Indian accents and names. "
                + (!TalkService.wantsIndian(this) ? "" : language.equals("on") ? "Ready and in use."
                : language.isEmpty() ? "" : "Status: " + language + ". Until it's ready, Talkpoint uses the phone's own language."),
                15, GRAPHITE, false), 4);

        Switch beep = new Switch(this);
        beep.setText("Beep when ready for the next command");
        beep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        beep.setTextColor(INK);
        beep.setTypeface(Letters.page(this, 17, false));
        beep.setChecked(prefs.getBoolean(TalkService.PREF_READY_BEEP, true));
        beep.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_READY_BEEP, c).apply());
        add(beep, 20);
        add(text("A short soft beep when Talkpoint starts and after each command, so you know it's listening again.",
                15, GRAPHITE, false), 4);

        Switch pause = new Switch(this);
        pause.setText("Pause the microphone");
        pause.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        pause.setTextColor(INK);
        pause.setTypeface(Letters.page(this, 17, false));
        pause.setChecked(TalkService.paused(this));
        pause.setOnCheckedChangeListener((CompoundButton bt, boolean c) -> TalkService.setPaused(this, c));
        add(pause, 20);
        add(text("For class or a meeting. Nothing is heard until you turn it back on, here or from the notification.",
                15, GRAPHITE, false), 4);

        Switch wake = new Switch(this);
        wake.setText("Only act after “Talkpoint”");
        wake.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        wake.setTextColor(INK);
        wake.setTypeface(Letters.page(this, 17, false));
        wake.setChecked(TalkService.wakeOn(this));
        wake.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_WAKE, c).apply());
        add(wake, 20);
        add(text("Say “Talkpoint, open WhatsApp”. For 8 seconds after each command you can go on without its name. "
                + "Other talk in the room is ignored.", 15, GRAPHITE, false), 4);

        Switch dark = new Switch(this);
        dark.setText("Listen when the screen is off");
        dark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        dark.setTextColor(INK);
        dark.setTypeface(Letters.page(this, 17, false));
        dark.setChecked(prefs.getBoolean(TalkService.PREF_SCREEN_OFF, false));
        dark.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_SCREEN_OFF, c).apply());
        add(dark, 20);
        add(text("Off saves battery: the microphone stops with the screen and starts again with it.",
                15, GRAPHITE, false), 4);

        Switch aloud = new Switch(this);
        aloud.setText("Speak on the phone's speaker");
        aloud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        aloud.setTextColor(INK);
        aloud.setTypeface(Letters.page(this, 17, false));
        aloud.setChecked(prefs.getBoolean(TalkService.PREF_SPEAKER, false));
        aloud.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_SPEAKER, c).apply());
        add(aloud, 20);
        add(text("When this is off, answers are only spoken into headphones. Without headphones they are shown on screen. "
                + "A Bluetooth speaker counts as headphones.", 15, GRAPHITE, false), 4);

        Switch sms = new Switch(this);
        sms.setText("SMS drafts");
        sms.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        sms.setTextColor(INK);
        sms.setTypeface(Letters.page(this, 17, false));
        sms.setChecked(prefs.getBoolean(TalkService.PREF_SMS, true));
        sms.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_SMS, c).apply());
        add(sms, 20);
        add(text("“SMS Dad I'm outside” writes a draft for you to check. Talkpoint never sends an SMS itself.", 15, GRAPHITE, false), 4);

        Switch auto = new Switch(this);
        auto.setText("Send messages without asking again");
        auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        auto.setTextColor(INK);
        auto.setTypeface(Letters.page(this, 17, false));
        auto.setChecked(prefs.getBoolean(TalkService.PREF_AUTO_SEND, true));
        auto.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(TalkService.PREF_AUTO_SEND, c).apply());
        add(auto, 20);
        add(text("“Text Rahul I'll be late” sends by itself after a 4 second countdown. Say “stop” to cancel. "
                + "When this is off, Talkpoint writes the message and waits for “send”.", 15, GRAPHITE, false), 4);

        Switch sure = new Switch(this);
        sure.setText("Ask before calling");
        sure.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        sure.setTextColor(INK);
        sure.setTypeface(Letters.page(this, 17, false));
        sure.setChecked(prefs.getBoolean(Asker.PREF_ASK_CALL, true));
        sure.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                prefs.edit().putBoolean(Asker.PREF_ASK_CALL, c).apply());
        add(sure, 20);
        add(text("“Call Rahul” shows who it found and their number. Say “yes” to call, “no” for someone else. "
                + "When this is off, it calls after a 4 second countdown, and only asks when the name is unclear.", 15, GRAPHITE, false), 4);

        if (Build.VERSION.SDK_INT >= 33) {
            Switch seg = new Switch(this);
            seg.setText("Fast continuous listening");
            seg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            seg.setTextColor(INK);
            seg.setTypeface(Letters.page(this, 17, false));
            seg.setChecked(prefs.getBoolean(TalkService.PREF_SEGMENTED, false));
            seg.setOnCheckedChangeListener((CompoundButton bt, boolean c) ->
                    prefs.edit().putBoolean(TalkService.PREF_SEGMENTED, c).apply());
            add(seg, 20);
            add(text("Experimental. Hands each command over the moment you pause, without restarting the microphone. "
                    + "Turn off if commands stop working; Talkpoint also turns it off by itself if the phone doesn't support it.",
                    15, GRAPHITE, false), 4);
        }

        String week = TalkService.timetable(this);
        if (!week.isEmpty()) {
            add(heading("Your timetable"), 36);
            add(text(week + "\nTalkpoint is quiet during these. Say “clear my timetable” to remove them.", 15, GRAPHITE, false), 8);
        }
        java.util.List<String> did = TalkService.history(this, 10);
        if (!did.isEmpty()) {
            add(heading("What you asked"), 36);
            add(text(String.join("\n", did), 15, GRAPHITE, false), 8);
            TextView clear = text("Clear history", 16, INK, true);
            clear.setPadding(0, px(12), 0, px(12));
            clear.setClickable(true);
            clear.setFocusable(true);
            clear.setOnClickListener(v -> { TalkService.clearHistory(this); clear.setText("History cleared"); });
            add(clear, 4);
        }

        add(heading("Things to say"), 36);
        group("Messages and calls",
                "text Rahul I'll be late", "open Dad on WhatsApp", "SMS Dad I'm outside", "reply on my way",
                "call Mum, video call Mum", "stop, to cancel before it goes");
        group("Search and play",
                "search on YouTube corridor crew", "play Arijit Singh on Spotify", "order biryani on Swiggy",
                "search Amazon for earbuds", "google how to tie a tie", "what's the weather today");
        group("Class and meetings",
                "I'm in class until 2 pm", "I have class on weekdays from 9 am to 4 pm", "class mode off", "what did I miss",
                "exam mode until 1 pm, no calls, alarms or sounds");
        group("Short follow-ups, for a minute after",
                "read Rahul's last message, then “tell him I'm on my way”", "call him back, open his chat", "brightness 60, then “a bit less” or “make it 40%”", "too bright, too loud",
                "add milk to my list, then “add bread too”");
        group("Two things at once",
                "brightness 30% and start a 20-minute timer", "turn off Wi-Fi and Bluetooth", "call Mum and open WhatsApp");
        group("Stop and silence",
                "panic, silences everything", "don't send that, ignore what I said, that wasn't for you", "swipe Talkpoint's words up to stop, hold them to silence everything", "always ask before messaging Rahul", "that was wrong");
        group("Messages for later",
                "text Dad at 5 pm that I'm leaving", "in 10 minutes text Rahul come down", "cancel my scheduled messages", "read Dad's last message");
        group("Notes and lists",
                "note that the assignment is due Friday", "read my notes", "add milk and eggs to my list", "what's on my list");
        group("Going places",
                "navigate to the airport", "nearest petrol pump", "book an Uber to MG Road");
        group("Quick things",
                "remind me to call Mum at 6 pm", "take a photo, take a selfie", "pause, next song, volume 50", "rewind 30 seconds, skip ahead a minute", "increase volume by 5%, volume down by 1%", "alarm volume 80%, mute notifications", "ringtone down by 10%, all volumes to 50%", "what's my volume", "brightness 40%, make it a bit dimmer",
                "what time is it, battery level", "what's 15 percent of 200", "read my notifications", "turn on Bluetooth");
        group("Several steps",
                "open camera then take a photo", "when I say good night, turn off the torch then go home",
                "do that again, undo that, undo the last 3 things, what did you do", "my shortcuts");
        group("Tap things",
                "tap Send", "open WhatsApp", "show numbers, then say a number",
                "show grid, then a number to zoom, then tap", "cancel");
        group("Move around",
                "scroll down, scroll up a lot", "swipe left", "go back, go home",
                "recent apps, notifications, quick settings");
        group("Write",
                "type see you at five", "start typing, then stop typing", "backspace 5 times, delete the last 3 words", "delete that, clear text",
                "replace tomorrow with today", "I meant Lakshmi", "new line, next box", "select all, copy that, cut that, paste",
                "go to the end of the text, go after meeting", "show words, then delete 4", "undo, redo", "type my roll number",
                "show keyboard, hide keyboard", "send");
        group("Cursor",
                "show cursor", "up, down a bit, left a lot", "tap, long press, double tap");
        group("Phone",
                "answer call, hang up", "volume up, volume down", "lock phone, take screenshot");
        group("Listening",
                "help", "go to sleep", "wake up", "check for updates", "open controls, make a backup", "change AI model");

        setContentView(scroll);
    }

    // ------------------------------------------------------------------ pieces

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean serviceOn() {
        if (TalkService.running) return true;
        String list = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return list != null && list.contains(getPackageName() + "/");
    }

    private int px(float v) { return Math.round(v * dp); }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Letters.page(this, sp, bold));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private TextView heading(String s) {
        TextView t = text(s, 22, INK, true);
        t.setPadding(0, 0, 0, px(4));
        return t;
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(topDp);
        page.addView(v, lp);
    }

    /** One numbered setup step. The steps really are an order, so they carry numbers. */
    private void step(int n, String title, String body, boolean done, String button, View.OnClickListener go) {
        LinearLayout r = row();
        r.setPadding(0, px(16), 0, px(16));
        TextView num = text(String.valueOf(n), 17, done ? GRAPHITE : PAPER, true);
        num.setGravity(Gravity.CENTER);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        if (done) { dot.setColor(PAPER); dot.setStroke(px(1.5f), GRAPHITE); }
        else dot.setColor(INK);
        num.setBackground(dot);
        r.addView(num, new LinearLayout.LayoutParams(px(32), px(32)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(16), 0, 0, 0);
        col.addView(text(title, 18, INK, true));
        TextView bt = text(body, 15, GRAPHITE, false);
        bt.setPadding(0, px(2), 0, px(10));
        col.addView(bt);
        if (done) {
            col.addView(text("Done", 15, GRAPHITE, true));
        } else {
            TextView btn = text(button, 16, PAPER, true);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(px(20), 0, px(20), 0);
            btn.setMinHeight(px(48));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(INK);
            bg.setCornerRadius(px(24));
            btn.setBackground(bg);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setOnClickListener(go);
            btn.setContentDescription(button + ": " + title);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, px(48));
            col.addView(btn, lp);
        }
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        View line = new View(this);
        line.setBackgroundColor(RULE);
        page.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)));
        page.addView(r);
    }

    private void group(String title, String... lines) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(16), px(14), px(16), px(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(MIST);
        bg.setCornerRadius(px(12));
        box.setBackground(bg);
        box.addView(text(title, 15, GRAPHITE, true));
        for (String l : lines) {
            TextView t = text("“" + l + "”", 18, INK, false);
            t.setPadding(0, px(6), 0, 0);
            box.addView(t);
        }
        add(box, 12);
    }

    /** The overlay's listening ring, drawn large: filled-in when listening, faint when off. */
    private final class Ring extends View {
        private final boolean live;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Ring(boolean live) { super(MainActivity.this); this.live = live; }
        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(live ? INK : MIST);
            c.drawCircle(cx, cy, getWidth() / 2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f * dp);
            p.setColor(live ? PAPER : Color.argb(110, 0, 0, 0));
            c.drawCircle(cx, cy, getWidth() * 0.22f, p);
            if (live) {
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, getWidth() * 0.07f, p);
            }
        }
    }

    // Opens the phone's speech/language settings, trying the most specific screen first.
    private void openSpeechSettings() {
        String[] actions = {
                "android.settings.VOICE_INPUT_SETTINGS",
                Settings.ACTION_LOCALE_SETTINGS,
                Settings.ACTION_SETTINGS };
        for (String a : actions) {
            try {
                Intent i = new Intent(a);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Exception ignored) { }
        }
        android.widget.Toast.makeText(this, "Open Settings and search for offline speech",
                android.widget.Toast.LENGTH_LONG).show();
    }
}
