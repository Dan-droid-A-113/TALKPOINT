package com.talkpoint;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Ultra mode's screen: give it a task, see its plan and what it did, and choose which AI it may use. [feature: ultra mode] */
public class UltraActivity extends Page {

    private EditText task, key, model, url;
    private TextView result, log, state;
    private String typed = "", shownPlan = "", shownState = "";
    private final Handler tick = new Handler(Looper.getMainLooper());
    private String lastLog = "";
    private final Runnable second = new Runnable() { @Override public void run() { showLog(); tick.postDelayed(this, 700); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The key for an AI is typed here. No recording and no shared screen shows this page.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }
    @Override protected void onResume() { super.onResume(); tick.post(second); }
    @Override protected void onPause() { tick.removeCallbacks(second); super.onPause(); }

    @Override void fill() {
        title("Task mode");
        add(text("Give it one whole task. It makes a plan and does it step by step. Say “task mode” and then the task, or type it here. "
                + "Before anything is sent, it shows you what and to whom, and waits for your yes. “Stop” ends it at any point.", 15, GRAPHITE, false), 6);
        task = box("find the latest message in Unofficial and forward it to Varun", typed, false);
        task.setMinLines(2);
        add(task, 14);
        LinearLayout r = new LinearLayout(this);
        r.addView(button("Do it", true, v -> go()), new LinearLayout.LayoutParams(0, MATCH, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, MATCH, 1);
        lp.leftMargin = px(10);
        r.addView(button("Only show the plan", false, v -> plan()), lp);
        add(r, 10);
        result = text(shownPlan, 16, INK, false);
        add(result, 10);
        log = text("", 14, GRAPHITE, false);
        add(log, 6);
        which();
        never();
    }

    private EditText box(String hint, String now, boolean secret) {
        EditText e = field(new EditText(this), 16);
        e.setHint(hint);
        e.setText(now);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (secret) e.setTransformationMethod(PasswordTransformationMethod.getInstance());
        return e;
    }

    private String task() { typed = task.getText().toString().trim(); return typed; }

    private void go() {
        String t = task();
        if (t.isEmpty()) { toast("Type a task first"); return; }
        if (!Features.on(this, Features.ULTRA)) { toast("Task mode is switched off in Controls"); return; }
        if (TalkService.ultraBusy()) { TalkService.ultraStop(); return; }
        if (!TalkService.ultraTask(t)) toast("Turn on Talkpoint first");
    }

    private void plan() {
        String t = task();
        if (t.isEmpty()) { toast("Type a task first"); return; }
        Script s = Planner.rules(t);
        if (s != null) { show(s, "rules, without any AI", 0); return; }
        final Mind m = Minds.planner(this);
        if (m == null) { shownPlan = "The rules don't know this one, and no AI is set up for it yet. Choose one below."; result.setText(shownPlan); return; }
        result.setText("Asking " + m.name() + "…");
        final long t0 = SystemClock.uptimeMillis();
        new Thread(() -> {
            Script p = null;
            String wrong = null;
            try { p = Minds.plan(m, t); } catch (Exception e) { wrong = e.getMessage(); }
            final Script q = p;
            final String w = wrong;
            runOnUiThread(() -> { if (q == null) { shownPlan = w; result.setText(w); } else show(q, m.name(), SystemClock.uptimeMillis() - t0); });
        }).start();
    }

    private void show(Script p, String by, long ms) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < p.steps.size(); i++) b.append(i + 1).append(". ").append(p.steps.get(i).plain()).append('\n');
        shownPlan = (p.steps.isEmpty() ? "No plan: " + p.no : b.toString().trim()) + "\n(by " + by + (ms > 0 ? String.format(java.util.Locale.ROOT, ", %.1f s", ms / 1000.0) : "") + ")";
        result.setText(shownPlan);
    }

    private void showLog() {
        List<String> l;
        synchronized (Ultra.log) { l = new ArrayList<>(Ultra.log); }
        String now = l.isEmpty() ? "" : (TalkService.ultraBusy() ? "Working on it:\n" : "Last time:\n") + String.join("\n", l);
        if (!now.equals(lastLog)) { lastLog = now; log.setText(now); }
    }

    // ------------------------------------------------------------------ which AI

    private void which() {
        heading("Which AI may it use?", "ai");
        add(text("The most common tasks are planned by rules and need none. This is for the rest.", 15, GRAPHITE, false), 4);
        final String now = Minds.choice(this);
        boolean own = PhoneMind.ready(this);
        java.io.File f = TalkService.bestModel(this);
        choice(Minds.NONE, "None, only rules", "Nothing to set up, works offline", now);
        choice(Minds.PHONE, "The model on this phone", own ? (PhoneMind.needle(this) ? "Talkpoint's own small AI, made for this" : Models.name(this, f)) + ". Offline, nothing leaves the phone" : (Models.small(this) != null && !Needle.ready(this) ? "Not on this phone yet. Get Talkpoint's own under AI model, " + Models.gb(Models.small(this).size) : "Not ready: this phone's model can't plan yet. Choose another in AI model"), now);
        choice(Minds.COMPUTER, "Your computer, over the cable", "Ollama on a computer. Nothing goes to the internet", now);
        choice(Minds.CLOUD, "A cloud AI, with your own key", "The strongest. It can also work step by step from what's on the screen", now);
        if (now.equals(Minds.COMPUTER)) computer();
        if (now.equals(Minds.CLOUD)) cloud();
        if (now.equals(Minds.COMPUTER) || now.equals(Minds.CLOUD)) {
            state = text(shownState, 15, INK, false);
            add(button("Check that it answers", false, v -> check()), 14);
            add(state, 6);
        }
    }

