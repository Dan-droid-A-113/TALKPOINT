package com.talkpoint;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.File;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Only for tests, and only when it's asked for, because it can be heard: plays a recording of somebody speaking on the phone's speaker, as loud as
 * the media volume is, and says how loud each of the two microphones hears it and which words the recognizer gets out of that. Nothing of it is taken
 * for a command, and no sound is kept. [feature: media filter]
 */
final class MediaTest {

    private MediaTest() {}

    private static final int RATE = VoiceTap.RATE;

    private static final String[] HOW = {"plain", "call"};

    /**
     * f: 16 kHz, 16 bit. at: where each piece begins, in seconds.
     */
    static void run(TalkService s, File f, int[] at, int seconds) {
        new Thread(() -> {
            try {
                show("Thank you! Now just leave the phone there, please, and be quiet.\n\nIt plays a few more pieces by itself, for about a minute.");
                for (int from : at) for (int k = 0; k < HOW.length; k++) {
                    VoiceTap t = new VoiceTap();
                    t.turnUp(true);
                    t.call(k > 0, null);
                    if (!t.start()) { Log.i(TalkService.TAG, "MEDIA the microphone couldn't be opened: " + t.problem); continue; }
                    SystemClock.sleep(1800);
                    long quiet = SystemClock.uptimeMillis();
                    double room = t.loudness(quiet - 1000, quiet);
                    long began = play(f, from, seconds);
                    long now = SystemClock.uptimeMillis();
                    double all = t.loudness(began + 1000, now);
                    byte[] sound = sound(t, began, now);
                    boolean really = t.callNow();
                    t.stop();
                    SystemClock.sleep(300);
                    String words = words(s, sound, sound.length);
                    Log.i(TalkService.TAG, String.format(Locale.ROOT, "MEDIA %s%s microphone, second %d: room %.0f dB, what plays %.0f dB, %d words heard: %s", HOW[k], really == k > 0 ? "" : " (not really)", from, room, all, words.isEmpty() ? 0 : words.split("\\s+").length, words));
                }
            } catch (Exception e) { Log.i(TalkService.TAG, "MEDIA failed: " + e); }
            show("Done. Thank you!");
            Log.i(TalkService.TAG, "MEDIA over");
        }, "talkpoint-mediatest").start();
    }

    /** What the recognizer would have got between two moments. */
    private static byte[] sound(VoiceTap t, long from, long to) throws InterruptedException {
        byte[] all = new byte[(int) ((to - from) * RATE / 1000 * 2)], b = new byte[3200];
        long[] pos = {t.position(from)};
        int n = 0;
        while (n < all.length) { int got = t.read(pos, b); if (got <= 0) break; got = Math.min(got, all.length - n); System.arraycopy(b, 0, all, n, got); n += got; }
        return n == all.length ? all : java.util.Arrays.copyOf(all, n);
    }

    // The page that says what to say. LookPages shows it.
    private static java.lang.ref.WeakReference<android.widget.TextView> page = new java.lang.ref.WeakReference<>(null);
    private static volatile String shown = "";

    static android.view.View page(android.app.Activity a) {
        android.widget.TextView t = new android.widget.TextView(a);
        int p = Math.round(28 * a.getResources().getDisplayMetrics().density);
        t.setPadding(p, p, p, p);
        t.setTextSize(32);
        t.setGravity(android.view.Gravity.CENTER);
        t.setTextColor(android.graphics.Color.WHITE);
        t.setBackgroundColor(android.graphics.Color.BLACK);
        t.setText(shown);
        a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        page = new java.lang.ref.WeakReference<>(t);
        return t;
    }

    private static void show(String s) {
        shown = s;
        new Handler(Looper.getMainLooper()).post(() -> { android.widget.TextView t = page.get(); if (t != null) t.setText(shown); });
    }

