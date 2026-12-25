package com.talkpoint;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say to select several things at once: "select the latest 5 images", "share the last 3 messages with Dad",
 * "two more", "forward them to Dad". It only works out what was meant.
 *
 * "Select" with anything else stays what it was: tapping something by its name, or words in a text box.
 *
 * [feature: select several] Plain Java, so it can be tested on a computer. OneShot asks it before a sentence can be taken for a
 * message: "send the last 5 messages to Dad" isn't a text that says "the last 5 messages".
 */
final class PickSay {

    private PickSay() {}

    /** More than this at once is a job for a finger. */
    static final int MOST = 50;

    private static Pattern p(String s) { return Pattern.compile(s); }

    // ------------------------------------------------------------------ the words, and what the recognizer makes of them

    private static final String
            SEL = "(?:select(?:s|ed|ing)?|se lect|sellect|silect|celect|elect|collect|pick(?: out)?|choose|mark|tick|highlight)",
            ONES = "one|two|three|four|five|six|seven|eight|nine",
            NUM = "(\\d{1,3}|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|(?:twenty|thirty|forty|fifty)(?: (?:" + ONES + "))?|" + ONES
                    + "|to|too|for|fore|tree|free|fife|sicks|sex|ate|tan|won|a couple of|a couple|couple of|couple|a few|few|half a dozen|a dozen|dozen)",
            LATEST = "latest|lates|letest|lattest|lattice|very last|very latest|last|lost|newest|most recent|recent", FIRST = "very first|first|top|topmost",
            END = "(" + LATEST + "|" + FIRST + ")",
            MESSAGES = "(?:text |chat |whatsapp )?(?:message's|messages?|massage's|massages?|mess ages?|messengers?|msgs?)|texts",
            CHATS = "chats?|conversations?|threads",
            PHOTOS = "photo's|photographs?|photos?|fotos?|picture's|pictures?|pitchers?|pics?|image is|image says|image's|images?|screenshots?|screen shots?|selfies?",
            VIDEOS = "video clips?|video's|videos?|vedios?",
            FILES = "file's|files?|documents?|pdfs?|p d fs?",
            MAILS = "mails?|e ?mails?|e males?",
            ITEMS = "items?|things?",
            NOUN = "(" + MESSAGES + "|" + CHATS + "|" + PHOTOS + "|" + VIDEOS + "|" + FILES + "|" + MAILS + "|" + ITEMS + ")",
            DET = "(?:(?:the|my|our|these|those|this|that|an?|only|just|exactly) )*";

    /** How many of what, at the beginning: "the latest 5 images", "5 of the last messages". 1: which end, 2: how many, 3: which end, 4: of what. */
    private static final Pattern COUNTED = p("^" + DET + "(?:" + END + " )?(?:" + NUM + " )?(?:of " + DET + ")?(?:" + END + " )?(?:(?:whatsapp|gallery|phone) )?" + NOUN + "(?= |$)");
    private static final Pattern EVERY = p("^(?:all|every)(?: of)?(?: the| my| these| those)* " + NOUN + "(?= |$)");
    private static final Pattern SINGLE = p("message|massage|photo|photograph|foto|picture|pic|image|screenshot|selfie|video|file|document|pdf|mail|e ?mail|chat|conversation|item|thing");

    /** What's done with them. Words that are only misheard count together with a number and what it's about, never alone. */
    private static final String[][] DO = {
            {"forward", "forwards?|forwarded|foreword|fore ?ward|for ward|for word|four word|four ward"},
            {"share", "shares?|shared|sharing|chair|shear|sheer|shair|sher|sends?|sent|sand|give|pass"},
            {"copy", "copy|copies|copied|coffee|kopi"},
            {"star", "star|stars|starred|favou?rite"},
            {"delete", "deletes?|deleted|delite|delight|remove|trash|erase"},
            {"save", "saves?|saved|safe|download|downloads"},
    };
    private static final String PLAIN = "(forward|share|send|copy|star|delete|remove|save|download)";
    private static final String ACT;
    static { StringBuilder b = new StringBuilder(); for (String[] d : DO) b.append(b.length() == 0 ? "" : "|").append(d[1]); ACT = "(" + b + ")"; }

