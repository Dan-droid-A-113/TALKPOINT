package com.talkpoint;

import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Finds the person someone named, and asks when it isn't certain: "Did you mean Gokul?"
 *
 * A sure match goes ahead. A likely one is offered on a card that takes "yes", "no", a number,
 * another name, or a name spelled out. Whatever the person picks is remembered for those words, so
 * the same mistake is only asked about once. Calls are always asked about first, unless that is
 * switched off.
 */
final class Asker {

    /** Gets the person, or null when it isn't a contact and WhatsApp's own search should be used. */
    interface Go { void go(Contacts.Person p); }

    static final String PREF_ASK_CALL = "ask_before_calling";
    private static final long WAIT_MS = 15_000;

    private final TalkService s;
    private final Runnable timeout = this::noAnswer;

    // The question on screen.
    private AskCard card;
    private List<AskCard.Choice> choices = Collections.emptyList();
    private boolean yes;                                // the first choice is what "yes" means
    private boolean naming;                             // waiting for a name
    private long until, deafToNo;
    private Runnable onNo;                              // set for a plain yes-or-no question
    private String saidNo = "";
    private Need need;

    /** What's being asked for: everything needed to try again with another name. */
    private static final class Need {
        String verb = "";                               // call, message, text, read, later
        String how = "";                                // for calls: phone, whatsapp, video
        Go go;
        final List<String> heard = new ArrayList<>();   // every way it was said, to learn from
        final List<Contacts.Person> not = new ArrayList<>();
        int tries;
        boolean always;                                 // asked about, whatever the settings say [feature: second listener]
        String word() { return heard.isEmpty() ? "" : heard.get(heard.size() - 1); }
        String first() { return heard.isEmpty() ? "" : heard.get(0); }
    }

    /** The person used last without asking, for "no, not him" during the countdown. */
    private Need last;
    private Contacts.Person lastPerson;
    private long lastAt;
    private boolean guessed;

    /** The name only sounded alike and nobody has confirmed it, so give a little more time to say no. */
    boolean guessed() { return guessed && SystemClock.uptimeMillis() - lastAt < 30_000; }

    Asker(TalkService s) { this.s = s; }

    boolean open() { return need != null && SystemClock.uptimeMillis() <= until; }

    // ------------------------------------------------------------------ asking for someone

    void person(String who, String verb, Go go) {
        Need n = new Need();
        n.verb = verb;
        n.go = go;
        n.heard.add(who);
        find(n);
    }

    /** The same person as last time, so there's nothing to look up. */
    void known(Contacts.Person p, String who, String verb, Go go) {
        close();
        Need n = new Need();
        n.verb = verb;
        n.go = go;
        n.heard.add(who);
        guessed = false;
        sure(n, p);
    }

    /** A plain question with only yes or no. No answer counts as no. */
    void confirm(String title, String detail, String yesWord, Runnable go, Runnable no, String saidNo) {
        close();
        Need n = new Need();
        n.verb = "confirm";
        need = n;
        show(title, detail, yesWord, new ArrayList<>(Collections.singletonList(new AskCard.Choice(yesWord, "", null, go))));
        onNo = no == null ? () -> {} : no;
        this.saidNo = saidNo;
    }

    void call(String who, String how) {
        Need n = new Need();
        n.verb = "call";
        n.how = how;
        n.always = always;                              // [feature: second listener]
        n.heard.add(who);
        find(n);
    }

    /** "Call 98765 43210?" for a number that was said out loud. */
    void number(String number) {
        close();
        Need n = new Need();
        n.verb = "call";
        n.how = "phone";
        need = n;
        Contacts.Person p = null;
        List<AskCard.Choice> c = new ArrayList<>();
        c.add(new AskCard.Choice(pretty(number), "", p, () -> s.place(number, pretty(number))));
        if (!asks()) { need = null; s.countdown("Calling " + pretty(number), () -> s.place(number, pretty(number))); return; }
        show("Call " + pretty(number) + "?", "", "Call", c);
    }

    private boolean asks() { return s.getSharedPreferences(TalkService.PREFS, 0).getBoolean(PREF_ASK_CALL, true); }

