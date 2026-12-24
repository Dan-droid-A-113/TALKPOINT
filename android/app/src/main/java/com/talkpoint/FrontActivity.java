package com.talkpoint;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;

/**
 * Nothing to see: it's in front for a moment and gone. OnePlus, OPPO and realme phones only let the
 * app in front change the media volume, and drop the change without an error for any other app.
 */
public class FrontActivity extends Activity {

    interface Job { boolean done(); }

    private static Job job;
    private static Runnable then;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable late = () -> { Log.i(TalkService.TAG, "couldn't come to the front"); finished(); };

    /** Tries the job from the front until it's done, for half a second at most, then runs after. */
    static void run(Context c, Job j, Runnable after) {
        job = j;
        then = after;
        main.postDelayed(late, 1500);
        try {
            c.startActivity(new Intent(c, FrontActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_NO_USER_ACTION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (RuntimeException e) { main.removeCallbacks(late); late.run(); }
    }

    private static void finished() {
        main.removeCallbacks(late);
        Runnable r = then;
        job = null;
        then = null;
        if (r != null) r.run();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The app underneath keeps its touches and its keyboard.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    @Override protected void onResume() {
        super.onResume();
        final long t0 = SystemClock.uptimeMillis();
        main.post(new Runnable() {
            @Override public void run() {
                long ms = SystemClock.uptimeMillis() - t0;
                boolean ok = job == null || job.done();
                if (!ok && ms < 500) { main.postDelayed(this, 40); return; }
                Log.i(TalkService.TAG, "from the front: " + (ok ? "done" : "not done") + " after " + ms + " ms");
                finish();
                overridePendingTransition(0, 0);
                finished();
            }
        });
    }
}
