package com.talkpoint;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

/**
 * Keeps the last few seconds of microphone sound in memory, so Talkpoint can check whose voice
 * said a command. It runs alongside the speech recognizer. The sound is never saved or sent
 * anywhere, and is overwritten every few seconds.
 *
 * With "own microphone" on, the recognizer gets its sound from here too (see OwnMic), turned up where it's quiet.
 */
final class VoiceTap implements OwnMic.Sound {

    static final int RATE = 16000;
    private static final int KEEP_SECONDS = 8;

    private final short[] ring = new short[RATE * KEEP_SECONDS];
    private long written;                       // samples since the start
    private long writtenAt;                     // when the newest sample arrived
    private volatile Object current;            // the recording in progress, or null. In a test, the file played instead
    volatile String problem = "";
    volatile ClickFinder clicks;                // set while two tongue clicks should be noticed
    volatile Runnable onClicks;

    // [feature: own microphone] The same sound turned up, for the recognizer.
    private Louder louder;
    private short[] loud;
    private float level;                        // the loudest moment since level() was last asked

    synchronized void turnUp(boolean on) {
        if (on && louder == null) { louder = new Louder(); if (loud == null) loud = new short[ring.length]; }
        else if (!on) louder = null;
    }

    double gain() { Louder l = louder; return l == null ? 1 : l.gain(); }

    /** The loudest moment since the last time, from 0 to 1. */
    synchronized float level() { float x = level; level = 0; return x; }

    /**
     * When something was said much too quietly for how far it was turned up: turns those words up again, in the sound that's
     * kept for the recognizer, and returns when they began (uptimeMillis). 0 when there's nothing like that.
     */
    synchronized long again() {
        int ago = louder == null ? 0 : louder.tooQuiet();
        if (ago == 0 || ago > RATE * 6) return 0;
        long from = Math.max(0, written - ago - RATE * 3 / 10);
        for (long i = from; i < written; i++) { int k = (int) (i % ring.length); loud[k] = Louder.louder(ring[k], louder.needed()); }
        return writtenAt - (written - from) * 1000 / RATE;
    }

    synchronized void understood() { if (louder != null) louder.tooQuiet(); }

    @Override public synchronized long position(long at) {
        if (written == 0) return 0;
        return Math.max(0, Math.min(written, written - (writtenAt - at) * RATE / 1000));
    }

    @Override public synchronized int read(long[] at, byte[] out) throws InterruptedException {
        if (written <= at[0]) wait(200);
        if (current == null || louder == null) return -1;
        long from = Math.max(at[0], written - ring.length + RATE / 2);      // the recognizer was far too slow: skip what's gone
        int n = (int) Math.max(0, Math.min(written - from, out.length / 2));
        for (int i = 0; i < n; i++) { short v = loud[(int) ((from + i) % ring.length)]; out[2 * i] = (byte) v; out[2 * i + 1] = (byte) (v >> 8); }
        at[0] = from + n;
        return n * 2;
    }

    boolean running() { return current != null; }

    @SuppressLint("MissingPermission")   // callers check RECORD_AUDIO first
    synchronized boolean start() {
        if (current != null) return true;
        AudioRecord r = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("not initialized");
            r.startRecording();
        } catch (RuntimeException e) {
            problem = e.toString();
            Log.w(TalkService.TAG, "voice tap failed: " + e);
            if (r != null) r.release();
            return false;
        }
        problem = "";
        written = 0;
        current = r;
        final AudioRecord rec = r;
        new Thread(() -> read(rec), "talkpoint-voicetap").start();
        return true;
    }

    /** Reads until stopped. Only this thread releases the recording, so it is never freed mid-read. */
    private void read(AudioRecord r) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        short[] buf = new short[RATE / 20];      // 50 ms
        short[] up = new short[buf.length];
        while (current == r) {
            int n = r.read(buf, 0, buf.length);
            if (n < 0) { problem = "microphone error " + n; break; }
            if (!take(r, buf, n, up)) break;
            ClickFinder f = clicks;
            Runnable go = onClicks;
            if (f != null && f.feed(buf, n) && go != null) go.run();
        }
        synchronized (this) { if (current == r) current = null; notifyAll(); }
        try { r.stop(); } catch (RuntimeException ignored) {}
        r.release();
    }

    /** Puts a piece of sound where the voice lock and the recognizer find it. False when this source isn't the current one any more. */
    private synchronized boolean take(Object from, short[] buf, int n, short[] up) {
        if (current != from) return false;
        if (louder != null) louder.turnUp(buf, n, up);
        for (int i = 0; i < n; i++) {
            int k = (int) ((written + i) % ring.length);
            ring[k] = buf[i];
            if (louder != null) loud[k] = up[i];
            level = Math.max(level, Math.abs(buf[i]) / 32768f);
        }
        written += n;
        writtenAt = SystemClock.uptimeMillis();
        notifyAll();
        return true;
    }

    /** Only for tests: this file (16 kHz, 16 bit) is heard instead of the microphone, as fast as it was spoken. */
    synchronized void pretend(java.io.File f, Runnable over) {
        current = f;
        written = 0;
        new Thread(() -> {
            short[] buf = new short[RATE / 20], up = new short[buf.length];
            byte[] b = new byte[buf.length * 2];
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(f)))) {
                long next = SystemClock.uptimeMillis();
                for (int quiet = 0; quiet < 80; ) {                     // four seconds of silence after the last word
                    int n = quiet > 0 ? -1 : in.read(b);
                    java.util.Arrays.fill(buf, (short) 0);
                    if (n <= 0) quiet++; else for (int i = 0; i + 1 < n; i += 2) buf[i / 2] = (short) (b[i] & 255 | b[i + 1] << 8);
                    next += 50;
                    long w = next - SystemClock.uptimeMillis();
                    if (w > 0) Thread.sleep(w);
                    if (!take(f, buf, buf.length, up)) break;
                }
            } catch (java.io.IOException | InterruptedException e) { problem = e.toString(); }
            synchronized (this) { if (current == f) current = null; notifyAll(); }
            over.run();
        }, "talkpoint-eartest").start();
    }

    synchronized void stop() { current = null; notifyAll(); }

    /** The sound from the given time (uptimeMillis) until now, as floats from -1 to 1. */
    synchronized float[] since(long from) {
        long ms = Math.max(0, writtenAt - from);
        int n = (int) Math.min(Math.min(RATE * ms / 1000, written), ring.length);
        float[] out = new float[n];
        long first = written - n;
        for (int i = 0; i < n; i++) out[i] = ring[(int) ((first + i) % ring.length)] / 32768f;
        return out;
    }
}
