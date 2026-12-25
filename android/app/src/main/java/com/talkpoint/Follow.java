package com.talkpoint;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Remembers for a minute who and what the last request was about, so the next one can be short:
 * "read Gokul's message", then "tell him I'm on my way". "Brightness 60", then "a bit less".
 * It only fills in the missing name and hands back a whole sentence, which then goes through the
 * same rules as if it had been said in full. Plain Java, so it can be tested on a computer.
 */
final class Follow {

    static final long KEEP_MS = 60_000;

    private String person = "", setting = "", list = "", zoom = "", remote = "";
    private long personAt, settingAt, listAt, zoomAt, remoteAt;
    private boolean remoteUp;

    void person(String name, long now) { if (name != null && !name.trim().isEmpty()) { person = name.trim(); personAt = now; } }
    void setting(String name, long now) { setting = name; settingAt = now; }
    void list(String name, long now) { list = name; listAt = now; }
    void clear() { person = setting = list = zoom = remote = ""; }

    String who(long now) { return !person.isEmpty() && now - personAt < KEEP_MS ? person : ""; }

    /** After any request: what it was about. */
    void did(OneShot o, long now) {
        switch (o.kind) {
            case BRIGHTNESS: setting("brightness", now); break;
            case VOLUME: setting(o.who.isEmpty() || o.who.equals("media") ? "volume" : o.who.equals("all") ? "all volumes" : o.who + " volume", now); break;
            case ZOOM: zoom = o.app.equals("out") || o.app.equals("reset") ? "out" : "in"; zoomAt = now; break;                  // [feature: zoom]
            case REMOTE: {                                                                                                     // [feature: tv and fan remote]
                remote = o.app.matches("volup|voldown") ? "volume" : o.app.matches("chup|chdown") ? "channel" : o.app.matches("speed|faster|slower") ? "speed" : "";
                remoteUp = o.app.matches("volup|chup|speed|faster");
                remoteAt = now;
                break;
            }
            case LIST_ADD: case LIST_REMOVE: case LIST_READ: list(o.app, now); break;
            default:
        }
    }

    private static Pattern p(String s) { return Pattern.compile(s, Pattern.CASE_INSENSITIVE); }

    private static final Pattern POLITE = p("^(?:(?:hey |ok |okay )?talkpoint[ ,]+)?(?:(?:please|can you|could you|and|then|now|also|ok|okay|no|actually|sorry|um+|uh+)[ ,]+)*");
    private static final String HIM = "(?:him|her|them)";
    private static final Pattern TELL = p("^(text|message|msg|tell|whatsapp|ping|sms|send) " + HIM + "(?: back)?(?:[ ,]+(.+))?$");
    private static final Pattern SAY_TO = p("^(?:say|send) (.+) to " + HIM + "$");
    private static final Pattern REPLY = p("^(?:reply|answer|text back|write back|message back)(?: back)?(?: to " + HIM + ")?(?: with| saying| that)?[ ,:]+(.+)$");
    private static final Pattern CALL = p("^((?:video |whatsapp |voice )?call|ring|phone|dial) " + HIM + "(?: back| up| now)*( on whatsapp)?$");
    private static final Pattern READ = p("^(?:read|show|open|check)(?: me)? (?:his|her|their) (?:(?:last|latest|new|newest) )?(?:messages?|texts?|reply)$|^what did (?:he|she|they) (?:say|text|send|reply|write)$|^(?:did|has) (?:he|she|they) (?:reply|replied|answer|answered|text|message)(?: back| me)?$");
    private static final Pattern CHAT = p("^(?:open|show|go to) (?:his|her|their) chat$");
    private static final Pattern REMIND = p("^(remind me (?:in .+? |at .+? )?to (?:call|text|message|meet|ask|tell|ring|reply to|email)) " + HIM + "\\b(.*)$");
    private static final Pattern HINDI = p("^(?:usko|use|unko|unhe) (.+)$");

    private static final String LEVEL = "(\\d{1,3} ?%|\\d{1,3}(?: percent| per cent)?|[a-z]+(?: [a-z]+)? percent|half|full|max|maximum|zero|ten|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)";
    private static final Pattern MAKE = p("^(?:make|set|put|turn|change|take|bring) (?:it|that|this)(?: up| down)?(?: to| at| on)? " + LEVEL + "$|^(\\d{1,3} ?%|\\d{1,3} (?:percent|per cent)|[a-z]+(?: [a-z]+)? percent)$");
    private static final Pattern STEP = p("^(?:make it |turn it |a |just a |just )?(?:(?:(?:tiny |little )?(bit|little|lot|touch)|slightly|even|still)(?: (?:more|bit))? )?(higher|lower|more|less|brighter|dimmer|darker|up more|down more|further up|further down|increase it|decrease it|reduce it|raise it|lower it)( more| please)?$");
    private static final Pattern TOO = p("^(?:it's |it is |that's |that is |this is |the screen is |the screen's |screen is |still )*(?:way |much |a bit |a little |still )*too (bright|dark|dim|loud|quiet|soft|low|high|much)(?: now)?$");

