package com.talkpoint;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps Talkpoint up to date without a computer. When Talkpoint is opened it reads one small file
 * from the update page. A newer version is offered, never installed without being asked for, and
 * only when it is the same app, signed with the same key, and exactly the file that page describes.
 */
public final class Updater extends BroadcastReceiver {

    private static final String REPO = "Dan-droid-A-113/talkpoint-updates";
    private static final String PAGE = "https://raw.githubusercontent.com/" + REPO + "/main/update.txt";
    private static final String[] FROM = {"https://github.com/" + REPO + "/", "https://raw.githubusercontent.com/" + REPO + "/"};

    private static final String LATER_CODE = "update_later_code", LATER_AT = "update_later_at", WANTED = "update_wanted_at",
            NOTES = "update_notes", SEEN = "update_seen_code";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** A newer version than this one, once it's been found. */
    static volatile UpdateInfo ready;
    /** What's going on, in words for the screen. Empty when nothing is. */
    static volatile String status = "";
    static volatile boolean busy;
    private static volatile long checkedAt, handedOverAt;
    /** Told whenever something above changes. Set by the screen that is showing. */
    static volatile Runnable watcher;

    private static void changed() { MAIN.post(() -> { Runnable w = watcher; if (w != null) w.run(); }); }
    private static void say(String s) { status = s; Log.i(TalkService.TAG, "update: " + s); changed(); }