    private void find(Need n) {
        close();
        String said = n.word();
        Contacts.Found f = Contacts.find(said);
        if (!Contacts.ready()) {
            if (n.verb.equals("message")) n.go.go(null);            // WhatsApp's own search is all there is
            else s.overlay.say(Contacts.allowed(s) ? "Your contacts are still loading. Try again" : "Open Talkpoint and allow contacts first");
            return;
        }
        boolean call = n.verb.equals("call");
        if (n.verb.equals("message") && f.person == null && (f.group || Fuzzy.normalize(said).matches("(.+ )?group( .+)?"))) {
            Log.i(TalkService.TAG, "'" + Private.of(said) + "' is a group");
            n.go.go(null);
            return;
        }
        List<Contacts.Person> options = new ArrayList<>(f.options);
        options.removeAll(n.not);
        if (f.person != null && !n.not.contains(f.person)) {
            Log.i(TalkService.TAG, "contact '" + Private.of(said) + "' -> '" + Private.of(f.person.name) + "' " + String.format(java.util.Locale.ROOT, "%.2f", f.score) + (f.learned ? " learned" : ""));
            if (!call) { guessed = f.guess(); sure(n, f.person); return; }
            if (!usable(n, f.person, true)) return;
            if (!n.always && !asks() && !f.guess() && !Important.is(s, f.person.name)) { Contacts.Person p = f.person; sureCall(n, p); return; }
            need = n;
            offer(n, f.person, f.guess() || f.learned ? options : Collections.singletonList(f.person));
            return;
        }
        need = n;
        if (call) options.removeIf(p -> !usable(n, p, false));
        if (options.isEmpty() && s.whoTwice(said, who -> second(n, said, who))) { need = null; return; }        // [feature: second listener]
        if (options.isEmpty()) { askName(n, "No contact sounds like “" + said + "”."); return; }
        boolean several = n.not.isEmpty() && f.several.size() > 1;
        if (several) options.retainAll(f.several);
        if (several && !options.isEmpty()) { list(n, options, "Which one?", "Say the number or the full name"); return; }
        offer(n, options.get(0), options);
    }

    /** What the second listener made of a name nobody here has. It can suggest someone, but never decide it. [feature: second listener] */
    private void second(Need n, String said, Contacts.Found f) {
        need = n;
        List<Contacts.Person> options = new ArrayList<>(f.score >= 0.9 ? f.options : Collections.emptyList());
        options.removeAll(n.not);
        if (n.verb.equals("call")) options.removeIf(p -> !usable(n, p, false));
        if (options.isEmpty()) askName(n, "No contact sounds like “" + said + "”."); else offer(n, options.get(0), options);
    }

    private boolean always;

    /** While this is on, a call is asked about whatever the settings say: only the second listener understood it as one. [feature: second listener] */
    void alwaysAsk(boolean on) { always = on; }

    private void sure(Need n, Contacts.Person p) {
        last = n;
        lastPerson = p;
        lastAt = SystemClock.uptimeMillis();
        Contacts.used(p);
        s.about(p);
        n.go.go(p);
    }

    private void sureCall(Need n, Contacts.Person p) {
        last = n;
        lastPerson = p;
        lastAt = SystemClock.uptimeMillis();
        s.countdown("Calling " + p.name, () -> { Contacts.used(p); ring(n, p, p.phone); });
    }

    private void ring(Need n, Contacts.Person p, String number) {
        s.about(p);
        if (n.how.equals("phone")) s.place(number, p.name); else s.whatsappCall(p, n.how.equals("video"));
    }

    private boolean usable(Need n, Contacts.Person p, boolean tell) {
        boolean ok = n.how.equals("phone") ? !p.phone.isEmpty() : p.onWhatsApp();
        if (!ok && tell) s.overlay.say(n.how.equals("phone") ? "No phone number for " + p.name : p.name + " isn't on WhatsApp");
        return ok;
    }

    // ------------------------------------------------------------------ the card

    private AskCard.Choice choice(Need n, Contacts.Person p) {
        if (!n.verb.equals("call")) return new AskCard.Choice(p.name, p.onWhatsApp() || n.verb.matches("text") ? "" : "Not on WhatsApp", p, () -> { sure(n, p); });
        return new AskCard.Choice(p.name, n.how.equals("phone") ? pretty(p.phone) : "", p, () -> { Contacts.used(p); ring(n, p, p.phone); });
    }

