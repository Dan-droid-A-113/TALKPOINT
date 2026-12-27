package com.talkpoint;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Talkpoint's small AI: Needle 3 by Cactus Compute (Apache License 2.0), 121 million parameters in 63 MB, trained further on
 * Talkpoint's own actions. It does both jobs: a single command said in free words, and a plan for a whole task.
 *
 * It runs as a program of its own beside Talkpoint, not inside it. While it's awake it takes about 80 MB that don't count as
 * Talkpoint's; the model before it took 500 MB more, and this phone then ended Talkpoint to get them back. It starts in
 * about a second, answers in about half a second, and ends by itself after a while without a question.
 *
 * It only ever talks to this phone (127.0.0.1) and sends nothing anywhere. Its file is fetched once, apart from the app.
 *
 * [feature: Needle]
 */
final class Needle {

    private static final long IDLE = 120_000, START = 8_000, SMALLEST = 5_000_000;

    private final Context c;
    private Process program;
    private int port;
    private long usedAt;
    volatile String state = "asleep";
    volatile long lastMs;

    Needle(Context c) { this.c = c.getApplicationContext(); }

    private static File lib(Context c, String name) { return new File(c.getApplicationInfo().nativeLibraryDir, name); }

    static File program(Context c) { return lib(c, "libcactus.so"); }

    /** Before Android 11, other apps can change what's in Talkpoint's folder. A model from there is only used if it's exactly the one it should be. */
    private static final boolean SAFE_FOLDER = Build.VERSION.SDK_INT >= 30;

    /**
     * Its file. "needle.cact" in Talkpoint's folder is one to try out. Otherwise it's the one this version of the app asks
     * for, an older one until that has been fetched, or a copy inside the app.
     */
    static File model(Context c) {
        File dir = c.getExternalFilesDir(null), own = dir == null || !SAFE_FOLDER ? null : new File(dir, "needle.cact");
        if (own != null && own.length() > SMALLEST) return own;
        Models.Offer o = Models.small(c);
        if (o != null && dir != null) {
            File f = new File(Models.folder(c), o.file);
            if (f.length() == o.size || !SAFE_FOLDER) return f;
            File[] all = Models.folder(c).listFiles((d, n) -> n.matches("talkpoint-ai-\\d+\\.cact"));
            File old = null;
            if (all != null) for (File x : all) if (!x.equals(f) && x.length() > SMALLEST && !toolsOf(c, x).isEmpty() && (old == null || x.lastModified() > old.lastModified())) old = x;
            if (old != null) return old;
        }
        return lib(c, "libneedle.so");
    }

    /** The list of actions a model was trained with. An older model has to get its own older list, "needle-tools-2.json". */
    private static String toolsOf(Context c, File m) {
        Models.Offer o = Models.small(c);
        if (o == null || !m.getName().startsWith("talkpoint-ai-") || m.getName().equals(o.file)) return "needle-tools.json";
        String own = "needle-tools-" + m.getName().replaceAll("\\D+", "") + ".json";
        try (InputStream in = c.getAssets().open(own)) { return own; } catch (IOException e) { return ""; }
    }

    private static volatile String eyesOf = "";
    private static volatile boolean eyes;

