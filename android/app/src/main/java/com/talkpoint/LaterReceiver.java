package com.talkpoint;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Wakes Talkpoint when a message for later is due, its notification is tapped, or a class starts or ends. */
public class LaterReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent in) {
        // Anything a test scheduled stops here unless that same test is still running. However late
        // the phone delivers it, it can't turn into a real message.
        if (in.getBooleanExtra("test", false)) {
            TalkService.testLaterDue(c, String.valueOf(in.getStringExtra("run")), in.getLongExtra("expires", 0), in.getLongExtra("id", 0));
            return;
        }
        if (in.getBooleanExtra("edge", false)) { TalkService.classEdge(c); return; }
        TalkService.laterDue(c, in.getLongExtra("id", 0), in.getBooleanExtra("tapped", false));
    }
}
