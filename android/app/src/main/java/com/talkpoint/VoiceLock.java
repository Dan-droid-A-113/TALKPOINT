package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Decides whose voice a piece of sound is. A small model on the phone turns speech into a
 * "voiceprint" (a list of numbers), which is compared with the prints of the people added.
 *
 * It keeps other people and the TV from controlling the phone. It is not a password: a good
 * recording of an added voice can pass.
 */
final class VoiceLock {

    static final String PREF_ON = "voice_lock";
    static final String PREF_STRICTNESS = "voice_lock_strictness";   // -1 easier, 0 normal, 1 strict
    /** Less speech than this says too little about whose voice it is. */
    static final float MIN_SECONDS = 0.25f;

    static final class Person {
        final String name;
        final float[] print;
        Person(String name, float[] print) { this.name = name; this.print = print; }
    }

    static final class Match {
        String name = "";       // closest person
        float score = -1;       // how close, 1 is identical
        float needed;           // the score needed for this much speech
        float seconds;          // seconds of actual speech
        float runnerUp = -1;    // the next closest person, when several voices are added
        float noise;            // how loud the background is under the speech, in dB (0 is as loud)
        boolean ok;
        @Override public String toString() {
            return String.format(java.util.Locale.ROOT, "%s closest=%s score=%.2f needed=%.2f speech=%.1fs background=%.0fdB",
                    ok ? "MATCH" : "no match", name, score, needed, seconds, noise);
        }
    }

    private static SpeakerEmbeddingExtractor engine;
    private static List<Person> people;

    private VoiceLock() {}