    /** One likely person, with the others under it. */
    private void offer(Need n, Contacts.Person p, List<Contacts.Person> options) {
        boolean call = n.verb.equals("call");
        List<AskCard.Choice> c = new ArrayList<>();
        c.add(choice(n, p));
        if (call && n.how.equals("phone")) for (java.util.Map.Entry<String, String> o : p.phones.entrySet())
            if (!Contacts.same(o.getKey(), p.phone) && c.size() < 3) c.add(new AskCard.Choice(o.getValue() + " " + pretty(o.getKey()), p.name, p, () -> { Contacts.used(p); ring(n, p, o.getKey()); }));
        for (Contacts.Person o : options) if (!o.equals(p) && c.size() < 4) c.add(choice(n, o));
        if (n.verb.equals("message") && !options.isEmpty() && c.size() < 5) c.add(search(n));
        String said = Names.tidy(n.word()), spelt = Names.spelled(said);       // what was said last, not what was turned down before
        if (spelt != null) said = spelt;
        boolean odd = !said.equals(p.plain) && !p.plain.startsWith(said + " ");
        String heard = odd ? "Heard “" + said + "”" : "";
        String number = call && n.how.equals("phone") ? p.phones.getOrDefault(p.phone, "Phone") + " " + pretty(p.phone) : "";
        String title = n.verb.equals("call") ? (n.how.equals("video") ? "Video call " + p.name + "?" : n.how.equals("whatsapp") ? "Call " + p.name + " on WhatsApp?" : "Call " + p.name + "?")
                : n.verb.equals("mark") ? p.name + "?"
                : n.verb.equals("read") ? "Read " + p.name + "'s last message?" : n.verb.equals("later") ? "Message " + p.name + " later?"
                : n.verb.equals("text") ? "SMS to " + p.name + "?" : "Message " + p.name + "?";
        show(title, number.isEmpty() ? heard : heard.isEmpty() ? number : number + "\n" + heard, call ? "Call" : "Yes", c);
    }

    private void list(Need n, List<Contacts.Person> options, String title, String detail) {
        List<AskCard.Choice> c = new ArrayList<>();
        for (Contacts.Person o : options) if (c.size() < 5) c.add(choice(n, o));
        if (n.verb.equals("message") && c.size() < 5 && n.not.size() > 0) c.add(search(n));
        show(title, detail, "", c);
    }

    private void askName(Need n, String why) {
        List<AskCard.Choice> c = new ArrayList<>();
        if (n.verb.equals("message") && !n.first().isEmpty()) c.add(search(n));
        show("Who?", (why.isEmpty() ? "" : why + " ") + (n.tries == 0 ? "Say the name again, or spell it: K, A, T…" : "Spell the name: K, A, T…"), "", c);
        naming = true;
    }

    /** For groups, which aren't in the contacts. Never done without being picked. */
    private AskCard.Choice search(Need n) {
        final String words = n.first();
        return new AskCard.Choice("Search WhatsApp for “" + words + "”", "For groups", null, () -> { Contacts.learn(words, null); n.go.go(null); });
    }

    private void show(String title, String detail, String main, List<AskCard.Choice> c) {
        remove();
        choices = c;
        yes = !main.isEmpty();
        naming = false;
        until = SystemClock.uptimeMillis() + WAIT_MS;
        StringBuilder b = new StringBuilder("ask: " + Private.of(title) + " (" + Private.of(detail.replace('\n', ' ')) + ")");
        for (int i = 0; i < c.size(); i++) b.append(" | ").append(i + 1).append(' ').append(Private.of(c.get(i).label));
        Log.i(TalkService.TAG, b.toString());
        card = new AskCard(s, title, detail, main, yes ? "No" : "Cancel", c, until, this::take, yes ? this::refused : this::cancel);
        try {
            WindowManager wm = s.getSystemService(WindowManager.class);
            wm.addView(card, card.window(s.screen().width(), s.overlay.below()));
        } catch (RuntimeException e) { Log.w(TalkService.TAG, "card: " + e); card = null; s.overlay.say(title + " Say yes or no"); }
        s.overlay.say(yes ? "Say yes or no" : c.isEmpty() ? "Say the name" : "Say a number or a name");
        s.askBeep();
        Buzz.waiting(s);
        s.main.removeCallbacks(timeout);
        s.main.postDelayed(timeout, WAIT_MS);
    }

