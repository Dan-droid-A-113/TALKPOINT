package com.talkpoint;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Selects several things at once: "select the latest 5 images", "share the last 3 messages with Dad", "two more", "forward them to Mum".
 *
 * These are only its eyes and hands on the phone. What was said is worked out in PickSay, what's on the page in PickPage, and what to do
 * next in PickPlan, which looks at the page again after every single touch.
 *
 * [feature: select several] TalkService calls it at the places marked like this.
 */
final class Picker {

    /** What it needs from the service. */
    interface Host {
        Scene scene();                                     // everything that's on the screen, as "record action" reads it
        boolean home(String app);                          // the phone's home screen
        void say(String words);
        void through(long ms, Runnable gesture);           // Talkpoint's own windows keep out of the way
        boolean press(AccessibilityNodeInfo n);
        boolean write(AccessibilityNodeInfo box, String text);
        boolean launch(String app, boolean fresh);
        boolean chatOf(Contacts.Person p);
        void pictures(Consumer<List<Rect>> then);          // for pages where Android lists none
        void ask(String title, String detail, String yes, Runnable go, Runnable no);
        void busy(boolean on);                             // something is under way, or it's over
        void window(long ms);                              // what's said now counts, without "Talkpoint" in front
    }

    private static final String TAG = TalkService.TAG;
    private static final java.util.regex.Pattern SMS = java.util.regex.Pattern.compile("com\\.google\\.android\\.apps\\.messaging|com\\.(?:android|samsung|oneplus|oplus|coloros|oppo|miui|vivo|huawei|motorola)\\b.*(?:mms|messag|sms).*");

    /** Where phones ask for a finger or a PIN before they open an app that's locked. Seen on his OnePlus: his gallery is locked that way. */
    private static final java.util.regex.Pattern LOCK = java.util.regex.Pattern.compile("com\\.(?:oplus|coloros|oneplus|vivo|samsung\\.android)\\.(?:safecenter|applock|applocker).*|com\\.miui\\.securitycenter|com\\.huawei\\.systemmanager|com\\.hihonor\\.systemmanager|.*\\.applock(?:er)?\\b.*");

    private final TalkService s;
    private final Handler main;
    private final Host host;
    private boolean on;                                    // the service knows that something is under way
    private int turn;                                      // goes up when everything is stopped, so nothing old goes on
    private long looked;
    private boolean any;

    Picker(TalkService s, Handler main, Host host) { this.s = s; this.main = main; this.host = host; }

    boolean busy() { return plan.busy(); }

    /** "Who should get them?" was asked, and the next words are the answer. */
    boolean asksWho() { return plan.asksWho(); }

    /** Whether "them" can mean something right now. It's asked again and again while a sentence is still being said. */
    boolean anything() {
        long now = SystemClock.uptimeMillis();
        if (looked > 0 && now - looked < 900) return any;
        any = !locked() && plan.anything();
        looked = SystemClock.uptimeMillis();
        return any;
    }

    void start(OneShot o) {
        turn++;
        looked = 0;
        working(true);
        Log.i(TAG, "select: " + Private.of(o.toString()));
        try { plan.start(o, names(o.who)); } catch (RuntimeException e) { broken(e); }
        if (!plan.busy()) working(false);
    }

    /** The answer to "Who should get them?" */
    void who(String said) {
        turn++;
        working(true);
        try { plan.who(names(said)); } catch (RuntimeException e) { broken(e); }
        if (!plan.busy()) working(false);
    }

    /** What was selected stays selected. True when something was under way. */
    boolean stop() {
        boolean was = plan.busy() || plan.asksWho();
        turn++;
        plan.stop();
        working(false);
        return was;
    }

    private void working(boolean now) { if (on == now) return; on = now; host.busy(now); }

    private void broken(RuntimeException e) {
        Log.w(TAG, "select: ", e);
        plan.stop();
        working(false);
        host.say("Something went wrong while I was selecting, so I stopped");
    }

    private boolean locked() { return s.getSystemService(KeyguardManager.class).isKeyguardLocked(); }

    private void answer(int mine, boolean[] answered, Runnable then) {
        if (mine != turn || answered[0]) return;
        answered[0] = true;
        try { then.run(); } catch (RuntimeException e) { broken(e); }
    }

    // ------------------------------------------------------------------ who

