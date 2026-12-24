package com.talkpoint;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say to record something and to have it done again: "record action", "stop recording and call it the usual",
 * "commit the usual". It only works out what was meant.
 *
 * [feature: record action] Plain Java, so it can be tested on a computer. OneShot asks it first.
 */
final class RecordSay {

    private static Pattern p(String s) { return Pattern.compile(s); }

    /** The words the recognizer makes of "action": auction, section… Only next to "record". */
    private static final String ACTION = "(?:actions?|auctions?|actually|axion|act)";
    /** It only begins when it's called by its name, "record action" or "record mode". "Start recording" and "record this" are said in any lecture, so they don't count. */
    private static final Pattern START = p("(?:please )?(?:(?:can|could|will) you )?(?:(?:start|begin|turn on|switch on|open|go to|enter|do|new|call) )?(?:to )?(?:the |a |an |my )?(?:"
            + "(?:re ?cord(?:ing|ed|er|s)?|recorded) (?:(?:an?|my|the|these|new|some) )*" + ACTION + "(?: mode| recording)?"
            + "|" + ACTION + " record(?:ing|er)?(?: mode)?|record(?:ing|er)? mode"
            + ")(?: mode)?(?: on)?(?: now| please)?");
    private static final Pattern NAMED = p("(.+?),? (?:and )?(?:called|named|name it|call it|with the name|under the name|as|for) (.+)");
    private static final Pattern AGAIN = p("re ?record (?:the )?(.+?)(?: again| once more)?|record (?:the )?(.+?) (?:again|once more|new)");

    private static final String REC = "(?:the |my |this |that |with |of )*(?:(?:action )?record(?:ing|ed|er|s)?(?: " + ACTION + ")?|" + ACTION + "(?: record(?:ing)?)?)(?: mode)?";
    private static final Pattern STOP = p("(?:okay |ok |please |now |and )*(?:(?:stop|end|finish|finished|done|complete|save|close|quit|exit|turn off|switch off|i'm done|i am done) " + REC + "|" + REC + "(?: is)? (?:done|finished|over|complete|off|stop)"
            + "|stop(?: it| now| here)?|done|finish(?: it| here)?|finished|i'm done|i am done|i'm finished|that's it|that is it|that's all|that is all|that will be all|end(?: it)?|save it|save this|save that)(?: now| please| here)*");
    private static final Pattern STOP_NAMED = p("(?:(.+?),? (?:and |then |and then )?)?(?:(?:save|call|name|keep|store|remember) (?:it|this|that|(?:the|this|that) (?:recording|action))(?: as| to| with the name| under the name| by the name)?|save as) (.+)");
    private static final Pattern DROP = p("(?:cancel|discard|delete|throw away|forget|drop|scrap|trash|don't save|do not save|don't keep)(?: the| this| my| that)?(?: recording| record| action| it| this| everything)?|throw (?:it|the recording) away|stop (?:and|but) (?:don't|do not) save(?: it)?|no recording");
    private static final Pattern PAUSE = p("(?:pause|hold)(?: the| my| this)? (?:recording|action)|pause"), RESUME = p("(?:resume|continue|go on with|unpause)(?: the| my| this| with the)?(?: recording| action)?|go on");
    private static final Pattern STEP = p("(?:undo|remove|delete|forget|drop|scratch|take back|erase|skip)(?: the| that| my)?(?: last| latest| previous)?(?: step| action| tap| click| one)|undo|undo that|scratch that|not that|not that one|that was wrong|wrong one");

    /** How "commit" comes out: comment, comet, come it. These have no other meaning when a recording's name follows. */
    private static final String COMMIT = "(?:commit(?:s|ted|ment)?|comit|comet|commet|comment|comments|commented|kommit|come it|come at|come eat|common it|call mitt|committee)";
    private static final Pattern DO = p("(?:please )?(?:" + COMMIT + "|do|run|repeat|perform|replay|execute|order)(?: to| on)?(?: the| my)?(?: (?:recording|recorded action|action|macro)(?: called| named)?)? (.+)");
    private static final Pattern COMMITS = p("(?:please )?(commit|comit|kommit) (?:to )?(.+)|(?:please )?" + COMMIT + " (?:to |on )?.+");
    private static final Pattern TAIL = p("(?: again| once more| now| for me| please| recording| action)+$");

    private static final Pattern LIST = p("(?:(?:show|list|open|see|view|what are|which are|tell)(?: me)? )?(?:all )?(?:of )?(?:the |my )*(?:recordings|recorded actions|saved actions|saved recordings|actions i(?: have)? recorded|action list|recording list|record list|macros)(?: list)?(?: please)?"
            + "|what (?:have i|did i) recorded?|what can (?:you|i) commit|which recordings do (?:i|you) have");
    private static final Pattern FORGET = p("(?:delete|remove|forget|erase|clear)(?: the| my)? (?:recording|recorded action|record|action|macro)(?: called| named| of| for)? (.+)|(?:delete|remove|forget|erase)(?: the| my)? (.+?) (?:recording|recorded action|action|macro)");
    private static final Pattern RENAME = p("(?:rename|change the name of)(?: the| my)?(?: recording| recorded action| action| macro)?(?: called| named)? (.+?) (?:to|as|into) (.+)");

    /** "Close WhatsApp". Only when there's an app of that name, or it's about the one in front. */
    private static final Pattern CLOSE = p("(?:please )?(?:close|exit|quit|shut|leave)(?: down)? (?:(?:this|the|that) (?:app|application)|(?:the )?(.+?)(?: app)?)(?: now| please)?");

    private RecordSay() {}