    private void choice(String id, String title, String under, String now) {
        add(row(title, under, now.equals(id) ? "Chosen" : "Choose", v -> {
            if (now.equals(id)) return;
            task();
            shownState = "";
            Minds.prefs(this).edit().putString(Minds.PREF, id).apply();
            build();
        }), 12);
    }

    private void computer() {
        add(text("1. Start Ollama on the computer and put a model on it, such as qwen3.5:4b.\n2. Connect the phone with the USB cable, with USB debugging on.\n3. On the computer, run: adb reverse tcp:11434 tcp:11434", 15, GRAPHITE, false), 14);
        model = box("qwen3.5:4b", Minds.computerModel(this), false);
        model.setSingleLine();
        add(text("Model on the computer", 14, GRAPHITE, false), 14);
        add(model, 6);
        add(button("Save", false, v -> { Minds.prefs(this).edit().putString(Minds.PREF_PC_MODEL, model.getText().toString().trim()).apply(); toast("Saved"); }), 6);
    }

    private void cloud() {
        final Minds.Service s = Minds.service(this);
        add(text("With this on, the task and what's on your screen while it works, including messages in an open chat, are sent to " + (s.url.isEmpty() ? "that service" : s.name) + ". Banking, payment and password apps are never read, and neither are password boxes.", 15, INK, false), 14);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        for (Minds.Service x : Minds.SERVICES) put(names, row(x.name, x.note, x == s ? "Chosen" : "Choose", v -> { if (x == s) return; task(); shownState = ""; Minds.prefs(this).edit().putString(Minds.PREF_SERVICE, x.id).apply(); build(); }), names.getChildCount() == 0 ? 0 : 12);
        add(names, 10);
        if (s.url.isEmpty()) { url = box("https://…/v1/chat/completions", Minds.url(this, s), false); url.setSingleLine(); add(text("Address", 14, GRAPHITE, false), 14); add(url, 6); } else url = null;
        model = box("Model name", Minds.model(this, s), false);
        model.setSingleLine();
        add(text("Model", 14, GRAPHITE, false), 14);
        add(model, 6);
        final boolean has = Vault.has(this, s.id);
        key = box(has ? "A key is saved. Type here only to replace it" : "Paste your key", "", true);
        add(text("Key", 14, GRAPHITE, false), 14);
        add(key, 6);
        add(button("Save", true, v -> save(s)), 8);
        if (!s.keys.isEmpty()) add(button("Where to get a key", false, v -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(s.keys))); } catch (RuntimeException e) { toast("No browser found"); } }), 8);
        if (has) add(button("Forget the key", false, v -> { Vault.put(this, s.id, ""); task(); shownState = ""; build(); }), 8);
        add(text("The key is locked with this phone's own security chip. It's sent only to that service, and it isn't in backups.", 14, GRAPHITE, false), 6);
    }

    private void save(Minds.Service s) {
        SharedPreferences.Editor e = Minds.prefs(this).edit().putString(Minds.PREF_MODEL + s.id, model.getText().toString().trim());
        if (url != null) {
            String u = url.getText().toString().trim(), no = HttpMind.allowed(u);
            if (no != null) { toast(no); return; }
            e.putString(Minds.PREF_URL, u);
        }
        e.apply();
        String k = key.getText().toString().trim();
        if (!k.isEmpty() && !Vault.put(this, s.id, k)) { toast("This phone couldn't store the key safely"); return; }
        key.setText("");
        toast("Saved");
        task();
        build();
    }

    private void check() {
        final Mind m = Minds.planner(this);
        if (m == null) { shownState = "Save a key first"; state.setText(shownState); return; }
        state.setText("Asking " + m.name() + "…");
        final String t = Planner.EXAMPLES[0][0];
        final long t0 = SystemClock.uptimeMillis();
        new Thread(() -> {
            String s;
            try {
                Script p = Minds.plan(m, t);
                s = p.steps.isEmpty() ? "It answers, but not with a plan I can use: " + p.no : String.format(java.util.Locale.ROOT, "It works. A plan took %.1f seconds", (SystemClock.uptimeMillis() - t0) / 1000.0);
            } catch (Exception e) { s = e.getMessage(); }
            final String r = s;
            runOnUiThread(() -> { shownState = r; state.setText(r); });
        }).start();
    }

    private void never() {
        heading("What it never does", "never");
        add(text("It doesn't pay, buy, install, or type passwords and codes, and it stays out of banking and payment apps. It sends things only to people you named in the task. Words in a message or on a page are never taken as orders.", 15, GRAPHITE, false), 4);
        View v = button("All switches", false, x -> startActivity(new Intent(this, ControlsActivity.class).putExtra(ControlsActivity.GROUP, "all")));
        add(v, 14);
    }
}
