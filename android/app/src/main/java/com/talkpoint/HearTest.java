package com.talkpoint;

import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Only for tests: gives sound files to the phone's own speech recognizer, without a sound being
 * played and without the microphone. If anything opens the microphone meanwhile, it stops at once.
 */
final class HearTest implements RecognitionListener {

    private final TalkService s;
    private final List<File> files = new ArrayList<>();
    private ArrayList<String> names;
    private SpeechRecognizer rec;
    private ParcelFileDescriptor sound;
    private String partial = "";
    private int at = -1;
    private long began, startedAt;
    private boolean over;

    HearTest(TalkService s) { this.s = s; }

    private final AudioManager.AudioRecordingCallback watch = new AudioManager.AudioRecordingCallback() {
        @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> c) { if (!c.isEmpty()) stop("something opened the microphone"); }
    };

    void run(String dir, boolean withNames) {
        File d = new File(s.getExternalFilesDir(null), dir == null ? "hear" : dir);
        File[] all = d.listFiles((x, n) -> n.endsWith(".pcm"));
        if (Build.VERSION.SDK_INT < 33 || all == null || all.length == 0) { Log.i(TalkService.TAG, "HEAR nothing to do in " + d); return; }
        Arrays.sort(all);
        files.addAll(Arrays.asList(all));
        if (withNames) try { names = new ArrayList<>(Files.readAllLines(new File(d, "names.txt").toPath())); } catch (java.io.IOException e) { names = null; }
        AudioManager am = s.getSystemService(AudioManager.class);
        if (!am.getActiveRecordingConfigurations().isEmpty()) { Log.i(TalkService.TAG, "HEAR not started: the microphone is in use"); return; }
        am.registerAudioRecordingCallback(watch, s.main);
        rec = SpeechRecognizer.isOnDeviceRecognitionAvailable(s) ? SpeechRecognizer.createOnDeviceSpeechRecognizer(s) : SpeechRecognizer.createSpeechRecognizer(s);
        rec.setRecognitionListener(this);
        began = SystemClock.uptimeMillis();
        Log.i(TalkService.TAG, "HEAR begin " + files.size() + " files, names=" + (names == null ? 0 : names.size()));
        next();
    }

    private final Runnable late = () -> { Log.i(TalkService.TAG, "HEAR late " + name()); result(null); };

    private String name() { return at >= 0 && at < files.size() ? files.get(at).getName().replace(".pcm", "") : "-"; }

    private void next() {
        if (over) return;
        if (++at >= files.size()) { stop("all done"); return; }
        if (!TestRun.active(s)) { stop("the run ended"); return; }
        if (at % 40 == 0) TestRun.renew(s);
        partial = "";
        startedAt = SystemClock.uptimeMillis();
        try {
            sound = ParcelFileDescriptor.open(files.get(at), ParcelFileDescriptor.MODE_READ_ONLY);
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, sound)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
            if (names != null) i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, names);
            rec.startListening(i);
        } catch (Exception e) { stop("failed: " + e); return; }
        s.main.removeCallbacks(late);
        s.main.postDelayed(late, 9000);
    }

    private void result(List<String> r) {
        if (over) return;
        s.main.removeCallbacks(late);
        String all = r == null || r.isEmpty() || r.get(0).trim().isEmpty() ? partial : String.join(" / ", r);
        Log.i(TalkService.TAG, "HEARD " + name() + " | " + all + " | " + (SystemClock.uptimeMillis() - startedAt) + " ms");
        try { if (sound != null) sound.close(); } catch (java.io.IOException ignored) {}
        s.main.postDelayed(this::next, 120);
    }

    private void stop(String why) {
        if (over) return;
        over = true;
        s.main.removeCallbacks(late);
        Log.i(TalkService.TAG, "HEAR end: " + why + ", " + Math.max(0, at) + " files in " + (SystemClock.uptimeMillis() - began) / 1000 + " s");
        s.getSystemService(AudioManager.class).unregisterAudioRecordingCallback(watch);
        try { rec.cancel(); rec.destroy(); } catch (RuntimeException ignored) {}
        try { if (sound != null) sound.close(); } catch (java.io.IOException ignored) {}
    }

    @Override public void onResults(Bundle b) { result(b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)); }
    @Override public void onError(int e) { if (partial.isEmpty()) partial = "(error " + e + ")"; result(null); }
    @Override public void onPartialResults(Bundle b) {
        List<String> p = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (p != null && !p.isEmpty() && !p.get(0).trim().isEmpty()) partial = p.get(0).trim();
    }
    @Override public void onReadyForSpeech(Bundle b) {}
    @Override public void onBeginningOfSpeech() {}
    @Override public void onRmsChanged(float v) {}
    @Override public void onBufferReceived(byte[] b) {}
    @Override public void onEndOfSpeech() {}
    @Override public void onEvent(int t, Bundle b) {}
}