    /** Somebody says what the page shows while a voice plays, once with each microphone: whether his own words still come through. Nothing of it is carried out. */
    static void say(TalkService s, File reel, String[] words) {
        final AudioManager am = (AudioManager) s.getSystemService(Context.AUDIO_SERVICE);
        new Thread(() -> {
            try {
                show("A voice plays now.\n\nSet the volume to how loud you watch reels.");
                SystemClock.sleep(2000);
                play(reel, 0, 8);
                Log.i(TalkService.TAG, "MEDIA volume " + am.getStreamVolume(AudioManager.STREAM_MUSIC) + " of " + am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                for (int k : new int[] {1, 0}) {
                    VoiceTap t = new VoiceTap();
                    t.turnUp(true);
                    t.call(k == 1, null);
                    if (!t.start()) { Log.i(TalkService.TAG, "MEDIA the microphone couldn't be opened: " + t.problem); continue; }
                    show((k == 1 ? "Now say out loud what you see here, the way you always talk to Talkpoint.\n\nThe voice plays meanwhile. Just talk over it." : "Once more, the same words, please."));
                    SystemClock.sleep(k == 1 ? 5500 : 3000);
                    final int seconds = 3 + words.length * 4;
                    Thread p = new Thread(() -> { try { play(reel, 8, seconds); } catch (java.io.IOException e) { Log.i(TalkService.TAG, "MEDIA failed: " + e); } }, "talkpoint-mediareel");
                    p.start();
                    SystemClock.sleep(1800);
                    byte[][] all = new byte[words.length][];
                    for (int i = 0; i < words.length; i++) {
                        long from = SystemClock.uptimeMillis();
                        show("Say:\n\n“" + words[i] + "”\n\n\n" + (i + 1) + " of " + words.length);
                        SystemClock.sleep(3700);
                        long until = SystemClock.uptimeMillis();
                        all[i] = sound(t, from, until);
                        show("");
                        SystemClock.sleep(250);
                    }
                    p.join();
                    boolean really = t.callNow();
                    double gain = t.gain();
                    t.stop();
                    show("One moment …");
                    SystemClock.sleep(300);
                    for (int i = 0; i < words.length; i++) Log.i(TalkService.TAG, "MEDIA said to the " + HOW[k] + " microphone" + (really == (k == 1) ? "" : " (not really)") + ", “" + words[i] + "”: heard “" + words(s, all[i], all[i].length) + "”" + (i == 0 ? String.format(Locale.ROOT, ", turned up %.1f times", gain) : ""));
                }
            } catch (Exception e) { Log.i(TalkService.TAG, "MEDIA failed: " + e); }
            Log.i(TalkService.TAG, "MEDIA said it all");
        }, "talkpoint-mediasay").start();
    }

    /** Only plays it, for the way back and forth between the microphones. On the emulator, where nothing can be heard. */
    static void play(File f, int seconds) {
        new Thread(() -> { try { play(f, 0, seconds); } catch (Exception e) { Log.i(TalkService.TAG, "MEDIA failed: " + e); } Log.i(TalkService.TAG, "MEDIA over"); }, "talkpoint-mediatest").start();
    }

    /** Plays it to the end. When it began. */
    private static long play(File f, int from, int seconds) throws java.io.IOException {
        byte[] b = new byte[RATE * 2 * seconds];
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) { in.seek(Math.min(f.length(), RATE * 2L * from)); int got = in.read(b); if (got < b.length) b = java.util.Arrays.copyOf(b, Math.max(0, got) / 2 * 2); }
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(b.length, 4096)).setTransferMode(AudioTrack.MODE_STATIC).build();
        try {
            t.write(b, 0, b.length);
            long began = SystemClock.uptimeMillis();
            t.play();
            SystemClock.sleep(b.length * 1000L / (RATE * 2) + 200);
            return began;
        } finally { try { t.stop(); } catch (RuntimeException ignored) {} t.release(); }
    }

    /** What the phone's own recognizer hears in it. */
    private static String words(TalkService s, byte[] sound, int n) throws Exception {
        final CountDownLatch over = new CountDownLatch(1);
        final StringBuilder out = new StringBuilder();
        final String[] partial = {""};
        final SpeechRecognizer[] rec = {null};
        final ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> {
            rec[0] = SpeechRecognizer.createOnDeviceSpeechRecognizer(s);
            rec[0].setRecognitionListener(new RecognitionListener() {
                private void add(Bundle b) { ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION); if (l != null && !l.isEmpty() && !l.get(0).trim().isEmpty()) { out.append(out.length() == 0 ? "" : " ").append(l.get(0).trim()); partial[0] = ""; } }
                @Override public void onResults(Bundle b) { add(b); over.countDown(); }
                @Override public void onSegmentResults(Bundle b) { add(b); }
                @Override public void onEndOfSegmentedSession() { over.countDown(); }
                @Override public void onError(int e) { over.countDown(); }
                @Override public void onPartialResults(Bundle b) { ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION); if (l != null && !l.isEmpty()) partial[0] = l.get(0); }
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onEvent(int t, Bundle b) {}
            });
            rec[0].startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, TalkService.INDIAN)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p[0]).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE));
        });
        Thread pour = new Thread(() -> { try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(p[1])) { for (int i = 0; i < n; i += 3200) o.write(sound, i, Math.min(3200, n - i)); o.write(new byte[RATE * 3]); } catch (java.io.IOException ignored) {} }, "talkpoint-mediapour");
        pour.start();
        boolean ended = over.await(12, TimeUnit.SECONDS);
        main.post(() -> { if (rec[0] != null) rec[0].destroy(); });
        SystemClock.sleep(400);
        String w = (out + " " + partial[0]).trim();
        return ended || !w.isEmpty() ? w : "";
    }
}