    private static final String THEN = "(?: and then| and also| and| then)";
    private static final String THESE = "(?:them|them all|those|these|it|that|this|all|both|all of them|all of these|all of those|both of them|everything|the selection|what's selected|what i selected|what you selected|what is selected|the same"
            + "|(?:the |my |these |those |all |all the )*(?:selected|marked) (?:ones|things|" + MESSAGES + "|" + CHATS + "|" + PHOTOS + "|" + VIDEOS + "|" + FILES + "|" + MAILS + "|" + ITEMS + "))";

    private static final Pattern
            SELECT = p("^(" + SEL + ") (.+)$"),
            HINDI = p("^(.+) select (?:karo|kar do|kijiye|karna)$"),
            ACTION = p("^" + ACT + " (.+)$"),
            GIVE = p("^(?:sends?|sent|forwards?|share|give) (.+?) ((?:the|my|our) (?:" + END + "|" + NUM + ") .+)$"),
            TASK = p("^(?:" + SEL + "|find|get|fetch|grab|see|look for|open|hold|take) (.+?)" + THEN + "+ " + ACT + "(?: (?:" + THESE + "|the (?:" + MESSAGES + "|" + PHOTOS + "|" + VIDEOS + "|" + FILES + ")))?(?: (.+))?$"),
            THEM = p("^(?:(?:and|also|then|now) )*" + PLAIN + "(?: " + THESE + ")?(?: ((?:to|with|on|in|via) .+))?$"),
            THEM_ALL = p("^(?:(?:and|also|then|now) )*" + PLAIN + " (?:the|all|all the) " + NOUN + "(?: ((?:to|with|on|in|via) .+))?$"),
            MORE = p("^(?:(?:and|also|then|now|okay) )*(?:(" + SEL + "|add|take) )?(?:(?:the )?(?:next|following)(?: " + NUM + ")?|" + NUM + " more|another(?: " + NUM + ")?)(?: (?:ones?|" + NOUN + "))?(?: too| also| as well)*$"),
            LESS = p("^(?:unselect|deselect|un select|de select|leave out)(?: the| that)?(?: (?:last|latest|previous))?(?: " + NUM + ")?(?: (?:ones?|of them|" + NOUN + "))?$"),
            CLEAR = p("^(?:unselect|deselect|un select|de select|unselected|clear|cancel|end|remove|drop|forget|close)(?: the| my| this| that)? (?:selection|selecting)$"
                    + "|^(?:unselect|deselect|un select|de select|clear|cancel)(?: the| my| these| those)? selected(?: ones| messages| photos| pictures| images| files| items| things)?$"
                    + "|^(?:unselect|deselect|un select|de select|unselected)(?: (?:all|everything|them|them all|all of them|that|it|those|these|all the \\w+|the \\w+s))?$|^select (?:none|nothing)$"),
            HEARD_CLEAR = p("^(?:and select|on select|an select|uncollect|i'm select|unselective|and selected|dis ?select)$");

    // ------------------------------------------------------------------ where they are, and who gets them

    private static final Pattern
            HERE = p("(?:right )?here|(?:on|from|in|of) (?:the |this |my )?(?:screen|page|display)|(?:in|from|of) (?:this|the|here)(?: whatsapp)? ?(?:chat|group|conversation|album|folder|list)?|in here|from here"),
            GALLERY = p("(?:in|from|on|of) (?:the |my )?(?:gallery|photo gallery|photos|photos app|google photos|camera roll|phone|mobile|device|camera)"),
            WHATSAPP = p(" ?(?:on|in|via|over|through|using|by) (?:my )?whats ?app$"),
            NOT_CHATS = p(".*\\b(?:lists?|notes?|cart|basket|bag|calendar|playlist|table|dataset|data|text|book|slides?|chapter|paragraph|sentence|word|words|document|website|web|internet|google|youtube|drive|minutes?|hours?|days?|weeks?|months?|years?|class|exam|story|status)$"),
            /** No number and no end: those that are on the page right now. "Select videos" alone may be the button of that name, which goes first. */
            THESE_HERE = p("^(?:only |just )?(?:(?:the|these|those|this|my|all these|all those) )*(?:only |visible )?(?:" + PHOTOS + "|" + VIDEOS + ")(?: (?:only|too|as well|also|instead|alone))*(?: (?:right )?here| (?:on|from) (?:the |this |my )?(?:screen|page|display))?$"),
            NOBODY = p("(?:me|myself|us|you|it|this|that|everyone|everybody|someone|somebody|anyone|people|notes?|my notes|notes app|status|my status|story|my story|drive|google drive|bin|the bin|trash|clipboard|gallery|the gallery|my gallery|computer|laptop|my laptop)");
    /** After "and" somebody's name can come, or the next request. */
    private static final Pattern REQUEST = p(".*\\b(?:and|then) (?:open|go|turn|switch|call|text|message|tell|play|set|take|lock|close|search|find|read|send|share|forward|remind|navigate|scroll|tap|click|mute|pause|start|stop|show|type|write|copy|delete|save|star|select|volume|brightness|torch|then|ask|say)\\b.*");

