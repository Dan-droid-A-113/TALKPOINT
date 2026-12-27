package com.talkpoint;

import android.app.ActivityManager;
import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Which AI model Talkpoint uses. Any .litertlm file will do: the format Google's AI Edge Gallery uses too.
 * Edge Gallery keeps its own downloads where Android lets no other app look, so models come from the
 * phone's shared folders (Downloads and the like), or are downloaded here.
 */
final class Models {

    static final String PREF = "ai_model";                  // the chosen file, or none for Talkpoint's own choice
    private static final String BROKEN = "ai_broken", TRYING = "ai_trying", SCORE = "ai_score ", LOADING = "ai_download ", PRINT = "ai_print ", WHOLE = "ai_whole ";
    private static final long SMALLEST = 50_000_000L;

    private Models() {}

    static final class Found {
        final File file;
        final boolean mine;                  // in Talkpoint's own folder, so Talkpoint may delete it
        Found(File f, boolean m) { file = f; mine = m; }
    }

    /** Models that can be downloaded without an account. */
    static final class Offer {
        final String name, about, url, file, sha;
        final long size;
        Offer(String n, String a, String f, long s, String u) { this(n, a, f, s, u, ""); }
        Offer(String n, String a, String f, long s, String u, String x) { name = n; about = a; file = f; size = s; url = u; sha = x; }
    }

    private static volatile Offer small;

    /**
     * Talkpoint's own small AI. It's fetched once, apart from the app: inside it, every update would be three times as big
     * and the phone would keep it twice. Which file it is stands in assets/small-ai.txt, written by ai-training/pack_ai.py.
     * [feature: Needle]
     */
    static Offer small(Context c) {
        if (small != null) return small;
        java.util.Properties p = new java.util.Properties();
        try (java.io.InputStream in = c.getAssets().open("small-ai.txt")) {
            p.load(in);
            return small = new Offer("Talkpoint's own", "Made for Talkpoint's commands, and plans whole tasks", p.getProperty("file"), Long.parseLong(p.getProperty("size").trim()), p.getProperty("url"), p.getProperty("sha256"));
        } catch (IOException | RuntimeException e) { return null; }
    }

    /** Whether a fetched file is exactly the one it should be. Looked at once, then remembered. Not on the main thread. */
    static boolean whole(Context c, File f, String sha) {
        String now = f.length() + ":" + f.lastModified() + ":" + sha;
        if (sha == null || sha.isEmpty() || Build.VERSION.SDK_INT >= 30 && now.equals(prefs(c).getString(WHOLE + f.getName(), ""))) return true;      // before Android 11 other apps can swap it, so it's looked at every time
        UpdateInfo u = new UpdateInfo();
        u.size = f.length();
        u.sha256 = sha;
        try { if (!u.matches(f)) return false; } catch (IOException e) { return false; }
        prefs(c).edit().putString(WHOLE + f.getName(), now).apply();
        return true;
    }

    /** The fingerprint of a file that Talkpoint fetched itself. "" for one that was put there by hand, or fetched before 0.36. */
    static String print(Context c, File f) { return folder(c).equals(f.getParentFile()) ? prefs(c).getString(PRINT + f.getName(), "") : ""; }
    /** This file comes from the person's own files, so it can be any. */
    static void byHand(Context c, File f) { prefs(c).edit().remove(PRINT + f.getName()).commit(); }

    /** Such a file is as good as a program, so each address is that of one version that never changes, and its fingerprint is known (Hugging Face, 27 December 2026). */
    static final Offer[] OFFERS = {
            new Offer("Qwen 3 0.6B", "Understands freer sentences. Slower than Talkpoint's own.", "Qwen3-0.6B.litertlm", 613_722_264L,
                    "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/e6687177e00897731e7716267eebd4eba0dde7c2/Qwen3-0.6B.litertlm", "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"),
            new Offer("Gemma 4 E2B", "Google's main phone model, the first one in Edge Gallery. Needs a strong phone.", "gemma-4-E2B-it.litertlm", 2_588_147_712L,
                    "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/6e5c4f1e395deb959c494953478fa5cec4b8008f/gemma-4-E2B-it.litertlm", "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"),
    };

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    static File folder(Context c) { return new File(c.getExternalFilesDir(null), "models"); }

    // ------------------------------------------------------------------ choosing

    /** The model the person chose, or null when it's gone, broken or was never chosen. */
    static File chosen(Context c) {
        String p = prefs(c).getString(PREF, "");
        if (p.isEmpty()) return null;
        File f = new File(p);
        return f.canRead() && f.length() > SMALLEST && !broken(c, f) ? f : null;
    }