    private void remove() {
        s.main.removeCallbacks(timeout);
        if (card == null) return;
        try { s.getSystemService(WindowManager.class).removeView(card); } catch (RuntimeException ignored) {}
        card = null;
    }

    void close() {
        remove();
        need = null;
        choices = Collections.emptyList();
        naming = yes = false;
        until = 0;
        onNo = null;
        saidNo = "";
    }

    private String nothingDone() {
        return !saidNo.isEmpty() ? saidNo : need == null ? "" : need.verb.equals("call") ? "No call was made" : need.verb.matches("message|text|later") ? "Nothing was sent" : "";
    }

    private void noAnswer() {
        if (need == null) return;
        Log.i(TalkService.TAG, "no answer to the question");
        String done = nothingDone();
        Runnable no = onNo;
        close();
        if (no != null) no.run();
        s.overlay.say(("No answer. " + done).trim());
    }

    private void cancel() {
        String done = nothingDone();
        Runnable no = onNo;
        close();
        if (no != null) no.run();
        Log.i(TalkService.TAG, "question cancelled");
        s.overlay.say((done.startsWith("Not ") ? done : "Cancelled. " + done).trim());
    }

    // ------------------------------------------------------------------ answers

    private void take(AskCard.Choice c) {
        Need n = need;
        if (n == null) return;
        close();
        guessed = false;
        Log.i(TalkService.TAG, "picked " + Private.of(c.label));
        // After a "no" they may simply have changed their mind: "google", no, "Asha" teaches nothing about "google".
        if (c.person != null) for (String h : n.heard) if (n.not.isEmpty() || h.equals(n.word()) || alike(h, c.person) >= 0.45) Contacts.learn(h, c.person);
        s.keepWindow();
        try { c.go.run(); } catch (RuntimeException e) { s.overlay.say("That didn't work: " + e.getMessage()); }
    }

    private static double alike(String heard, Contacts.Person p) { String h = Names.tidy(heard); return Names.score(h, Names.sound(h), p.entry); }

    /** "No": the next best people, or the name again. */
    private void refused() {
        Need n = need;
        if (n == null) return;
        if (onNo != null) { cancel(); return; }
        List<Contacts.Person> rest = new ArrayList<>();
        if (!choices.isEmpty() && choices.get(0).person != null) {
            Contacts.Person no = choices.get(0).person;
            n.not.add(no);
            for (String h : n.heard) Contacts.unlearn(h, no);
            for (AskCard.Choice c : choices) if (c.person != null && !n.not.contains(c.person) && !rest.contains(c.person)) rest.add(c.person);
        }
        deafToNo = 0;
        if (rest.isEmpty() || !yes) askName(n, ""); else list(n, rest, "Which one?", "Say the number, or the right name");
    }

    /** Someone said another name for the same thing. */
    private void again(String name) {
        Need n = need;
        if (n == null) return;
        n.heard.add(name);
        n.tries++;
        find(n);
    }

    private static final java.util.regex.Pattern CANCEL = java.util.regex.Pattern.compile(
            "^(?:no )?(?:stop|cancel|cancel it|cancel that|never mind|leave it|forget it|don't call|do not call|don't send|do not send|don't|nobody|no one|ruko|rehne do|mat karo)(?: .*)?$");

