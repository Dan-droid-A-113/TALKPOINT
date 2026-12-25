package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityWindowInfo;

import com.google.android.gms.common.moduleinstall.ModuleInstall;
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest;
import com.google.mlkit.common.MlKit;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The text reader (OCR): takes a picture of the app on the screen and reads the words in it, on this phone. It never runs by
 * itself. The small AI calls it (look_for, read_picture) when what was asked for isn't in Android's list of what's on the
 * screen, so ordinary commands don't wait for it.
 *
 * The picture stays in memory, isn't saved and goes nowhere. The reader itself is Google's ML Kit, which comes with Play
 * services, so it adds next to nothing to the app. Apps that forbid screenshots (banks) can't be looked at.
 *
 * [feature: text reader]
 */
final class Eyes {

    interface Then { void seen(List<SeenText.Line> lines, String problem); }

    static volatile long lastMs, pictureMs;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "talkpoint-eyes"); t.setDaemon(true); return t; });
    private static TextRecognizer reader;                   // only touched on WORK
    private static boolean asked;
    private static volatile long usedAt;
    private static final android.os.Handler LATER = new android.os.Handler(android.os.Looper.getMainLooper());
    /** It holds 60 MB. When it hasn't been needed for two minutes, those go back. */
    private static final Runnable REST = () -> WORK.execute(() -> {
        if (reader == null || SystemClock.uptimeMillis() - usedAt < 110_000) return;
        reader.close();
        reader = null;
        Log.i(TalkService.TAG, "text reader: put away");
    });

    /** Gets a small copy of the same picture, about one dot for each dp, for whoever looks for photos in it. at: where the picture is on the screen. [feature: look at the screen] */
    interface Small {
        void seen(int[] dots, int w, int h, float dot, Rect at);
        /** The words in it aren't needed. */
        default boolean alone() { return false; }
    }

    /** Every so many dots one is taken as it is. Mixed ones would blur the thin lines between photos. [feature: look at the screen] */
    private static void copy(Context c, Bitmap b, Rect at, Small small) {
        float d = c.getResources().getDisplayMetrics().density;
        int w = Math.max(1, Math.min(480, Math.round(b.getWidth() / d))), h = Math.max(1, Math.round((float) w * b.getHeight() / b.getWidth()));
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, w, h, false);
            int[] dots = new int[w * h];
            s.getPixels(dots, 0, w, 0, 0, w, h);
            small.seen(dots, w, h, w * d / b.getWidth(), new Rect(at.left, at.top, at.left + b.getWidth(), at.top + b.getHeight()));
        } catch (RuntimeException | OutOfMemoryError e) { Log.i(TalkService.TAG, "look at the screen: " + e); }
    }

    private Eyes() {}

    static boolean possible() { return Build.VERSION.SDK_INT >= 30; }

    private static TextRecognizer reader(Context c) {
        if (reader == null) {
            // It's started here, not with the app: most days it isn't needed at all.
            try { MlKit.initialize(c.getApplicationContext()); } catch (IllegalStateException ignored) {}       // it was already
            reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        }
        return reader;
    }

    /** Asks Play services once to have the reader ready. It's about 2 MB and comes in the background. */
    static void prepare(Context c) {
        if (!possible() || asked) return;
        asked = true;
        WORK.execute(() -> {
            try {
                ModuleInstall.getClient(c.getApplicationContext()).installModules(ModuleInstallRequest.newBuilder().addApi(reader(c)).build())
                        .addOnSuccessListener(WORK, r -> Log.i(TalkService.TAG, "text reader: " + (r.areModulesAlreadyInstalled() ? "ready" : "being set up by Play services")))
                        .addOnFailureListener(WORK, e -> Log.i(TalkService.TAG, "text reader not set up: " + e.getMessage()));
            } catch (Throwable e) { Log.i(TalkService.TAG, "text reader not possible: " + e); }
        });
    }

    /** Looks at the screen once. notThere is where Talkpoint's own words are, on phones where they get into the picture. */
    static void look(TalkService s, Rect notThere, Then then) { look(s, notThere, null, then); }           // [feature: look at the screen]
    static void look(TalkService s, Rect notThere, Small small, Then then) {                               // [feature: look at the screen]
        final long t0 = usedAt = SystemClock.uptimeMillis();
        LATER.removeCallbacks(REST);
        LATER.postDelayed(REST, 120_000);
        final Rect at = new Rect();
        final AccessibilityWindowInfo w = Build.VERSION.SDK_INT >= 34 ? s.frontWindow() : null;
        final Rect not = w == null ? notThere : null;            // in a picture of the app's window, Talkpoint's own words aren't
        final boolean[] again = {true};
        AccessibilityService.TakeScreenshotCallback got = new AccessibilityService.TakeScreenshotCallback() {
            @Override public void onSuccess(AccessibilityService.ScreenshotResult r) {
                Bitmap soft = null;
                try (android.hardware.HardwareBuffer b = r.getHardwareBuffer()) {
                    Bitmap hard = Bitmap.wrapHardwareBuffer(b, r.getColorSpace());
                    if (hard != null) soft = hard.copy(Bitmap.Config.ARGB_8888, false);
                } catch (RuntimeException e) { Log.i(TalkService.TAG, "text reader: " + e); }
                pictureMs = SystemClock.uptimeMillis() - t0;
                if (soft == null) { then.seen(null, "I couldn't look at the screen"); return; }
                if (small != null && small.alone()) { copy(s, soft, at, small); then.seen(new ArrayList<>(), null); return; }        // [feature: look at the screen]
                read(s, soft, at, not, t0, then);
                if (small != null) copy(s, soft, at, small);                                               // [feature: look at the screen] while the reader is at it
            }
            @Override public void onFailure(int code) {
                // Android allows about three pictures a second, and the glass may just have needed one.
                if (code == 3 && again[0]) { again[0] = false; LATER.postDelayed(() -> picture(s, w, this, then), 350); return; }
                Log.i(TalkService.TAG, "text reader: no picture, " + code);
                then.seen(null, code == 6 ? "This app doesn't let anything look at its screen" : code == 3 ? "One moment, I just looked. Say it again" : "I couldn't look at the screen (" + code + ")");
            }
        };
        if (w != null) w.getBoundsInScreen(at);
        picture(s, w, got, then);
    }

    private static void picture(TalkService s, AccessibilityWindowInfo w, AccessibilityService.TakeScreenshotCallback got, Then then) {
        try {
            if (w != null && Build.VERSION.SDK_INT >= 34) s.takeScreenshotOfWindow(w.getId(), WORK, got);        // without Talkpoint's own words on top
            else s.takeScreenshot(Display.DEFAULT_DISPLAY, WORK, got);
        } catch (RuntimeException e) { then.seen(null, "I couldn't look at the screen: " + e.getMessage()); }
    }

    private static void read(Context c, Bitmap b, Rect at, Rect notThere, long t0, Then then) {
        try {
            reader(c).process(InputImage.fromBitmap(b, 0)).addOnSuccessListener(WORK, t -> {
                List<SeenText.Line> out = new ArrayList<>();
                int part = 0;
                for (Text.TextBlock k : t.getTextBlocks()) {
                    part++;
                    for (Text.Line l : k.getLines()) {
                        SeenText.Line x = new SeenText.Line(part);
                        for (Text.Element e : l.getElements()) {
                            Rect r = e.getBoundingBox();
                            if (r == null) continue;
                            r.offset(at.left, at.top);
                            if (notThere != null && Rect.intersects(notThere, r)) continue;
                            x.words.add(new SeenText.Word(e.getText(), r.left, r.top, r.right, r.bottom));
                        }
                        if (!x.words.isEmpty()) out.add(x);
                    }
                }
                lastMs = SystemClock.uptimeMillis() - t0;
                then.seen(out, null);
            }).addOnFailureListener(WORK, e -> {
                Log.i(TalkService.TAG, "text reader failed: " + e);
                asked = false;
                prepare(c);
                then.seen(null, String.valueOf(e.getMessage()).contains("download") ? "The text reader is still being set up by Google Play services. Try again in a minute" : "The text reader didn't work: " + e.getMessage());
            });
        } catch (Throwable e) { then.seen(null, "This phone has no text reader. It needs Google Play services"); }
    }
}
