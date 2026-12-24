package com.talkpoint;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * Android only shows what's playing, and where in the song it is, to apps with notification access.
 * This asks for that access and nothing else: it leaves again the moment Android connects it, so
 * Talkpoint is never handed a notification.
 */
public class SoundAccess extends NotificationListenerService {

    @Override public void onListenerConnected() { try { requestUnbind(); } catch (RuntimeException ignored) {} }

    static boolean allowed(Context c) {
        String on = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return on != null && on.contains(c.getPackageName() + "/");
    }

    /** What's playing now, or the newest thing that was. Null without access. */
    static MediaController player(Context c) {
        if (!allowed(c)) return null;
        try {
            List<MediaController> all = c.getSystemService(MediaSessionManager.class).getActiveSessions(new ComponentName(c, SoundAccess.class));
            for (MediaController m : all) if (m.getPlaybackState() != null && m.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) return m;
            return all.isEmpty() ? null : all.get(0);
        } catch (SecurityException e) { return null; }
    }

    /** {from, to} in ms, or null when this player can't jump to a place. */
    static long[] jump(MediaController m, long by) {
        PlaybackState s = m.getPlaybackState();
        if (s == null || (s.getActions() & PlaybackState.ACTION_SEEK_TO) == 0 || s.getPosition() < 0) return null;
        long at = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING) at += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        MediaMetadata d = m.getMetadata();
        long end = d == null ? 0 : d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long to = Math.max(0, at + by);
        if (end > 0) to = Math.min(end - 500, to);
        return new long[] {at, to};
    }

    static String clock(long ms) { long s = ms / 1000; return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60; }
}