    static void choose(Context c, File f) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (f == null) e.remove(PREF); else e.putString(PREF, f.getPath());
        e.commit();
    }

    /** Made only for picking an action: the prompt and the limits differ for these. */
    static boolean own(Context c, File f) { return f.equals(TalkService.trainedModelFile(c)) || f.getName().toLowerCase(Locale.ROOT).contains("functiongemma"); }

    /** Talkpoint's own model after its second training, which also taught it to plan. [feature: ultra mode] */
    static boolean plans(Context c, File f) { return f.equals(TalkService.trainedModelFile(c)) && f.getName().contains("-2"); }

    static long limitMs(Context c, File f) { return own(c, f) ? 8_000 : 25_000; }

    static String name(Context c, File f) {
        if (f.equals(TalkService.trainedModelFile(c))) return Needle.ready(c) ? "Talkpoint's first AI" : "Talkpoint's own";
        for (Offer o : OFFERS) if (o.file.equals(f.getName())) return o.name;
        String n = f.getName().replaceAll("(?i)\\.litertlm$", "").replaceAll("[_-]+", " ").trim();
        return n.equalsIgnoreCase("functiongemma") ? "FunctionGemma 270M" : n;
    }

    // ------------------------------------------------------------------ models that don't work

    private static String stamp(File f) { return f.getName() + ":" + f.length(); }

    static boolean broken(Context c, File f) { return ("\n" + prefs(c).getString(BROKEN, "") + "\n").contains("\n" + stamp(f) + "\n"); }

    static void setBroken(Context c, File f, boolean on) {
        String all = ("\n" + prefs(c).getString(BROKEN, "") + "\n").replace("\n" + stamp(f) + "\n", "\n").trim();
        prefs(c).edit().putString(BROKEN, on ? (all + "\n" + stamp(f)).trim() : all).commit();
    }

    /** Around anything a strange model could bring all of Talkpoint down with. Off again when it went well. */
    static void trying(Context c, File f, boolean on) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (on) e.putString(TRYING, f.getPath()); else e.remove(TRYING);
        e.commit();
    }

    /** Called when Talkpoint starts. A model that took it down last time isn't used again by itself. Returns its name, or null. */
    static String afterCrash(Context c) {
        String p = prefs(c).getString(TRYING, "");
        if (p.isEmpty()) return null;
        prefs(c).edit().remove(TRYING).commit();
        File f = new File(p);
        if (own(c, f)) return null;
        setBroken(c, f, true);
        return name(c, f);
    }

    /** The small one that comes with the app. [feature: Needle] */
    static String smallScore(Context c) { return prefs(c).getString(SCORE + "needle", ""); }
    static void smallScore(Context c, String s) { prefs(c).edit().putString(SCORE + "needle", s).apply(); }

    static void score(Context c, File f, String s) { prefs(c).edit().putString(SCORE + stamp(f), s).apply(); }
    static String score(Context c, File f) { return prefs(c).getString(SCORE + stamp(f), ""); }

    // ------------------------------------------------------------------ finding

    /** Whether Talkpoint may look through the shared folders. */
    static boolean mayLook() { return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager(); }

    /** Every usable model on the phone that Android lets Talkpoint see. Takes a moment, so not on the main thread. */
    static List<Found> find(Context c) {
        List<Found> out = new ArrayList<>();
        File trained = TalkService.trainedModelFile(c), plain = TalkService.modelFile(c);
        if (trained.length() > TalkService.TRAINED_MIN_BYTES && real(trained)) out.add(new Found(trained, true));
        if (plain.length() > TalkService.MODEL_MIN_BYTES && real(plain)) out.add(new Found(plain, true));
        File[] mine = folder(c).listFiles();
        if (mine != null) for (File f : mine) if (isModel(f) && !loading(c, f)) out.add(new Found(f, true));
        if (mayLook()) for (File f : look(Environment.getExternalStorageDirectory())) out.add(new Found(f, false));
        return out;
    }

    /** Four folders deep, leaving out the places where only photos and other apps' things are. */
    private static List<File> look(File root) {
        List<File> out = new ArrayList<>();
        Deque<File> next = new ArrayDeque<>();
        next.add(root);
        int seen = 0, base = root.getPath().split("/").length;
        while (!next.isEmpty() && seen < 40_000 && out.size() < 30) {
            File[] all = next.poll().listFiles();
            if (all == null) continue;
            for (File f : all) {
                seen++;
                String n = f.getName();
                if (f.isDirectory()) {
                    if (!n.startsWith(".") && !n.matches("Android|DCIM|Pictures|Movies|Music|Ringtones|Alarms|Notifications|Podcasts|Recordings") && f.getPath().split("/").length - base < 4) next.add(f);
                } else if (isModel(f)) out.add(f);
            }
        }
        return out;
    }

    private static boolean isModel(File f) { return f.getName().toLowerCase(Locale.ROOT).endsWith(".litertlm") && f.length() > SMALLEST && real(f); }

    /** The first letters of every such file. A half-finished or renamed file doesn't have them. */
    static boolean real(File f) {
        byte[] b = new byte[8];
        try (FileInputStream in = new FileInputStream(f)) { return in.read(b) == 8 && new String(b, java.nio.charset.StandardCharsets.US_ASCII).equals("LITERTLM"); }
        catch (IOException e) { return false; }
    }

    // ------------------------------------------------------------------ does it fit

    static long free(Context c) { return c.getExternalFilesDir(null) == null ? 0 : c.getExternalFilesDir(null).getUsableSpace(); }

    /** The engine makes a prepared copy, about as big as the model, to start faster. Without room for it, it does without. */
    static String cache(Context c, File f) { return c.getCacheDir().getUsableSpace() > f.length() + 700_000_000L ? c.getCacheDir().getPath() : ":nocache"; }

    /** A word of warning when a model is big for this phone, or "". */
    static String warning(Context c, long size) {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        return size > m.totalMem * 0.45 ? "Too big for this phone's " + gb(m.totalMem) + " of memory" : size > m.totalMem * 0.25 ? "Heavy for this phone's " + gb(m.totalMem) + " of memory" : "";
    }

    static String gb(long bytes) { return bytes >= 950_000_000L ? String.format(Locale.ROOT, "%.1f GB", bytes / 1e9) : Math.round(bytes / 1e6) + " MB"; }

    // ------------------------------------------------------------------ downloading

    static void download(Context c, Offer o, boolean mobileData) {
        folder(c).mkdirs();
        File to = new File(folder(c), o.file);
        if (to.exists()) to.delete();
        long id = c.getSystemService(DownloadManager.class).enqueue(new DownloadManager.Request(Uri.parse(o.url)).setTitle(o.name).setDescription("AI model for Talkpoint")
                .setAllowedOverMetered(mobileData).setAllowedOverRoaming(false).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationUri(Uri.fromFile(to)));
        prefs(c).edit().putLong(LOADING + o.file, id).putString(PRINT + o.file, o.sha).commit();
    }

    static void stopDownload(Context c, Offer o) {
        long id = prefs(c).getLong(LOADING + o.file, -1);
        if (id >= 0) c.getSystemService(DownloadManager.class).remove(id);
        prefs(c).edit().remove(LOADING + o.file).commit();
        new File(folder(c), o.file).delete();
    }

    static boolean loading(Context c, File f) { return prefs(c).contains(LOADING + f.getName()); }

    /** "downloading, 12%", why it's waiting, "" when nothing is going on. */
    static String progress(Context c, Offer o) {
        long id = prefs(c).getLong(LOADING + o.file, -1);
        if (id < 0) return "";
        try (Cursor k = c.getSystemService(DownloadManager.class).query(new DownloadManager.Query().setFilterById(id))) {
            if (k == null || !k.moveToFirst()) { prefs(c).edit().remove(LOADING + o.file).apply(); return ""; }
            int status = k.getInt(k.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)), why = k.getInt(k.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
            long got = k.getLong(k.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)), all = k.getLong(k.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            switch (status) {
                case DownloadManager.STATUS_SUCCESSFUL: prefs(c).edit().remove(LOADING + o.file).commit(); return "";
                case DownloadManager.STATUS_FAILED:
                    stopDownload(c, o);
                    return why == DownloadManager.ERROR_INSUFFICIENT_SPACE ? "stopped: not enough space" : "stopped (" + why + "). Try again";
                case DownloadManager.STATUS_PAUSED: return why == DownloadManager.PAUSED_QUEUED_FOR_WIFI ? "waiting for Wi-Fi" : "waiting for the network";
                default: return "downloading, " + (all > 0 ? 100 * got / all + "%" : gb(got));
            }
        } catch (RuntimeException e) { return ""; }
    }
}
