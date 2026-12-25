package com.talkpoint;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say to have the screen looked at: "look at the screen", "scan screen", "what's on my screen", and the same with something
 * after it: "scan the screen and select the latest 5 images". It only works out what was meant.
 *
 * "Look up …" stays a search, "read the screen" still reads it out loud, and "look at the board" is talk.
 *
 * [feature: look at the screen] Plain Java, so it can be tested on a computer. OneShot asks it.
 */
final class LookSay {

    private static Pattern p(String s) { return Pattern.compile(s); }

    private static final String MY = "(?:(?:the|my|this|that|your|our|a) )?(?:(?:phone|mobile|phone's|mobile's|whole|entire|full|complete|current|app's|app|live) )*";
    /** How "screen" comes out of the recognizer: green, scream, scene. Only next to a word that asks for a look. */
    private static final String SCREEN = MY + "(?:screens?|display)", HEARD = MY + "(?:screens?|display|greens?|screams?|scene|seen|skreen|scrin|skin|cream|stream|screened)";
    /** "Scan" in the same way. "Can the screen" and "skin the screen" have no other meaning when nothing comes after them. */
    private static final String SCAN = "(?:re ?|double )?(?:scan|scans|scanned|scanning|scann)", SCAN_HEARD = "(?:can|scam|skin|skim|span|stan|scant|skan|scallan|sken)";
    private static final String LOOK = "(?:(?:take|have|get|do) (?:a |an |another |one )?(?:(?:quick|good|close|closer|new|fresh|careful) )*look|(?:just )?(?:look|looking|glance|peek))(?: again| closely| carefully| properly)?";
    private static final String VERB = "(?:check(?: out)?|analy[sz]e|analy[sz]ing|analysis of|understand|recogni[sz]e|examine|inspect|describe|explain|interpret|summari[sz]e|identify)";
    private static final String OCR = "(?:ocr|o c r|o cr|oc r|text recognition|text reader)";
    private static final String AFTER = "(?: (?:again|now|right now|please|for me|once|once more|one more time|carefully|closely|properly|quickly|here|first|to me))*";
    private static final String THERE = "(?: (?:there|there is|written|displayed|shown|showing|visible|going on|happening|open|all|exactly|this|that|it|the thing|everything|currently|right now))*";
    private static final String PAGE = "(?:this|that|the current|my) (?:page|app|application|website|web page|site)";

    /** The whole request, with nothing after it. */
    private static final Pattern HEAD = p("(?:"
            + SCAN + " " + HEARD + "|" + SCAN_HEARD + " " + SCREEN + "|" + SCAN + " (?:it )?again|re ?scan(?: it)?|(?:do |start |run |make )?(?:a |the )?(?:screen (?:scan|scanning|analysis|reading|check)|scan of " + SCREEN + ")"
            + "|" + LOOK + " (?:at|on|into|in|over|around|through|to) " + SCREEN + "|(?:look|looking) (?:at|on) (?:the |my |this )(?:green|scream|screams|scene|seen)|(?:looked|looks|luck|lock|locked|book|cook|loot) at " + SCREEN + "|look " + SCREEN
            + "|" + VERB + "(?:(?: and| then|,)? (?:" + VERB + "|read|scan|look at))* " + SCREEN + "|read (?:and|then) " + VERB + " " + SCREEN
            + "|(?:(?:run|use|do|start|try|turn on) )?(?:an |the |your )?" + OCR + "(?: (?:on|for|at|of) " + SCREEN + "| " + SCREEN + "| here)|(?:run|use|do) (?:an |the |your )?" + OCR
            + "|(?:(?:" + VERB + "|read|tell me|show me|see|find out|look at|look|identify|say|know|give me)(?: to me| me| out)? )?(?:everything|all(?: the things| things)?|(?:the |all the )?(?:things|text|words|contents?|stuff)|what(?:'s|s| is| are| all is)?)" + THERE + " (?:on|in|at|of) " + SCREEN
            + "|(?:(?:tell|show|say|describe|explain)(?: to)?(?: me)? )?what (?:do|can|did|could|are) (?:you|we|i) (?:see|seeing|looking at|find|recogni[sz]e|understand|notice)(?: (?:there|it|on it|in it|in front of you))? (?:on|in|at) " + SCREEN
            + "|(?:tell me |say |describe |explain |read(?: me| out)? )?what (?:you see|you can see|you are seeing|you're seeing|i am seeing|i'm seeing|i'm looking at|am i looking at|am i seeing|are we looking at|are we seeing)(?: there)? (?:on|in|at) " + SCREEN
            + "|what(?:'s|s| is) " + SCREEN + " (?:about|showing|saying)"
            + "|what does " + SCREEN + " (?:say|show|mean|have|contain)"
            + "|what (?:can|could|should) i (?:tap|press|click|touch|select|do|choose|pick|say)(?: on)? on " + SCREEN
            + "|(?:tell me|say something|talk)(?: more)? about " + SCREEN + "|(?:give me |i want |i need )?(?:a |an |the )?(?:quick |short |brief )?(?:summary|description|overview|idea) of " + SCREEN
            + "|" + MY + "screen (?:ko |par |pe |mein |me |ki taraf )?(?:dekho|dekh|dekhiye|dekho na|(?:scan|check|analy[sz]e|analysis) (?:karo|kar do|kar|kijiye)|kya hai|kya likha hai|kya dikh raha hai|kya chal raha hai|kya aa raha hai)"
            + ")" + AFTER);