    @SuppressWarnings("deprecation") static int code(Context c) {
        try {
            PackageInfo p = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) p.getLongVersionCode() : p.versionCode;
        } catch (PackageManager.NameNotFoundException e) { return Integer.MAX_VALUE; }
    }
    static String name(Context c) {
        try { return String.valueOf(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName); }
        catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    // ------------------------------------------------------------------ looking

    /** asked: the person said "check for updates", so say so when there's nothing or no connection. */
    static void check(Context context, boolean asked) {
        final Context c = context.getApplicationContext();
        if (busy || !asked && checkedAt != 0 && SystemClock.elapsedRealtime() - checkedAt < 60_000) return;
        checkedAt = SystemClock.elapsedRealtime();
        if (asked) say("Looking for a new version…");
        WORK.execute(() -> {
            try {
                UpdateInfo u = UpdateInfo.parse(UpdateInfo.read(PAGE), FROM);
                if (u == null) throw new IOException("the update page couldn't be read");
                ready = u.code > code(c) ? u : null;
                Log.i(TalkService.TAG, "update: newest is " + u.name + ", this is " + name(c));
                if (ready == null) tidy(c);
                if (asked) say(ready == null ? "Talkpoint " + name(c) + " is the newest version" : "");
                else changed();
            } catch (Exception e) {
                Log.i(TalkService.TAG, "update: not checked, " + e);
                if (asked) say("Couldn't check for updates. Is the phone online?");
            }
        });
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    /** Whether to ask now. After "Later", the same version waits half a day before it's offered again. */
    static boolean shouldAsk(Context c) {
        UpdateInfo u = ready;
        if (u == null || busy || TestRun.active(c)) return false;
        SharedPreferences p = prefs(c);
        return p.getInt(LATER_CODE, 0) != u.code || Math.abs(System.currentTimeMillis() - p.getLong(LATER_AT, 0)) > 12 * 3600_000L;
    }
    static void later(Context c) {
        UpdateInfo u = ready;
        if (u != null) prefs(c).edit().putInt(LATER_CODE, u.code).putLong(LATER_AT, System.currentTimeMillis()).apply();
    }

    static boolean allowed(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }
    /** They're on their way to allow installing. Android may restart Talkpoint there, so it's written down. */
    static void want(Context c, boolean on) { prefs(c).edit().putLong(WANTED, on ? System.currentTimeMillis() : 0).apply(); }
    static boolean wanted(Context c) { return Math.abs(System.currentTimeMillis() - prefs(c).getLong(WANTED, 0)) < 10 * 60_000L; }

    // ------------------------------------------------------------------ fetching and installing

    private static File folder(Context c) { return new File(c.getCacheDir(), "update"); }

    private static void tidy(Context c) {
        File[] old = folder(c).listFiles();
        if (old != null) for (File f : old) f.delete();
    }

    static void start(Context context) {
        final Context c = context.getApplicationContext();
        final UpdateInfo u = ready;
        if (u == null || busy) return;
        busy = true;
        want(c, false);
        say("Downloading " + u.name + "…");
        WORK.execute(() -> {
            try {
                File dir = folder(c), apk = new File(dir, "talkpoint-" + u.code + ".apk");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no room for the download");
                File[] old = dir.listFiles();
                if (old != null) for (File f : old) if (!f.equals(apk)) f.delete();
                if (dir.getUsableSpace() + apk.length() < u.size * 5 / 2) throw new IOException("the phone needs about " + u.size * 5 / 2 / 1_000_000 + " MB free for this");
                u.download(apk, p -> { status = "Downloading " + u.name + ": " + p + "%"; changed(); }, () -> false);
                verify(c, apk, u);
                prefs(c).edit().putString(NOTES, u.name + "\n" + String.join("\n", u.changes)).apply();
                say("Installing " + u.name + ". Tap Update or Install if the phone asks");
                handedOverAt = SystemClock.elapsedRealtime();
                install(c, apk);
            } catch (Exception e) {
                busy = false;
                handedOverAt = 0;
                say("Not updated: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }

    /** The same app, newer, and signed with the same key as the one that's running. */
    private static void verify(Context c, File apk, UpdateInfo u) throws IOException {
        PackageManager pm = c.getPackageManager();
        PackageInfo n = pm.getPackageArchiveInfo(apk.getPath(), signatures());
        if (n == null) throw new IOException("the downloaded file isn't an app");
        if (!c.getPackageName().equals(n.packageName)) throw new IOException("the downloaded file is a different app");
        long v = Build.VERSION.SDK_INT >= 28 ? n.getLongVersionCode() : n.versionCode;
        if (v != u.code || v <= code(c)) throw new IOException("the downloaded file isn't a newer version");
        try {
            PackageInfo mine = pm.getPackageInfo(c.getPackageName(), signatures());
            if (!Arrays.equals(signers(mine), signers(n))) throw new IOException("the new version isn't signed by the same developer");
        } catch (PackageManager.NameNotFoundException e) { throw new IOException(e); }
    }
    @SuppressWarnings("deprecation") private static int signatures() { return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES; }
    @SuppressWarnings("deprecation") private static Signature[] signers(PackageInfo p) throws IOException {
        Signature[] s = Build.VERSION.SDK_INT >= 28 ? p.signingInfo == null ? null : p.signingInfo.getApkContentsSigners() : p.signatures;
        if (s == null || s.length == 0) throw new IOException("the new version isn't signed");
        return s;
    }

    private static void install(Context c, File apk) throws IOException {
        PackageInstaller in = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(apk.length());
        // They already said yes in Talkpoint. Newer Androids may then skip their own question; many phones still ask.
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = in.createSession(sp);
        try (PackageInstaller.Session s = in.openSession(id)) {
            try (InputStream from = new FileInputStream(apk); OutputStream to = s.openWrite("talkpoint", 0, apk.length())) {
                byte[] b = new byte[256 * 1024];
                for (int n; (n = from.read(b)) > 0; ) to.write(b, 0, n);
                s.fsync(to);
            }
            Intent back = new Intent(c, Updater.class).setAction("com.talkpoint.UPDATE_RESULT");
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(c, id, back, flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            try { in.abandonSession(id); } catch (RuntimeException ignored) {}
            throw e;
        }
    }

    /** How the install went. When it works, Android closes this version, so only trouble ends up here. */
    @SuppressWarnings("deprecation")
    @Override public void onReceive(Context c, Intent r) {
        int s = r.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String why = String.valueOf(r.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        Log.i(TalkService.TAG, "update: install status " + s + " " + why);
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = r.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (RuntimeException e) { why = e.toString(); }
        }
        busy = false;
        handedOverAt = 0;
        if (s == PackageInstaller.STATUS_SUCCESS) { say("Updated"); return; }
        say(s == PackageInstaller.STATUS_FAILURE_ABORTED ? "Not updated. You can try again any time"
                : s == PackageInstaller.STATUS_FAILURE_STORAGE ? "Not updated: the phone is out of space"
                : s == PackageInstaller.STATUS_FAILURE_BLOCKED ? "Not updated: the phone blocked it" : "Not updated: " + why);
    }

    /** Back in Talkpoint with the old version still running: the phone's question was left unanswered. */
    static void cameBack() {
        final long at = handedOverAt;
        if (at == 0 || SystemClock.elapsedRealtime() - at < 15_000) return;
        // It may be a second away from finishing, and then this version is closed. Only give up after a while.
        MAIN.postDelayed(() -> {
            if (handedOverAt != at) return;
            handedOverAt = 0;
            busy = false;
            say("Not updated yet. Tap Update to try again");
        }, 25_000);
    }

    // ------------------------------------------------------------------ afterwards

    /** True once, the first time a new version runs. */
    static boolean justUpdated(Context c) {
        SharedPreferences p = prefs(c);
        int now = code(c), before = p.getInt(SEEN, 0);
        if (before == now) return false;
        p.edit().putInt(SEEN, now).apply();
        if (before == 0 || before > now) return false;
        WORK.execute(() -> tidy(c.getApplicationContext()));
        return true;
    }

    /** What changed in this version, if it came from the update page. The first line is its number. */
    static String notes(Context c) {
        String n = prefs(c).getString(NOTES, "");
        return n.startsWith(name(c) + "\n") ? n : "";
    }
    static void notesSeen(Context c) { prefs(c).edit().remove(NOTES).apply(); }
}
