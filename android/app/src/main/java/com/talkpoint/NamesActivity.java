package com.talkpoint;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Teaching Talkpoint how you say a name, and the lists of what it has learned. */
public class NamesActivity extends Activity {

    private static final int INK = 0xFF111111, GRAPHITE = 0xFF5A5A5A, PAPER = 0xFFFFFFFF, MIST = 0xFFF1F1F1;
    private static final int TIMES = 3;
    private float dp;
    private LinearLayout page, results;
    private Contacts.Person who;                    // being taught now
    private final List<String> heard = new ArrayList<>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        Page.darkIcons(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        build();
    }

    @Override protected void onPause() { stopTeaching(); super.onPause(); }

    private void build() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        scroll.setFitsSystemWindows(true);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(24), px(28), px(24), px(48));
        scroll.addView(page);
        add(text("Names", 28, INK, true), 0);
        if (who == null) list(); else teach();
        setContentView(scroll);
        // [feature: learned words] "show learned words" comes straight to them.
        if (who == null && learnedAt != null && "words".equals(getIntent().getStringExtra("at"))) scroll.post(() -> { scroll.scrollTo(0, learnedAt.getTop()); getIntent().removeExtra("at"); });
    }

    // ------------------------------------------------------------------ choosing someone, and what's known

    private void list() {
        add(text("Speech recognition often writes an English word instead of an Indian name, such as “Google” for Gokul. "
                + "Talkpoint compares the sounds, asks when it isn't sure, and remembers your answer. You can also teach it a name here.", 16, GRAPHITE, false), 8);
        add(text("Teach a name", 22, INK, true), 32);
        if (!Contacts.allowed(this)) { add(text("Allow contacts in Talkpoint first.", 16, INK, false), 4); return; }
        final EditText find = new EditText(this);
        find.setSingleLine(true);
        find.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        find.setTextColor(INK);
        find.setContentDescription("Find a contact");
        add(text("Find a contact", 15, GRAPHITE, true), 12);
        add(find, 0);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        add(results, 4);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { show(e.toString()); }
        });

        Map<String, String> known = Contacts.lessons(this);
        add(text("Learned", 22, INK, true), 32);
        add(text(known.isEmpty() ? "Nothing yet. When Talkpoint asks “Message Gokul?” and you say yes, what it heard is kept here."
                : "When Talkpoint hears the first, it uses the second.", 15, GRAPHITE, false), 4);
        for (Map.Entry<String, String> k : known.entrySet())
            row("“" + k.getKey() + "”", k.getValue().equals("@group") ? "A WhatsApp group" : k.getValue(), "Remove", v -> { Contacts.unlearn(this, k.getKey()); build(); });
        words();
    }

    // [feature: learned words]
    private View learnedAt;

    /** Everything else that was learned from being corrected. */
    private void words() {
        final List<WordLearner.Word> all = LearnedWords.list(this);
        final boolean on = Features.on(this, Features.LEARN);
        if (!on && all.isEmpty()) return;
        add(learnedAt = text("Learned words", 22, INK, true), 32);
        add(text(!on ? "Switched off. Say “turn on the learned words feature” to use them again."
                : all.isEmpty() ? "Nothing yet. When something you say isn't understood, say it again. If it's understood then, Talkpoint remembers what the first words meant."
                : "When nothing else fits and Talkpoint hears the first, it takes it as the second.", 15, GRAPHITE, false), 4);
        for (final WordLearner.Word w : all)
            row("“" + w.heard + "”" + (w.trust < 2 ? " (asks first)" : ""), w.meant, "Remove", v -> { new LearnedWords(this).remove(w.key()); build(); });
        if (all.isEmpty()) return;
        add(button("Forget all learned words", v -> new android.app.AlertDialog.Builder(this).setTitle("Forget all learned words?").setMessage("Names you taught Talkpoint stay.")
                .setPositiveButton("Forget", (d, x) -> { LearnedWords.clear(this); build(); }).setNegativeButton("Cancel", null).show()), 24);
    }

    private void show(String letters) {
        results.removeAllViews();
        if (letters.trim().isEmpty()) return;
        List<Contacts.Person> found = Contacts.search(letters, 6);
        if (found.isEmpty()) { results.addView(text("No contact with those letters", 16, GRAPHITE, false)); return; }
        for (Contacts.Person p : found) {
            TextView t = text(p.name, 17, INK, false);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setMinHeight(px(48));
            t.setClickable(true);
            t.setFocusable(true);
            t.setOnClickListener(v -> start(p));
            results.addView(t);
        }
    }

    // ------------------------------------------------------------------ saying it

    private void start(Contacts.Person p) {
        who = p;
        heard.clear();
        if (TalkService.isOn()) TalkService.teacher = said -> runOnUiThread(() -> hear(said));
        View f = getCurrentFocus();
        if (f != null) getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(f.getWindowToken(), 0);
        build();
    }

    private void teach() {
        boolean on = TalkService.isOn(), done = heard.size() >= TIMES;
        String first = who.name.split(" ")[0].length() > 2 ? who.name.split(" ")[0] : who.name;
        add(text(who.name, 22, INK, true), 24);
        add(text(!on ? "Turn on Talkpoint first, so it can listen." : TalkService.paused(this) ? "The microphone is paused. Resume it first."
                : done ? "Done. These all mean " + who.name + " now." : "Say “" + first + "”, the way you always say it. " + (heard.isEmpty() ? "Three times, with a pause between." : (TIMES - heard.size()) + " more."), 17, INK, false), 8);
        for (String h : heard) add(text("Heard “" + h + "”", 17, GRAPHITE, false), 8);
        if (done) add(button("Teach another name", v -> { who = null; build(); }), 24);
        else add(button("Cancel", v -> { stopTeaching(); who = null; build(); }), 24);
    }

    private void hear(List<String> said) {
        if (who == null || said == null || said.isEmpty() || heard.size() >= TIMES) return;
        String h = Names.tidy(said.get(0));
        if (h.isEmpty() || h.split(" ").length > 4) return;              // someone talking, not a name
        heard.add(h);
        if (heard.size() >= TIMES) {
            for (String x : heard) Contacts.learn(x, who);
            stopTeaching();
        }
        build();
    }

    private void stopTeaching() { TalkService.teacher = null; }

    // ------------------------------------------------------------------ pieces

    private int px(float v) { return Math.round(v * dp); }

    private void add(View v, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        page.addView(v, lp);
    }

    private void row(String left, String right, String action, View.OnClickListener go) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(left, 15, GRAPHITE, false));
        col.addView(text(right, 17, INK, true));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView b = text(action, 15, INK, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(px(48));
        b.setPadding(px(16), 0, 0, 0);
        b.setContentDescription(action + " " + left);
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(go);
        r.addView(b);
        add(r, 12);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Letters.page(this, sp, bold));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private View button(String s, View.OnClickListener go) {
        TextView t = text(s, 17, INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(48));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(24));
        bg.setColor(MIST);
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(go);
        return t;
    }
}