    /**
     * Only when it's said with "Talkpoint" in front. A teacher says these all day: "look here", "what do you see", "can you see my screen",
     * "what is this application about". When it listens without its name, they would have the screen read again and again.
     */
    private static final Pattern CALLED = p("(?:look|scan|look at (?:this|that|it)|see (?:this|that|here)|what(?:'s|s| is) (?:this|that|here)|describe (?:this|that|it)|scan (?:this|that|it)|check (?:this|that)(?: out)?|have a look|take a look"
            + "|look(?: over)? here|look again|look once (?:more|again)|look (?:at )?(?:it|this|that) again|have another look"
            + "|(?:just )?see(?: (?:at|on|in))? " + SCREEN + "|(?:observe|study) " + SCREEN + "|(?:" + VERB + "|observe|study)(?:(?: and| then|,)? (?:" + VERB + "|read|scan|look at))* (?:" + PAGE + "|the page)"
            + "|(?:(?:tell|show|say|describe|explain)(?: to)?(?: me)? )?what (?:do|can|did|could|are) (?:you|we|i) (?:see|seeing|looking at|find|recogni[sz]e|understand|notice)(?: (?:there|here|it|on it|in it|in front of you))?"
            + "|(?:tell me |say |describe |explain |read(?: me| out)? )?what (?:you see|you can see|you are seeing|you're seeing|i am seeing|i'm seeing|i'm looking at|am i looking at|am i seeing|are we looking at|are we seeing)(?: there| here)?"
            + "|what(?:'s|s| is) (?:this|that) (?:screen|page|app|application|website|site)(?: about| for| saying| showing)?|what (?:screen|page|app|website) is (?:this|that|it|open)"
            + "|what does (?:" + PAGE + "|the page) (?:say|show|mean|have|contain)|what (?:can|could|should) i (?:tap|press|click|touch|select|do|choose|pick|say)(?: on)? (?:here|on " + PAGE + ")"
            + "|(?:do|did|are|can) you (?:see|seeing|look at|looking at|read|understand) " + SCREEN + "|you see " + SCREEN
            + "|(?:tell me|say something|talk)(?: more)? about " + PAGE + "|(?:give me |i want |i need )?(?:a |an |the )?(?:quick |short |brief )?(?:summary|description|overview|idea) of (?:" + PAGE + "|the page)"
            + ")" + AFTER);

    /** The words such a request begins with. Everything else is let through at once. */
    private static final Set<String> FIRST = new HashSet<>(Arrays.asList(("scan scans scanned scanning scann rescan re double can scam skin skim span stan scant skan scallan sken take have get do just look looking glance peek see check analyse analyze analysing analyzing "
            + "analysis understand recognise recognize examine inspect describe explain interpret summarise summarize identify observe study start run make a the an screen ocr o oc text use try turn looked looks luck lock locked book cook loot read tell show find say know give everything all things "
            + "words content contents stuff what what's whats did are you talk i my this phone mobile").split(" ")));

