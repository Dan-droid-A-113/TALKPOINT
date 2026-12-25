package com.talkpoint;

import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * While everything that's said is typed: is this more text, or meant for Talkpoint? Only short requests that hardly anyone would
 * dictate on their own count as one. Plain Java, so it can be tested on a computer. [feature: keep typing]
 */
final class Dictation {

    private Dictation() {}

    enum Does { TYPE, END, COMMAND, ENTER }

    static final long IDLE_MS = 45_000;                  // so long nothing was said: typing ends by itself
    static final int LESSONS = 5;                        // so many clicks teach it somebody's own

    private static final Pattern END = Pattern.compile("^(?:(?:ok|okay|now|please) )?(?:stop|stop it|stop now|bas|bas karo|(?:stop|end|finish|quit|exit) (?:typing|the typing|dictation|the dictation|dictating|writing)"
            + "|(?:turn |switch )off (?:the )?(?:typing|dictation)(?: mode)?|(?:i'm |i am )?(?:done|finished) (?:typing|writing|dictating)|typing (?:off|done|over)|(?:(?:go )?back to )?(?:commands|command mode)(?: again)?)$");
    private static final Pattern ENTER = Pattern.compile("^(?:(?:press|hit|tap) )?(?:the )?(?:search|enter|return)(?: key| button| it| now| for it)?$");
    private static final Pattern COMMAND = Pattern.compile("^(?:please )?(?:"
            + "send(?: (?:it|this|that|now|the message|message|it now|the mail|the email))?|(?:tap|press|hit|click) (?:the )?send(?: button)?"
            + "|go (?:back|home)|(?:show |open )?recent apps|switch apps|(?:lock|turn off) (?:the |my )?(?:phone|screen)|(?:take (?:a )?)?screenshot|take screenshot"
            + "|(?:show|hide) (?:the )?(?:numbers|labels|grid|cursor)|volume (?:up|down)|(?:answer|pick up|end|reject|cut|decline) (?:the |this )?call|hang up"
            + "|go to sleep|stop listening|(?:scroll|swipe|page) (?:up|down|left|right)(?: a bit| a little| a lot| more)?|scroll (?:to|all the way to) (?:the )?(?:top|bottom|end))(?: please| now)?$");
    private static final Pattern OPEN = Pattern.compile("^(?:open|launch) (?:the )?(.+?)(?: app)?$"), TAP = Pattern.compile("^tap (?:on )?(?:the )?(.+?)(?: button)?$");

    /** t: what was said, normalized. app: whether exactly that app is on the phone. shown: whether exactly that is to be tapped on the screen. */
    static Does what(String t, Predicate<String> app, Predicate<String> shown) {
        if (END.matcher(t).matches()) return Does.END;
        if (ENTER.matcher(t).matches()) return Does.ENTER;
        if (COMMAND.matcher(t).matches()) return Does.COMMAND;
        Matcher m = OPEN.matcher(t);
        if (m.matches() && m.group(1).split(" ").length <= 3 && app.test(m.group(1))) return Does.COMMAND;
        m = TAP.matcher(t);
        if (m.matches() && m.group(1).split(" ").length <= 5 && shown.test(m.group(1))) return Does.COMMAND;
        return Does.TYPE;
    }

    private static final Pattern AGAIN = Pattern.compile("(?i)^(?:and |now )?type (?!(?:of|in|with|up|out|[a-e]|one|two|three|error|is|was|and|the following)\\b|\\d)(?=\\S)");

    /** "Type see you tomorrow" once more, although everything is typed already: without the first word. */
    static String plain(String said) { return AGAIN.matcher(said.trim()).replaceFirst(""); }

    private static final Pattern CLICK = Pattern.compile("(?i)^[ ,.]*(?:t(?:sk|ch|ut|ck|k|t|ick|ic|ock|ok|uk|uck|ak|ack|ek)?|ch(?:k|a)?|k|kt|cl(?:ick|ack|uck|ik)|d(?:uck|ock)|p(?:op)?)(?:[ ,.]+(?:tsk|tch|tut|tick|click))*[.,!?]*$");

    /** What the recognizer makes of the click itself isn't text. atKnock: the words there were when the click began. */
    static String withoutClick(String now, String atKnock) {
        String a = now == null ? "" : now.trim(), b = atKnock == null ? "" : atKnock.trim();
        return a.length() > b.length() && a.regionMatches(true, 0, b, 0, b.length()) && CLICK.matcher(a.substring(b.length())).matches() ? b : a;
    }
}
