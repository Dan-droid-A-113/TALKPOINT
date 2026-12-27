package com.talkpoint;

import android.Manifest;
import android.app.AlertDialog;
import android.net.ConnectivityManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * What opens with Talkpoint's icon: the tiles, once it's set up. Before that, and from Tools, the steps to set it up. Someone with use of their
 * hands (a carer, family member or therapist) goes through those once; after that the phone is used by voice alone.
 */
public class MainActivity extends ControlsActivity {

    private AlertDialog updateQuestion;
    private LinearLayout updateBox;
    private boolean steps;                                // the steps were asked for, though all is set up

    @Override protected void onCreate(Bundle b) {
        steps = "setup".equals(getIntent().getStringExtra("at"));
        super.onCreate(b);
        if (b == null && getIntent().getBooleanExtra("update", false)) Updater.check(this, true);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        steps = "setup".equals(i.getStringExtra("at"));
        if (i.getBooleanExtra("update", false)) Updater.check(this, true);
    }

    @Override public void onBackPressed() { if (steps && ready() && isTaskRoot()) { steps = false; build(); } else super.onBackPressed(); }

    @Override protected void onPause() {
        Updater.watcher = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (updateQuestion != null) updateQuestion.dismiss();
        super.onDestroy();
    }

    @Override protected void onResume() {
        TalkService.endExamIfOver(this);
        // Start the microphone service now, while Talkpoint is on screen: Android only allows
        // a microphone service to start from the foreground, and without it a background app
        // hears silence.
        if (granted(Manifest.permission.RECORD_AUDIO)) MicService.start(this);
        super.onResume();                                 // makes the page again: permissions may have changed while the user was in Settings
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

    /** On the tiles only when there's something to say, on the page with the steps always. */
    private void showUpdate() {
        String notes = Updater.notes(this), status = Updater.status;
        UpdateInfo u = Updater.ready;
        boolean quiet = notes.isEmpty() && status.isEmpty() && u == null;
        updateBox.removeAllViews();
        updateBox.setVisibility(quiet && !stepping() ? View.GONE : View.VISIBLE);
        if (!notes.isEmpty()) {
            String[] n = notes.split("\n");
            line(text("Updated to " + n[0], 18, INK, true), 0);
            for (int i = 1; i < n.length; i++) if (!n[i].isEmpty()) line(text(n[i], 15, GRAPHITE, false), 9);
            line(button("Got it", false, v -> { Updater.notesSeen(this); showUpdate(); }), 14);
        }
        if (u != null && !Updater.busy) line(text("Talkpoint " + u.name + " is ready, " + megabytes(u.size), 18, INK, true), notes.isEmpty() ? 0 : 18);
        if (!status.isEmpty()) line(text(status, 16, INK, false), 8);
        if (Updater.busy) return;
        if (u != null) line(button("Update", true, v -> startUpdate()), 14);
        else if (notes.isEmpty() && stepping()) {
            if (status.isEmpty()) line(text("Version " + Updater.name(this), 16, INK, true), 0);
            line(button("Check for updates", false, v -> Updater.check(this, true)), 14);
        }
    }

    private void line(View v, int top) { put(updateBox, v, updateBox.getChildCount() == 0 ? 0 : top); }

    /** The sheet the update is on. */
    private void updates() {
        updateBox = sheet();
        showUpdate();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (granted(Manifest.permission.RECORD_AUDIO)) MicService.start(this);
        build();
    }

    // ------------------------------------------------------------------ the tiles

    /** Nothing that's really needed is missing. */
    private boolean ready() { return granted(Manifest.permission.RECORD_AUDIO) && serviceOn(); }
    private boolean stepping() { return steps || !ready(); }

    @Override String called() { return "Talkpoint"; }

    @Override void fill() { if (stepping()) steps(); else super.fill(); }

    @Override void above() {
        updates();
        // What the service really saw, so problems are visible without a computer.
        String problem = !MicService.running ? "The microphone service isn't running. Close Talkpoint and open it again" : TalkService.lastProblem;
        if (!problem.isEmpty()) { sheet(); add(text("Problem", 18, INK, true), 0); add(text(problem, 15, GRAPHITE, false), 6); }
        // [feature: laptop] The app this was tried in first.
        if (String.valueOf(Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)).contains("com.talkpoint.pointtalk/")) {
            sheet();
            add(text("Point Talk is on as well", 18, INK, true), 0);
            add(text("So both act on what you say. Talkpoint has the laptop now, so Point Talk can go: turn it off in Accessibility and uninstall it.", 15, GRAPHITE, false), 6);
            add(button("Open Accessibility", false, v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))), 14);
        }
    }

    // ------------------------------------------------------------------ the steps

    private void steps() {
        boolean mic = granted(Manifest.permission.RECORD_AUDIO), calls = granted(Manifest.permission.ANSWER_PHONE_CALLS), on = serviceOn();
        title("Set up", ready());
        add(text(on && mic ? "Everything Talkpoint needs is on. Say “Talkpoint, help” to see what you can say, and “Talkpoint, go to sleep” to pause."
                : "Talkpoint lets someone use this phone by voice alone. Ask a helper to do these steps once.", 16, INK, false), 0);
        if (on && mic) add(text(TalkService.lastHeard.isEmpty() ? "Last heard: nothing yet" : "Last heard: “" + TalkService.lastHeard + "”", 15, GRAPHITE, false), 8);

        step(1, "Allow the microphone", "So Talkpoint can hear commands.", mic, "Allow",
                v -> requestPermissions(Build.VERSION.SDK_INT >= 33
                        ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                        : new String[]{Manifest.permission.RECORD_AUDIO}, 1));
        step(2, "Allow phone calls", "So “call Dad” really calls, after asking you, and “answer call” and “hang up” work.",
                calls && granted(Manifest.permission.CALL_PHONE), "Allow",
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
        step(7, "Allow contacts", "So “message Lakshmi” finds the right person and opens the chat directly. "
                        + "Names are read on this phone only and never sent anywhere.", Contacts.allowed(this), "Allow",
                v -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 3));
        step(8, "Allow brightness", "Optional. For “brightness 40%”. Turn on “Allow modifying system settings”.", Settings.System.canWrite(this), "Allow",
                v -> startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + getPackageName()))));
        boolean silent = getSystemService(android.app.NotificationManager.class).isNotificationPolicyAccessGranted();
        step(9, "Allow silent mode", "Optional. For “silent mode”, and for changing the ringtone while the phone is on silent.", silent, "Allow",
                v -> startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        final boolean stays = getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        step(10, "Keep it running", "Optional. Some phones, such as OnePlus and Realme, end apps that work in the background. In App info, open Battery and choose “Unrestricted”, or allow background activity.", stays, "Open App info",
                v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        if (!TalkService.canExact(this)) step(11, "Allow alarms", "So class mode and messages for later happen on time.", false, "Allow",
                v -> startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName()))));
        updates();
    }

    /** One numbered step on a sheet of its own. The steps really are an order, so they carry numbers. */
    private void step(int n, String title, String body, boolean done, String button, View.OnClickListener go) {
        sheet();
        LinearLayout r = box(false), col = box(true);
        TextView num = name(String.valueOf(n), n > 9 ? 20 : 24);
        num.setTextColor(done ? 0xFF757575 : PAPER);
        num.setGravity(Gravity.CENTER);
        num.setBackground(new Look.Sheet(this, 22, done ? MIST : INK));
        r.addView(num, lp(px(44), px(44), 0));
        col.addView(text(title, 18, INK, true));
        put(col, text(body, 15, GRAPHITE, false), 5);
        if (done) put(col, text("Done", 15, INK, true), 10);
        else {
            TextView b = button(button, true, go);
            b.setContentDescription(button + ": " + title);
            LinearLayout.LayoutParams p = lp(WRAP, WRAP, 0);
            p.topMargin = px(14);
            col.addView(b, p);
        }
        LinearLayout.LayoutParams p = lp(0, WRAP, 1);
        p.leftMargin = px(16);
        r.addView(col, p);
        add(r, 0);
    }

    // ------------------------------------------------------------------ pieces

    private boolean granted(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    private boolean serviceOn() {
        if (TalkService.running) return true;
        String list = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return list != null && list.contains(getPackageName() + "/");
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