    /** One of these is in every such request, so that all other sentences cost next to nothing. */
    private static final Pattern KEY = p(".*\\b(?:screens?|screened|display|greens?|screams?|scene|seen|skreen|scrin|skin|cream|stream|here|again|once more|another look|re ?scan|page|app|application|website|site|ocr|o c r|o cr|oc r|text recognition|text reader|(?:do|can|could|are|am|did) (?:you|we|i) (?:see|seeing|looking|find|recogni[sz]e|understand|notice)|you (?:see|can see|are seeing)|you're seeing|i'm (?:seeing|looking)|i am seeing)\\b.*");
    /** The words such a request can end with. */
    private static final Set<String> LAST = new HashSet<>(Arrays.asList(("screen screens screened display green greens scream screams scene seen skreen scrin skin cream stream again it here look ocr r cr reader recognition page app application website site about for saying showing say show mean have contain rescan scan scanning analysis reading check "
            + "dekho dekh dekhiye na karo do kar kijiye hai now please me once more time carefully closely properly quickly first see seeing at find recognise recognize understand notice there this that open").split(" ")));

    /** What may stand between the look and what's wanted after it. */
    private static final Pattern JOIN = p("(?i)^[\\s,.;:]*(?:(?:and then|and also|then also|after that|and|then|also|so|to|next|now|please|just|you can|phir|aur)\\b[\\s,]*)+|^[\\s,.;:]+");
    /** More words for the same: "understand it and tell me what you see". */
    private static final Pattern SAME = p("(?i)^(?:(?:(?:tell|show|let|give|say)(?: to)?(?: me| us)?(?: know)? )?(?:what (?:you (?:see|can see|find|found|recogni[sz]e|understand)|is (?:there|it|on it|here|this|that)|it (?:is|says|shows|is about))|what's (?:there|on it|here|this|that|it about|on (?:the |my )?screen|in it)|(?:a |the )?(?:summary|description|overview)(?: of it)?)"
            + "|tell me(?: about it| everything| more)?|(?:describe|explain|understand|analy[sz]e|recogni[sz]e|scan|summari[sz]e|identify|check|interpret|study|examine)(?: (?:it|this|that|everything|all of it|the screen|the text|the words|what's (?:there|on (?:it|the screen|screen|my screen))|what is (?:there|on (?:it|the screen|screen|my screen))))?(?: to me| for me)?"
            + "|(?:use|do|run) (?:the |an |your )?(?:ocr|o c r|o cr|text reader|text recognition)|(?:show|put|give)(?: me)? (?:the )?numbers(?: on (?:it|everything|them))?|number (?:it|everything|them|the buttons))(?=$|[\\s,.;:])");
    private static final Pattern ALOUD = p("(?i)^read (?:it|this|that|everything|all of it|the text)(?: out)?(?: loud| aloud| to me)?$");
    private static final Pattern FIND = p("(?i)^(?:for|find(?: me)?|look for|locate|show me where|tell me where|where(?:'s| is| are)|see if there(?:'s| is)|check for) (?:the |a |an |any |my )?(.+?)(?: is| are)?(?: on (?:it|the screen))?$");
    private static final Pattern ASKED = p("(?i)^(?:(?:tell|show|let) me (?:know )?|say |answer )?((?:the |my |about |how (?:much|many|long|old|far)|what|who|whose|when|where|which|why|if|whether|is |are |does |do ).+)$");
    /** What a command can begin with. Things that are only said to people ("write it down", "pay attention") don't count. */
    private static final Pattern COMMAND = p("(?i)^(?:please |just )*(?:tap|click|press|touch|hit|choose|select|pick|open|play|pause|resume|share|send|forward|delete|copy|save|download|like|long press|press and hold|hold|double tap|type|write|enter|scroll|swipe|go|turn|switch|close|call|reply|zoom|drag|mark|tick|untick|uncheck|read|start|stop|skip|next|accept|reject|decline|allow|deny|"
            + "answer|add|remove|show|hide|search|text|message|whatsapp|set|put|take|star|pin|mute|unmute|archive|deselect|unselect|record|remind|note|order|book|rewind|undo|increase|decrease|volume|brightness) (.+)");
    private static final Pattern TALK = p("(?i).*\\b(?:down|notebooks?|books?|copies|attention|carefully|loudly|together|one by one|everyone|everybody|children|class|students?|pens?|pencils?|paper|answers?|question|questions|exercise|chapter|page \\d+|diagram|figure|equation|formula|example)\\b.*");
    private static final Pattern ONE_WORD = p("(?i)^(?:back|home|scroll|play|pause|next|send|undo|mute|like|share|select all|go back|go home)$");

