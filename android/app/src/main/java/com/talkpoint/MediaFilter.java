package com.talkpoint;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecordingConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;

/**
 * Notices when the phone plays something through its own speaker, and has Talkpoint listen with the microphone of a phone call meanwhile, which
 * takes that out. Android tells about every start and stop, so nothing runs in between. With headphones there's nothing to take out.
 * When to do what is in MediaPlan, the microphones are in VoiceTap. [feature: media filter]
 */
final class MediaFilter {

    /** What it needs from Talkpoint. */
    interface Host {
        /** Talkpoint's own microphone is in use, and there's no call. */
        boolean free();
        /** Whether Talkpoint itself is speaking. */
        boolean speaks();
        /** Whether somebody is in the middle of a sentence whose first words were there before that moment (uptimeMillis). */
        boolean talking(long before);
        /** Listen anew from now on: what was just heard came from the speaker. in: so many milliseconds from now. */
        void anew(long in);
    }

    private static final String KEPT = "media_filter_takes_out";
    private static final long ANY = Long.MAX_VALUE, HIS = 250;                               // words that came up sooner than this after a song began were said before it
    private static final long PLAIN_MS = 1500, SETTLES_MS = 1200, CALL_MS = 1500;       // so long each one is measured

    private final Context c;
    private final Handler main;
    private final AudioManager am;
    private final VoiceTap tap;
    private final Host host;
    private final MediaPlan plan = new MediaPlan();
    private boolean on, others;
    private long beganAt, lookedAt;
    private boolean measuring;

    MediaFilter(Context c, Handler main, VoiceTap tap, Host host) {
        this.c = c; this.main = main; this.tap = tap; this.host = host;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        plan.known(c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getString(KEPT, ""));
    }

    private final AudioManager.AudioPlaybackCallback plays = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> l) { look(); }
    };
    private final AudioManager.AudioRecordingCallback records = new AudioManager.AudioRecordingCallback() {
        @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> l) { look(); }
    };
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { look(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { look(); }
    };
    private final Runnable later = this::look;

    /** Begins or ends watching, as the switch says. */
    void set(boolean want) {
        if (want == on) return;
        on = want;
        if (on) {
            am.registerAudioPlaybackCallback(plays, main);
            am.registerAudioRecordingCallback(records, main);
            am.registerAudioDeviceCallback(devices, main);
        } else {
            am.unregisterAudioPlaybackCallback(plays);
            am.unregisterAudioRecordingCallback(records);
            am.unregisterAudioDeviceCallback(devices);
            main.removeCallbacks(later);
            plan.plays(false, SystemClock.uptimeMillis() - MediaPlan.STAY);
            tap.call(false, null);
        }
        if (on) look();
    }

    /** The switch was turned off and on again: it finds out anew how much is taken out on this phone. */
    void forget() { plan.forget(); keep(); }
    private void keep() { c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit().putString(KEPT, plan.kept()).apply(); }

    private boolean free() { return on && !others && host.free(); }
    boolean nameOnly() { return on && plan.nameOnly(SystemClock.uptimeMillis(), free()); }
    boolean sounds() { return on && plan.sounds(SystemClock.uptimeMillis()); }
    /** Once in a while, when Talkpoint begins to listen: Android doesn't tell when only the volume changed. */
    void ready() { if (on && SystemClock.uptimeMillis() - lookedAt > 4000) { main.removeCallbacks(later); main.post(later); } }
    String state() { return !on ? "off" : plan.state(SystemClock.uptimeMillis(), free()); }

    /** Something changed: what plays, where it comes out, or who records. */
    private void look() {
        if (!on) return;
        long now = lookedAt = SystemClock.uptimeMillis();
        boolean before = plan.plays(), is = aloud();
        others = othersRecord();
        plan.plays(is, now);
        if (is && !before) {
            beganAt = now;
            Log.i(TalkService.TAG, "media filter: something plays, " + state());
            // The first times it listens to it for a moment with both microphones, to know what the other one takes out. Nobody is heard meanwhile.
            if (plan.unsure() && free() && tap.running() && !tap.callNow() && !host.talking(now + HIS)) { measure(); return; }
        } else if (!is && before) Log.i(TalkService.TAG, "media filter: it stopped");
        if (measuring) { if (is) return; measuring = false; }
        main.removeCallbacks(later);
        long next = plan.next(now);
        if (next > 0) main.postDelayed(later, next);
        apply();
    }

    private void apply() {
        boolean call = plan.mic(SystemClock.uptimeMillis(), free()) == MediaPlan.Mic.CALL;
        if (call == wanted) return;
        if (!call && !others && host.talking(ANY)) { main.removeCallbacks(later); main.postDelayed(later, 1000); return; }        // not in the middle of a word
        wanted = call;
        tap.call(call, () -> main.post(() -> { plan.failed(SystemClock.uptimeMillis()); wanted = false; look(); }));
        // What was heard until now is the beginning of the song, unless somebody was just saying something.
        if (call && !host.talking(beganAt + HIS)) host.anew(400);
        Log.i(TalkService.TAG, "media filter: " + state());
    }
    private boolean wanted;

    private void measure() {
        measuring = true;
        final long began = beganAt;
        host.anew(PLAIN_MS + 400);
        main.postDelayed(() -> {
            if (!measuring || beganAt != began) return;
            long now = SystemClock.uptimeMillis();
            final double room = tap.loudness(began - 1500, began - 200), plain = tap.loudness(began + 500, now);
            measuring = false;
            apply();
            main.postDelayed(() -> {
                long then = SystemClock.uptimeMillis();
                if (!plan.plays() || beganAt != began || !tap.callNow() || host.talking(ANY)) return;
                double call = tap.loudness(then - CALL_MS, then);
                boolean says = plan.measured(room, plain, call);
                Log.i(TalkService.TAG, String.format(java.util.Locale.ROOT, "media filter: room %.0f dB, what plays %.0f dB with the plain microphone and %.0f dB with that of a call%s", room, plain, call, says ? "" : ", too quiet to tell"));
                if (says) { keep(); apply(); }
            }, SETTLES_MS + CALL_MS);
        }, PLAIN_MS);
    }

    /** Something is playing and comes out of the phone's own speaker. */
    private boolean aloud() {
        if (host.speaks() || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return false;
        boolean any = false;
        for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations()) {
            int u = p.getAudioAttributes().getUsage();
            // Also the voice of a map and of an assistant. Not ringtones, alarms and beeps: they say nothing, and are over before it would help.
            if (u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME || u == AudioAttributes.USAGE_UNKNOWN || u == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                    || u == AudioAttributes.USAGE_ASSISTANT || u == AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY) any = true;
        }
        return any && speaker();
    }

    private boolean speaker() {
        if (Build.VERSION.SDK_INT >= 33) {
            List<AudioDeviceInfo> l = am.getAudioDevicesForAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build());
            for (AudioDeviceInfo d : l) if (own(d)) return true;
            if (!l.isEmpty()) return false;
        }
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (!own(d) && d.getType() != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE && d.getType() != AudioDeviceInfo.TYPE_TELEPHONY) return false;
        return true;
    }
    private static boolean own(AudioDeviceInfo d) { return d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || d.getType() == 24 /* TYPE_BUILTIN_SPEAKER_SAFE */; }

    /** Another app has the microphone: a voice message, a video. Android gives Talkpoint the sound beside it only with the plain one. */
    private boolean othersRecord() {
        int mine = tap.running() ? 1 : 0;
        return am.getActiveRecordingConfigurations().size() > mine;
    }
}
