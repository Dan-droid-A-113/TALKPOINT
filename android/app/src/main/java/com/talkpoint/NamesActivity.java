package com.talkpoint;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Teaching Talkpoint how you say a name, and the lists of what it has learned. */
public class NamesActivity extends Page {

    private static final int TIMES = 3;
    private LinearLayout results;
    private Contacts.Person who;                    // being taught now
    private final List<String> heard = new ArrayList<>();

    @Override protected void onPause() { stopTeaching(); super.onPause(); }

    @Override void fill() {
        title("Names");
        if (who == null) list(); else teach();
        // [feature: learned words] "show learned words" comes straight to them.
        final View v = who == null && "words".equals(getIntent().getStringExtra("at")) ? places.get("words") : null;
        if (v != null) { getIntent().removeExtra("at"); final ScrollView s = scroll; s.post(() -> s.scrollTo(0, Math.max(0, v.getTop() - px(16)))); }
    }

    // ------------------------------------------------------------------ choosing someone, and what's known

    private void list() {
        add(text("Speech recognition often writes an English word instead of an Indian name, such as “Google” for Gokul. "
                + "Talkpoint compares the sounds, asks when it isn't sure, and remembers your answer. You can also teach it a name here.", 15, INK, false), 0);
        heading("Teach a name", "teach");
        if (!Contacts.allowed(this)) { add(text("Allow contacts in Talkpoint first.", 16, INK, false), 4); return; }
        final EditText find = field(new EditText(this), 17);
        find.setSingleLine(true);
        find.setContentDescription("Find a contact");
        find.setHint("Find a contact");
        add(find, 12);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        add(results, 4);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { show(e.toString()); }
        });

        Map<String, String> known = Contacts.lessons(this);
        heading("Learned", "learned");
        add(text(known.isEmpty() ? "Nothing yet. When Talkpoint asks “Message Gokul?” and you say yes, what it heard is kept here."
                : "When Talkpoint hears the first, it uses the second.", 15, GRAPHITE, false), 4);
        for (Map.Entry<String, String> k : known.entrySet())
            known("“" + k.getKey() + "”", k.getValue().equals("@group") ? "A WhatsApp group" : k.getValue(), v -> { Contacts.unlearn(this, k.getKey()); build(); });
        words();
    }

    /** Everything else that was learned from being corrected. [feature: learned words] */
    private void words() {
        final List<WordLearner.Word> all = LearnedWords.list(this);
        final boolean on = Features.on(this, Features.LEARN);
        if (!on && all.isEmpty()) return;
        heading("Learned words", "words");
        add(text(!on ? "Switched off. Say “turn on the learned words feature” to use them again."
                : all.isEmpty() ? "Nothing yet. When something you say isn't understood, say it again. If it's understood then, Talkpoint remembers what the first words meant."
                : "When nothing else fits and Talkpoint hears the first, it takes it as the second.", 15, GRAPHITE, false), 4);
        for (final WordLearner.Word w : all)
            known("“" + w.heard + "”" + (w.trust < 2 ? " (asks first)" : ""), w.meant, v -> { new LearnedWords(this).remove(w.key()); build(); });
        if (all.isEmpty()) return;
        add(button("Forget all learned words", false, v -> new android.app.AlertDialog.Builder(this).setTitle("Forget all learned words?").setMessage("Names you taught Talkpoint stay.")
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
        heading(who.name, "who");
        add(text(!on ? "Turn on Talkpoint first, so it can listen." : TalkService.paused(this) ? "The microphone is paused. Resume it first."
                : done ? "Done. These all mean " + who.name + " now." : "Say “" + first + "”, the way you always say it. " + (heard.isEmpty() ? "Three times, with a pause between." : (TIMES - heard.size()) + " more."), 17, INK, false), 8);
        for (String h : heard) add(text("Heard “" + h + "”", 17, GRAPHITE, false), 8);
        if (done) add(button("Teach another name", true, v -> { who = null; build(); }), 24);
        else add(button("Cancel", false, v -> { stopTeaching(); who = null; build(); }), 24);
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

    private void known(String left, String right, View.OnClickListener go) { add(row(right, left, "Remove", go), 14); }
}
