package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.ConsumerIrManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

/**
 * The phone's infrared light as the remote of a TV and of a fan. RemotePlan says which buttons, this presses them, and finds the right
 * remote together with the person: "pair the TV", and "yes" as soon as its volume moves. Nothing of it needs the internet.
 * [feature: tv and fan remote]
 */
final class RemoteControl {

    private static final String REMOTE = "remote_", SPEED = "remote_speed";
    private static final long REST_MS = 60_000;

    private static Boolean light;                            // whether this phone has one, which never changes

    /** This phone can send infrared light, as many from OnePlus, Xiaomi, Vivo and Honor can. */
    static boolean there(Context c) {
        if (light == null) {
            try { ConsumerIrManager m = c.getSystemService(ConsumerIrManager.class); light = m != null && m.hasIrEmitter(); } catch (RuntimeException e) { light = false; }
        }
        return light;
    }

    /** The brand of what's paired, or "". For the Controls screen. */
    static String name(Context c, String kind) { return c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getString(REMOTE + kind + "_name", ""); }

    private final TalkService s;
    private Remotes all;
    private HandlerThread thread;
    private Handler worker;
    private volatile int run;                                // goes up with everything new, so that nothing old is sent any more
    private boolean toggle;                                  // changes with every press, for remotes that tell a second press from a held button that way

    private RemotePlan.Pairing pairing;
    private PairCard card;
    private final Runnable next = () -> { if (pairing != null) show(pairing.next()); };

    RemoteControl(TalkService s) { this.s = s; }

