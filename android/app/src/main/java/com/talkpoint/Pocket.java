package com.talkpoint;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;

/**
 * Whether the phone is in a pocket or bag: something right in front of the screen, and dark. A hand or
 * a face in a lit room doesn't count, nor does a dark room. The sensors are only on for a few seconds
 * around a sentence, and are started with its first word, so nothing has to wait for them.
 */
final class Pocket implements SensorEventListener {

    private static final long KEEP_MS = 4000;
    private final Context c;
    private final SensorManager sensors;
    private final Sensor near, light;
    private final Handler main;
    private final Runnable rest = this::stop;
    private boolean on, isNear, haveNear;
    private float lux = -1;
    Boolean pretend;                         // tests

    Pocket(Context c, Handler main) {
        this.c = c;
        this.main = main;
        sensors = c.getSystemService(SensorManager.class);
        near = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        light = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
    }

    /** The first words of a sentence came in. */
    void look() {
        if (near == null || !Features.on(c, Features.POCKET)) return;
        main.removeCallbacks(rest);
        main.postDelayed(rest, KEEP_MS);
        if (on) return;
        on = true;
        haveNear = false;
        lux = -1;
        sensors.registerListener(this, near, SensorManager.SENSOR_DELAY_NORMAL, main);
        if (light != null) sensors.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL, main);
    }

    void stop() {
        main.removeCallbacks(rest);
        if (on) sensors.unregisterListener(this);
        on = false;
    }

    /** False whenever it isn't sure: a missed command is worse than one said in a pocket. */
    boolean covered() {
        if (!Features.on(c, Features.POCKET)) return false;
        if (pretend != null) return pretend;
        if (!on || !haveNear || !isNear || lux < 0 || lux > 3) return false;
        return TalkService.headphones(c).isEmpty();         // talking into a headset with the phone put away is on purpose
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (e.sensor == near) { haveNear = true; isNear = e.values[0] < Math.min(5f, near.getMaximumRange()); }
        else lux = e.values[0];
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {}

    @Override public String toString() { return "near=" + (haveNear ? isNear : "?") + " light=" + lux; }
}