    /** "to dad", "from unofficial with dad", "with dad on whatsapp". False when it's something else, so that the sentence isn't about this at all. */
    private static boolean tail(String rest, String verb, OneShot o) {
        String r = WHATSAPP.matcher(" " + rest.trim()).replaceFirst("").trim().replaceFirst("^(?:on|in|via|over|through) whats ?app (?=\\S)", "");
        r = r.replaceAll("(?: please| now| for me| too| also)+$", "").trim();
        boolean send = verb.equals("forward") || verb.equals("share"), pictures = o.text.equals("photos") || o.text.equals("videos");
        if (r.isEmpty()) return true;
        Matcher m;
        String from = null, who = null;
        if (HERE.matcher(r).matches()) return true;
        if (GALLERY.matcher(r).matches()) { if (!pictures) return r.matches(".*(?:phone|mobile|device)"); o.from = "gallery"; return true; }
        if (send && (m = p("^((?:from|in|of|inside|on) .+) (?:to|with|two) (.+)$").matcher(r)).matches()) { from = m.group(1); who = m.group(2); }
        else if (send && (m = p("^(?:to|with|two) (.+?) ((?:from|in) .+)$").matcher(r)).matches()) { who = m.group(1); from = m.group(2); }
        else if (send && (m = p("^(?:to|with|two) (.+)$").matcher(r)).matches()) who = m.group(1);
        else from = r;
        if (from != null && !HERE.matcher(from).matches()) {
            if (GALLERY.matcher(from).matches()) { if (!pictures) return false; o.from = "gallery"; }
            else {
                m = p("^(?:from|in|inside|sent by|sent in" + (pictures ? "" : "|of|by" + (send ? "" : "|with")) + ") (.+)$").matcher(from);
                if (!m.matches()) return false;
                String chat = name(m.group(1));
                if (chat.isEmpty() || chat.matches(".* (?:to|with|and|from|in|of|the|on)") || NOT_CHATS.matcher(chat).matches() || NOBODY.matcher(chat).matches() || REQUEST.matcher(chat).matches() || chat.split(" ").length > 6) return false;
                o.from = chat;
            }
        }
        if (who == null) return true;
        o.who = name(who);
        return !o.who.isEmpty() && !NOBODY.matcher(o.who).matches() && !REQUEST.matcher(o.who).matches() && o.who.split(" ").length <= 7;
    }

    /** "my friend gokul" is gokul, "dad's chat" is dad. That it's a group stays, because then nobody of that name is meant. */
    private static String name(String said) {
        return said.trim().replaceFirst("^(?:(?:the|my|our) )+(?=\\S)", "").replaceFirst("^(?:good |best |close )?(?:friend|buddy|classmate|teammate|roommate|cousin|contact)(?: named| called)? (?=\\S)", "")
                .replaceFirst("(?:'s)? (?:whatsapp )?(?:chat|conversation|dm|inbox)$", "").replaceFirst(" group chat$", " group").replaceFirst("(?<=\\w)'s$", "").trim();
    }

    // ------------------------------------------------------------------ understanding

    private static final Set<String> BEGINS = new HashSet<>(Arrays.asList("find", "get", "fetch", "grab", "see", "look", "open", "hold", "take", "and", "also", "then", "now", "okay", "the", "next", "another", "add", "leave", "un", "de", "clear", "cancel", "end", "drop",
            "forget", "close", "on", "an", "i'm"));
    private static final Pattern VERB = p("^(?:" + SEL + "|" + ACT + "|unselect\\w*|deselect|uncollect|disselect|dis)\\b.*");