    private LookSay() {}

    /** s: the words as they were said, without "please". t: the same in small letters. Null when it's about something else. */
    static OneShot parse(String s, String t, OneShot.World w) {
        int space = t.indexOf(' ');
        if (!FIRST.contains(space < 0 ? t : t.substring(0, space))) return null;
        if (w.called() && CALLED.matcher(t).matches()) return made("", "");
        if (!KEY.matcher(t).matches() || READ_ALOUD.matcher(t).matches()) return null;               // "read the screen" has its own rule, and says all of it out loud
        if (HEAD.matcher(t).matches()) return made("", "");
        // Something comes after it. The longest beginning that is such a request counts.
        String[] all = s.split(" ");
        for (int k = Math.min(all.length - 1, 16); k >= 2; k--) {
            String last = Fuzzy.normalize(all[k - 1]);
            if (!LAST.contains(last.substring(last.lastIndexOf(' ') + 1))) continue;
            String head = Fuzzy.normalize(String.join(" ", Arrays.copyOf(all, k)));
            if (!HEAD.matcher(head).matches() && !(w.called() && CALLED.matcher(head).matches())) continue;
            return more(String.join(" ", Arrays.copyOfRange(all, k, all.length)), w);
        }
        return null;
    }

    private static final Pattern READ_ALOUD = p("read(?: me)?(?: out)?(?: the| my| this| these)*(?: (?:screen|page|messages?|chat|it|out|notifications?|article))?(?: out)?(?: loud| aloud| to me)?");

    /** What's wanted after the look. Null when that's only talk: "look at the screen and pay attention". */
    private static OneShot more(String rest, OneShot.World w) {
        String r = rest;
        for (int i = 0; i < 6; i++) {
            String x = JOIN.matcher(r).replaceFirst("").trim();
            Matcher m = SAME.matcher(x);
            if (m.find()) { r = x.substring(m.end()).trim(); if (r.isEmpty()) return made("", ""); continue; }
            r = x;
            break;
        }
        r = r.replaceFirst("[\\s,.;:!?]+$", "").trim();
        if (r.isEmpty()) return made("", "");
        if (ALOUD.matcher(r).matches()) return made("read the screen", "");
        Matcher m = FIND.matcher(r);
        if (m.matches() && !TALK.matcher(r).matches()) return made(m.group(1), "find");
        String t = Fuzzy.normalize(r);
        if (w.command(t) || ONE_WORD.matcher(t).matches() || OneShot.everyday(r)) return made(r, "");
        if (TALK.matcher(r).matches()) return null;
        if (COMMAND.matcher(r).matches() || OneShot.parse(r, w) != null) return made(r, "");
        m = ASKED.matcher(r);
        return m.matches() ? made(m.group(1).trim(), "ask") : null;
    }

    private static OneShot made(String text, String app) { OneShot o = new OneShot(OneShot.Kind.LOOK); o.text = text; o.app = app; return o; }

    /** The sentence isn't over yet: "look at the…", "what's on my…". */
    static boolean unfinished(String t) { return t.matches("(?:scan|look at|look on|have a look at|take a look at|what's on|what is on|analy[sz]e|describe|understand)(?: (?:the|my|this|your))?(?: (?:phone|whole|phone's))?|what (?:do|can) you"); }
}