    // ------------------------------------------------------------------ settings and people

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
    }

    static boolean isOn(Context c) { return prefs(c).getBoolean(PREF_ON, false); }

    static void setOn(Context c, boolean on) { prefs(c).edit().putBoolean(PREF_ON, on).apply(); }

    static int strictness(Context c) { return prefs(c).getInt(PREF_STRICTNESS, 0); }

    static void setStrictness(Context c, int s) { prefs(c).edit().putInt(PREF_STRICTNESS, s).apply(); }

    private static File file(Context c) { return new File(c.getFilesDir(), "voices.json"); }

    static synchronized List<Person> people(Context c) {
        if (people == null) {
            List<Person> list = new ArrayList<>();
            File f = file(c);
            if (f.exists()) {
                try (FileInputStream in = new FileInputStream(f)) {
                    byte[] b = new byte[(int) f.length()];
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                    JSONArray a = new JSONArray(new String(b, 0, off, StandardCharsets.UTF_8));
                    for (int i = 0; i < a.length(); i++) {
                        JSONArray p = a.getJSONObject(i).getJSONArray("print");
                        float[] v = new float[p.length()];
                        for (int k = 0; k < v.length; k++) v[k] = (float) p.getDouble(k);
                        list.add(new Person(a.getJSONObject(i).getString("name"), v));
                    }
                } catch (IOException | JSONException e) {
                    Log.w(TalkService.TAG, "couldn't read voices: " + e);
                }
            }
            people = list;
        }
        return new ArrayList<>(people);
    }

    /** Adds a person, replacing anyone with the same name. */
    static synchronized void add(Context c, Person p) throws IOException {
        List<Person> list = people(c);
        list.removeIf(x -> x.name.equalsIgnoreCase(p.name));
        list.add(p);
        save(c, list);
    }

    /** Removes a person. With nobody left there is nobody to match, so the lock goes off. */
    static synchronized void remove(Context c, String name) throws IOException {
        List<Person> list = people(c);
        list.removeIf(x -> x.name.equals(name));
        save(c, list);
        if (list.isEmpty()) setOn(c, false);
    }

    private static void save(Context c, List<Person> list) throws IOException {
        JSONArray a = new JSONArray();
        try {
            for (Person p : list) {
                JSONArray v = new JSONArray();
                for (float x : p.print) v.put((double) x);
                a.put(new JSONObject().put("name", p.name).put("print", v));
            }
        } catch (JSONException e) { throw new IOException(e); }
        File tmp = new File(c.getFilesDir(), "voices.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(a.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(file(c))) throw new IOException("couldn't save");
        people = list;
    }

    // ------------------------------------------------------------------ matching

    /** Loads the model if needed (under a second). Not for the main thread. */
    static synchronized void load(Context c) {
        if (engine == null) {
            engine = new SpeakerEmbeddingExtractor(c.getApplicationContext().getAssets(),
                    new SpeakerEmbeddingExtractorConfig("speaker.onnx", 2, false, "cpu"));
        }
    }

    /** The voiceprint of some speech. Not for the main thread. */
    static synchronized float[] print(Context c, float[] speech) {
        load(c);
        OnlineStream s = engine.createStream();
        try {
            s.acceptWaveform(speech, VoiceTap.RATE);
            s.inputFinished();
            return unit(engine.compute(s));
        } finally { s.release(); }
    }

    /** Who said this? Not for the main thread. */
    static Match match(Context c, float[] sound) {
        Match m = new Match();
        float[] speech = speechOnly(sound);
        m.seconds = speech.length / (float) VoiceTap.RATE;
        m.needed = needed(m.seconds, strictness(c)) + tuned(c);
        m.noise = background(sound);
        if (m.seconds < MIN_SECONDS) return m;
        float[] v = print(c, speech);
        for (Person p : people(c)) {
            float s = dot(v, p.print);
            if (s > m.score) { m.runnerUp = m.score; m.score = s; m.name = p.name; } else m.runnerUp = Math.max(m.runnerUp, s);
        }
        m.ok = m.score >= m.needed;
        return m;
    }

    /**
     * Short commands carry less of a voice, so even the right person scores lower on them. These
     * levels come from trying real recordings of several people cut to different lengths.
     */
    static float needed(float seconds, int strictness) {
        float base = seconds < 0.7f ? 0.28f : seconds < 1.2f ? 0.34f : 0.40f;
        return base + (strictness > 0 ? 0.07f : strictness < 0 ? -0.06f : 0f);
    }

    // ------------------------------------------------------------------ tuning for a room, and the score log

    private static final String PREF_TUNED = "voice_lock_tuned", PREF_LOG = "voice_lock_log";

    /** What tuning added to (or took off) the needed score. */
    static float tuned(Context c) { return prefs(c).getFloat(PREF_TUNED, 0); }

    static void setTuned(Context c, float t) { prefs(c).edit().putFloat(PREF_TUNED, t).apply(); }

    /** How far above or below the ordinary level a score is, whatever the length of the speech. */
    static float margin(Match m) { return m.score - needed(m.seconds, 0); }

    /** The result of tuning: how much to move the needed score, or a reason not to. */
    static final class Tuning { float move; boolean ok; String say = ""; }

    /**
     * Finds the level between the person's own commands and the room without them. mine are margins
     * from their commands, room the best margin of anything heard while they were quiet (-1 when
     * nobody spoke). The level stays nearer to the room, so the person isn't ignored.
     */
    static Tuning tune(float[] mine, float room) {
        Tuning t = new Tuning();
        float low = 1;
        for (float m : mine) low = Math.min(low, m);
        if (mine.length == 0) { t.say = "I didn't hear your commands. Try again, a little louder."; return t; }
        if (room > -1 && low - room < 0.06f) {
            t.say = "Your voice and the room are too close to tell apart here. Nothing was changed. Hold the phone nearer, or add your voice again in a quiet place.";
            return t;
        }
        float move = room > -1 ? room + (low - room) * 0.4f : Math.min(0, low - 0.05f);
        t.move = Math.max(-0.10f, Math.min(0.15f, move));
        t.ok = low >= t.move;
        t.say = !t.ok ? "Your voice scored too low here. Add it again in a quiet place, holding the phone the usual way."
                : Math.abs(t.move) < 0.01f ? "The usual level fits this room." : t.move > 0 ? "Tuned: a little stricter, because of other voices here." : "Tuned: a little easier, so you aren't ignored here.";
        if (!t.ok) t.move = 0;
        return t;
    }

    /** The background under the speech: the quietest tenth compared with the loudest piece, in dB. */
    static float background(float[] x) {
        int f = VoiceTap.RATE / 50, n = x.length / f;
        if (n < 10) return -99;
        double[] db = new double[n];
        for (int i = 0; i < n; i++) {
            double e = 0;
            for (int k = 0; k < f; k++) { float v = x[i * f + k]; e += v * v; }
            db[i] = 10 * Math.log10(e / f + 1e-12);
        }
        java.util.Arrays.sort(db);
        return (float) (db[n / 10] - db[n - 1]);
    }

    /** Keeps the last 40 checks: the numbers and the time, never the sound or the words. */
    static void note(Context c, Match m) {
        String line = String.format(java.util.Locale.ROOT, "%d|%d|%s|%.3f|%.3f|%.2f|%.0f", System.currentTimeMillis(), m.ok ? 1 : 0, m.name.replace("|", " "), m.score, m.needed, m.seconds, m.noise);
        String[] old = prefs(c).getString(PREF_LOG, "").split("\n");
        StringBuilder b = new StringBuilder(line);
        for (int i = 0; i < old.length && i < 39; i++) if (!old[i].isEmpty()) b.append('\n').append(old[i]);
        prefs(c).edit().putString(PREF_LOG, b.toString()).apply();
    }

    static void clearLog(Context c) { prefs(c).edit().remove(PREF_LOG).apply(); }

    /** The checks as lines to read, newest first. */
    static List<String> log(Context c, int max) {
        List<String> out = new ArrayList<>();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM h:mm a", java.util.Locale.ENGLISH);
        for (String l : prefs(c).getString(PREF_LOG, "").split("\n")) {
            String[] w = l.split("\\|");
            if (w.length < 7 || out.size() >= max) continue;
            out.add(f.format(new java.util.Date(Long.parseLong(w[0]))) + (w[1].equals("1") ? "  accepted " + w[2] : "  ignored") + ", scored " + Math.round(Math.max(0, Float.parseFloat(w[3])) * 100)
                    + ", needed " + Math.round(Float.parseFloat(w[4]) * 100) + ", " + w[5] + " s of speech");
        }
        return out;
    }

    /**
     * Checks on the phone itself that the voice model works, with recordings copied over by a
     * test. Files are named like person-anything.wav. Nothing is recorded.
     */
    static void selfTest(Context c) {
        File[] f = new File(c.getExternalFilesDir(null), "voicetest").listFiles((d, n) -> n.endsWith(".wav"));
        if (!TestRun.active(c) || f == null || f.length < 2) { Log.i(TalkService.TAG, "VOICETEST nothing to test"); return; }
        java.util.Arrays.sort(f);
        try {
            long t0 = android.os.SystemClock.uptimeMillis();
            load(c);
            long loaded = android.os.SystemClock.uptimeMillis() - t0;
            List<float[]> prints = new ArrayList<>();
            List<Match> info = new ArrayList<>();
            long ms = 0;
            for (File w : f) {
                float[] s = speechOnly(wav(w));
                long a = android.os.SystemClock.uptimeMillis();
                prints.add(print(c, s));
                ms += android.os.SystemClock.uptimeMillis() - a;
                Match m = new Match();
                m.seconds = s.length / (float) VoiceTap.RATE;
                info.add(m);
            }
            int same = 0, sameOk = 0, other = 0, otherOk = 0;
            float lowSame = 1, highOther = -1;
            StringBuilder all = new StringBuilder();
            for (int i = 0; i < f.length; i++) for (int k = i + 1; k < f.length; k++) {
                float s = dot(prints.get(i), prints.get(k));
                float need = needed(Math.min(info.get(i).seconds, info.get(k).seconds), 0);
                boolean one = who(f[i]).equals(who(f[k]));
                if (one) { same++; if (s >= need) sameOk++; lowSame = Math.min(lowSame, s); } else { other++; if (s < need) otherOk++; highOther = Math.max(highOther, s); }
                all.append(String.format(java.util.Locale.ROOT, "%.3f ", s));
            }
            Log.i(TalkService.TAG, String.format(java.util.Locale.ROOT, "VOICETEST loaded in %d ms, %d ms per clip, same person %d/%d accepted (lowest %.2f), others %d/%d ignored (highest %.2f)",
                    loaded, ms / f.length, sameOk, same, lowSame, otherOk, other, highOther));
            for (int i = 0; i < all.length(); i += 900) Log.i(TalkService.TAG, "VOICETEST scores " + all.substring(i, Math.min(all.length(), i + 900)));
        } catch (Throwable e) { Log.i(TalkService.TAG, "VOICETEST failed: " + e); }
    }

    private static String who(File f) { return f.getName().split("-")[0]; }

    /** A 16 kHz, 16-bit mono recording as numbers from -1 to 1. */
    private static float[] wav(File f) throws IOException {
        byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
        int at = 12;
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        while (at + 8 <= b.length) {
            int size = w.getInt(at + 4);
            if (b[at] == 'd' && b[at + 1] == 'a' && b[at + 2] == 't' && b[at + 3] == 'a') {
                int n = Math.min(size, b.length - at - 8) / 2;
                float[] out = new float[n];
                for (int i = 0; i < n; i++) out[i] = w.getShort(at + 8 + i * 2) / 32768f;
                return out;
            }
            at += 8 + size + (size & 1);
        }
        throw new IOException("no sound in " + f.getName());
    }

    /** Drops the quiet parts: keeps 20 ms pieces within 28 dB of the loudest one. */
    static float[] speechOnly(float[] x) {
        int f = VoiceTap.RATE / 50, n = x.length / f;
        double[] db = new double[n];
        double top = -200;
        for (int i = 0; i < n; i++) {
            double e = 0;
            for (int k = 0; k < f; k++) { float v = x[i * f + k]; e += v * v; }
            db[i] = 10 * Math.log10(e / f + 1e-12);
            top = Math.max(top, db[i]);
        }
        double floor = Math.max(top - 28, -65);    // below -65 dB is silence, not a voice
        int kept = 0;
        for (double d : db) if (d > floor) kept++;
        float[] out = new float[kept * f];
        int o = 0;
        for (int i = 0; i < n; i++) if (db[i] > floor) { System.arraycopy(x, i * f, out, o, f); o += f; }
        return out;
    }

    static float dot(float[] a, float[] b) {
        if (a.length != b.length) return -1;
        float s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    static float[] unit(float[] a) {
        double s = 0;
        for (float v : a) s += v * v;
        float k = (float) (1 / Math.sqrt(s + 1e-12));
        float[] out = new float[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i] * k;
        return out;
    }

    /** The average print, leaving out one of them (or none with -1). */
    static float[] average(List<float[]> prints, int skip) {
        float[] sum = new float[prints.get(0).length];
        for (int i = 0; i < prints.size(); i++) {
            if (i == skip) continue;
            for (int k = 0; k < sum.length; k++) sum[k] += prints.get(i)[k];
        }
        return unit(sum);
    }

    /** How well the recordings of one person agree with each other: about 0.6 to 0.9 is good. */
    static float agreement(List<float[]> prints) {
        float s = 0;
        for (int i = 0; i < prints.size(); i++) s += dot(prints.get(i), average(prints, i));
        return s / prints.size();
    }
}