    /** t: small letters, without polite words. Null when it's about something else. */
    static OneShot parse(String s, String t, OneShot.World w) {
        // Asked for every sentence, a few times over while it's being said, so what surely isn't one is out at once.
        int sp = t.indexOf(' ');
        if (!BEGINS.contains(sp < 0 ? t : t.substring(0, sp)) && !VERB.matcher(t).matches() && !t.endsWith(" more") && !t.contains(" more ") && !t.contains(" select k")) return null;
        t = t.replaceAll("(?: please| now| for me)+$", "");
        Matcher m;
        OneShot o;

        if (CLEAR.matcher(t).matches() || HEARD_CLEAR.matcher(t).matches() && w.picked()) return made("clear", "them");
        if ((m = LESS.matcher(t)).matches() && (!t.startsWith("leave ") || w.picked())) { int n = number(m.group(1)); if (n > 0) { o = made("less", "them"); o.n = n; return o; } }
        if ((m = MORE.matcher(t)).matches()) {
            String n = m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4), noun = m.group(5);
            boolean next = t.contains("next ") || t.contains("following "), on = w.picked();
            // Said by itself it only means something while things are selected. "Select the next 3 messages" is clear without that.
            if (on || m.group(1) != null && (noun != null || t.contains(" more")) && !t.matches("(?:mark|take|add) .*")) {
                o = made(!on && next ? "select" : "more", noun == null ? "them" : what(noun));
                o.n = number(n);
                o.on = true;
                return o.n < 1 ? null : o;
            }
        }
        if ((m = THEM.matcher(t)).matches() || (m = THEM_ALL.matcher(t)).matches()) {
            // Only when something is selected right now. Otherwise "delete it" is about a text box, and "share" a button.
            String rest = m.group(m.groupCount()) == null ? "" : m.group(m.groupCount()), verb = act(m.group(1));
            if (t.matches("(?:(?:and|also|then|now) )*send")) return null;                      // that's a button, and it sends
            o = made(verb, "them");
            if (tail(rest, verb, o) && o.from.isEmpty() && w.picked()) return o;
        }

