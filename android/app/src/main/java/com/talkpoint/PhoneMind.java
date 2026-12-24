package com.talkpoint;

import android.content.Context;

import java.io.IOException;

/**
 * The model on this phone, for ultra mode: Talkpoint's own once it has learned to plan, or the
 * bigger one the person chose. It shares the model with the ordinary AI helper, so only one is
 * ever in memory. [feature: ultra mode]
 */
final class PhoneMind implements Mind {

    private final Context c;

    PhoneMind(Context c) { this.c = c.getApplicationContext(); }

    /** Talkpoint's own small AI is there and no other model was chosen. [feature: Needle] */
    static boolean needle(Context c) { return Needle.ready(c) && Models.chosen(c) == null; }

    static boolean ready(Context c) {
        if (needle(c)) return true;
        java.io.File f = TalkService.bestModel(c);
        return f != null && (!Models.own(c, f) || Models.plans(c, f));
    }

    @Override public String name() { if (needle(c)) return "Talkpoint's own AI"; java.io.File f = TalkService.bestModel(c); return f == null ? "this phone" : Models.name(c, f).startsWith("Talkpoint") ? "Talkpoint's own AI" : Models.name(c, f); }

    /** Too slow and too small to look at a whole screen again and again. */
    @Override public boolean sees() { return false; }

    @Override public String ask(String system, String[][] examples, String question, int mostWords) throws IOException {
        if (needle(c)) throw new IOException("That model only plans");
        StringBuilder b = new StringBuilder();
        for (String[] e : examples) b.append(e[0]).append('\n').append(e[1]).append("\n\n");
        return TalkService.writeWithAi(system, b.append(question).toString());
    }

    Script plan(String task) throws IOException {
        if (needle(c)) {
            NeedleCalls.Answer a = TalkService.askSmallAi(task);
            if (!a.problem.isEmpty()) throw new IOException("The AI couldn't answer: " + a.problem);
            Script s = NeedleCalls.script(a.calls);
            String no = s.steps.isEmpty() ? s.no : NeedleCalls.madeUp(a.calls, task) != null ? "I'm not sure what you meant" : s.wrong(task);
            if (no != null) { s.steps.clear(); s.no = no; }
            return s;
        }
        java.io.File f = TalkService.bestModel(c);
        if (f != null && Models.own(c, f)) return Planner.fromModel(TalkService.writeWithAi(null, "Plan: " + task), task);
        return Planner.fromModel(TalkService.writeWithAi(Planner.SYSTEM, Planner.prompt(task)), task);
    }
}