    /** True when this was an answer (or only chatter while waiting for one). */
    boolean answer(String said) {
        if (need == null) return false;
        if (!open()) { close(); return false; }
        String t = Fuzzy.normalize(said);
        if (CANCEL.matcher(t).matches()) { cancel(); return true; }
        Names.Answer a = Names.answer(said, AskCard.entries(choices));
        if (onNo != null) {                                 // yes or no, nothing else counts
            if (a.no) cancel();
            else if (a.yes || t.matches("send|send it|yes send( it)?")) take(choices.get(0));
            else {
                OneShot o = OneShot.parse(said, s.world());
                if (o != null || s.isSimpleCommand(said)) { Log.i(TalkService.TAG, "a new request instead of an answer"); cancel(); return false; }
                Log.i(TalkService.TAG, "not an answer: '" + Private.of(t) + "'");
            }
            return true;
        }
        if (a.no && !a.name.isEmpty()) {
            if (yes && !choices.isEmpty() && choices.get(0).person != null) {
                need.not.add(choices.get(0).person);
                for (String h : need.heard) Contacts.unlearn(h, choices.get(0).person);
            }
            again(a.name);
            return true;
        }
        if (a.no) {
            if (SystemClock.uptimeMillis() < deafToNo) return true;     // the same "no" that brought us here
            if (yes) refused(); else cancel();
            return true;
        }
        if (a.yes) {
            if (yes) take(choices.get(0)); else s.overlay.say(choices.isEmpty() ? "Say the name" : "Say a number or a name");
            return true;
        }
        if (a.pick >= 0) { take(choices.get(a.pick)); return true; }
        // Another name, or a whole new request, which then replaces the question.
        String name = t.replaceAll("^(?:it's|its|i said|i meant|i mean|the name is|name is|his name is|her name is) ", "");
        OneShot o = OneShot.parse(said, s.world());
        if (o != null && !o.who.isEmpty() && need.verb.equals("call") == (o.kind == OneShot.Kind.CALL) && o.text.isEmpty()) { again(o.who); return true; }
        if (o != null || s.isSimpleCommand(said)) { Log.i(TalkService.TAG, "a new request instead of an answer"); close(); return false; }
        int words = name.split(" ").length;
        if (naming ? words <= 4 || Names.spelled(name) != null : words <= 3 && Contacts.find(name).person != null) {
            Contacts.Found f = Contacts.find(name);
            if (f.options.isEmpty() && need.tries >= 2) { cancel(); s.overlay.say("I couldn't find that name. " + "Check how it's saved in your contacts"); return true; }
            if (f.options.isEmpty() && !naming) return true;
            again(name);
            return true;
        }
        Log.i(TalkService.TAG, "not an answer: '" + Private.of(t) + "'");
        return true;
    }

    /** How long live words have to stay the same before they count as the answer. -1 when nothing is being asked. */
    long settle(String said) {
        if (!open()) return -1;
        String t = Fuzzy.normalize(said);
        if (CANCEL.matcher(t).matches()) return 100;
        Names.Answer a = Names.answer(said, AskCard.entries(choices));
        if (a.yes) return t.matches("call|go|send|ok|okay|please|now|a|ha|ya") ? 600 : 250;
        if (a.no) return a.name.isEmpty() ? 800 : 700;          // "no…": a name may follow
        if (a.pick >= 0) return 500;
        return naming ? 1200 : 900;                             // spelling takes a moment between letters
    }

    // ------------------------------------------------------------------ "no, not him" during a countdown

    /** After a countdown was stopped with "no": asks who was meant instead. False when that isn't what happened. */
    boolean insteadOf(String said) {
        if (last == null || SystemClock.uptimeMillis() - lastAt > 45_000 || open()) return false;
        String t = Fuzzy.normalize(said);
        Names.Answer a = Names.answer(said, Collections.emptyList());
        if (!a.no || CANCEL.matcher(t).matches() || a.name.matches("(stop|cancel|don't|dont|wait|no|not)( .*)?")) return false;
        Need n = last;
        last = null;
        s.clearDraft();
        n.not.add(lastPerson);
        for (String h : n.heard) Contacts.unlearn(h, lastPerson);
        need = n;
        if (!a.name.isEmpty()) { again(a.name); return true; }
        List<Contacts.Person> rest = new ArrayList<>(Contacts.find(n.first()).options);
        rest.removeAll(n.not);
        if (rest.isEmpty()) askName(n, nothingDone() + "."); else list(n, rest, "Who then?", nothingDone() + ". Say the number, or the right name");
        deafToNo = SystemClock.uptimeMillis() + 2500;
        return true;
    }

    /** "+91 98765 43210" */
    static String pretty(String number) {
        String d = number.replaceAll("[^+\\d]", "");
        if (d.matches("\\+91\\d{10}")) return "+91 " + d.substring(3, 8) + " " + d.substring(8);
        if (d.matches("\\d{10}")) return d.substring(0, 5) + " " + d.substring(5);
        return d;
    }
}