        if ((m = SELECT.matcher(t)).matches() || (m = HINDI.matcher(t)).matches()) {
            String which = m.group(m.groupCount());
            if (THESE_HERE.matcher(which).matches() && !SINGLE.matcher(which.replaceFirst("^(?:the|this|my) ", "")).matches()) {
                o = made("select", which.matches(".*\\b(?:" + VIDEOS + ")\\b.*") ? "videos" : "photos");
                o.n = 0;
                o.end = "here";
                return o;
            }
            o = counted(m.group(m.groupCount()), "select", true);
            if (o != null && !(o.text.equals("items") && !m.group(1).startsWith("select"))) return o;       // "pick two things" is said in any lesson
        }
        if ((m = TASK.matcher(t)).matches()) {
            String verb = act(m.group(m.groupCount() - 1)), rest = m.group(m.groupCount());
            o = counted(m.group(1), verb, false);
            if (o != null && !(t.startsWith("take ") && o.end.isEmpty())) {                // "take 5 photos and send them to dad" needs the camera
                String from = o.from;
                if (rest == null) return o;
                o.from = "";
                if (tail(rest, verb, o)) { if (o.from.isEmpty()) o.from = from; return o; }
            }
        }
        if ((m = ACTION.matcher(t)).matches()) {
            o = counted(m.group(2), act(m.group(1)), false);
            if (o != null && o.on && !o.text.equals("items") && !(t.matches("(?:give|pass) .*") && o.end.isEmpty())) return o;
        }
        if ((m = GIVE.matcher(t)).matches() && w.person(m.group(1)) >= Names.SURE) {
            o = counted(m.group(2), t.startsWith("forward") ? "forward" : "share", false);
            if (o != null && o.on && o.who.isEmpty()) { o.who = name(m.group(1)); return o; }
        }
        return null;
    }

    /** "the latest 5 images in unofficial". on: a number or an end was said, so it can't be the name of a button. */
    private static OneShot counted(String rest, String verb, boolean select) {
        Matcher m = COUNTED.matcher(rest);
        if (!m.find()) {
            if (!select || !(m = EVERY.matcher(rest)).find()) return null;
            OneShot o = made(verb, what(m.group(1)));
            o.n = 0;
            o.on = true;
            return tail(rest.substring(m.end()), verb, o) ? o : null;
        }
        String end = m.group(1) != null ? m.group(1) : m.group(3), noun = m.group(4), num = m.group(2);
        OneShot o = made(verb, what(noun));
        o.n = num == null ? 1 : number(num);
        o.end = end == null ? "" : end.matches(FIRST) ? "first" : "latest";
        o.on = num != null || end != null;
        if (o.n < 1 || !o.on && !(select && SINGLE.matcher(noun).matches() && o.text.matches("photos|videos|messages"))) return null;      // "select photos" may well be the button called Photos
        if (o.end.equals("first") && num == null && !o.text.matches("photos|messages")) return null;       // "select the first video" taps it
        if (verb.equals("save") && !o.text.matches("photos|videos|files|items")) return null;           // a message is saved as a note
        if (end == null && num != null && num.equals("one") && !select) return null;
        return tail(rest.substring(m.end()), verb, o) ? o : null;
    }

    private static OneShot made(String verb, String what) { OneShot o = new OneShot(OneShot.Kind.PICK); o.app = verb; o.text = what; return o; }

    private static String act(String said) { for (String[] d : DO) if (said.matches(d[1])) return d[0]; return "share"; }

    private static String what(String noun) {
        return noun.matches(MESSAGES) ? "messages" : noun.matches(CHATS) ? "chats" : noun.matches(PHOTOS) ? "photos" : noun.matches(VIDEOS) ? "videos" : noun.matches(FILES) ? "files" : noun.matches(MAILS) ? "mails" : "items";
    }

    static int number(String s) {
        if (s == null) return 1;
        switch (s) {
            case "a couple of": case "a couple": case "couple of": case "couple": return 2;
            case "a few": case "few": return 3;
            case "half a dozen": return 6;
            case "a dozen": case "dozen": return 12;
            case "fife": return 5;
            case "sex": case "sicks": return 6;
            case "tan": return 10;
            default: return Fuzzy.number(s);
        }
    }

    // ------------------------------------------------------------------ listening

    private static final String ALL_NOUNS = "(?:" + MESSAGES + "|" + CHATS + "|" + PHOTOS + "|" + VIDEOS + "|" + FILES + "|" + MAILS + ")";
    private static final Pattern BEGUN = p("^" + SEL + "$|^(?:" + SEL + "|" + PLAIN + ")(?: (?:the|my|these|those|of|" + END + "|" + NUM + "|next))+$|^(?:" + SEL + "|" + ACT + ")\\b.* (?:" + ALL_NOUNS + "|them|these|those) (?:.* )?(?:to|with|from|in|of|and|then|on)(?: the| my)?$|^" + PLAIN + " (?:to|with)(?: my)?$");

    /** The sentence may go on: "select the latest 5…", "share the last 3 messages with…". */
    static boolean unfinished(String t) { return BEGUN.matcher(t).matches() && !t.matches("(?:pick|mark|choose|tick|highlight|elect|collect|save|copy|delete|star) (?:the|my|these|those)|(?:pick|mark|choose|tick|elect|collect)|.* (?:next|last|latest|first|top) one"); }

    /** How long to wait after the last word: "…and forward them to Dad" may follow. */
    static long settle(OneShot o, OneShot.World w) {
        String name = !o.who.isEmpty() ? o.who : o.from.equals("gallery") ? "" : o.from;
        if (!name.isEmpty()) return w.person(name) >= 0.9 ? 700 : 1200;
        return o.app.matches("clear|less|more|copy|star|save") ? 700 : o.text.equals("them") ? 900 : 1000;
    }

    // ------------------------------------------------------------------ saying it

    /** "5 messages", "1 photo". */
    static String count(int n, String what) {
        String w = what.equals("them") || what.isEmpty() ? "items" : what;
        return n + " " + (n == 1 ? w.substring(0, w.length() - 1) : w);
    }

    /** For the screen where sentences are tried out. */
    static String plain(OneShot o) {
        String which = o.text.equals("them") ? "what's selected" : o.end.equals("here") ? "the " + o.text + " on this page" : o.n == 0 ? "all the " + o.text : (o.end.isEmpty() ? "" : "the " + o.end + " ") + count(o.n, o.text);
        if (!o.from.isEmpty()) which += o.from.equals("gallery") ? " in the gallery" : " in " + o.from;
        switch (o.app) {
            case "select": return "Select " + which;
            case "more": return "Select " + o.n + " more";
            case "less": return "Unselect the last " + (o.n == 1 ? "one" : o.n);
            case "clear": return "Unselect everything";
            case "forward": case "share": return (o.app.equals("forward") ? "Forward " : "Share ") + which + (o.who.isEmpty() ? ", and ask who gets them" : " with " + o.who + ", after asking");
            case "delete": return "Delete " + which + ", after asking";
            default: return Character.toUpperCase(o.app.charAt(0)) + o.app.substring(1) + " " + which;
        }
    }
}
