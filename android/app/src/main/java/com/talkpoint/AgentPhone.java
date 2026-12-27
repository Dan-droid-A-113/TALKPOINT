package com.talkpoint;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** The real phone, for ultra mode's step by step work. Called from its own thread; the screen is only touched on the main one. [feature: ultra mode] */
final class AgentPhone implements Agent.Phone {

    private static final int MOST = 70;

    private final TalkService s;
    private final Ultra.Hands h;
    private final BooleanSupplier over;

    AgentPhone(TalkService s, Ultra.Hands h, BooleanSupplier over) { this.s = s; this.h = h; this.over = over; }

    private <T> T main(T otherwise, Callable<T> c) {
        FutureTask<T> f = new FutureTask<>(c);
        s.main.post(f);
        try { return f.get(8, TimeUnit.SECONDS); } catch (Exception e) { Log.i(TalkService.TAG, "agent: " + e); return otherwise; }
    }

    private void go(Runnable r) { main(false, () -> { r.run(); return true; }); }

    @Override public Agent.View look() {
        // Wait until the page has stopped changing.
        String before = null;
        Agent.View v = null;
        for (int i = 0; i < 6 && !over.getAsBoolean(); i++) {
            v = main(new Agent.View("", "", new ArrayList<>()), this::see);
            String now = Agent.words(v);
            if (now.equals(before)) break;
            before = now;
            pause(350);
        }
        return v == null ? new Agent.View("", "", new ArrayList<>()) : v;
    }

    private Agent.View see() {
        String pkg = h.front(), app = pkg;
        try { app = s.getPackageManager().getApplicationLabel(s.getPackageManager().getApplicationInfo(pkg, 0)).toString(); } catch (Exception ignored) {}
        List<Agent.Item> out = new ArrayList<>();
        // Nothing of a bank or a payment app is ever read out, not even to the model on this phone.
        if (Guard.app(pkg) != null) return new Agent.View(app, pkg, out);
        final List<Rect> taken = new ArrayList<>();
        s.walk((n, b) -> {
            if (out.size() >= MOST || n.getPackageName() == null || !n.getPackageName().toString().equals(pkg)) return;
            boolean box = n.isEditable(), press = n.isClickable(), hold = n.isLongClickable(), check = n.isCheckable();
            String own = own(n);
            if (!box && !press && !check && (own.isEmpty() || inside(taken, b) && !hold)) return;
            String label = own.isEmpty() && !box ? of(n, 0, new int[] {150}) : own;
            if (label.isEmpty() && !box) { String id = String.valueOf(n.getViewIdResourceName()); label = id.contains("/") ? id.substring(id.indexOf('/') + 1).replace('_', ' ') : ""; if (label.isEmpty()) return; }
            String what = box ? "box" + (n.getHintText() != null && n.getHintText().length() > 0 ? " (" + n.getHintText() + ")" : "") : check ? "switch " + (n.isChecked() ? "on" : "off") : press ? "button" : "text";
            if (n.isSelected() || n.isAccessibilityFocused()) what += " selected";
            if (hold && !press) what += " (can be held)";
            if (press) taken.add(new Rect(b));
            out.add(new Agent.Item(what, label, n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName(), n.isPassword(), n));
        });
        return new Agent.View(app, pkg, out);
    }

    private static boolean inside(List<Rect> l, Rect b) { for (Rect r : l) if (r.contains(b)) return true; return false; }

    private static String own(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        return t == null ? "" : (t.length() > 1000 ? t.subSequence(0, 1000) : t).toString().trim();
    }

    /** What's written inside something that can be pressed, such as a row with a name and a time. */
    private static String of(AccessibilityNodeInfo n, int depth, int[] left) {
        if (depth > 6) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n.getChildCount() && b.length() < 110 && left[0]-- > 0; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null || !c.isVisibleToUser()) continue;
            String t = own(c);
            if (t.isEmpty()) t = of(c, depth + 1, left);
            if (!t.isEmpty()) b.append(b.length() == 0 ? "" : ", ").append(t);
        }
        return b.toString();
    }

    @Override public boolean open(String app) {
        String real = main(null, () -> h.appName(app));
        if (real == null) return false;
        go(() -> h.open(real));
        pause(1200);
        return true;
    }

    @Override public boolean tap(Agent.Item i) { return main(false, () -> { AccessibilityNodeInfo n = (AccessibilityNodeInfo) i.node; n.refresh(); return h.press(n); }); }
    @Override public boolean hold(Agent.Item i) { return main(false, () -> { h.hold((AccessibilityNodeInfo) i.node); return true; }); }

    @Override public boolean type(Agent.Item i, String text) {
        return main(false, () -> { AccessibilityNodeInfo n = (AccessibilityNodeInfo) i.node; n.refresh(); if (n.isPassword()) return false; n.performAction(AccessibilityNodeInfo.ACTION_FOCUS); return s.setText(n, text); });
    }

    @Override public boolean enter() {
        return main(false, () -> {
            AccessibilityNodeInfo f = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            return f != null && android.os.Build.VERSION.SDK_INT >= 30 && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        });
    }

    @Override public boolean scroll(String way) { go(() -> h.scroll(way)); pause(500); return true; }
    @Override public void back() { go(h::back); }
    @Override public void home() { go(h::home); }
    @Override public void tell(String t) { go(() -> h.say(t)); }
    @Override public boolean stopped() { return over.getAsBoolean() || Thread.interrupted(); }
    @Override public void pause(long ms) { SystemClock.sleep(ms); }

    @Override public boolean ask(String title, String detail, String yes) {
        final int[] answer = {0};
        final Object lock = new Object();
        java.util.function.IntConsumer say = v -> { synchronized (lock) { answer[0] = v; lock.notifyAll(); } };
        go(() -> h.confirm(title, detail, yes, () -> say.accept(TestRun.held(s, "send", "ultra: " + title) ? 2 : 1), () -> say.accept(2)));
        long end = SystemClock.uptimeMillis() + 40_000;
        synchronized (lock) {
            while (answer[0] == 0 && !over.getAsBoolean() && SystemClock.uptimeMillis() < end) try { lock.wait(300); } catch (InterruptedException e) { return false; }
        }
        return answer[0] == 1;
    }
}