    /** Whether the model in use knows the text reader (from the third training round on). */
    static boolean knowsEyes(Context c) {
        File m = model(c);
        String now = m.getPath() + m.length();
        if (!now.equals(eyesOf)) {
            try (InputStream in = c.getAssets().open(toolsOf(c, m))) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                copy(in, b);
                eyes = new String(b.toByteArray(), StandardCharsets.UTF_8).contains("look_for");
            } catch (IOException e) { eyes = false; }
            eyesOf = now;
        }
        return eyes;
    }

    static boolean ready(Context c) { return program(c).canExecute() && model(c).length() > SMALLEST; }

    /** Whether the one this version asks for is there, not just an older one. */
    static boolean newest(Context c) {
        Models.Offer o = Models.small(c);
        File f = model(c);
        return ready(c) && (o == null || !f.getName().startsWith("talkpoint-ai-") || f.getName().equals(o.file));
    }

    boolean awake() { Process p = program; return p != null && p.isAlive(); }

    /** Gets it ready before the question is finished. Blocks for a second. */
    synchronized void wake() throws IOException {
        if (awake()) return;
        start();
        usedAt = SystemClock.uptimeMillis();
    }

    /** Asks it. Blocks for a second or so, so never on the main thread. */
    synchronized NeedleCalls.Answer ask(String said) throws IOException {
        long t0 = SystemClock.uptimeMillis();
        if (!awake()) start();
        usedAt = SystemClock.uptimeMillis();
        try {
            post("/reset", "{}");
            NeedleCalls.Answer a = NeedleCalls.read(post("/complete", Json.write(Json.map("input", NeedleCalls.plain(said)))), said);
            lastMs = SystemClock.uptimeMillis() - t0;
            usedAt = SystemClock.uptimeMillis();
            // Other apps on this phone can reach the port, so what was asked doesn't stay in its memory.
            try { post("/reset", "{}"); } catch (IOException ignored) {}
            return a;
        } catch (IOException e) {
            stop("no answer: " + e.getMessage());
            throw e;
        }
    }

    private void start() throws IOException {
        state = "waking up";
        File m = model(c);
        Models.Offer o = Models.small(c);
        if (o != null && m.getName().equals(o.file)) {
            if (!Models.whole(c, m, o.sha)) { m.delete(); state = "damaged"; throw new IOException("Its file was damaged on the way here. Get it again under AI model"); }
            File[] all = Models.folder(c).listFiles((d, n) -> n.matches("talkpoint-ai-\\d+\\.cact") && !n.equals(o.file));
            if (all != null) for (File x : all) if (x.delete()) Log.i(TalkService.TAG, "Needle: removed the older " + x.getName());
        }
        File tools = new File(c.getFilesDir(), "needle-tools.json");
        try (InputStream in = c.getAssets().open(toolsOf(c, m)); OutputStream out = new FileOutputStream(tools)) { copy(in, out); }
        IOException last = null;
        for (int round = 0; round < 3; round++) {
            port = freePort();
            Process p = new ProcessBuilder(program(c).getPath(), "--model", m.getPath(), "--tools", tools.getPath(), "--threads", "4", "--max", "384", "--serve", "--port", String.valueOf(port))
                    .directory(c.getFilesDir()).redirectErrorStream(true).start();
            StringBuilder said = new StringBuilder();
            Thread ears = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    for (String l; (l = r.readLine()) != null; ) synchronized (said) { if (said.length() < 2000) said.append(l).append('\n'); said.notifyAll(); }
                } catch (IOException ignored) {}
                synchronized (said) { said.notifyAll(); }
            }, "talkpoint-needle");
            ears.setDaemon(true);
            ears.start();
            long end = SystemClock.uptimeMillis() + START;
            boolean up = false;
            synchronized (said) {
                while (!(up = said.indexOf("serving on") >= 0 || answers(port)) && p.isAlive() && SystemClock.uptimeMillis() < end) {
                    try { said.wait(150); } catch (InterruptedException e) { break; }
                }
            }
            // Somebody answers there, but its own words haven't come yet. If it was another app, ours finds the place taken and ends.
            if (up && said.indexOf("serving on") < 0) SystemClock.sleep(300);
            if (up && p.isAlive()) { program = p; state = "ready"; Log.i(TalkService.TAG, "Needle awake"); return; }
            p.destroy();
            last = new IOException(said.length() == 0 ? "it didn't start" : said.toString().trim());
        }
        state = "failed: " + last.getMessage();
        throw last;
    }

    /** Android picks one that's free, so no other app can already be waiting there to answer in its place. */
    private static int freePort() throws IOException {
        try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) { return s.getLocalPort(); }
    }

    private static boolean answers(int port) {
        try (java.net.Socket s = new java.net.Socket(java.net.Proxy.NO_PROXY)) { s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 100); return true; }
        catch (IOException e) { return false; }
    }

    private String post(String path, String body) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection(java.net.Proxy.NO_PROXY);
        try {
            h.setConnectTimeout(1000);
            h.setReadTimeout(12_000);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Content-Type", "application/json");
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            h.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = h.getOutputStream()) { o.write(b); }
            InputStream in = h.getResponseCode() < 400 ? h.getInputStream() : h.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) try (InputStream i = in) { copy(i, out); }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally { h.disconnect(); }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
    }

    /** Ends it when it wasn't asked anything for a while. Returns true while it should be looked at again later. */
    boolean restIfIdle() {
        if (!awake()) return false;
        if (SystemClock.uptimeMillis() - usedAt < IDLE) return true;
        stop("idle");
        return false;
    }

    void stop(String why) {
        Process p = program;
        program = null;
        if (p == null) return;
        p.destroy();
        state = "asleep";
        Log.i(TalkService.TAG, "Needle asleep (" + why + ")");
    }
}