    /** "Dad and Mum" as the names they're saved under. Whoever isn't in the contacts can be a group, so that stays as it was said. */
    private static List<String> names(String who) {
        List<String> out = new ArrayList<>();
        String w = who.trim().replaceFirst("(?i)^(?:(?:send|give|forward|share)(?: (?:it|them|those|these))? )?(?:to|with|for) ", "");
        if (w.isEmpty()) return out;
        String whole = saved(w);
        if (whole != null) { out.add(whole); return out; }
        for (String x : w.split("(?i) and |, ")) if (!x.trim().isEmpty()) { String one = saved(x.trim()); out.add(one == null ? x.trim() : one); }
        return out;
    }

    private static Contacts.Found found(String name) { return Contacts.ready() && !name.toLowerCase(java.util.Locale.ROOT).endsWith(" group") ? Contacts.find(name) : null; }

    private static String saved(String name) {
        Contacts.Found f = found(name);
        return f == null || f.group || f.person == null ? null : f.person.name;
    }

    // ------------------------------------------------------------------ eyes and hands

    private static AccessibilityNodeInfo node(Scene.Thing t) { return t == null ? null : (AccessibilityNodeInfo) t.node; }

    /** What else Android knows about the things on the page: whether they're selected, and whether a list goes on. */
    private Scene page() {
        Scene c = host.scene();
        for (Scene.Thing t : c.all) {
            AccessibilityNodeInfo n = node(t);
            if (n == null) continue;
            t.picked = n.isSelected();
            if (Build.VERSION.SDK_INT >= 30 && n.getStateDescription() != null) t.state = n.getStateDescription().toString();
            if (t.scroll) for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) {
                if (a.getId() == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) t.more = true;
                if (a.getId() == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) t.less = true;
            }
            AccessibilityNodeInfo.CollectionItemInfo i = n.getCollectionItemInfo();
            if (i != null) { t.row = i.getRowIndex(); t.col = i.getColumnIndex(); }
        }
        return c;
    }

    private void touch(int ms, int... xy) {
        Path p = new Path();
        p.moveTo(Math.max(0, xy[0]), Math.max(0, xy[1]));
        for (int i = 2; i + 1 < xy.length; i += 2) p.lineTo(Math.max(0, xy[i]), Math.max(0, xy[i + 1]));
        final GestureDescription one = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build();
        host.through(ms + 60, () -> { if (!s.dispatchGesture(one, null, null)) Log.i(TAG, "select: a touch didn't go through"); });
    }

    /** The phone's own gallery at its first page. Where there are several, the one that Android would open, and otherwise the phone maker's. */
    private boolean gallery() {
        PackageManager pm = s.getPackageManager();
        Intent any = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY);
        List<String> all = new ArrayList<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY), 0)) if (pm.getLaunchIntentForPackage(r.activityInfo.packageName) != null) all.add(r.activityInfo.packageName);
        ResolveInfo usual = pm.resolveActivity(any, PackageManager.MATCH_DEFAULT_ONLY);
        String app = usual == null || usual.activityInfo == null ? "" : usual.activityInfo.packageName;
        if (!all.contains(app)) {
            app = "";
            for (String a : all) if (app.isEmpty() || app.startsWith("com.google.") && !a.startsWith("com.google.")) app = a;
        }
        if (app.isEmpty() && pm.getLaunchIntentForPackage("com.google.android.apps.photos") != null) app = "com.google.android.apps.photos";
        return !app.isEmpty() && host.launch(app, true);
    }

    private final PickPlan plan = new PickPlan(new PickPlan.Hands() {
        @Override public Scene page() { return Picker.this.page(); }
        @Override public long now() { return SystemClock.uptimeMillis(); }
        @Override public void later(long ms, Runnable r) {
            final int mine = turn;
            main.postDelayed(() -> { if (mine != turn) return; try { r.run(); } catch (RuntimeException e) { broken(e); } }, ms);
        }
        @Override public LocalDate today() { return LocalDate.now(); }
        @Override public void hold(Scene.Thing t, int x, int y, boolean finger) {
            AccessibilityNodeInfo n = node(t);
            if (!finger && t != null && t.hold && n != null && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return;
            touch(700, x, y);
        }
        @Override public void tap(int x, int y) { touch(45, x, y); }
        @Override public void press(Scene.Thing t) { if (!host.press(node(t))) touch(45, t.cx(), t.cy()); }
        @Override public void move(Scene.Thing list, int dots) {
            Rect r = s.screen();
            if (list != null && !r.intersect(list.left, list.top, list.right, list.bottom)) return;
            // Slowly, so that it hardly swings on afterwards. Not at the edge, where the phone has gestures of its own.
            int most = Math.round(r.height() * 0.8f), d = Math.max(-most, Math.min(most, dots)), x = r.left + r.width() * 45 / 100, from = r.centerY() - d / 2;
            touch(Math.max(450, Math.min(1200, Math.abs(d))), x, from, x, from + d);
        }
        @Override public void back() { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); }
        @Override public void write(Scene.Thing box, String text) {
            AccessibilityNodeInfo n = node(box);
            if (n == null) return;
            if (!n.isFocused()) { n.performAction(AccessibilityNodeInfo.ACTION_FOCUS); n.performAction(AccessibilityNodeInfo.ACTION_CLICK); }
            host.write(n, text);
        }
        @Override public String chat(String name) {
            if (s.getPackageManager().getLaunchIntentForPackage("com.whatsapp") == null) return null;
            Contacts.Found f = found(name);
            if (f != null && f.person != null && !f.group && (f.person.whatsappRow > 0 || !f.person.whatsapp.isEmpty()) && host.chatOf(f.person)) return f.person.name;
            return host.launch("com.whatsapp", true) ? "" : null;
        }
        @Override public boolean gallery() { return Picker.this.gallery(); }
        @Override public void pictures(Consumer<List<int[]>> then) {
            final int mine = turn;
            host.pictures(found -> {
                if (mine != turn) return;
                List<int[]> l = new ArrayList<>();
                for (Rect r : found) l.add(new int[] {r.left, r.top, r.right, r.bottom});
                try { then.accept(l); } catch (RuntimeException e) { broken(e); }
            });
        }
        @Override public void lengths(Consumer<List<int[]>> then) {
            final int mine = turn;
            if (!Eyes.possible() || !Features.on(s, Features.EYES)) { then.accept(null); return; }
            Eyes.look(s, null, (lines, problem) -> main.post(() -> {
                if (mine != turn) return;
                List<int[]> l = lines == null ? null : new ArrayList<>();
                if (lines != null) for (SeenText.Line x : lines) for (SeenText.Word w : x.words) if (PickPage.length(w.text)) l.add(new int[] {w.l, w.t, w.r, w.b});
                if (l != null) Log.i(TAG, "select: " + l.size() + " lengths of videos read");
                try { then.accept(l); } catch (RuntimeException e) { broken(e); }
            }));
        }
        @Override public double fits(String name, String label) {
            String n = Names.tidy(name), l = Fuzzy.normalize(Contacts.latin(label));
            return l.isEmpty() ? 0 : Math.max(Fuzzy.score(name, label), Names.score(n, Names.sound(n), new Names.Entry(l)));
        }
        @Override public String offLimits(String app) { return locked() ? "The phone is locked, so I stopped" : Guard.app(app) != null ? "I select nothing in apps for money, passwords and security" : null; }
        @Override public boolean appLock(String app) { return LOCK.matcher(app).matches(); }
        @Override public boolean home(String app) { return host.home(app); }
        @Override public boolean sms(String app) { return SMS.matcher(app).matches() || app.equals(android.provider.Telephony.Sms.getDefaultSmsPackage(s)); }
        @Override public void say(String words) { host.say(words); }
        @Override public void ask(String title, String detail, String yes, Runnable go, Runnable no) {
            final int mine = turn;
            final boolean[] answered = {false};
            final Runnable left = () -> answer(mine, answered, no);
            host.ask(title, detail, yes, () -> { main.removeCallbacks(left); answer(mine, answered, go); }, () -> { main.removeCallbacks(left); left.run(); });
            main.postDelayed(left, 45_000);                    // a question can go without any answer, when another one takes its place
        }
        @Override public boolean held(String what, String detail) { return TestRun.held(s, what, detail); }
        @Override public void log(String words) { Log.i(TAG, "select: " + Private.of(words)); }
        @Override public void ended(boolean ok, String words) {
            looked = 0;
            working(false);
            host.say(words);
            if (ok) Buzz.done(s); else Buzz.missed(s);
            host.window(asksWho() ? 25_000 : 12_000);          // "forward them to Dad" can follow
        }
    });

    /** Only for tests: what it sees on the page that's open. */
    void test(String what) {
        PickPage p = new PickPage(page(), what, false, LocalDate.now());
        Log.i(TAG, "PICK " + p.items().size() + " " + what + ", chat " + p.chat + ", selected " + anything() + ": " + Private.of(p.describe()));
    }
}
