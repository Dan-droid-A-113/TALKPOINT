package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.function.Consumer;

/**
 * [feature: second listener] The small second listener itself: Whistle by Cactus Compute (Apache License 2.0), 17 MB. What it's asked
 * and what is made of its answer is in SecondEar.
 *
 * It's the same program that runs the small AI (see Needle), only with another model. It's started for one question and ends with
 * the answer, so it takes no memory in between. It only gets sound Talkpoint has heard already, never opens the microphone, and
 * sends nothing anywhere. The sound and the words it's told to expect lie in Talkpoint's own folder while it listens to them, where
 * no other app can look, and are deleted as soon as it's done.
 *
 * Its file isn't in the app. It's fetched when the person wants it, and can be deleted again. Without it everything works as before.
 */
final class Whistle {

    /** Longer than this nobody waits for it: then things go on as if it weren't there. */
    static final long LIMIT = 1200;

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Process program;
    private volatile boolean busy, over;            // over: nobody waits for this answer any more
    volatile long lastMs;
    volatile String lastProblem = "";

    Whistle(Context c) {
        this.c = c.getApplicationContext();
        clean();
    }

    // ------------------------------------------------------------------ its file

    private static volatile Models.Offer offer;

    /** Which file it is stands in assets/second-ear.txt. */
    static Models.Offer offer(Context c) {
        if (offer != null) return offer;
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = c.getAssets().open("second-ear.txt")) {
            p.load(in);
            return offer = new Models.Offer("Second listener", "Listens to the same words again when they weren't clear, above all numbers and names", p.getProperty("file"), Long.parseLong(p.getProperty("size").trim()),
                    p.getProperty("url"), p.getProperty("sha256"));
        } catch (IOException | RuntimeException e) { return null; }
    }

    static File model(Context c) { Models.Offer o = offer(c); return new File(Models.folder(c), o == null ? "none" : o.file); }

    /** Whether it's on this phone, all of it. While it's being fetched, the file can have its full length already. */
    static boolean there(Context c) {
        Models.Offer o = offer(c);
        if (o == null) return false;
        return model(c).length() == o.size && Models.progress(c, o).isEmpty();
    }

    /** Fetches it, 17 MB, and switches it on. Only after the person asked for it. */
    static void get(Context c, boolean mobileData) {
        Features.set(c, Features.EAR, true);
        Models.download(c, offer(c), mobileData);
    }

    /** Whether the fetched file is exactly the one it should be. Looked at once, then remembered. */
    private boolean whole(File f, String sha) throws IOException {
        SharedPreferences p = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
        String now = f.length() + ":" + f.lastModified();
        if (Build.VERSION.SDK_INT >= 30 && now.equals(p.getString("ear_whole", ""))) return true;      // before Android 11 other apps can swap it, so it's looked at every time
        UpdateInfo u = new UpdateInfo();
        u.size = f.length();
        u.sha256 = sha;
        if (!u.matches(f)) return false;
        p.edit().putString("ear_whole", now).apply();
        return true;
    }

    static void delete(Context c) {
        File[] all = Models.folder(c).listFiles((d, n) -> n.matches("talkpoint-ear-\\d+\\.cact"));
        if (all != null) for (File f : all) if (!f.delete()) Log.w(TalkService.TAG, "second listener: couldn't delete " + f.getName());
    }

    // ------------------------------------------------------------------ asking it

    /** Whether it could be asked right now. Never two questions at once. */
    boolean ready() { return !busy && there(c) && Needle.program(c).canExecute(); }

    private File folder() { return new File(c.getFilesDir(), "ear"); }

    /** Left over when Talkpoint was stopped in the middle of a question. */
    private void clean() { File[] all = folder().listFiles(); if (all != null) for (File f : all) if (!f.delete()) Log.w(TalkService.TAG, "second listener: " + f.getName() + " is still there"); }

    /**
     * Gives it this sound (16 kHz, from -1 to 1) and the words to expect. then gets what it heard on the main thread, exactly once:
     * null when it didn't manage, after LIMIT at the latest. False when it can't be asked now, then nothing happens at all.
     */
    boolean ask(float[] sound, Collection<String> words, Consumer<SecondEar.Said> then) {
        if (!ready()) return false;
        busy = true;
        over = false;
        final long t0 = SystemClock.uptimeMillis();
        final boolean[] told = {false};
        final Runnable late = () -> {
            if (told[0]) return;
            told[0] = true;
            lastMs = SystemClock.uptimeMillis() - t0;
            lastProblem = "it took too long";
            stop();
            then.accept(null);
        };
        main.postDelayed(late, LIMIT);
        new Thread(() -> {
            final SecondEar.Said s = hear(sound, words);
            main.post(() -> {
                main.removeCallbacks(late);
                if (told[0]) return;
                told[0] = true;
                lastMs = SystemClock.uptimeMillis() - t0;
                then.accept(s);
            });
        }, "talkpoint-ear").start();
        return true;
    }

    private SecondEar.Said hear(float[] sound, Collection<String> words) {
        File wav = new File(folder(), "said.wav"), list = new File(folder(), "words.txt");
        lastProblem = "";
        try {
            Models.Offer o = offer(c);
            File m = model(c);
            if (o == null || !whole(m, o.sha)) { m.delete(); throw new IOException("its file was damaged. Get it again under AI model"); }
            folder().mkdirs();
            write(wav, SecondEar.wav(SecondEar.trim(sound)));
            write(list, SecondEar.file(words).getBytes(StandardCharsets.UTF_8));
            Process p;
            synchronized (this) {
                if (over) return null;
                p = program = new ProcessBuilder(Needle.program(c).getPath(), "--model", m.getPath(), "--audio", wav.getPath(), "--audio-language", "en", "--audio-keywords", list.getPath(),
                        "--audio-word-timestamps", "--threads", "4").directory(c.getFilesDir()).redirectErrorStream(true).start();
            }
            p.getOutputStream().close();
            String out = read(p.getInputStream());              // until it ends, by itself or because of stop()
            if (over) return null;
            SecondEar.Said s = SecondEar.read(out);
            if (s == null) lastProblem = out.trim().isEmpty() ? "no answer" : out.trim();
            return s;
        } catch (IOException | RuntimeException e) {
            lastProblem = String.valueOf(e.getMessage());
            return null;
        } finally {
            stop();
            wav.delete();
            list.delete();
            busy = false;
        }
    }

    /** Nobody waits for the answer any more. */
    synchronized void stop() {
        over = true;
        if (program != null) program.destroyForcibly();
        program = null;
    }

    private static void write(File f, byte[] b) throws IOException { try (OutputStream o = new FileOutputStream(f)) { o.write(b); } }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] part = new byte[4096];
        for (int n; (n = in.read(part)) > 0 && b.size() < 60_000; ) b.write(part, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