    /** s: the words as they were said, without "please". t: the same in small letters. Null when it's about something else. */
    static OneShot parse(String s, String t, OneShot.World w) {
        Matcher m;
        if (w.recording()) {                                             // everything that ends it, or takes something back
            if (DROP.matcher(t).matches()) return made(OneShot.Kind.RECORD_STOP, "", "drop");
            if (STEP.matcher(t).matches()) return made(OneShot.Kind.RECORD_STOP, "", "step");
            if (STOP.matcher(t).matches()) return made(OneShot.Kind.RECORD_STOP, "", "");
            if ((m = STOP_NAMED.matcher(t)).matches() && (m.group(1) == null || STOP.matcher(m.group(1)).matches() || m.group(1).matches(".*\\brecord(?:ing)?"))) return made(OneShot.Kind.RECORD_STOP, name(m.group(2)), "");
            if (PAUSE.matcher(t).matches()) return made(OneShot.Kind.RECORD_STOP, "", "pause");
            if (RESUME.matcher(t).matches()) return made(OneShot.Kind.RECORD_STOP, "", "resume");
        }
        if (LIST.matcher(t).matches()) return new OneShot(OneShot.Kind.RECORDINGS);
        if ((m = CLOSE.matcher(t)).matches()) {
            String app = m.group(1) == null ? "this" : w.app(m.group(1));
            if (app != null) return made(OneShot.Kind.CLOSE_APP, "", app);
        }
        if ((m = RENAME.matcher(t)).matches()) {
            String r = w.recorded(m.group(1), false);
            if (r != null) { OneShot o = made(OneShot.Kind.RECORD_NAME, name(m.group(2)), ""); o.who = r; return o; }
        }
        if ((m = FORGET.matcher(t)).matches()) {
            String said = m.group(1) != null ? m.group(1) : m.group(2), r = w.recorded(said, false);
            if (r != null || m.group(1) != null && t.matches(".*\\b(?:recording|recorded action)\\b.*")) return made(OneShot.Kind.RECORD_FORGET, r == null ? said : r, "");
        }
        if (START.matcher(t).matches()) return made(OneShot.Kind.RECORD, "", "");
        if ((m = NAMED.matcher(t)).matches() && START.matcher(m.group(1)).matches()) return made(OneShot.Kind.RECORD, name(m.group(2)), "");
        if ((m = AGAIN.matcher(t)).matches()) { String r = w.recorded(m.group(1) != null ? m.group(1) : m.group(2), true); if (r != null) return made(OneShot.Kind.RECORD, r, ""); }
        // "Commit the usual". Other verbs need the very name, because "order the usual suspects" is something else.
        if ((m = DO.matcher(t)).matches()) {
            boolean commit = COMMITS.matcher(t).matches();
            String said = m.group(1), r = w.recorded(said, !commit);
            if (r == null) r = w.recorded(TAIL.matcher(said).replaceFirst(""), !commit);
            if (r == null) r = w.recorded(t.replaceFirst("^(?:please )?\\S+ ", ""), !commit);
            if (r != null) return made(OneShot.Kind.REPLAY, r, "");
            Matcher c = COMMITS.matcher(t);
            if (c.matches() && c.group(1) != null && w.recorded(null, true) != null) { OneShot o = made(OneShot.Kind.REPLAY, c.group(2), "none"); return o; }
        }
        return null;
    }

    /** Only the name, with nothing in front: asked last, when it isn't anything else. "The usual" is easily said to somebody else, so it takes "Talkpoint" before it. */
    static OneShot named(String t, OneShot.World w) {
        if (!w.called() || w.command(t)) return null;
        String r = w.recorded(t, true);
        return r == null ? null : made(OneShot.Kind.REPLAY, r, "");
    }

    private static OneShot made(OneShot.Kind k, String text, String app) { OneShot o = new OneShot(k); o.text = text; o.app = app; return o; }

    /** "it the usual please" as "the usual". Empty when it's no name at all. */
    static String name(String said) {
        String n = Fuzzy.normalize(said).isEmpty() ? said.trim() : Fuzzy.normalize(said);
        n = n.replaceFirst("^(?:(?:um|uh|okay|ok|please|just|so|hmm|well|let's|lets|you can|i want to|i'll|i would|i'd like to) )+", "")
                .replaceFirst("^(?:(?:save|call|name|keep|store)(?: it| this| that)?(?: as)?|(?:the |its |it's |it is |the name is |its name is |name is |the name should be |it should be |should be )?(?:called|named)|the name is|name is|its name is|it's|it is|as) (?=.)", "")
                .replaceFirst(" (?:please|okay|ok|thanks|thank you)$", "").trim();
        String[] w = n.split(" ");
        return w.length > 6 ? String.join(" ", java.util.Arrays.copyOf(w, 6)) : n;
    }

    /** Nothing that could be a name: they only want to be left alone, or aren't talking to Talkpoint. */
    static boolean noName(String said) {
        String t = Fuzzy.normalize(said);
        return t.matches("(?:no|nope|nothing|no name|never mind|skip|skip it|i don't know|don't know|whatever|anything|stop|stop it|cancel|leave it|doesn't matter|you choose|yes|yeah|okay|ok|hello|hey|what|sorry|um|uh|hmm)(?: (?:it|that|this|please|now|thanks|then))?");
    }

    /** The sentence may go on: "stop recording and call it…". */
    static boolean unfinished(String t) { return t.matches(".*\\brecord(?:ing)?\\b.* (?:and|then|and then|and (?:save|call|name)|(?:save|call|name)(?: it| this)?(?: as)?|called|named|as)|(?:save|call|name)(?: it| this)?(?: as)?|commit(?: the| my)?|rename .*|delete (?:the |my )?recording"); }
}