    private static final Pattern ADD = p("^add (.+?)(?: too| also| as well)?$");
    private static final Pattern REMOVE = p("^(?:remove|take off|cross off|tick off) (.+?)$");
    private static final Pattern READ_IT = p("^(?:read|show)(?: me)?(?: it| the list| that list)?(?: back)?(?: to me)?$|^what's on it$|^what is on it$");

    /**
     * The whole sentence, or null when this doesn't lean on the last request.
     * chatOpen: a chat is on screen, so "reply…" already has somewhere to go. Only looked at when it matters.
     */
    String full(String raw, long now, java.util.function.BooleanSupplier chatOpen) {
        String s = raw.trim().replace('’', '\'').replaceAll("\\s+", " ").replaceAll("[.!?]+$", "");
        s = POLITE.matcher(s).replaceFirst("").trim();
        if (s.isEmpty()) return null;
        Matcher m;

        // [feature: tv and fan remote] "TV volume up", then "a bit more" or "too loud".
        if (fresh(remote, remoteAt, now) && remoteAt >= settingAt && remoteAt >= zoomAt) { String z = RemoteSay.more(Fuzzy.normalize(s), remote, remoteUp); if (z != null) return z; }
        // [feature: zoom] "more", "too much": what came last counts.
        if (fresh(zoom, zoomAt, now) && zoomAt >= settingAt && zoomAt >= remoteAt) { String z = ZoomSay.more(Fuzzy.normalize(s), zoom); if (z != null) return z; }

        // These name what they're about by themselves.
        if ((m = TOO.matcher(s)).matches()) {
            String w = m.group(1).toLowerCase(Locale.ROOT);
            boolean seen = w.matches("bright|dark|dim"), down = w.matches("bright|loud|high|much");
            String what = seen ? "brightness" : w.matches("loud|quiet|soft") ? (heard(now) ? setting : "volume") : fresh(setting, settingAt, now) ? setting : null;
            return what == null ? null : (down ? "decrease " : "increase ") + what + " by 10%";
        }

        if (fresh(person, personAt, now)) {
            if ((m = TELL.matcher(s)).matches()) {
                String verb = m.group(1).toLowerCase(Locale.ROOT);
                return (verb.equals("send") ? "text" : verb) + " " + person + (m.group(2) == null ? "" : " " + m.group(2));
            }
            if ((m = SAY_TO.matcher(s)).matches()) return "text " + person + " " + m.group(1);
            if ((m = REPLY.matcher(s)).matches() && !chatOpen.getAsBoolean()) return "text " + person + " " + m.group(1);
            if ((m = CALL.matcher(s)).matches()) return m.group(1) + " " + person + (m.group(2) == null ? "" : m.group(2));
            if (READ.matcher(s).matches()) return "read " + person + "'s last message";
            if (CHAT.matcher(s).matches()) return "open " + person + "'s chat";
            if ((m = REMIND.matcher(s)).matches()) return m.group(1) + " " + person + m.group(2);
            if ((m = HINDI.matcher(s)).matches()) return person + " ko " + m.group(1);
        }
        if (fresh(setting, settingAt, now)) {
            if ((m = MAKE.matcher(s)).matches()) {
                String v = (m.group(1) != null ? m.group(1) : m.group(2)).toLowerCase(Locale.ROOT);
                if (v.equals("zero")) v = "0";
                if (v.matches("\\d+") && Integer.parseInt(v) > 100) return null;
                return "set " + setting + " to " + v + (v.matches("\\d+") ? "%" : v.matches("[a-z]+") && !v.matches("half|full|max|maximum") ? " percent" : "");
            }
            if ((m = STEP.matcher(s)).matches()) {
                String w = m.group(2).toLowerCase(Locale.ROOT);
                boolean up = w.matches("higher|more|brighter|up more|further up|increase it|raise it");
                String what = w.matches("brighter|dimmer|darker") ? "brightness" : setting;
                String much = m.group(1) == null ? "10%" : m.group(1).equalsIgnoreCase("lot") ? "25%" : "5%";
                return (up ? "increase " : "decrease ") + what + " by " + much;
            }
        }
        if (fresh(list, listAt, now)) {
            if ((m = ADD.matcher(s)).matches() && !s.toLowerCase(Locale.ROOT).matches(".*\\b(list|note|reminder|event|contact|class)\\b.*")) return "add " + m.group(1) + " to my " + list + " list";
            if ((m = REMOVE.matcher(s)).matches() && !s.toLowerCase(Locale.ROOT).matches(".* (it|that|this|list|word|words|note|line|all)\\b.*")) return "remove " + m.group(1) + " from my " + list + " list";
            if (READ_IT.matcher(s).matches()) return "read my " + list + " list";
        }
        return null;
    }

    private boolean heard(long now) { return fresh(setting, settingAt, now) && !setting.equals("brightness"); }

    private static boolean fresh(String what, long at, long now) { return !what.isEmpty() && now - at < KEEP_MS; }
}