    private SharedPreferences prefs() { return s.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE); }

    /** What's paired: "tv", "fan", "tv fan" or "". */
    String paired() {
        SharedPreferences p = prefs();
        return ((p.contains(REMOTE + "tv") ? "tv " : "") + (p.contains(REMOTE + "fan") ? "fan" : "")).trim();
    }

    private Remotes all() {
        if (all == null) {
            try (InputStream in = s.getAssets().open("remotes.txt")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(20_000);
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                all = Remotes.read(out.toString("UTF-8"));
            } catch (java.io.IOException e) { Log.w(TalkService.TAG, "remotes: " + e); all = Remotes.read(""); }
        }
        return all;
    }

    // ------------------------------------------------------------------ what was asked for

    void go(OneShot o) {
        if (o.app.equals("pair")) { pair(o.who, o.text); return; }
        stop();
        final boolean tv = o.who.equals("tv");
        final String it = tv ? "TV" : "fan";
        final SharedPreferences p = prefs();
        final String id = p.getString(REMOTE + o.who, ""), name = p.getString(REMOTE + o.who + "_name", "");
        if (o.app.equals("forget")) {
            if (id.isEmpty()) { s.overlay.say("No " + it + " is paired"); return; }
            if (!TestRun.active(s)) p.edit().remove(REMOTE + o.who).remove(REMOTE + o.who + "_name").apply();
            s.undoWith("forgetting the " + it, () -> keep(o.who, id, name));
            s.overlay.say("Forgot the " + it + "'s remote");
            return;
        }
        final Remotes.Remote r = all().byId(id);
        if (r == null) { s.overlay.say("No " + it + " is paired yet. Point the top of the phone at it and say “pair the " + it + "”"); return; }
        final int was = tv ? 0 : p.getInt(SPEED, 0);
        final RemotePlan plan = RemotePlan.of(o, r, was);
        if (!plan.can()) { s.overlay.say(plan.says); return; }
        if (plan.speed > 0 && !TestRun.active(s)) p.edit().putInt(SPEED, plan.speed).apply();
        if (plan.speed > 0 && was > 0 && was != plan.speed) s.undoWith("the fan's speed", () -> { p.edit().putInt(SPEED, was).apply(); send(r, Collections.singletonList(String.valueOf(was)), 0, 0); });
        else if (!plan.back.isEmpty()) s.undoWith("that on the " + it, () -> send(r, Collections.nCopies(plan.keys.size(), plan.back), plan.apart, 0));
        send(r, plan.keys, plan.apart, 0);
        s.overlay.say(plan.says);
    }

    private void keep(String kind, String id, String name) {
        if (TestRun.active(s)) return;
        prefs().edit().putString(REMOTE + kind, id).putString(REMOTE + kind + "_name", name).remove(SPEED).apply();
    }

    // ------------------------------------------------------------------ the light

    /** Presses these buttons one after the other. apart: from the beginning of one to the next. first: how long to wait before that. */
    private void send(Remotes.Remote r, List<String> keys, int apart, long first) {
        final int mine = ++run;
        Log.i(TalkService.TAG, "REMOTE " + r.id + ": " + String.join(" ", keys));
        if (TestRun.held(s, "infrared", r.id + " " + String.join(" ", keys))) return;
        if (thread == null) { thread = new HandlerThread("talkpoint-remote"); thread.start(); worker = new Handler(thread.getLooper()); }
        worker.removeCallbacksAndMessages(null);
        worker.postDelayed(() -> {
            try {
                ConsumerIrManager ir = s.getSystemService(ConsumerIrManager.class);
                for (int i = 0; i < keys.size() && mine == run; i++) {
                    long from = SystemClock.uptimeMillis();
                    toggle = !toggle;
                    Infrared.Signal x = r.signal(keys.get(i), toggle);
                    if (x != null) ir.transmit(x.hz, x.times);                 // on most phones this comes back when it's sent
                    if (i + 1 < keys.size()) SystemClock.sleep(Math.max(40, apart - (SystemClock.uptimeMillis() - from)));
                }
            } catch (RuntimeException e) {
                Log.w(TalkService.TAG, "infrared: " + e);
                s.main.post(() -> s.overlay.say("The phone's infrared light didn't work"));
            }
        }, first);
        s.main.removeCallbacks(rest);
        s.main.postDelayed(rest, REST_MS);
    }

    /** Its thread and the table of remotes aren't kept while nobody uses them. */
    private final Runnable rest = () -> {
        if (pairing != null) return;
        if (thread != null) thread.quitSafely();
        thread = null;
        worker = null;
        all = null;
    };

    /** Whatever is still being pressed ends, and so does pairing. */
    void stop() {
        run++;
        if (pairing == null) return;
        pairing = null;
        s.main.removeCallbacks(next);
        close();
    }

    // ------------------------------------------------------------------ pairing

    boolean pairing() { return pairing != null; }

    void pair(String kind, String brand) {
        stop();
        if (!there(s)) { s.overlay.say("This phone has no infrared light, so it can't be a remote"); return; }
        if (kind.isEmpty()) { s.overlay.say("Say “pair the TV” or “pair the fan”"); return; }
        pairing = new RemotePlan.Pairing(all(), kind, brand);
        s.overlay.say("Pairing the " + (kind.equals("tv") ? "TV" : "fan"));
        show(pairing.begin());
    }

    private void show(RemotePlan.Step x) {
        s.main.removeCallbacks(next);
        if (x == null || pairing == null) return;
        s.keepWindow();
        Log.i(TalkService.TAG, "REMOTE pairing: " + x.title + (x.asks ? " (asks)" : ""));
        if (x.over) {
            String kind = pairing.kind;
            stop();
            if (x.found != null) { keep(kind, x.found.id, x.found.name()); Buzz.done(s); }
            s.overlay.say(x.title + ". " + x.detail);
            return;
        }
        card(x);
        if (x.remote != null) send(x.remote, Collections.nCopies(x.times, x.key), 260, x.first);
        if (x.asks) Buzz.waiting(s);
        s.main.postDelayed(next, x.ms);
    }

    /** Something was said while pairing. True when it was about that, or nothing Talkpoint would do. command: it's a request of its own. */
    boolean heard(List<String> all, boolean command) {
        if (pairing == null) return false;
        for (String a : all) {
            RemotePlan.Step x = pairing.heard(a);
            if (x != null) { show(x); return true; }
        }
        if (command) { stop(); return false; }
        s.overlay.hideWords();                               // people talking, or the TV itself
        return true;
    }

    long settle(String said) { return pairing == null ? -1 : pairing.settle(said); }

    private void answer(String word) { if (pairing != null) show(pairing.heard(word)); }

    private void card(RemotePlan.Step x) {
        if (card != null) { card.show(x); return; }
        card = new PairCard(s, this::answer);
        card.show(x);
        try { s.getSystemService(WindowManager.class).addView(card, card.window(s.screen().width(), s.overlay.below())); }
        catch (RuntimeException e) { Log.w(TalkService.TAG, "pairing: " + e); card = null; s.overlay.say(x.title + ". " + x.detail); }
    }

    private void close() {
        if (card == null) return;
        try { s.getSystemService(WindowManager.class).removeView(card); } catch (RuntimeException ignored) {}
        card = null;
    }

    /** Which remote is being tried, and the three answers. Everything on it can be said as well. It stays and only its words change. */
    private static final class PairCard extends LinearLayout {
        private final float dp;
        private final TextView title, detail, no;

        PairCard(Context c, java.util.function.Consumer<String> said) {
            super(c);
            dp = c.getResources().getDisplayMetrics().density;
            setOrientation(VERTICAL);
            setPadding(px(20), px(18), px(20), px(18));
            setBackground(shape(0xF2000000, 0x33FFFFFF, 20));
            title = text(22, 0xFFFFFFFF, true);
            title.setMaxLines(3);
            addView(title);
            detail = text(15, 0xB3FFFFFF, false);
            detail.setMaxLines(5);
            LayoutParams d = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            d.topMargin = px(4);
            addView(detail, d);
            LinearLayout row = new LinearLayout(c);
            TextView yes = button("Yes", true);
            no = button("Next", false);
            TextView stop = button("Stop", false);
            yes.setOnClickListener(v -> said.accept("yes"));
            no.setOnClickListener(v -> said.accept("no"));
            stop.setOnClickListener(v -> said.accept("stop"));
            for (TextView b : new TextView[] {yes, no, stop}) {
                LayoutParams lp = new LayoutParams(0, px(52), 1);
                if (b != yes) lp.leftMargin = px(8);
                row.addView(b, lp);
            }
            LayoutParams r = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            r.topMargin = px(14);
            addView(row, r);
        }

        void show(RemotePlan.Step x) { title.setText(x.title); detail.setText(x.detail); no.setText(x.asks ? "No" : "Next"); }

        /** Under Talkpoint's own words. The screen stays on, because pointing a phone at a TV isn't touching it. */
        WindowManager.LayoutParams window(int wide, int top) {
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(Math.min(wide - px(24), px(420)), WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = top;
            return lp;
        }

        private int px(float v) { return Math.round(v * dp); }

        private GradientDrawable shape(int fill, int line, float round) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(fill);
            g.setCornerRadius(px(round));
            g.setStroke(px(1), line);
            return g;
        }

        private TextView text(float sp, int color, boolean bold) {
            TextView t = new TextView(getContext());
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setTextColor(color);
            t.setTypeface(Letters.page(getContext(), sp, bold));
            t.setEllipsize(TextUtils.TruncateAt.END);
            return t;
        }

        private TextView button(String words, boolean strong) {
            TextView t = text(17, strong ? 0xFF000000 : 0xFFFFFFFF, true);
            t.setText(words);
            t.setGravity(Gravity.CENTER);
            t.setClickable(true);
            t.setBackground(shape(strong ? 0xFFFFFFFF : 0x1FFFFFFF, strong ? 0xFFFFFFFF : 0x33FFFFFF, 26));
            return t;
        }
    }
}
