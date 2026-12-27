package com.talkpoint;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

/**
 * Keeps the last few seconds of microphone sound in memory, so Talkpoint can check whose voice
 * said a command. It runs alongside the speech recognizer. The sound is never saved or sent
 * anywhere, and is overwritten every few seconds.
 *
 * With "own microphone" on, the recognizer gets its sound from here too (see OwnMic), turned up where it's quiet.
 * [feature: second listener] Whistle gets the words that weren't clear, in a file of Talkpoint's own that's gone a second later.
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
    volatile Runnable onKnock;                  // [feature: keep typing] a click may have begun
    volatile java.util.function.Consumer<ClickFinder.Click> onClick;     // [feature: keep typing] it was one, and it stood alone

    // [feature: own microphone] The same sound turned up, for the recognizer.
    private Louder louder;
    private short[] loud;
    private float level;                        // the loudest moment since level() was last asked

    // [feature: rests in silence] Notices when someone may be beginning to speak. It runs along all the time, so it always knows the room.
    private VoiceStart start;
    private boolean rings;                      // something began in the piece that was just taken in
    private Runnable wake;                      // who wants to know that, once
    private int ease;                           // how much more willing it has become

    synchronized void watch(boolean on) {
        if (!on) { start = null; wake = null; }
        else if (start == null) anew();
    }

    private void anew() { start = new VoiceStart(); start.ease(ease); }

    /** It watches, and has done so long enough to know the room. */
    synchronized boolean watches() { return start != null && current != null && start.knows(); }

    /** Runs this once, on the microphone's own thread, when a voice may be beginning or the microphone gives nothing at all any more. */
    synchronized void wake(Runnable r) { wake = r; rings = false; }

    private synchronized Runnable woken() {
        if (!rings || wake == null) return null;
        Runnable w = wake;
        wake = null;
        rings = false;
        return w;
    }

    /** When the newest thing that may have been a voice began (uptimeMillis), 0 when there was none. */
    synchronized long voiceBegan() { long ago = start == null ? -1 : start.began(); return ago < 0 ? 0 : writtenAt - ago * 1000 / RATE; }

    /** Whether something that may have been a voice was to be heard after that moment (uptimeMillis). */
    synchronized boolean voiceSince(long from) { long ago = start == null ? -1 : start.sounded(); return ago >= 0 && writtenAt - ago * 1000 / RATE >= from; }

    /** More willing from now on, because a voice was missed. */
    synchronized void ease(int steps) { ease = steps; if (start != null) start.ease(steps); }

    synchronized void turnUp(boolean on) {
        if (on && louder == null) { louder = callNow ? new Louder().atMost(CALL_MOST) : new Louder(); if (loud == null) loud = new short[ring.length]; }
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
        return Math.max(0, Math.min(written + 4L * RATE, written - (writtenAt - at) * RATE / 1000));       // a moment that's still to come counts too: nothing before it is given away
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

    // [feature: media filter] The microphone the way a phone call uses it: what the phone's own speaker plays is taken out of it.
    private static final double CALL_MOST = 4;          // so much is it turned up at most, or what's left of a song would be heard again
    private static final long CALL_DEAF = 2500;         // nothing at all from the beginning on, for so long: it doesn't work here. Later on, nothing is what's left of a song
    private volatile boolean callWanted, callNow;
    private volatile Runnable callFails;
    private Louder plain;                               // what the plain microphone had learned

    // Only the echo taken out, not the noise, or recorded three times as fine: neither kept more of his voice (his phone, 27 December, four ways, 16 commands).
    /** From now on with the microphone of a call, or with the plain one again. fails: called when the first can't be opened or gives nothing. */
    synchronized void call(boolean on, Runnable fails) { callFails = fails; callWanted = on; }
    boolean callNow() { return callNow && current != null; }

    /** How loud it was between two moments (uptimeMillis), in decibels below the loudest there can be. -100: nothing at all. */
    synchronized double loudness(long from, long to) {
        float[] x = between(from, to);
        double sum = 0;
        for (float v : x) sum += v * v;
        return x.length == 0 || sum == 0 ? -100 : Math.max(-100, 10 * Math.log10(sum / x.length));
    }

    @SuppressLint("MissingPermission")   // callers check RECORD_AUDIO first
    private static AudioRecord open(boolean call) {
        int min = Math.max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE), source = call ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.VOICE_RECOGNITION;
        AudioRecord r = null;
        try {
            // An app that records a voice message or a video meanwhile isn't cut off by it.
            if (call && Build.VERSION.SDK_INT >= 30) r = new AudioRecord.Builder().setAudioSource(source).setPrivacySensitive(false).setBufferSizeInBytes(min)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).build();
            else r = new AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min);
            if (r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("not initialized");
            r.startRecording();
            return r;
        } catch (RuntimeException e) {
            if (r != null) r.release();
            throw e;
        }
    }

    synchronized boolean start() {
        if (current != null) return true;
        final AudioRecord rec;
        final boolean call = callWanted;
        try { rec = open(call); }
        catch (RuntimeException e) {
            problem = e.toString();
            Log.w(TalkService.TAG, "voice tap failed: " + e);
            if (call) failed("couldn't be opened, " + e);
            return false;
        }
        problem = "";
        written = 0;
        if (start != null) anew();                  // [feature: rests in silence] what was heard before the microphone went off is long ago
        final Object me = new Object();
        current = me;
        new Thread(() -> read(me, rec, call), "talkpoint-voicetap").start();
        return true;
    }

    private void failed(String why) {
        callWanted = false;
        Log.i(TalkService.TAG, "media filter: the call microphone " + why);
        Runnable f = callFails;
        if (f != null) f.run();
    }

    /** Takes the echo out where the phone can do that. It's on by itself on most phones, but not on all. */
    private static android.media.audiofx.AudioEffect[] effects(AudioRecord r) {
        android.media.audiofx.AudioEffect[] e = {null, null};
        try { if (AcousticEchoCanceler.isAvailable() && (e[0] = AcousticEchoCanceler.create(r.getAudioSessionId())) != null) e[0].setEnabled(true); } catch (RuntimeException ignored) {}
        try { if (NoiseSuppressor.isAvailable() && (e[1] = NoiseSuppressor.create(r.getAudioSessionId())) != null) e[1].setEnabled(true); } catch (RuntimeException ignored) {}
        Log.i(TalkService.TAG, "media filter: call microphone, echo " + (e[0] == null ? "not offered" : e[0].getEnabled() ? "taken out" : "stays") + ", noise " + (e[1] == null ? "not offered" : e[1].getEnabled() ? "taken out" : "stays"));
        return e;
    }

    /** The other microphone is on: what was learned about the room and the voice with the first one doesn't count for it, but it's kept for later. */
    private synchronized void changed(boolean call) {
        if (call == callNow) return;
        callNow = call;
        if (louder != null && call) { plain = louder; louder = new Louder().atMost(CALL_MOST); }
        else if (louder != null) louder = plain == null ? new Louder() : plain;
        if (!call) plain = null;
        if (start != null) anew();                  // [feature: rests in silence]
    }

    /** Reads until stopped. Only this thread releases the recording, so it is never freed mid-read. */
    private void read(Object me, AudioRecord r, boolean call) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        short[] buf = new short[RATE / 20];      // 50 ms
        short[] up = new short[buf.length];
        android.media.audiofx.AudioEffect[] fx = call ? effects(r) : null;                  // [feature: media filter]
        long heard = SystemClock.uptimeMillis();                                            // [feature: media filter] 0: it gave something
        changed(call);                                                                      // [feature: media filter]
        while (current == me) {
            if (callWanted != call) {                                                       // [feature: media filter]
                boolean to = callWanted;
                close(r, fx);
                try { r = open(to); }
                catch (RuntimeException e) {
                    r = null;
                    if (to) { failed("couldn't be opened, " + e); try { r = open(false); to = false; } catch (RuntimeException again) { e = again; } }
                    if (r == null) { problem = e.toString(); Log.w(TalkService.TAG, "voice tap failed: " + e); break; }
                }
                call = to;
                fx = call ? effects(r) : null;
                heard = SystemClock.uptimeMillis();
                changed(call);
            }
            int n = r.read(buf, 0, buf.length);
            if (n < 0) { problem = "microphone error " + n; break; }
            if (call) {                                                                     // [feature: media filter]
                for (int i = 0; i < n && heard > 0; i++) if (buf[i] != 0) heard = 0;
                if (heard > 0 && SystemClock.uptimeMillis() - heard > CALL_DEAF) failed("gives nothing");
            }
            if (!take(me, buf, n, up)) break;
            Runnable w = woken();                    // [feature: rests in silence]
            if (w != null) w.run();
            clicked(buf, n);
        }
        synchronized (this) { if (current == me) current = null; notifyAll(); }
        if (r != null) close(r, fx);
    }

    private static void close(AudioRecord r, android.media.audiofx.AudioEffect[] fx) {
        if (fx != null) for (android.media.audiofx.AudioEffect e : fx) if (e != null) try { e.release(); } catch (RuntimeException ignored) {}
        try { r.stop(); } catch (RuntimeException ignored) {}
        r.release();
    }

    private void clicked(short[] buf, int n) {
        ClickFinder f = clicks;
        if (f == null) return;
        Runnable two = onClicks, knock = onKnock;
        java.util.function.Consumer<ClickFinder.Click> one = onClick;
        if (f.feed(buf, n) && two != null) two.run();
        if (f.knock() && knock != null) knock.run();
        if (f.one() && one != null) one.accept(f.newest());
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
        if (start != null) rings = start.feed(buf, n) | start.dead() & !callNow;           // [feature: rests in silence] the microphone of a call gives nothing at all while only the speaker sounds
        notifyAll();
        return true;
    }

    /** Only for tests: this file (16 kHz, 16 bit) is heard instead of the microphone, as fast as it was spoken. */
    synchronized void pretend(java.io.File f, Runnable over) {
        current = f;
        written = 0;
        if (f.getName().startsWith("still")) anew();                // [feature: rests in silence] a recording with long pauses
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
                    Runnable r = woken();                    // [feature: rests in silence]
                    if (r != null) r.run();                  // [feature: rests in silence]
                    clicked(buf, buf.length);
                }
            } catch (java.io.IOException | InterruptedException e) { problem = e.toString(); }
            synchronized (this) { if (current == f) current = null; notifyAll(); }
            over.run();
        }, "talkpoint-eartest").start();
    }

    synchronized void stop() { current = null; notifyAll(); }

    /** The sound from the given time (uptimeMillis) until now, as floats from -1 to 1. */
    synchronized float[] since(long from) { return between(from, writtenAt); }

    /** The same until another time. [feature: second listener] */
    synchronized float[] between(long from, long to) {
        long last = Math.max(0, writtenAt - to) * RATE / 1000, ms = Math.max(0, writtenAt - from);
        int n = (int) Math.max(0, Math.min(Math.min(RATE * ms / 1000, written), ring.length) - last);
        float[] out = new float[n];
        long first = written - last - n;
        for (int i = 0; i < n; i++) out[i] = ring[(int) ((first + i) % ring.length)] / 32768f;
        return out;
    }
}
