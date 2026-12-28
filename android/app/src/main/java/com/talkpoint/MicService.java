package com.talkpoint;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Keeps Talkpoint allowed to use the microphone while another app is on screen.
 *
 * Since Android 11 an app in the background gets silence from the microphone unless it runs a
 * foreground service of type "microphone". The speech recognizer records on Talkpoint's behalf,
 * so without this it "listens" to nothing. The notification is what Android requires in return.
 */
public class MicService extends Service {

    static volatile boolean running;
    private static final String CHANNEL = "listening";

    /** Starts the service. Returns false if Android refused (for example, started from the background). */
    static boolean start(Context c) {
        if (running) return true;
        if (c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            c.startForegroundService(new Intent(c, MicService.class));
            return true;
        } catch (RuntimeException e) {   // ForegroundServiceStartNotAllowedException and friends
            return false;
        }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, MicService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while Talkpoint can hear voice commands");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = build(this);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(1, n);
            }
            running = true;
        } catch (RuntimeException e) {
            // Android 14+ refuses a microphone service that was started from the background.
            running = false;
            TalkService.lastProblem = "Open Talkpoint once so it may use the microphone";
            stopSelf();
        }
        return START_STICKY;
    }

    private static Notification build(Context c) {
        boolean paused = TalkService.resting(c);
        boolean button = TalkService.buttonOnly(c) && !TalkService.paused(c) && TalkService.classEnds(c) == 0;          // [feature: button only]
        long end = TalkService.classEnds(c);
        boolean silent = TalkService.panicked(c), exam = TalkService.examOn(c) && end > 0;
        PendingIntent open = PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(silent ? "Everything is silent" : exam ? "Exam mode until " + TalkService.clockText(end) : end > 0 ? "Class mode until " + TalkService.clockText(end) : button ? "Ultra mode is off" : paused ? "Talkpoint is paused" : "Talkpoint is listening")
                .setContentText(silent ? "Sound and microphone are off. “Put it back” undoes it" : exam ? "No microphone, calls, alarms or sounds" : button ? "Hold the power button, then talk" : paused ? "The microphone is off. Tap Resume to use it again" : "Say “Talkpoint, help” for commands, or “turn off Talkpoint” to stop it")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, silent ? "Put it back" : exam ? "End exam mode" : button ? "Turn on ultra mode" : paused ? "Resume" : "Pause microphone",
                        PendingIntent.getBroadcast(c, 2,
                                new Intent(TalkService.ACTION_PAUSE).setPackage(c.getPackageName()),
                                PendingIntent.FLAG_IMMUTABLE)).build())
                .setOngoing(true);
        if (!paused) b.addAction(new Notification.Action.Builder(null, "Silence everything",
                        PendingIntent.getBroadcast(c, 3,
                                new Intent(TalkService.ACTION_SILENCE).setPackage(c.getPackageName()),
                                PendingIntent.FLAG_IMMUTABLE)).build());
        return b.addAction(new Notification.Action.Builder(null, "Turn off Talkpoint",
                        PendingIntent.getBroadcast(c, 1,
                                new Intent(TalkService.ACTION_SHUTDOWN).setPackage(c.getPackageName()),
                                PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
    }

    /** Updates the notification after pausing or resuming. */
    static void refresh(Context c) {
        if (running) c.getSystemService(NotificationManager.class).notify(1, build(c));
    }

    @Override public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
