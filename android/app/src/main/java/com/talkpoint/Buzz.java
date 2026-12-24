package com.talkpoint;

import android.content.Context;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

/**
 * Answers you can feel, for when the screen isn't in view: one tick for understood, two for not
 * understood, a long soft one when it's waiting for you, and two long ones when the microphone is
 * on again. Nothing buzzes during a test, during class or an exam.
 */
final class Buzz {

    private Buzz() {}

    static void done(Context c) { play(c, "done", Build.VERSION.SDK_INT >= 29 ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK) : VibrationEffect.createOneShot(15, 90)); }

    static void missed(Context c) { play(c, "not understood", Build.VERSION.SDK_INT >= 29 ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK) : VibrationEffect.createWaveform(new long[] {0, 25, 90, 25}, -1)); }

    static void waiting(Context c) { play(c, "waiting for you", VibrationEffect.createOneShot(220, soft(c, 70))); }

    static void micOn(Context c) { play(c, "microphone on", VibrationEffect.createWaveform(new long[] {0, 160, 140, 160}, new int[] {0, soft(c, 110), 0, soft(c, 110)}, -1)); }

    private static Vibrator motor(Context c) {
        return Build.VERSION.SDK_INT >= 31 ? c.getSystemService(VibratorManager.class).getDefaultVibrator() : (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
    }

    private static int soft(Context c, int strength) {
        Vibrator v = motor(c);
        return v != null && v.hasAmplitudeControl() ? strength : VibrationEffect.DEFAULT_AMPLITUDE;
    }

    private static void play(Context c, String what, VibrationEffect e) {
        if (!Features.on(c, Features.BUZZ)) return;
        if (TestRun.active(c)) { Log.i(TalkService.TAG, "buzz: " + what + " (not during a test)"); return; }
        if (TalkService.classEnds(c) > 0) return;
        try {
            Vibrator v = motor(c);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY));
            else v.vibrate(e);
            Log.i(TalkService.TAG, "buzz: " + what);
        } catch (RuntimeException x) { Log.i(TalkService.TAG, "buzz: " + x); }
    }
}
