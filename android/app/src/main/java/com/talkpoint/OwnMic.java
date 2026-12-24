package com.talkpoint;

import android.content.Intent;
import android.media.AudioFormat;
import android.os.ParcelFileDescriptor;
import android.speech.RecognizerIntent;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;

/**
 * [feature: own microphone] Gives the phone's recognizer the sound from Talkpoint's own microphone instead of letting it
 * record by itself (Android 13 and later).
 *
 * That solves two things. The recognizer is started again after every command, which takes a moment, and until now
 * whatever was said in that moment was gone: usually the first half of a number or a name. Talkpoint's own microphone
 * never stops, so each new round begins where the last command ended. And quiet speech is turned up first, see Louder.
 */
final class OwnMic {

    /** Where the sound comes from: the running microphone, or a file in tests. */
    interface Sound {
        /** The number of the sample recorded at this moment (uptimeMillis). */
        long position(long at);
        /** Sound from sample at[0] on, waiting a little if there's none yet, and moves at[0] past it. How many bytes; 0 for none yet, -1 when it's over. */
        int read(long[] at, byte[] out) throws InterruptedException;
    }

    private final Sound sound;
    private Pour pour;

    OwnMic(Sound s) { sound = s; }

    /** Adds the sound to this request, beginning with what was said at that moment (uptimeMillis). False if it can't be done. */
    synchronized boolean into(Intent i, long from) {
        close();
        try {
            ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
            pour = new Pour(p, sound.position(from));
        } catch (IOException e) { return false; }
        i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pour.ends[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceTap.RATE);
        pour.start();
        return true;
    }

    /** This round is over. */
    synchronized void close() {
        if (pour != null) pour.end();
        pour = null;
    }

    /** Pours the sound into the recognizer's end of the pipe until the round is over or the recognizer has had enough. */
    private final class Pour extends Thread {
        final ParcelFileDescriptor[] ends;
        private final long[] at;
        private volatile boolean over;

        Pour(ParcelFileDescriptor[] p, long from) { super("talkpoint-ownmic"); ends = p; at = new long[]{Math.max(0, from)}; }

        void end() { over = true; interrupt(); }

        @Override public void run() {
            byte[] b = new byte[3200];              // a tenth of a second
            try {
                FileDescriptor to = ends[1].getFileDescriptor();
                Os.fcntlInt(to, OsConstants.F_SETFL, OsConstants.O_NONBLOCK);       // never stuck in a pipe nobody empties
                while (!over) {
                    int n = sound.read(at, b);
                    if (n < 0) break;
                    for (int done = 0; done < n && !over; ) {
                        try { done += Os.write(to, b, done, n - done); }
                        catch (ErrnoException e) { if (e.errno != OsConstants.EAGAIN) throw e; Thread.sleep(20); }
                    }
                }
            } catch (ErrnoException | IOException | InterruptedException ignored) { /* it stopped reading, or the round ended */ }
            try { ends[1].close(); } catch (IOException ignored) {}
            // The recognizer gets its own copy of this end, but the request can still be on its way for a moment.
            // Android stops the whole app when it finds a closed one in it.
            android.os.SystemClock.sleep(3000);
            try { ends[0].close(); } catch (IOException ignored) {}
        }
    }
}
