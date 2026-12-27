package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Understands requests that take several steps but are said in one sentence: "text Gokul I'll be
 * late", "search on YouTube corridor crew", "open Dad on WhatsApp". It only works out what was
 * asked; TalkService does it. Plain Java, no Android, so it can be tested on a computer.
 */
final class OneShot {

    enum Kind {
        MESSAGE, SMS, CHAT, CALL, SEARCH, PLAY, NAVIGATE, NEARBY, RIDE, MEDIA, VOLUME, RINGER, INFO,
        ASSISTANT,                                                                            // [feature: digital assistant]
        REMIND, PHOTO, SITE, CLOSE_APPS, CLEAR_NOTIFICATIONS, SWITCH, TYPE_SEND, READ, STEPS, TEACH, FORGET, LIST, AGAIN,
        PICK,                                                                                 // [feature: select several]
        CLASS, UNDO, HISTORY, LATER, LATER_CLEAR, NOTE, NOTES, LIST_ADD, LIST_REMOVE, LIST_READ, LIST_CLEAR, BRIGHTNESS, LAST_MESSAGE,
        SEEK, PANIC, IMPORTANT, FEATURE, WRONG, CONTROLS, NOTHING,
        LOOK,                                                                                 // [feature: look at the screen]
        ZOOM,                                                                                 // [feature: zoom]
        BELOW,                                                                                // [feature: further down]
        REMOTE,                                                                               // [feature: tv and fan remote]
        RECORD, RECORD_STOP, REPLAY, RECORDINGS, RECORD_FORGET, RECORD_NAME, CLOSE_APP        // [feature: record action]
    }

    /** What the phone knows: its contacts, apps, saved shortcuts and simple commands. */
    interface World {
        double person(String name);      // 0..1, how well this is someone in the contacts
        String app(String name);         // the installed app with this name, or null
        boolean command(String s);       // a simple command on its own, like "go back"
        List<String> shortcut(String s); // steps the person taught for exactly these words, or null
        // [feature: record action]
        default boolean recording() { return false; }                       // what the person does is being recorded right now
        default boolean called() { return false; }                          // it was said with "Talkpoint" in front
        default String recorded(String name, boolean sure) { return null; } // the recording that's meant, or null. name null: any at all
        default boolean picked() { return false; }                          // [feature: select several] something is selected on the screen right now, so "them" means those
        default boolean infrared() { return false; }                        // [feature: tv and fan remote] the phone has an infrared light and may use it
        default String remotes() { return ""; }                             // [feature: tv and fan remote] what's paired: "tv", "fan" or "tv fan"
        default boolean picks() { return false; }                           // [feature: select several] whoever asks can select things. Until then these sentences mean what they did before
    }

    final Kind kind;
    String who = "";       // person
    String text = "";      // message, search words, place, reminder
    String app = "";       // app, or a detail ("video", "whatsapp", "pause")
    int n = -1, hour = -1, minute = 0, endHour = -1, endMinute = 0;
    boolean on;
    String from = "", end = "";      // [feature: select several] the chat they're in, and which of them: "latest" or "first"
    List<String> steps = new ArrayList<>();

    OneShot(Kind k) { kind = k; }

    @Override public String toString() {
        return kind + (who.isEmpty() ? "" : " who=" + who) + (text.isEmpty() ? "" : " text=" + text)
                + (app.isEmpty() ? "" : " app=" + app) + (n < 0 ? "" : " n=" + n)
                + (hour < 0 ? "" : " at=" + hour + ":" + (minute < 10 ? "0" : "") + minute)
                + (endHour < 0 ? "" : " to=" + endHour + ":" + (endMinute < 10 ? "0" : "") + endMinute)
                + (from.isEmpty() ? "" : " from=" + from) + (end.isEmpty() ? "" : " end=" + end)                  // [feature: select several]
                + (kind == Kind.SWITCH || kind == Kind.IMPORTANT || kind == Kind.FEATURE ? " on=" + on : "") + (steps.isEmpty() ? "" : " steps=" + steps);
    }

    // ---------------------------------------------------------------- apps by the names people use

    private static final Map<String, String> ALIAS = new HashMap<>();
    static {
        String[] a = {"youtube", "youtube", "you tube", "youtube", "yt", "youtube", "youtube music", "youtube music", "yt music", "youtube music",
                "google", "google", "chrome", "google", "the internet", "google", "internet", "google", "the web", "google", "browser", "google",
                "maps", "maps", "google maps", "maps", "google map", "maps", "map", "maps",
                "play store", "play store", "google play", "play store", "google play store", "play store", "app store", "play store", "playstore", "play store",
                "spotify", "spotify", "amazon", "amazon", "flipkart", "flipkart", "flip kart", "flipkart",
                "whatsapp", "whatsapp", "whats app", "whatsapp", "instagram", "instagram", "insta", "instagram",
                "swiggy", "swiggy", "zomato", "zomato", "blinkit", "blinkit", "blink it", "blinkit", "zepto", "zepto", "myntra", "myntra",
                "telegram", "telegram", "netflix", "netflix", "hotstar", "hotstar", "jio hotstar", "hotstar", "jiohotstar", "hotstar",
                "prime video", "prime video", "facebook", "facebook", "twitter", "twitter", "linkedin", "linkedin", "reddit", "reddit",
                "pinterest", "pinterest", "snapchat", "snapchat", "gmail", "gmail", "settings", "settings", "contacts", "contacts"};
        for (int i = 0; i < a.length; i += 2) ALIAS.put(a[i], a[i + 1]);
    }

    private static String appNamed(String name, World w) {
        String s = Fuzzy.normalize(name).replaceFirst("^(the|my) ", "").replaceFirst(" app$", "");
        if (s.isEmpty()) return null;
        String a = ALIAS.get(s);
        return a != null ? a : w.app(s);
    }

    /** An app's name as people say it, whether it's installed or not. [feature: learned words] */
    static boolean appWord(String s) { return ALIAS.containsKey(s); }

    /** Splits "youtube corridor crew" into the app and the rest. Null if it doesn't start with an app. */
    private static String[] appFirst(String s, World w) {
        String[] p = s.trim().split("\\s+");
        for (int k = Math.min(3, p.length - 1); k >= 1; k--) {
            String app = appNamed(String.join(" ", Arrays.copyOf(p, k)), w);
            if (app != null) return new String[] {app, String.join(" ", Arrays.copyOfRange(p, k, p.length))};
        }
        return null;
    }

    // ---------------------------------------------------------------- the patterns

    private static final int I = Pattern.CASE_INSENSITIVE;
    private static final Map<String, Pattern> MADE = new java.util.concurrent.ConcurrentHashMap<>(256);
    /** Patterns are made once and kept: making them again for every sentence took most of the time. */
    private static Pattern p(String s) {
        Pattern k = MADE.get(s);
        if (k == null) MADE.put(s, k = Pattern.compile(s, I));
        return k;
    }
    private static final Map<String, Pattern> EXACT = new java.util.concurrent.ConcurrentHashMap<>(256);
    private static boolean is(String text, String pattern) {
        Pattern k = EXACT.get(pattern);
        if (k == null) EXACT.put(pattern, k = Pattern.compile(pattern));
        return k.matcher(text).matches();
    }

    private static final Pattern POLITE = p("^(?:(?:hey |ok |okay )?talkpoint[ ,]+)?(?:(?:please|can you|could you|would you|will you|i want to|i need to|i'd like to|ok|okay|hey|just|now|um+|uh+|hmm+|erm)[ ,]+)*");

    private static final Pattern MESSAGE = p("^(?:send |write |drop |shoot )?(?:a |an )?(?:quick )?(sms|text|message|msg|whatsapp|ping|tell)(?: (?:message|text|msg))?(?: to)? (.+)$");
    private static final Pattern SEND_X_MESSAGE = p("^(?:send|write|drop|shoot) (.+?) (?:a |an )(?:quick )?(sms|text|message|msg|whatsapp)(?: message)?(?: on whatsapp)?(?: saying| that says| to say| that)?[ ,:]+(.+)$");
    private static final Pattern SEND_TO = p("^(?:send|say|write) (.+) to (.+?)( on whatsapp| (?:by|via|on|as|through|using) (?:an )?sms)?$");
    private static final Pattern HINDI_TELL = p("^(.+?) ko (?:(sms|whatsapp|message|msg|text) )?(?:karo|kar do|karke bolo|bhejo|bhej do|bolo|bol do|bata do|batao)(?: (?:ki|ke))? (.+)$");
    private static final Pattern HINDI_CHAT = p("^(.+?) ko (?:whatsapp )?(?:message|msg|whatsapp|text) (?:karo|kar do|bhejo|bhej do|karna)$");
    private static final Pattern HINDI_CALL = p("^(.+?) ko (whatsapp |video )?(?:call|phone|fone) (?:karo|kar do|lagao|laga do|karna|milao)$");
    private static final Pattern SMS_WORD = p("\\s*\\b(?:by|via|on|as|through|using) (?:an )?sms\\b\\s*");

    private static final Pattern CHAT1 = p("^(?:open|show me|show|go to|find|search for|search up|search|look for|pull up|bring up) (.+?)(?:'s)?(?: chat| messages?)? (?:on|in) whats ?app(?: and open.*)?$");
    private static final Pattern CHAT2 = p("^(?:open|go to|launch|start) whats ?app(?: and then| and| then|,)? (?:search|find|open|go to|look for|search for|chat with|message|text)(?: for)? (.+?)(?:'s)?(?: chat)?(?: and open.*)?$");
    private static final Pattern CHAT3 = p("^(?:open |show |go to )?(?:my |the )?(?:whatsapp )?chat (?:with|of) (.+?)(?: on whatsapp)?$");
    private static final Pattern CHAT4 = p("^(?:open|show me|show|go to) (.+?)(?:'s)? (?:whatsapp )?(?:chat|messages)$");
    private static final Pattern CHAT5 = p("^(?:search|find) (?:on|in) whats ?app(?: for)? (.+)$");
    private static final Pattern CHAT6 = p("^whats ?app (?:pe|par|mein|me) (.+?) (?:ka chat )?(?:kholo|khol do|dhundo|search karo|open karo)$");

    private static final Pattern CHAT7 = p("^whats ?app (?:search|such|find|chat with)(?: for)? (.+?)(?: search)?$");

    private static final Pattern CALL = p("^((?:whatsapp|video|voice|audio) )*(?:call|ring|dial|phone) (.+?)( on (?:whatsapp|video|video call|whatsapp video))?$");
    private static final Pattern MAKE_CALL = p("^(?:make|start|place|give) (?:a |an )?((?:whatsapp|video|voice|audio|phone) )*call (?:to|with) (.+?)( on whatsapp)?$");
    private static final Pattern GIVE_CALL = p("^give (.+?) a (call|ring|video call|whatsapp call)( on whatsapp)?$");

    private static final String FIND = "(?:search|find|look up|look for|search up|check|dhundo)";
    private static final Pattern SEARCH_ON = p("^" + FIND + "(?: for)? (?:on|in|at) (.+)$");
    private static final Pattern SEARCH_LAST = p("^" + FIND + "(?: for)? (.+) (?:on|in|from) (.+?)$");
    private static final Pattern SEARCH_APP = p("^search (.+)$");
    private static final Pattern OPEN_SEARCH = p("^(?:open|go to|launch|start) (.+?)(?:,| and then| and| then) (search|find|look up|look for|type|play|watch|order)(?: for| up)? (.+)$");
    private static final Pattern APP_SEARCH = p("^(.+?) (?:search|pe search karo|par search karo) (?:for )?(.+)$");
    private static final Pattern HINDI_SEARCH = p("^(.+?) (?:pe|par|mein|me) (.+?) (search|play|dhundo|chalao|chala do|dikhao|lagao)(?: karo| kar do)?$");
    private static final Pattern PLAY_ON = p("^(?:play|watch|put on|listen to|stream) (.+) (?:on|in|from) (.+?)$");
    private static final Pattern PLAY_FIRST = p("^(?:play|watch) (?:on|in) (.+)$");
    private static final Pattern PLAY = p("^(?:play|put on|listen to) (.+)$");
    private static final Pattern ORDER = p("^(?:order|buy|get me|shop for) (.+) (?:on|from|in) (.+?)$");
    private static final Pattern GOOGLE = p("^google (?:for )?(\\S+ .+)$");
    // [feature: look up] "look up arijit singh": on Google, or in the app that's open when it's one people search in.
    private static final Pattern LOOK_UP = p("^(?:look up|search up|search online|look online|(?:search|look on) the (?:web|internet|net))(?: for| about)? (.+?)(?: online| on the (?:web|internet|net))?$");
    private static final Pattern FIND_WEB = p("^(?:find|find me|find out|look for|hunt for|hunt down|search|search for|check)(?: about)? (.+?) (?:online|on the (?:web|internet|net))$");
    private static final Pattern FIND_ME = p("^(?:find me|hunt for|dig up) (.+)$");
    private static final Pattern SHOW_ON = p("^(?:hunt for|dig up|pull up|bring up|show me|get me|find me|put up) (.+) (?:on|in|from) (.+?)$");
    private static final String SEARCHED = "youtube|youtube music|spotify|google|chrome|amazon|flipkart|maps|play store|instagram|netflix|hotstar|prime video|pinterest|reddit|myntra|swiggy|zomato|facebook|twitter|linkedin";
    private static final Pattern WEATHER = p("^(?:what's|what is|what will|how's|how is|show me|show|check)?(?: be)?(?: the)? ?weather(?: like| forecast| report)?(?: be)?((?: today| tomorrow| now| outside| this week| tonight)?(?: in .+)?)(?: today| tomorrow)?$");

    private static final Pattern NAVIGATE = p("^(?:navigate|navigate me|start navigation|get directions|directions|show me directions|show directions|route|show me the way|show me the route|how do i get|how to get|how do i reach|take me|drive me)(?: to| for)? (.+)$");
    private static final Pattern HINDI_NAV = p("^(?:mujhe )?(.+?) (?:le chalo|ka rasta dikhao|ka raasta dikhao)$");
    private static final Pattern NEAREST = p("^(?:find|search|search for|show|show me|look for|where is|where's|take me to|navigate to)?(?: me)?(?: the| a| an)? ?(?:nearest|closest) (.+)$");
    private static final Pattern NEAR_ME = p("^(?:find|search|search for|show|show me|look for|any|are there any)?(?: me)?(?: the| a| an| some)? ?(.+?) (?:near me|nearby|near by|around me|near here|around here)$");
    private static final Pattern RIDE = p("^(?:book|get|call|order|find)(?: me)?(?: an?| the)? (uber|ola|rapido|cab|taxi|auto|ride)(?: ride| cab| auto)?(?: to| for) (.+)$");

    private static final Pattern TIME_TAIL = p("^(.+?)[ ,]+(?:at|by) (.+)$");

    // ---------------------------------------------------------------- understanding

    /** The last sentence and what it meant. While words come in, the same sentence is looked at four times in a row. */
    private static final class Seen {
        final String raw; final World world; final OneShot is; final long at = System.nanoTime();
        Seen(String r, World w, OneShot o) { raw = r; world = w; is = o; }
    }
    private static volatile Seen seen;
    /** How long working out the last new sentence took. */
    static volatile long tookNanos;
    private static final long SEEN_NS = 1_500_000_000L;

    static OneShot parse(String raw, World w) {
        Seen k = seen;
        if (k != null && k.world == w && k.raw.equals(raw) && System.nanoTime() - k.at < SEEN_NS) return k.is;
        long t = System.nanoTime();
        OneShot o = parse(raw, w, true);
        tookNanos = System.nanoTime() - t;
        if (raw != null) seen = new Seen(raw, w, o);
        return o;
    }

    /** Contacts, apps or shortcuts changed, so the same words may mean something else now. */
    static void forget() { seen = null; }

    /** Nobody says this much in one go. A lecture or a film without a pause must not make the phone stand still. */
    static final int LONGEST = 1500;
    private static final int MOST_ANDS = 30;

    private static OneShot parse(String raw, World w, boolean outer) {
        if (raw == null || raw.length() > LONGEST) return null;
        String s = raw.trim().replace('’', '\'').replaceAll("\\s+", " ").replaceAll("[.!?]+$", "");
        String s1 = verbFixed(POLITE.matcher(s).replaceFirst("").trim(), w);
        if (s1.isEmpty()) return null;
        String t = Fuzzy.normalize(s1).replaceAll("( please| for me)+$", "");
        Matcher m;

        if (outer) {
            OneShot o = RecordSay.parse(s1, t, w);                      // [feature: record action]
            if (o != null) return o;
            if ((o = shortcuts(s1, t, w)) != null) return o;
            if ((o = nothing(s1, t, w)) != null) return o;
        }
        OneShot some = w.picks() ? PickSay.parse(s1, t, w) : null;      // [feature: select several] before "send … to Dad" can be a message
        if (some != null) return some;                                  // [feature: select several]
        { OneShot look = LookSay.parse(s1, t, w); if (look != null) return look; }       // [feature: look at the screen]
        { OneShot zoom = ZoomSay.parse(t); if (zoom != null) return zoom; }                    // [feature: zoom]
        { OneShot far = RemoteSay.parse(t, w); if (far != null) return far; }                  // [feature: tv and fan remote]
        { OneShot below = BelowSay.parse(t); if (below != null) return below; }                // [feature: further down]
        OneShot o = later(s1, w);
        if (o != null) return o;
        if ((o = message(s1, w)) != null) return o;
        if ((o = personal(s1, t, w)) != null) return o;
        String plain = s1.replaceAll("(?i)( please| for me| now)+$", "");
        if ((o = chat(plain, w)) != null) return o;
        if ((m = RIDE.matcher(plain)).matches()) {
            o = new OneShot(Kind.RIDE);
            o.app = m.group(1).toLowerCase(Locale.ROOT).matches("ola|rapido") ? m.group(1).toLowerCase(Locale.ROOT) : "uber";
            o.text = m.group(2);
            return o;
        }
        if ((o = call(plain, w)) != null) return o;
        if ((o = remind(s1)) != null) return o;
        if ((o = small(t, s1)) != null) return o;
        if (outer && (o = steps(s1, w)) != null) return o;
        if ((o = places(plain, t, w)) != null) return o;
        if ((o = search(plain, t, w)) != null || !outer) return o;
        return RecordSay.named(t, w);                                   // [feature: record action]
    }

    private static final Pattern TEXT_HEARD = p("^(?:next|tex|tax|taxed|taxi|texts|test|takes|techs|tech|nexts|txt|tags|types|desk) (.+)$");
    private static final Pattern CALL_HEARD = p("^(?:col|cole|coal|cold|cal|kal|kaal|kala|kol|kaun|kon|koi|ka|whole|all|hall|paul|pal|called|calls|caught|court|car|core|goal|kall|call of|call to|recall) (.+)$");
    private static final Pattern SEARCH_HEARD = p("^(?:such|sarch|surch|searched|church|sir|sach) (.+ (?:on|in) whats ?app)$");
    /** Words that follow "text" or "call" without being anyone's name. */
    private static final Pattern NOT_PEOPLE = p("^(?:it|that|this|me|him|her|them|back|you|us|off|for|now|again|someone|somebody|everyone|anyone|people|a|an|the|and|or|in|on|at|by|with|from|is|was|size|settings?|setting|app|apps|box|boxes|"
            + "mode|field|history|logs?|number|numbers|waiting|forwarding|recording|cent(?:er|re)|tone|message|messages|text|font|colou?r|bubble|ring|ringtone|volume|screen|notifications?|status|type|wrap|book|books|only|like|when|if|what|how|why|who)(?: .*)?$");

    /** "next Gokul" and "such Katin on WhatsApp" are how "text" and "search" are often heard. Only changed when a person follows. */
    private static String verbFixed(String s, World w) {
        Matcher m;
        if ((m = SEARCH_HEARD.matcher(s)).matches()) return "search " + m.group(1);
        boolean whatsapp = s.toLowerCase(Locale.ROOT).matches(".* on whats ?app$");
        if ((m = TEXT_HEARD.matcher(s)).matches()) {
            String[] a = m.group(1).replaceFirst("(?i) on whats ?app$", "").split(" ");
            for (int k = Math.min(3, a.length); k >= 1; k--) {
                String who = String.join(" ", Arrays.copyOf(a, k));
                if (!NOT_PEOPLE.matcher(who).matches() && w.person(who) >= (whatsapp ? Names.MAYBE : 0.92)) return "text " + m.group(1);
            }
        }
        if ((m = CALL_HEARD.matcher(s)).matches() && !NOT_PEOPLE.matcher(m.group(1)).matches() && w.person(m.group(1).replaceFirst("(?i) on whats ?app$", "")) >= 0.92) return "call " + m.group(1);
        return s;
    }

    private static OneShot shortcuts(String s, String t, World w) {
        List<String> saved = w.shortcut(t);
        if (saved != null && !saved.isEmpty()) {
            OneShot o = new OneShot(Kind.STEPS);
            o.steps = saved;
            return o;
        }
        if (is(t, "(show |list |what are )?my shortcuts|(show|list) shortcuts")) return new OneShot(Kind.LIST);
        Matcher m = p("^(?:forget|delete|remove) (?:the |my )?shortcut (.+)$").matcher(t);
        if (m.matches()) { OneShot o = new OneShot(Kind.FORGET); o.text = m.group(1); return o; }
        m = p("^(?:when|whenever|if) i say (.+?),? (?:then |you should |i want you to )?((?:do|open|play|turn|switch|go|call|message|text|tell|search|navigate|take|set|volume|mute|pause|start|launch|show|torch|lock|read|remind|put|scroll)\\b.*)$").matcher(s);
        if (m.matches() && Fuzzy.normalize(m.group(1)).contains(" ")) {
            OneShot o = new OneShot(Kind.TEACH);
            o.text = Fuzzy.normalize(m.group(1));
            for (String part : m.group(2).replaceFirst("(?i)^do ", "").split("(?i)\\s*(?:,| and then | then | and (?=(?:open|play|turn|switch|go|call|message|text|search|navigate|take|set|volume|mute|pause|start|launch|show|torch|lock|read|put|scroll)\\b))\\s*")) {
                if (!part.trim().isEmpty()) o.steps.add(part.trim());
            }
            for (String part : o.steps) if (parse(part, w, false) == null && !w.command(part) && !looksEveryday(part)) return null;
            return o;
        }
        return null;
    }

    // ---------------------------------------------------------------- "don't"

    private static final Pattern DONT = p("^(?:(?:no|oh|sorry|wait|please)[ ,]+)*(?:don't|do not|dont|you don't (?:have|need) to|you do not (?:have|need) to|no need to|stop trying to|i don't want (?:you )?to|i do not want (?:you )?to|i didn't (?:ask|tell) you to|i did not (?:ask|tell) you to|i didn't say to) (?!disturb\\b)(.+)$");
    private static final Pattern DONT_FORGET = p("^(?:please )?(?:don't|do not|dont) (?:let me )?forget (to |about |that )?(.+)$");
    private static final Pattern NOT_FOR_YOU = p("^(?:(?:no|oh|sorry|wait|actually)[ ,]+)*(?:ignore (?:that|it|me|this|him|her|them|what (?:i|he|she|they) (?:just )?said|everything i said)|forget (?:it|that|about (?:it|that)|what i (?:just )?said|i said (?:that|anything))"
            + "|scratch that|disregard(?: that)?|i (?:didn't|did not) mean (?:that|it|you)|(?:that|this|it) (?:wasn't|was not|isn't|is not) (?:for|meant for) you|not (?:you|talking to you|for you)"
            + "|(?:(?:i was|i'm|i am) )?(?:just |only )?(?:joking|kidding)|(?:please )?(?:don't|do not)(?: please)?|(?:i'm|i am|i was|i wasn't) (?:not )?talking to (?:you|someone else|my friend)|nothing|kuch nahi|chhodo|choro)(?: talkpoint)?$");
    /** "text Gokul I'll be late, no wait, cancel that" */
    private static final Pattern TOOK_BACK = p("^.+?[ ,.]+(?:no|no no|wait|actually|oh no|sorry)[ ,]+(?:(?:no|wait|actually)[ ,]+)*(?:never mind|cancel(?: that| it)?|scratch that|forget (?:it|that)|ignore that|leave it|don't(?: do (?:it|that)| send(?: it| that)?| call(?: him| her| them)?)?)$");

    /** Being told not to do something, or that it wasn't meant for Talkpoint. Checked before anything else can act on the words inside. */
    private static OneShot nothing(String s, String t, World w) {
        Matcher m;
        if ((m = DONT_FORGET.matcher(s)).matches()) {
            String what = m.group(2);
            if (is(Fuzzy.normalize(what), "(it|that|this|me|about it)")) return new OneShot(Kind.NOTHING);
            OneShot o = remind("remind me " + (m.group(1) == null ? "to " : m.group(1)) + what);
            if (o != null) return o;
            o = new OneShot(Kind.NOTE);
            o.text = Character.toUpperCase(what.charAt(0)) + what.substring(1);
            return o;
        }
        if (DONT.matcher(s).matches() || NOT_FOR_YOU.matcher(t).matches() || TOOK_BACK.matcher(s).matches()) return new OneShot(Kind.NOTHING);
        return null;
    }

    /** The torch, timers and alarms, said as a request. TalkService's older rules carry these out. */
    static final Pattern EVERYDAY = p("^(?:(?:turn|switch|put) (?:on|off) (?:the |my )?(?:torch|flash ?light|flash)|(?:turn|switch|put) (?:the |my )?(?:torch|flash ?light|flash) (?:on|off)|(?:the )?(?:torch|flash ?light) (?:on|off|chalu|band)(?: karo| kar do)?"
            + "|(?:set |start |put |make )?(?:a |an |the )?(?:timer|countdown) (?:for|of|to) (?:\\d+|[a-z]+|half an|twenty \\w+|thirty \\w+|forty \\w+) (?:minutes?|mins?|hours?|seconds?)|(?:set |start |put |make )?(?:a |an )?(?:\\d+|[a-z]+|twenty \\w+|thirty \\w+|forty \\w+) (?:minutes?|mins?|hours?|seconds?) (?:timer|countdown)"
            + "|(?:set |put )?(?:a |an |the |my )?alarm (?:for|at) .+|wake me(?: up)? at .+)$");

    static boolean everyday(String s) { return EVERYDAY.matcher(Fuzzy.normalize(POLITE.matcher(upBy(s)).replaceFirst("")).replaceAll("( please| for me| now)+$", "")).matches(); }

    private static final Pattern BE_UP = p("^(?:(?:i|we) (?:need|have|want|must|should|gotta|got)(?: to)? |make sure (?:i am|i'm|im|i) |get me |help me )(?:be |get |wake )?up (?:by|at|before|around) (?=(?:half past |quarter (?:past|to) )?(?:\\d{1,2}(?:[:. ]?\\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?: thirty| fifteen| forty five)?"
            + "(?: ?[ap]\\.? ?m\\.?| o'? ?clock| in the (?:morning|evening|afternoon)| tomorrow(?: morning)?| tonight| sharp| today)*$)");

    /** "I need to be up by 6:45 tomorrow" asks for an alarm too. */
    static String upBy(String s) { return BE_UP.matcher(s.trim().replaceAll("[.!?]+$", "")).replaceFirst("wake me up at "); }

    /** Things TalkService's older rules understand (torch, alarms, timers, settings). */
    private static boolean looksEveryday(String s) {
        return is(Fuzzy.normalize(s), ".*\\b(torch|flashlight|alarm|timer|wi ?fi|bluetooth|brightness|battery|location|gps|mobile data)\\b.*");
    }

    private static OneShot message(String s, World w) {
        Matcher m;
        String s2 = s.replaceFirst("(?i)^(?:open|go to|launch) whats ?app(?: and then| and| then|,) (?=(?:send|write|text|message|msg|tell) )", "");
        if ((m = SEND_X_MESSAGE.matcher(s2)).matches() && w.person(m.group(1)) >= 0.9)
            return to(m.group(1), m.group(3), m.group(2).equalsIgnoreCase("sms"));
        if ((m = MESSAGE.matcher(s2)).matches()) {
            String verb = m.group(1).toLowerCase(Locale.ROOT);
            boolean sms = verb.equals("sms");
            String rest = m.group(2);
            if (verb.equals("whatsapp") && is(rest, "(?i)(?:search|such|find|chat with|pe|par|mein|me) .+")) return null;       // looking for a chat
            if (Names.spelled(Fuzzy.normalize(rest)) != null) return to(rest, "", sms);          // "text k a t i n"
            String[] a = rest.split(" ");
            int best = 0;
            double bestScore = 0;
            for (int k = Math.min(4, a.length); k >= 1; k--) {
                double v = w.person(String.join(" ", Arrays.copyOf(a, k)).replaceAll("[,:]+$", ""));
                if (v > bestScore + 0.001) { bestScore = v; best = k; }
            }
            if (bestScore < 0.95 && NOT_PEOPLE.matcher(rest).matches()) return null;        // "tell me a joke" isn't for Maya
            if (bestScore < 0.9) {
                // Nobody by exactly this name. The recognizer may have misheard it: "text google I'll be late".
                if (bestScore < (verb.equals("tell") || verb.equals("ping") ? Names.SURE : Names.MAYBE)) {
                    // "text zxy saying hello": it's clear where the name ends, so ask who that is.
                    Matcher cut = p("^(\\S+(?: \\S+){0,2}?) (?:saying that|saying|that says)[ ,:]+(.+)$").matcher(rest);
                    if (!cut.matches()) return null;
                    return to(cut.group(1), cut.group(2), sms);
                }
            }
            String who = String.join(" ", Arrays.copyOf(a, best)).replaceAll("[,:]+$", "");
            String msg = String.join(" ", Arrays.copyOfRange(a, best, a.length)).trim();
            if (verb.equals("tell")) {
                if (msg.isEmpty()) return null;
                msg = msg.replaceFirst("(?i)^to (?=\\w)", "");
            }
            // How to send it can come right after the name or at the very end.
            Matcher sw = p("^(?:by|via|on|as|through|using) (?:an )?sms\\b[ ,:]*").matcher(msg);
            if (sw.find()) { sms = true; msg = msg.substring(sw.end()); }
            sw = p("[ ,]+(?:by|via|as|through|using|on) (?:an )?sms$").matcher(" " + msg);
            if (sw.find()) { sms = true; msg = (" " + msg).substring(0, sw.start()).trim(); }
            msg = msg.replaceFirst("(?i)^(?:on|in|through|via) whats ?app\\b[ ,:]*", "").replaceFirst("(?i)(?:^|[ ,]+)on whats ?app$", "").trim();
            return to(who, msg, sms);
        }
        if ((m = SEND_TO.matcher(s)).matches() && w.person(m.group(2)) >= (s.toLowerCase(Locale.ROOT).startsWith("send ") ? Names.SURE : 0.9)
                && !is(Fuzzy.normalize(m.group(1)), "(a |an |the |my |this |that )?(message|text|msg|sms|whatsapp|photo|picture|video|location|file|it|this|that)( .*)?"))
            return to(m.group(2), m.group(1), m.group(3) != null && m.group(3).toLowerCase(Locale.ROOT).contains("sms"));
        if ((m = HINDI_TELL.matcher(s)).matches() && w.person(m.group(1)) >= Names.SURE)
            return to(m.group(1), m.group(3), "sms".equalsIgnoreCase(m.group(2)));
        return null;
    }

    private static final String DAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)days?";
    private static final String MSG_VERB = "(?:text|message|msg|tell|whatsapp|send)";

    /** "at 5 pm text Dad I'm leaving", "text Dad at 5 pm that I'm leaving". A time at the END belongs to the message itself. */
    private static OneShot later(String s, World w) {
        String when, rest;
        Matcher m = p("^(?:at|in|after) (.+?),? (" + MSG_VERB + " .+)$").matcher(s);
        if (m.matches()) { when = m.group(1); rest = m.group(2); }
        else {
            m = p("^(?:schedule (?:a |an )?(?:message|text)(?: to| for)?|" + MSG_VERB + "(?: (?:a |an )?(?:message|text))?(?: to)?) (.+?) (?:at|in|after) (.+?),? (?:that|saying|to say|and say) (.+)$").matcher(s);
            if (!m.matches() || NOT_PEOPLE.matcher(m.group(1)).matches() || w.person(m.group(1)) < Names.MAYBE) return null;
            when = m.group(2);
            rest = "message " + m.group(1) + " saying " + m.group(3);
        }
        OneShot o = new OneShot(Kind.LATER);
        Matcher in = p("^(?:about )?(\\d+|[a-z]+(?: [a-z]+)?) (minutes?|mins?|hours?|hrs?)$").matcher(when);
        if (in.matches()) {
            int v = in.group(1).equalsIgnoreCase("half an") ? -2 : amount(in.group(1));
            if (v == -2) o.n = 30; else if (v < 1) return null; else o.n = in.group(2).toLowerCase(Locale.ROOT).startsWith("h") ? v * 60 : v;
        } else {
            int[] at = clock(when);
            if (at == null) return null;
            o.hour = at[0]; o.minute = at[1]; o.on = at[2] == 1;
            if (p("\\btomorrow\\b").matcher(when).find()) o.app = "tomorrow";
        }
        OneShot msg = message(rest, w);
        if (msg == null || msg.kind != Kind.MESSAGE) return null;
        o.who = msg.who;
        o.text = msg.text;
        return o;
    }

    /** Class mode, undo, notes, lists, brightness and reading someone's last message. */
    private static OneShot personal(String s, String t, World w) {
        Matcher m;
        OneShot o;
        if (is(t, "undo|undo (that|it|this|(my |the )?typing|the last (one|thing|command|change))|take (that|it) back|reverse that|wapas karo")) return new OneShot(Kind.UNDO);
        if (is(t, "undo (everything|all|all of (it|that|them)|all that)")) { o = new OneShot(Kind.UNDO); o.n = UndoStack.MAX; return o; }
        if ((m = p("^undo (?:the )?(?:last )?(?:(\\w+) (?:things|changes|commands|times|steps)|(twice))$").matcher(t)).matches()) {
            int v = m.group(2) != null ? 2 : Fuzzy.number(m.group(1));
            if (v < 1) return null;
            o = new OneShot(Kind.UNDO);
            o.n = Math.min(UndoStack.MAX, v);
            return o;
        }
        if (is(t, "(show |my |show my |talkpoint )?history|what did you (just )?do|what have you done( today)?|show what you did")) return new OneShot(Kind.HISTORY);
        if (is(t, "(cancel|clear|delete|remove)( all)?( my| the)? (scheduled|pending|later) (messages?|texts?)|(cancel|delete) the message for later")) return new OneShot(Kind.LATER_CLEAR);
        if (is(t, "what did i miss|catch me up|anything new|what's new|did i miss anything|what have i missed")) { o = new OneShot(Kind.READ); o.app = "notifications"; return o; }

        if (is(t, "panic|panic (mute|mode|button|now)|(emergency|instant) (mute|silence)|(silence|shush|quiet) everything( now)?|kill (all )?(the )?sounds?")) return new OneShot(Kind.PANIC);
        if (is(t, "(that|it|this) (was|is) (wrong|not right|not what i (said|asked|meant|wanted))|that's (wrong|not right|not what i (said|asked|meant|wanted))|you (got|heard|did) (that|it|me) wrong|not what i (said|asked|meant|wanted)|wrong (command|action|thing)|(report|save) that mistake|galat( hai)?")) return new OneShot(Kind.WRONG);
        // [feature: digital assistant]
        if (is(t, "(set|make|use|choose|select|pick) (talkpoint|talk point|yourself|this)( app)? (as )?(the |my |a )?(phone's |default )*(digital |voice )?assistant( app)?|(open |change |choose |set |show )?(the |my )?(default )?digital assistant( app)?( settings?)?|(open |change |choose |set |show )?(the |my )?default assistant( app)?( settings?)?")) return new OneShot(Kind.ASSISTANT);
        if ((m = p("^(?:open |show |go to )?(?:the |my |talkpoint )?(controls?|control screen|controls page|speed|microphone log|mic log|missed sentences|sentence tester|features?|switches|status)$").matcher(t)).matches() && !t.equals("speed") && !t.equals("status")
                || is(t, "(open|show|change|choose|pick|select|switch) (the |my |your )?(ai )?models?( screen| settings| list)?|(the |my )?ai models?( screen| settings| list)?|(use|try) (another|a different) (ai )?model|(find|look for|scan for|search for) (ai |new |ai )models|(try|test) (a )?sentences?|(make|save|create|take) (a |my )?backup|back up (talkpoint|my (talkpoint|data|settings))|restore (a |my |the )?backup")) {
            o = new OneShot(Kind.CONTROLS);
            o.app = t.contains("model") ? "model" : t.contains("back") ? "backup" : t.contains("sentence") && !t.contains("missed") ? "try" : t.contains("missed") ? "missed" : t.contains("log") ? "mic" : t.contains("speed") ? "speed" : "";
            return o;
        }
        // [feature: glass island] "Turn on the dynamic island", "go back to the capsule"
        if ((m = p("^(?:(?:(?:turn|switch) (on|off)|(enable|disable)|(show|use|bring back|start|activate|give me|go back to|switch to|change to)|(hide|remove|stop|close|get rid of|deactivate)) (?:the |my |a |your )?(?:(?:dynamic|dynamics|dynamite|dynamo) (?:island|islands|ireland|highland)|glass island|(?:clear |liquid )?glass circle)"
                + "|(?:turn|switch) (?:the |my )?(?:dynamic|glass) island (on|off)|(?:the |my )?(?:dynamic|glass) island (on|off))(?: feature| switch| mode| notification| widget)?$").matcher(t)).matches()) {
            o = new OneShot(Kind.FEATURE);
            o.text = "dynamic island";
            o.on = "on".equals(m.group(1)) || "enable".equals(m.group(2)) || m.group(3) != null || "on".equals(m.group(5)) || "on".equals(m.group(6));
            return o;
        }
        if (is(t, "(?:show|use|bring back|give me|go back to|switch(?: back)? to|change(?: back)? to|turn on|i want) (?:the |my |a |your )?(?:(?:small|usual|old|black|plain|normal|little|simple|previous|first) )*(?:capsule|pill)(?: shaped?)?(?: thing| thingy| one| again| notification| widget)?")) {
            o = new OneShot(Kind.FEATURE);
            o.text = "dynamic island";
            return o;
        }
        // [feature: glass island] "switch to frosted glass" is the switch "Clear glass" the other way round
        if ((m = p("^(?:(?:(?:turn|switch) (on|off)|(enable|disable)|use|(?:switch|change|turn|move)(?: it| the glass| the island| the dynamic island)?(?: back)? to|go(?: back)? to|bring back) (?:the |my |a )?(clear|frosted)(?: glass)(?: island| look| texture)?(?: again)?(?: feature| switch)?"
                + "|make (?:the |my )?(?:glass|island|dynamic island) (clear|frosted)(?: again)?)$").matcher(t)).matches()) {
            o = new OneShot(Kind.FEATURE);
            o.text = "clear glass";
            o.on = "clear".equals(m.group(3) != null ? m.group(3) : m.group(4)) != ("off".equals(m.group(1)) || "disable".equals(m.group(2)));
            return o;
        }
        // [feature: media filter] "Turn off the media filter", "stop listening to the music"
        if ((m = p("^(?:(?:turn|switch) (on|off) |(enable|use|start) |(disable|stop) )(?:the |my |your )?(?:media|music|echo|sound|reels?) (?:filter|filtering)(?: feature| switch)?$").matcher(t)).matches()
                || (m = p("^(on|off|)(enable|)(disable|)stop (?:listening|reacting) to (?:the |my |any )?(?:music|media|reels?|videos?|songs?|lyrics|captions)$").matcher(t)).matches()) {
            o = new OneShot(Kind.FEATURE);
            o.text = "media filter";
            o.on = !"off".equals(m.group(1)) && !"disable".equals(m.group(3)) && !"stop".equals(m.group(3));
            return o;
        }
        if ((m = p("^(?:(turn|switch) (on|off)|(enable|disable)) (?:the |my )?(.+?) (?:feature|switch)$").matcher(t)).matches()) {
            o = new OneShot(Kind.FEATURE);
            o.text = m.group(4);
            o.on = "on".equals(m.group(2)) || "enable".equals(m.group(3));
            return o;
        }
        // People who are always asked about
        if ((m = p("^(?:always )?(?:ask|check with|confirm with)(?: me)?(?: twice| first| again)* before (?:messaging|texting|calling|contacting|sending(?: anything| a message| messages)? to|you (?:message|text|call)) (.+)$").matcher(s)).matches()
                || (m = p("^(?:mark|set|add) (.+?) as (?:an? )?(?:important|vip|v i p|professor|teacher|boss)(?: person| contact)?$").matcher(s)).matches()
                || (m = p("^(.+?) is (?:an? |my )?(?:important|vip|very important)(?: person| contact)?$").matcher(s)).matches()) {
            if (w.person(m.group(1)) >= Names.MAYBE) { o = new OneShot(Kind.IMPORTANT); o.who = m.group(1); o.on = true; return o; }
        }
        if ((m = p("^(?:stop asking|don't ask)(?: me)?(?: twice| first)? (?:before (?:messaging|texting|calling)|about) (.+)$").matcher(s)).matches() || (m = p("^(.+?) (?:is not|isn't) (?:important|vip|an important person)(?: anymore)?$").matcher(s)).matches()
                || (m = p("^(?:unmark|remove) (.+?) (?:from|as) (?:the |my )?(?:important|vip)(?: people| list| person)?$").matcher(s)).matches()) {
            if (w.person(m.group(1)) >= Names.MAYBE) { o = new OneShot(Kind.IMPORTANT); o.who = m.group(1); return o; }
        }

        // Exams: like class mode, and the phone makes no sound at all
        String exam = "(?:(?:turn on |start )?exam (?:mode|lock)|i have (?:an? |my )?(?:exam|test|viva)|i'm (?:in|writing) (?:an? |my )?(?:exam|test)|i am (?:in|writing) (?:an? |my )?(?:exam|test))(?: now)?(?: on)?";
        if ((m = p("^" + exam + "(?: for (?:the next |about )?(\\d+|[a-z]+(?: [a-z]+)?) (minutes?|mins?|hours?|hrs?))?$").matcher(t)).matches() && (m.group(1) != null || t.contains("exam mode") || t.contains("exam lock"))) {
            int v = m.group(1) == null ? 180 : m.group(1).equals("half an") ? 30 : amount(m.group(1));
            if (v < 1) return null;
            o = new OneShot(Kind.CLASS);
            o.app = "exam";
            o.n = m.group(1) != null && m.group(2).startsWith("h") && !m.group(1).equals("half an") ? v * 60 : v;
            return o;
        }
        if ((m = p("^" + exam + " (?:till|until|to|upto|up to) (.+)$").matcher(s)).matches()) {
            int[] at = clock(m.group(1));
            if (at == null) return null;
            o = new OneShot(Kind.CLASS);
            o.app = "exam";
            o.hour = at[0]; o.minute = at[1]; o.on = at[2] == 1;
            return o;
        }

        // Class mode
        if (is(t, "(turn off|stop|end|cancel|clear|delete|forget) (class mode|my (class )?timetable|my classes)|class mode off|class (is )?over")) {
            o = new OneShot(Kind.CLASS);
            o.app = t.contains("timetable") || t.contains("classes") ? "clear" : "off";
            return o;
        }
        String subject = "(?:(?:turn on |start )?class mode|i'm in class|i am in class|i have (?:a )?class|i'm in a (?:meeting|lecture)|i am in a (?:meeting|lecture)|pause(?: yourself| talkpoint| listening| the microphone)?|stop listening|(?:go to )?sleep|be quiet)";
        if ((m = p("^" + subject + "(?: on)? for (?:the next |about )?(\\d+|[a-z]+(?: [a-z]+)?) (minutes?|mins?|hours?|hrs?)$").matcher(t)).matches()) {
            int v = m.group(1).equals("half an") ? 30 : amount(m.group(1));
            if (v < 1) return null;
            o = new OneShot(Kind.CLASS);
            o.n = m.group(2).startsWith("h") && !m.group(1).equals("half an") ? v * 60 : v;
            return o;
        }
        if ((m = p("^" + subject + "(?: on)? (?:till|until|to|upto|up to) (.+)$").matcher(s)).matches()) {
            int[] at = clock(m.group(1));
            if (at == null) return null;
            o = new OneShot(Kind.CLASS);
            o.hour = at[0]; o.minute = at[1]; o.on = at[2] == 1;
            return o;
        }
        if (is(t, "(turn on |start )?class mode( on)?|i'm in class|i am in class")) { o = new OneShot(Kind.CLASS); o.n = 60; return o; }
        if ((m = p("^(?:i have |my |add )?(?:a )?(?:class|classes|college|lectures?)(?: is| are)?(?: on| every)? ?((?:every ?day|daily|weekdays?|" + DAY + "(?:(?:,| and|, and)? " + DAY + ")*))?(?: is| are)? from (.+?) (?:to|till|until) (.+?)(?: on| every)? ?(every ?day|daily|weekdays?|" + DAY + "(?:(?:,| and|, and)? " + DAY + ")*)?$").matcher(s)).matches()) {
            int[] a = clock(m.group(2)), b = clock(m.group(3));
            String days = m.group(1) != null ? m.group(1) : m.group(4);
            if (a == null || b == null || days == null) return null;
            // "from 9 to 4": the end is after the start.
            if (b[2] == 0 && b[0] < 12 && b[0] * 60 + b[1] <= a[0] * 60 + a[1]) b[0] += 12;
            if (a[2] == 0 && a[0] < 7) { a[0] += 12; if (b[0] < 12) b[0] += 12; }
            if (b[0] * 60 + b[1] <= a[0] * 60 + a[1]) return null;
            o = new OneShot(Kind.CLASS);
            o.app = "weekly";
            o.text = days(days);
            o.hour = a[0]; o.minute = a[1]; o.endHour = b[0]; o.endMinute = b[1];
            return o;
        }

        // Someone's last message, read aloud
        if ((m = p("^(?:read|read me|read out|show me|play)(?: the)? (?:last|latest|newest|recent) (?:messages?|text|msg|whatsapp)(?: message)? (?:from|by|of) (.+)$").matcher(s)).matches()
                || (m = p("^(?:read|read me|read out)(?: my)? (.+?)(?:'s)? (?:(?:last|latest|newest|recent) )?(?:messages?|text|msg)$").matcher(s)).matches()
                || (m = p("^what did (.+?) (?:say|text|send|message|write)(?: me)?$").matcher(s)).matches()
                || (m = p("^(?:is there |are there )?any (?:new )?(?:messages?|texts?) from (.+)$").matcher(s)).matches()) {
            if (w.person(m.group(1)) >= Names.MAYBE) { o = new OneShot(Kind.LAST_MESSAGE); o.who = m.group(1).replaceFirst("(?i)'s$", ""); return o; }
        }

        // Notes
        if (is(t, "(read|show|open|what are|list)( me)? my notes|my notes")) return new OneShot(Kind.NOTES);
        if (is(t, "(clear|delete|remove)( all)? my notes")) { o = new OneShot(Kind.NOTES); o.app = "clear"; return o; }
        if (is(t, "(delete|remove|clear) (my |the )?last note")) { o = new OneShot(Kind.NOTES); o.app = "last"; return o; }
        if ((m = p("^(?:(?:make|take|write|add|save) (?:a |down a )?(?:note|quick note)(?: of| to self)?(?: that| saying)?|note(?: down)?(?: that)?|remember(?: that)?)[ :,]+(.+)$").matcher(s)).matches()) {
            if (is(Fuzzy.normalize(m.group(1)), "(me|when|the time|him|her|to)( .*)?")) return null;
            o = new OneShot(Kind.NOTE);
            o.text = Character.toUpperCase(m.group(1).charAt(0)) + m.group(1).substring(1);
            return o;
        }
        // Lists
        if ((m = p("^(?:add|put) (.+?) (?:to|on|in) (?:my |the )(?:(.+?) )?list$").matcher(s)).matches()) { o = new OneShot(Kind.LIST_ADD); o.text = m.group(1); o.app = listName(m.group(2)); return o; }
        if ((m = p("^(?:remove|delete|take|cross|tick) (?:off )?(.+?) (?:off|from) (?:my |the )?(?:(.+?) )?list$").matcher(s)).matches()) { o = new OneShot(Kind.LIST_REMOVE); o.text = m.group(1); o.app = listName(m.group(2)); return o; }
        if ((m = p("^(?:clear|empty|delete) (?:my |the )?(?:(.+?) )?list$").matcher(s)).matches()) { o = new OneShot(Kind.LIST_CLEAR); o.app = listName(m.group(1)); return o; }
        if ((m = p("^(?:read|read me|show|show me|open|what's on|what is on|what's in|check) (?:my |the )?(?:(.+?) )?list$").matcher(s)).matches()) { o = new OneShot(Kind.LIST_READ); o.app = listName(m.group(1)); return o; }

        if ((o = whichVolume(t, s)) != null) return o;

        // Brightness, said the same ways as volume
        if (is(t, ".*\\bbright(ness|er|en)?\\b.*|.*\\bdim(mer)?\\b.*|.*\\bscreen (light|darker)\\b.*")) {
            String v = t.replaceAll("\\b(?:the |my )?(?:screen|display|phone) brightness\\b", "brightness").replaceAll("\\bbrightness (?:of|on) (?:the |my )?(?:screen|display|phone)\\b", "brightness")
                    .replaceAll("\\b(?:the |my )?(?:screen|display)\\b(?: light)?", "it").replace("brightness", "volume").replaceAll("\\bbrighter\\b", "louder").replaceAll("\\b(dimmer|darker)\\b", "quieter").replaceAll("^dim (?:it )?by ", "turn down it by ").replaceAll("^brighten (?:it )?by ", "turn up it by ").replaceAll("^brighten it$", "louder").replaceAll("^dim it$", "quieter");
            OneShot k = small(v, s);
            if (k == null || k.kind != Kind.VOLUME) return null;
            o = new OneShot(Kind.BRIGHTNESS);
            o.n = k.n; o.app = k.app; o.text = k.text;
            return o;
        }
        return null;
    }

    private static final String STREAM = "(alarms?|alarm clock|notifications?|ring ?tones?|ringer|ringing|ring|phone calls?|voice calls?|in ?calls?|calls?|media|music|system|all|everything|every)";

    /** "increase the alarm volume by 5%", "mute notifications": which of the phone's volumes. Without a name it's the main one. */
    private static OneShot whichVolume(String t, String s) {
        if (is(t, "(what's|what is|what are|tell me|check|show)( all)?( the| my)* (volumes?|volume levels?|sound levels?)( at| now)?|how loud is (it|my phone)|volume levels?")) {
            OneShot o = new OneShot(Kind.INFO);
            o.app = "volume";
            return o;
        }
        if (!is(t, ".*\\b(volumes?|louder|quieter|softer|mute|unmute|silence|loud|awaaz)\\b.*")) {
            // "ringtone down by 10%", "set the alarm to 80 percent": the word volume is left out.
            Matcher q = p("^((?:increase|decrease|reduce|raise|lower|set|put|turn (?:up|down)) )?(?:the |my )?(ring ?tones?|ringer|media|alarms?|notifications?)((?: (?:up|down))?(?: (?:by|to|at))? \\d{1,3}(?: percent)?| up| down)$").matcher(t);
            if (!q.matches() || q.group(3).matches(".*\\d.*") && !s.contains("%") && !t.contains("percent")) return null;
            t = (q.group(1) == null ? "" : q.group(1)) + q.group(2) + " volume" + q.group(3);
        }
        Matcher m = p("\\b(?:(?:of|for|on) )?(?:the |my |your )?" + STREAM + "(?:'s)?(?: of (?:the |my )?(?:phone|volumes?))?(?=$| )").matcher(t);
        if (!m.find()) return null;
        String w = m.group(1), who = w.startsWith("alarm") ? "alarm" : w.startsWith("notif") ? "notification" : w.startsWith("ring") ? "ringtone"
                : w.contains("call") ? "call" : is(w, "all|every|everything") ? "all" : "media";
        String v = (t.substring(0, m.start()) + "@" + t.substring(m.end())).replace("volumes", "volume");
        // "make the ringtone louder": the name stands for "it". "alarm volume up": it's just a label.
        v = v.contains("volume") || is(v, "(un)?mute @|silence @") ? v.replace("@", " ") : v.replace("@", "it");
        v = v.replaceAll("\\b(?:the|my) (?=volume)", "").replaceAll("\\s+", " ").trim();
        OneShot k = small(v, s);
        if (k == null && is(v, "volume (up|down)")) { k = new OneShot(Kind.VOLUME); k.app = v.endsWith("up") ? "up" : "down"; }
        if (k == null || k.kind != Kind.VOLUME) return null;
        k.who = who;
        return k;
    }

    private static String listName(String s) {
        String n = s == null ? "" : Fuzzy.normalize(s);
        return n.isEmpty() || n.equals("to do") || n.equals("todo") ? (n.isEmpty() ? "shopping" : "to do") : n;
    }

    /** "weekdays" to "23456": Calendar's day numbers, Sunday is 1. */
    static String days(String s) {
        String t = s.toLowerCase(Locale.ROOT);
        if (is(t, "every ?day|daily")) return "1234567";
        if (t.startsWith("weekday")) return "23456";
        String[] n = {"sun", "mon", "tues", "wednes", "thurs", "fri", "satur"};
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 7; i++) if (t.contains(n[i] + "day")) b.append(i + 1);
        return b.toString();
    }

    private static OneShot to(String who, String msg, boolean sms) {
        msg = msg.trim().replaceFirst("(?i)^(?:saying that|saying|that says|to say)[ ,:]+", "")
                .replaceFirst("(?i)^that (?=(?:i|i'm|i'll|i've|i'd|we|we're|we'll|he|she|they|it's|the|my|you|there|his|her|our|dinner|lunch)\\b)", "").trim();
        OneShot o = new OneShot(msg.isEmpty() && !sms ? Kind.CHAT : sms ? Kind.SMS : Kind.MESSAGE);
        o.who = who.trim();
        o.text = msg.isEmpty() ? "" : Character.toUpperCase(msg.charAt(0)) + msg.substring(1);
        return o;
    }

    private static OneShot chat(String s, World w) {
        Matcher m;
        String who = null;
        boolean sure = true;        // WhatsApp was named, so it needn't be a saved contact (groups)
        if ((m = CHAT1.matcher(s)).matches() || (m = CHAT2.matcher(s)).matches() || (m = CHAT5.matcher(s)).matches()
                || (m = CHAT6.matcher(s)).matches() || (m = CHAT7.matcher(s)).matches() || (m = CHAT3.matcher(s)).matches()) who = m.group(1);
        else if ((m = CHAT4.matcher(s)).matches() || (m = HINDI_CHAT.matcher(s)).matches()) { who = m.group(1); sure = s.toLowerCase(Locale.ROOT).endsWith("chat"); }
        if (who == null) return null;
        who = who.replaceFirst("(?i)^(?:my|the) ", "").replaceFirst("(?i)'s$", "").trim();
        if (who.isEmpty() || is(Fuzzy.normalize(who), "chats?|messages?|settings|status|a|new|all|it|this")) return null;
        if (!sure && w.person(who) < Names.SURE) return null;
        OneShot o = new OneShot(Kind.CHAT);
        o.who = who;
        return o;
    }

    private static OneShot call(String s, World w) {
        Matcher m;
        String who, how;
        if ((m = HINDI_CALL.matcher(s)).matches()) { who = m.group(1); how = m.group(2) == null ? "" : m.group(2); }
        else if ((m = MAKE_CALL.matcher(s)).matches()) { who = m.group(2); how = s.substring(0, m.start(2)) + (m.group(3) == null ? "" : m.group(3)); }
        else if ((m = GIVE_CALL.matcher(s)).matches()) { who = m.group(1); how = m.group(2) + (m.group(3) == null ? "" : m.group(3)); }
        else if ((m = CALL.matcher(s)).matches()) { who = m.group(2); how = s.substring(0, m.start(2)) + (m.group(3) == null ? "" : m.group(3)); }
        else return null;
        how = how.toLowerCase(Locale.ROOT);
        OneShot o = new OneShot(Kind.CALL);
        o.app = how.contains("video") ? "video" : how.contains("whatsapp") ? "whatsapp" : "phone";
        String digits = who.replaceAll("[ +()-]", "");
        if (is(digits, "\\d{3,15}")) { o.who = who.replaceAll("[ ()-]", ""); o.app = "phone"; return o; }
        if (is(Fuzzy.normalize(who), "(it|that|this|me|him|her|them|back|you|us|off|for|now)( .*)?")) return null;
        if (w.person(who) < 0.9 && (NOT_PEOPLE.matcher(who).matches() || who.split(" ").length > 3)) return null;
        o.who = who.replaceFirst("(?i)^my ", "");
        return o;
    }

    private static OneShot remind(String s) {
        Matcher m = p("^remind me (.+)$").matcher(s);
        if (!m.matches()) return null;
        String rest = m.group(1).trim();
        String in = "in (?:about )?(\\d+|[a-z]+(?: [a-z]+)?) (minutes?|mins?|hours?|hrs?)";
        OneShot o = new OneShot(Kind.REMIND);
        Matcher k;
        if ((k = p("^" + in + "(?: to| about| that)? (.+)$").matcher(rest)).matches()) o.text = k.group(3);
        else if ((k = p("^(?:to |about |that )?(.+?) " + in + "$").matcher(rest)).matches()) {
            o.text = k.group(1);
            int v = amount(k.group(2));
            if (v < 1) return null;
            o.n = k.group(3).toLowerCase(Locale.ROOT).startsWith("h") ? v * 60 : v;
            return o;
        } else k = null;
        if (k != null) {
            int v = amount(k.group(1));
            if (v < 1) return null;
            o.n = k.group(2).toLowerCase(Locale.ROOT).startsWith("h") ? v * 60 : v;
            return o;
        }
        String when = null;
        if ((k = p("^(?:today |tonight |tomorrow )?at (.+?) (?:to|about|that) (.+)$").matcher(rest)).matches()) { when = k.group(1); o.text = k.group(2); }
        else if ((k = TIME_TAIL.matcher(rest.replaceFirst("(?i)^(?:to|about|that) ", ""))).matches()) { o.text = k.group(1); when = k.group(2); }
        if (when == null) return null;
        int[] at = clock(when);
        if (at == null) return null;
        o.hour = at[0];
        o.minute = at[1];
        o.on = at[2] == 1;                          // am or pm was said
        if (p("\\btomorrow\\b").matcher(rest).find()) o.app = "tomorrow";
        o.text = o.text.replaceFirst("(?i) (?:today|tonight|tomorrow)$", "");
        return o;
    }

    private static int amount(String s) {
        String t = Fuzzy.normalize(s);
        if (t.equals("a") || t.equals("an")) return 1;
        return Fuzzy.number(t);
    }

    /** {hour, minute, 1 if am or pm was said}, or null. */
    static int[] clock(String words) {
        String c = clockWords(words.toLowerCase(Locale.ROOT));
        Matcher m = Pattern.compile("^(?:at )?(\\d{1,2})(?:[:. ](\\d{2}))?\\s*(?:o'?clock\\s*)?(a\\.? ?m\\.?|p\\.? ?m\\.?|in the morning|in the evening|in the afternoon|at night|tonight)?(?: today| tomorrow)?$").matcher(c.trim());
        if (!m.matches()) return null;
        int h = Integer.parseInt(m.group(1)), min = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        String ap = m.group(3) == null ? "" : m.group(3);
        boolean pm = ap.startsWith("p") || ap.contains("evening") || ap.contains("afternoon") || ap.contains("night");
        boolean am = ap.startsWith("a") && !pm || ap.contains("morning");
        if (pm && h < 12) h += 12;
        if (am && h == 12) h = 0;
        return h > 23 || min > 59 ? null : new int[] {h, min, pm || am || h > 12 ? 1 : 0};
    }

    /** "quarter past seven" to "7:15", "half past 6" to "6:30", "seven thirty" to "7:30". */
    static String clockWords(String s) {
        String[] n = {"twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven"};
        for (int i = 0; i < n.length; i++) s = s.replaceAll("\\b" + n[i] + "\\b", String.valueOf(i == 0 ? 12 : i));
        s = s.replaceAll("\\bhalf past (\\d{1,2})\\b", "$1:30").replaceAll("\\b(?:a )?quarter past (\\d{1,2})\\b", "$1:15");
        Matcher m = Pattern.compile("\\b(?:a )?quarter to (\\d{1,2})\\b").matcher(s);
        if (m.find()) {
            int h = Integer.parseInt(m.group(1));
            s = s.substring(0, m.start()) + (h == 1 ? 12 : h - 1) + ":45" + s.substring(m.end());
        }
        return s.replaceAll("\\b(\\d{1,2}) (?:thirty|30)\\b", "$1:30").replaceAll("\\b(\\d{1,2}) (?:fifteen|15)\\b", "$1:15")
                .replaceAll("\\b(\\d{1,2}) (?:forty[ -]?5|45)\\b", "$1:45");
    }

    /** Short commands that must be exactly this, so ordinary talk doesn't set them off. */
    private static OneShot small(String t, String s) {
        Matcher m;
        OneShot o;
        if (is(t, "again|do (it|that) again|repeat|repeat that|one more time|once more|phir se|ek baar aur")) return new OneShot(Kind.AGAIN);
        // Music and video
        String media = "(?: the| my| this)?(?: (?:music|song|songs|video|playback|track|podcast))";
        String key = is(t, "pause|pause it|(?:pause|stop)" + media + "|gaana band karo|music band karo") ? "pause"
                : is(t, "(?:play|resume|unpause|continue)" + media + "|unpause|resume playing|gaana chalao|music chalao") ? "play"
                : is(t, "(?:next|skip|play the next|play next|skip to the next)(?: this| the)?(?: (?:song|track|video|one|episode))|skip|agla gaana(?: chalao)?") ? "next"
                : is(t, "(?:previous|last|play the previous|play the last)(?: (?:song|track|video|episode))|(?:the )?previous one|pichla gaana(?: chalao)?") ? "previous" : null;
        if (key != null) { o = new OneShot(Kind.MEDIA); o.app = key; return o; }
        // [feature: media filter] There the next one comes with a swipe. "Reel" is mostly heard as "real".
        String reel = "(?:reels?|real|rail|riel|wheel|shorts?|clip)", way = is(t, "(?:(?:(?:go|swipe|scroll|move) to |show me |show |play )?(?:the )?next|another|skip(?: this| the| to the next)?) " + reel) ? "next"
                : is(t, "(?:(?:(?:go|go back|swipe|scroll|move) to |show me |show |play )?(?:the )?(?:previous|last)|go back (?:one|a)) " + reel) ? "previous" : null;
        if (way != null) { o = new OneShot(Kind.MEDIA); o.app = way; o.text = "reel"; return o; }
        String it = is(t, "(?:pause|stop|freeze) (?:the |this |my )?" + reel) ? "pause" : is(t, "(?:resume|unpause|continue) (?:the |this |my )?" + reel + "|play (?:the |this )" + reel) ? "play" : null;
        if (it != null) { o = new OneShot(Kind.MEDIA); o.app = it; return o; }
        if ((o = seek(t)) != null) return o;
        // Volume and ringing
        if ((o = volumeStep(t, s)) != null) return o;
        if (is(t, "(?:mute|silence)(?: it| the)?(?: phone| sound| music| volume| video)?|awaaz band karo")) { o = new OneShot(Kind.VOLUME); o.n = 0; return o; }
        if (is(t, "unmute(?: it| the)?(?: phone| sound| music| volume| video)?")) { o = new OneShot(Kind.VOLUME); o.n = 40; return o; }
        if (is(t, "(?:full|max|maximum) volume|(?:set |turn |put )?(?:the )?volume (?:to |on |at )?(?:full|max|maximum)|awaaz full karo")) { o = new OneShot(Kind.VOLUME); o.n = 100; return o; }
        if (is(t, "(?:turn|make) (?:it|this) up|make it louder|louder|turn up (?:the )?volume|turn (?:the )?volume up|increase (?:the )?volume|volume badhao|awaaz badhao")) { o = new OneShot(Kind.VOLUME); o.app = "up"; return o; }
        if (is(t, "(?:turn|make) (?:it|this) down|make it quieter|quieter|turn down (?:the )?volume|turn (?:the )?volume down|(?:decrease|reduce|lower) (?:the )?volume|volume kam karo|awaaz kam karo")) { o = new OneShot(Kind.VOLUME); o.app = "down"; return o; }
        if ((m = p("^(?:set |turn |put )?(?:the )?volume (?:to |at )?([a-z0-9 ]+?)( percent)?$").matcher(t)).matches()) {
            int v = m.group(1).equals("half") ? 50 : m.group(1).matches("up|down|one hundred|a hundred") ? (m.group(1).endsWith("hundred") ? 100 : -1) : Fuzzy.number(m.group(1));
            boolean percent = m.group(2) != null || s.contains("%");
            if (v >= 0) { o = new OneShot(Kind.VOLUME); o.n = Math.min(100, v <= 10 && !percent ? v * 10 : v); return o; }
        }
        if (is(t, "(?:(?:put|set|turn|switch) )?(?:the |my )?(?:phone )?(?:on |to |on to )?(vibrate|vibration)(?: mode)?(?: on)?")) { o = new OneShot(Kind.RINGER); o.app = "vibrate"; return o; }
        if (is(t, "(?:(?:put|set|turn|switch) )?(?:the |my )?(?:phone )?(?:on |to |on to )?(?:ring|ringing|ringer|normal|sound)(?: mode)(?: on)?")) { o = new OneShot(Kind.RINGER); o.app = "ring"; return o; }
        if (is(t, "(?:(?:put|set|turn|switch|keep) )?(?:the |my )?(?:phone )?(?:on |to |on to )?silent(?: mode)?(?: on)?|phone silent karo")) { o = new OneShot(Kind.RINGER); o.app = "silent"; return o; }
        if (is(t, "(?:turn off|switch off|stop|take (?:my |the )?phone off|get off|leave) silent(?: mode)?|silent mode off|(?:turn|take|switch) (?:my |the )?(?:phone )?off silent(?: mode)?")) { o = new OneShot(Kind.RINGER); o.app = "ring"; return o; }
        // Quick answers, also spoken
        if (is(t, "(?:what's|what is|tell me|check)(?: the)? time(?: is it)?(?: now)?|what time is it(?: now)?|(?:abhi )?(?:time kya hua|kitne baje|time kya)(?: hai| hain)?")) { o = new OneShot(Kind.INFO); o.app = "time"; return o; }
        if (is(t, "(?:what's|what is|tell me)(?: the| today's)? (?:date|day)(?: today| is it)?|what (?:day|date) is it(?: today)?|(?:aaj )?(?:kya )?(?:date|tarikh) (?:kya )?hai")) { o = new OneShot(Kind.INFO); o.app = "date"; return o; }
        if (is(t, "how much (?:battery|charge)(?: do i have| is left| left| is there)*|(?:what's|what is|check)(?: my| the)? battery(?: level| percentage| status| at)?|battery (?:level|percentage|percent|status)|battery kitni hai|how's my battery")) { o = new OneShot(Kind.INFO); o.app = "battery"; return o; }
        String sum = sum(s);
        if (sum != null) { o = new OneShot(Kind.INFO); o.app = "sum"; o.text = sum; return o; }
        // Camera, screen, housekeeping
        if (is(t, "(?:take|click|capture|snap)(?: a| my| the)? (?:photo|picture|pic|snap)|photo (?:lo|kheencho|khicho)")) { o = new OneShot(Kind.PHOTO); o.app = "photo"; return o; }
        if (is(t, "(?:take|click|capture|snap)(?: a| my)? selfie|selfie (?:lo|kheencho|khicho)")) { o = new OneShot(Kind.PHOTO); o.app = "selfie"; return o; }
        if (is(t, "(?:record|shoot|take|start recording|start)(?: a)? video(?: recording)?")) { o = new OneShot(Kind.PHOTO); o.app = "video"; return o; }
        if (is(t, "(?:close|clear|kill)(?: all| all the| all my| the| my)* (?:apps|open apps|recent apps|background apps|recents)|sab(?:hi)? apps? band karo")) return new OneShot(Kind.CLOSE_APPS);
        if (is(t, "(?:clear|dismiss|remove)(?: all| all the| all my| the| my)* notifications?")) return new OneShot(Kind.CLEAR_NOTIFICATIONS);
        if ((m = p("^read(?: me)?(?: out)?(?: the| my| this| these)*(?: (screen|page|messages?|chat|it|out|notifications?|article))?(?: out)?(?: loud| aloud| to me)?$").matcher(t)).matches() && !t.equals("read")) {
            o = new OneShot(Kind.READ);
            o.app = m.group(1) != null && m.group(1).startsWith("notif") ? "notifications" : "screen";
            return o;
        }
        String net = "(wi ?fi|bluetooth)";
        if ((m = p("^(?:turn|switch|put) (on|off)(?: the| my)? " + net + "$").matcher(t)).matches()) return flip(m.group(2), m.group(1).equalsIgnoreCase("on"));
        if ((m = p("^(?:turn |switch |put )?(?:the |my )?" + net + " (on|off|chalu|band|bandh)(?: karo| kar do)?$").matcher(t)).matches()) return flip(m.group(1), m.group(2).toLowerCase(Locale.ROOT).matches("on|chalu"));
        if ((m = p("^(?:disable|enable)(?: the| my)? " + net + "$").matcher(t)).matches()) return flip(m.group(1), t.startsWith("enable"));
        // Typing into the chat that is open
        if ((m = p("^(?:type|write) (.+?),? and send(?: it)?$").matcher(s)).matches() || (m = p("^reply(?: with| saying| that)?[ ,:]+(.+?)(?: and send(?: it)?)?$").matcher(s)).matches()) {
            o = new OneShot(Kind.TYPE_SEND);
            o.text = Character.toUpperCase(m.group(1).charAt(0)) + m.group(1).substring(1);
            return o;
        }
        if ((m = p("^(?:open|go to|visit|browse to) (?:the website |the site |website )?((?:[a-z0-9-]+(?:\\.| dot ))+(?:com|in|org|net|io|co|ai|dev|gov|edu|me|app)(?:(?:\\.| dot )in)?)$").matcher(s)).matches()) {
            o = new OneShot(Kind.SITE);
            o.text = m.group(1).toLowerCase(Locale.ROOT).replace(" dot ", ".").replace(" ", "");
            return o;
        }
        return null;
    }

    private static final String SPAN = "(\\d+|[a-z]+(?: (?!sec|min)[a-z]+)?) (seconds?|secs?|minutes?|mins?)";
    private static final Pattern SEEK = p("^(rewind|go back|jump back|skip back|seek back|move back|go backwards?|fast forward|forward|skip ahead|skip forward|skip|jump ahead|jump forward|go forward|go ahead|seek forward|move forward)(?: it| this| that)?(?: (?:the |my |this )?(?:song|video|music|track|podcast|movie))?(?: by)? " + SPAN + "$");
    private static final Pattern SEEK_LAST = p("^(?:go |jump |skip |move |take it )?" + SPAN + " (back|backwards?|behind|ahead|forwards?|peeche|piche|aage)(?: karo| jao)?$");
    private static final Pattern SEEK_BIT = p("^(rewind|fast forward)(?: it| this| that)?(?: (?:the |my |this )?(?:song|video|music|track|podcast|movie))?( a (?:bit|little|little bit|lot))?$");

    /** "rewind 30 seconds", "skip ahead a minute". n is in seconds. */
    private static OneShot seek(String t) {
        Matcher m;
        String way, much, unit;
        if ((m = SEEK.matcher(t)).matches()) { way = m.group(1); much = m.group(2); unit = m.group(3); }
        else if ((m = SEEK_LAST.matcher(t)).matches()) { way = m.group(3); much = m.group(1); unit = m.group(2); }
        else if ((m = SEEK_BIT.matcher(t)).matches()) { way = m.group(1); much = m.group(2) != null && m.group(2).endsWith("lot") ? "60" : "10"; unit = "s"; }
        else return null;
        int v = is(much, "half a|half") && unit.startsWith("m") ? -30 : much.equals("a couple of") ? 2 : amount(much);
        if (v == -30) v = 30; else if (v < 1) return null; else if (unit.startsWith("m")) v *= 60;
        if (v > 3600) return null;
        OneShot o = new OneShot(Kind.SEEK);
        o.app = is(way, "rewind|.*back.*|behind|peeche|piche") ? "back" : "ahead";
        o.n = v;
        return o;
    }

    private static final String LOUDER = "increase|raise|boost|bump up|bump|turn up|crank up|push up|up|badhao|badha do|badha";
    private static final String SOFTER = "decrease|reduce|lower|turn down|bring down|drop|cut|cut down|down|kam karo|kam kar do|kam|ghatao|ghata do";
    private static final String SOUND = "(?:(?:the|my|media|music|phone|phone's|video) )*(?:volume|sound|audio|awaaz|awaz)";
    private static final String AMOUNT = "([a-z0-9 ]+?|a (?:little |tiny |wee )?bit(?: more)?|a little(?: bit)?(?: more)?|slightly|a lot|loads|a touch)( percentage points?| percentage| percent| per cent| points?| steps?| notches| notch| levels?)?";
    private static final Pattern[] BY = {
            p("^(" + LOUDER + "|" + SOFTER + ") " + SOUND + "(?: up| down)?(?: by)? " + AMOUNT + "$"),              // increase volume by 5%
            p("^(" + LOUDER + "|" + SOFTER + ") (?:it|this|that) by " + AMOUNT + "$"),                                // turn up it by 5
            p("^(?:turn|bring|put|make|take|push|move) (?:" + SOUND + "|it|this) (up|down|louder|quieter|softer|lower|higher)(?: by)? " + AMOUNT + "$"),
            p("^" + SOUND + " (up|down|badhao|kam karo|increase|decrease|louder|lower|higher)(?: by)? " + AMOUNT + "$"),   // volume up 5
            p("^(louder|quieter|softer)(?: by)? " + AMOUNT + "$"),                                                    // quieter by 10%
    };
    private static final Pattern[] BY_AMOUNT_FIRST = {
            p("^" + SOUND + "(?: ko)? " + AMOUNT + " (up|down|more|less|higher|lower|louder|quieter|increase|decrease|reduce|badhao|badha do|kam karo|kam kar do|kam|ghatao|zyada)(?: karo| kar do)?$"),
            p("^(?:make it |make this |turn it )?" + AMOUNT + " (louder|quieter|softer|higher|lower|more volume|less volume)$"),
            p("^(?:increase|decrease|reduce) " + AMOUNT + " (?:of )?(volume)$"),
    };

    /** "increase the volume by 5%": up or down from where it is now. n is how much, app is up or down. */
    private static OneShot volumeStep(String t, String s) {
        String t2 = t.replaceAll("^(?:a )?(?:little|bit) ", "a little ");
        // "increase the volume to 40" is a level, not a step.
        Matcher m = p("^(?:" + LOUDER + "|" + SOFTER + "|set|put|make|turn|bring|take)(?: up| down)? (?:" + SOUND + "|it)(?: up| down)? (?:to|at) ([a-z0-9 ]+?)( percent| per cent)?$").matcher(t2);
        if (m.matches()) {
            int v = m.group(1).equals("half") ? 50 : m.group(1).matches("full|max|maximum|(?:a |one )?hundred") ? 100 : Fuzzy.number(m.group(1));
            if (v < 0) return null;
            OneShot o = new OneShot(Kind.VOLUME);
            o.n = Math.min(100, v <= 10 && m.group(2) == null && !s.contains("%") ? v * 10 : v);
            return o;
        }
        String way = null, much = null, unit = null;
        for (Pattern q : BY) if (way == null && (m = q.matcher(t2)).matches()) { way = m.group(1); much = m.group(2); unit = m.group(3); }
        if (way == null) {
            for (int i = 0; i < BY_AMOUNT_FIRST.length && way == null; i++) {
                if (!(m = BY_AMOUNT_FIRST[i].matcher(t2)).matches()) continue;
                much = m.group(1); unit = m.group(2);
                way = i == 2 ? t2.split(" ")[0] : m.group(3);
            }
        }
        if (way == null) return null;
        int v = is(much, "a lot|loads") ? 25 : is(much, "a .*|slightly") && Fuzzy.number(much) < 0 && !much.equals("a") ? 5
                : much.equals("a") ? 1 : is(much, "half") ? 50 : is(much, "one hundred|a hundred") ? 100 : Fuzzy.number(much);
        if (v < 1) return null;
        OneShot o = new OneShot(Kind.VOLUME);
        boolean up = way.toLowerCase(Locale.ROOT).matches(LOUDER + "|louder|more|higher|zyada|more volume");
        o.app = (up ? "up" : "down") + (unit != null && unit.trim().matches("steps?|notch|notches|levels?") ? " steps" : "");
        o.text = String.valueOf(Math.min(100, v));
        return o;
    }

    private static OneShot flip(String what, boolean on) {
        OneShot o = new OneShot(Kind.SWITCH);
        o.app = what.toLowerCase(Locale.ROOT).startsWith("wi") ? "wifi" : "bluetooth";
        o.on = on;
        return o;
    }

    /** "what's 25 times 4", "calculate 15 percent of 200". Null when it isn't a sum. */
    static String sum(String s) {
        Matcher m = p("^(?:what's|what is|calculate|how much is|work out|solve) (.+)$").matcher(s);
        if (!m.matches()) return null;
        String e = m.group(1).toLowerCase(Locale.ROOT).replaceAll("(?<=\\d),(?=\\d)", "")
                .replaceAll("\\s*(?:percent|per cent|%) of\\s*", " / 100 * ").replaceAll("\\bmultiplied by\\b|\\btimes\\b|\\binto\\b|×", "*").replaceAll("(?<=\\d) ?x ?(?=\\d)", "*")
                .replaceAll("\\bdivided by\\b|\\bby\\b|\\bover\\b|÷", "/").replaceAll("\\bplus\\b|\\band\\b", "+").replaceAll("\\bminus\\b", "-");
        String[] ones = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve"};
        for (int i = 0; i < ones.length; i++) e = e.replaceAll("\\b" + ones[i] + "\\b", String.valueOf(i));
        e = e.replace(" ", "");
        if (!is(e, "\\d+(?:\\.\\d+)?(?:[-+*/]\\d+(?:\\.\\d+)?)+")) return null;
        double total = 0, term = 0;
        char add = '+', op = 0;
        Matcher k = Pattern.compile("([-+*/]?)(\\d+(?:\\.\\d+)?)").matcher(e);
        while (k.find()) {
            double v = Double.parseDouble(k.group(2));
            op = k.group(1).isEmpty() ? '+' : k.group(1).charAt(0);
            if (op == '*') term *= v;
            else if (op == '/') { if (v == 0) return "You can't divide by zero"; term /= v; }
            else { total = add == '+' ? total + term : total - term; add = op; term = v; }
        }
        total = add == '+' ? total + term : total - term;
        if (Double.isInfinite(total) || Double.isNaN(total)) return null;
        return new java.math.BigDecimal(total).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    /**
     * "open settings then scroll down then go back", "brightness 30% and start a 20-minute timer":
     * only when every part is a command by itself. "Then" always divides. "And" is just as often part
     * of what's being looked for or written ("tom and jerry"), so it divides only between two requests.
     */
    private static OneShot steps(String s, World w) {
        String[] parts = STRONG.split(s);
        boolean and = AND.matcher(s).find();
        if (parts.length < 2 && !and || parts.length > MOST_ANDS) return null;
        if (and) { Matcher m = AND.matcher(s); int n = 0; while (m.find()) if (++n > MOST_ANDS) return null; }
        OneShot o = new OneShot(Kind.STEPS);
        for (String part : parts) {
            String x = part.trim();
            if (x.isEmpty()) continue;
            List<String> many = and ? apart(x, w) : null;
            if (many != null) { o.steps.addAll(many); continue; }
            if (parts.length < 2 || parse(x, w, false) == null && !w.command(x) && !looksEveryday(x)) return null;
            o.steps.add(x);
        }
        return o.steps.size() < 2 || o.steps.size() > 8 ? null : o;
    }

    private static final Pattern STRONG = p("[ ,]+(?:and then|then|after that|phir|uske baad)[ ,]+");
    private static final Pattern AND = p("[ ,]+(?:and also|and|also|aur)[ ,]+|,[ ]*");
    /** What a request after "and" starts with. */
    private static final Pattern STARTS = p("^(?:zoom|open|launch|start|scroll|tap|click|go|turn|switch|take|play|show|type|volume|brightness|mute|unmute|pause|resume|next song|call|video call|message|text|sms|whatsapp|tell|navigate|set|put|make|increase|decrease|reduce|raise|lower|dim|remind|note|add|read|search|find|google|lock|close|clear|torch|flashlight|wi ?fi|bluetooth|silent|vibrate|rewind|skip|wake|undo|what|what's|ringtone|alarm|notification|all volumes|louder|quieter|brighter)\\b.*");
    /** Things in a search or a message that only look like a request. */
    private static final Pattern LOOKS_LIKE = p("^(?:send|tap|click|type|press|enter|copy|cut|paste|delete|select|go (?:ahead|on|to sleep)|show|start|open|make|put|set|take|find|call|text|message) (?:it|that|this|them|him|her|me|us|on|off|up|out|over|a lot)(?: .*)?$");

    private static final Pattern OPENS = p("^(?:open|go to|launch|start) (?:(?! and ).)+$"), SEARCHES = p("^(?:search|find|look up|look for|type|play|watch|order)\\b.*");
    private static final Pattern VERB = p("^(increase|decrease|reduce|raise|lower|set|(?:turn|switch) (?:on|off))\\b"), DEVICE = p("^(?:the |my )?(?:volume|brightness|ringtone|alarm|notification|media|call|all volumes|wi ?-?fi|bluetooth|torch|flash ?light)\\b.*");
    private static final Pattern OPEN_APP = p("^(?:open|launch|start) (.+)$");

    /** Cuts at "and" where both sides are requests. Null when this is one request, or not one at all. */
    private static List<String> apart(String s, World w) {
        Matcher m = AND.matcher(s);
        while (m.find()) {
            String left = s.substring(0, m.start()).trim(), right = s.substring(m.end()).trim();
            // "turn off Wi-Fi and Bluetooth": the verb counts for both.
            Matcher verb = VERB.matcher(left);
            if (verb.find() && DEVICE.matcher(right).matches() && parse(right, w, false) == null && !everyday(right))
                right = verb.group(1) + " " + right.replaceFirst("(?i)^((?:the |my )?(?:ringtone|alarm|notification|media|call)) (?=by|to|up|down)", "$1 volume ");
            // [feature: look at the screen] "open YouTube and look at the screen and tap play": from the look on it's one request.
            if (!left.isEmpty() && LookSay.parse(right, Fuzzy.normalize(right), w) != null && (parse(left, w, false) != null || w.command(left) || everyday(left))) return new ArrayList<>(Arrays.asList(left, right));       // [feature: look at the screen]
            if (left.isEmpty() || right.isEmpty() || !STARTS.matcher(right).matches() || !right.contains(" ") && !is(right, "(?i)pause|mute|unmute|undo|louder|quieter|brighter")) continue;
            // "open YouTube and search for…" is one request: the search belongs to that app.
            if (OPENS.matcher(left).matches() && SEARCHES.matcher(right).matches()) continue;
            OneShot l = parse(left, w, false);
            if (l == null && !w.command(left) && !everyday(left)) continue;
            boolean words = l != null && (l.kind == Kind.SEARCH || l.kind == Kind.PLAY || l.kind == Kind.NAVIGATE || l.kind == Kind.NEARBY || l.kind == Kind.CHAT || l.kind == Kind.CALL);
            if (words && LOOKS_LIKE.matcher(right).matches()) continue;
            // A message or note takes everything after it.
            OneShot r = parse(right, w, false);
            boolean takesAll = r != null && (r.kind == Kind.MESSAGE || r.kind == Kind.SMS || r.kind == Kind.LATER || r.kind == Kind.NOTE || r.kind == Kind.TYPE_SEND || r.kind == Kind.REMIND || r.kind == Kind.LIST_ADD);
            List<String> rest = takesAll ? null : apart(right, w);
            if (rest == null) {
                Matcher app = OPEN_APP.matcher(right);
                boolean opens = app.matches() && appNamed(app.group(1), w) != null || right.matches("(?i)go (?:home|back)|lock (?:the )?(?:phone|screen)|take (?:a )?screenshot|scroll (?:up|down)");
                if (r == null && !everyday(right) && !opens && (words || !w.command(right))) continue;
                rest = new ArrayList<>();
                rest.add(right);
            }
            List<String> out = new ArrayList<>();
            out.add(left);
            out.addAll(rest);
            return out;
        }
        return null;
    }

    private static OneShot places(String s, String t, World w) {
        Matcher m;
        OneShot o;
        if ((m = NEAREST.matcher(s)).matches() || (m = NEAR_ME.matcher(s)).matches()) {
            o = new OneShot(Kind.NEARBY);
            o.text = m.group(1).trim();
            return is(Fuzzy.normalize(o.text), "(is|are|he|she|it|they|was|someone|anyone|i)( .*)?") ? null : o;
        }
        if ((m = NAVIGATE.matcher(s)).matches() || (m = HINDI_NAV.matcher(s)).matches()) {
            String place = m.group(1).trim(), x = Fuzzy.normalize(place);
            if (is(x, "(the )?(home|back|recents?|recent apps|notifications?|quick settings|top|bottom|start|end|next|previous).*") && !is(x, "home")) return null;
            if (t.startsWith("take me") && (x.equals("home") || appNamed(x, w) != null || is(x, ".*\\b(screen|page|settings|app)\\b.*") || x.startsWith("through") || !t.startsWith("take me to "))) return null;
            if (is(t, "(route|directions|how to get|how do i get|navigate) .*") && !is(t, ".*? (to|for) .*") && !t.startsWith("navigate")) return null;
            if (is(t, "how (to|do i) get (?!to ).*")) return null;
            o = new OneShot(Kind.NAVIGATE);
            o.text = place.replaceFirst("(?i)^(?:to|for) ", "").replaceFirst("(?i) (?:by|on) (?:walk|foot|walking|bike|car|bus)$", "");
            o.app = p("\\b(?:by walk|on foot|walking|by foot)\\b").matcher(s).find() ? "w" : p("\\bby (?:bike|scooter)\\b").matcher(s).find() ? "l" : "d";
            return o;
        }
        return null;
    }

    private static OneShot search(String s, String t, World w) {
        Matcher m;
        String[] a;
        if ((m = OPEN_SEARCH.matcher(s)).matches()) {
            String app = appNamed(m.group(1), w);
            if (app != null) return find(m.group(2).toLowerCase(Locale.ROOT).matches("play|watch") ? Kind.PLAY : Kind.SEARCH, app, m.group(3));
        }
        if ((m = SEARCH_ON.matcher(s)).matches() && (a = appFirst(m.group(1), w)) != null) return find(Kind.SEARCH, a[0], a[1]);
        if ((m = PLAY_FIRST.matcher(s)).matches() && (a = appFirst(m.group(1), w)) != null) return find(Kind.PLAY, a[0], a[1]);
        if ((m = PLAY_ON.matcher(s)).matches()) {
            String app = appNamed(m.group(2), w);
            if (app != null) return find(Kind.PLAY, app, m.group(1));
        }
        if ((m = SEARCH_LAST.matcher(s)).matches()) {
            String app = appNamed(m.group(2), w);
            if (app != null) return find(Kind.SEARCH, app, m.group(1));
        }
        if ((m = ORDER.matcher(s)).matches()) {
            String app = appNamed(m.group(2), w);
            if (app != null) return find(Kind.SEARCH, app, m.group(1).replaceFirst("(?i)^(?:some|a|an) ", ""));
        }
        if ((m = HINDI_SEARCH.matcher(s)).matches()) {
            String app = appNamed(m.group(1), w);
            if (app != null) return find(m.group(3).toLowerCase(Locale.ROOT).matches("play|chalao|chala do|lagao") ? Kind.PLAY : Kind.SEARCH, app, m.group(2));
        }
        if ((m = APP_SEARCH.matcher(s)).matches()) {
            String app = appNamed(m.group(1), w);
            if (app != null) return find(Kind.SEARCH, app, m.group(2));
        }
        if ((m = SHOW_ON.matcher(s)).matches()) {
            String app = appNamed(m.group(2), w);
            if (app != null && app.matches(SEARCHED) && !is(m.group(1), "(?:my|the|your|this|that|it|settings?|notifications?)\\b.*")) return find(Kind.SEARCH, app, m.group(1));
        }
        if ((m = LOOK_UP.matcher(s)).matches() || (m = FIND_WEB.matcher(s)).matches() || (m = FIND_ME.matcher(s)).matches()) {
            String x = Fuzzy.normalize(m.group(1));
            // "look up at the sky", "look up from the board", "find me later"
            if (is(x, "(at|to|from|and|or|here|there|now|then|when|if|in|on|it|this|that|these|those|him|her|them|later|outside|after|before|something|anything|someone|online)( .*)?") || is(x, ".*'s (phone |mobile )?(number|contact)")) return null;
            return find(Kind.SEARCH, "web", m.group(1).replaceFirst("(?i)^some ", ""));
        }
        if ((m = SEARCH_APP.matcher(s)).matches()) {
            String q = m.group(1);
            if (!q.toLowerCase(Locale.ROOT).startsWith("for ") && (a = appFirst(q, w)) != null) return find(Kind.SEARCH, a[0], a[1]);
            if (is(Fuzzy.normalize(q), "(on|in|bar|box|button|icon|it|this|that|for)( youtube| google| amazon)?")) return null;
            return find(Kind.SEARCH, "", q);
        }
        if ((m = WEATHER.matcher(s)).matches()) return find(Kind.SEARCH, "google", "weather" + m.group(1));
        if ((m = GOOGLE.matcher(s)).matches() && appNamed(s, w) == null) {
            a = appFirst(s, w);     // "google maps petrol pump" isn't a web search
            return a != null && !a[0].equals("google") ? null : find(Kind.SEARCH, "google", m.group(1));
        }
        if ((m = PLAY.matcher(s)).matches()) {
            String q = m.group(1);
            if (is(Fuzzy.normalize(q), "(it|that|this|with|along|around|store|a game|games?|outside|some|now|again|the|on|in)( .*)?")) {
                if (!is(Fuzzy.normalize(q), "(some|the) \\w+.*") || is(Fuzzy.normalize(q), ".*\\b(role|part|game|store)\\b.*")) return null;
                q = q.replaceFirst("(?i)^some ", "");
            }
            if (appNamed("play " + q, w) != null || appNamed(q, w) != null) return null;     // "Play Store", "play Subway Surfers"
            return find(Kind.PLAY, "youtube", q);
        }
        return null;
    }

    private static OneShot find(Kind k, String app, String q) {
        q = q.trim().replaceFirst("(?i)^(?:for|about|the video|a video of|videos? of) ", "").trim();
        if (q.isEmpty() || Fuzzy.normalize(q).isEmpty() && is(q, "\\W*")) return null;
        OneShot o = new OneShot(k);
        o.app = app;
        o.text = q;
        return o;
    }

    // ---------------------------------------------------------------- listening

    /** The sentence has clearly only begun ("text Gokul", "search on YouTube"), so wait for the rest. */
    static boolean unfinished(String raw, World w) {
        String t = Fuzzy.normalize(POLITE.matcher(raw.trim()).replaceFirst(""));
        if (RecordSay.unfinished(t)) return true;                        // [feature: record action]
        if (w.picks() && PickSay.unfinished(t)) return true;             // [feature: select several]
        if (LookSay.unfinished(t)) return true;                          // [feature: look at the screen]
        if (ZoomSay.unfinished(t)) return true;                          // [feature: zoom]
        if (RemoteSay.unfinished(t, w)) return true;                     // [feature: tv and fan remote]
        if (BelowSay.unfinished(t)) return true;                         // [feature: further down]
        if (is(t, "(send|write) .*\\b(saying|that|to)|(search|find|play|look up|look for|navigate|directions|remind me|order|book|google|text|message|msg|sms|whatsapp|tell|call|reply|type)( .*)?\\b(for|on|in|to|at|saying|that|from|a|an|the|my|and|then)")) return true;
        if (is(t, "(increase|decrease|reduce|raise|lower|turn|volume|make|set|put|bring) .*\\b(by|to|the|my)")) return true;      // "increase volume by…"
        if (is(t, "search|find|look up|look for|find me|hunt for|play|navigate|remind me|text|message|msg|sms|whatsapp|tell|call|reply|video call|google|order|book")) return true;
        if (is(t, "(search|play|search for|find)( on| in)? (youtube|you tube|google|spotify|amazon|flipkart|maps|google maps|play store|instagram|swiggy|zomato|netflix)")) return true;
        if (is(t, "remind me to .+") && remind(raw) == null) return true;
        if (is(t, ".+ (and|then|and then)")) return true;
        OneShot o = parse(raw, w);
        return o != null && o.kind == Kind.CHAT && is(t, "(send |write )?(a )?(text|message|msg|sms|whatsapp)( message)?( to)? .*");
    }

    /** "Talkpoint" as it's heard. Not "point talks": lecturers say that. */
    private static final Pattern WAKE3 = p("(?:point|pointe) (?:talk|tok|toc|tock|talc|tack|tak|taak|dock|doc|dog)|(?:pointed|pointer|poin) talk");
    private static final Pattern WAKE2 = p("(?:talk|top|chalk|tock|torque|dog|doc|dock|tok|toc|talks|tack|tak|taak) ?(?:point|points|pointe|paint|pint|joint)");

    /**
     * What was said after "Talkpoint", or null if that wasn't said. It counts anywhere in the
     * sentence, because the recognizer often runs a room's talk and the command together.
     */
    static String afterWake(String raw) {
        String[] w = raw.trim().split("\\s+");
        int from = -1;
        for (int i = 0; i < w.length; i++) {
            String a = Fuzzy.normalize(w[i]).replace(" ", "");
            if (a.length() >= 7 && Fuzzy.ratio(a, "talkpoint") >= 0.77 || WAKE2.matcher(a).matches() && a.length() >= 7) from = i + 1;
            else if (a.length() >= 7 && Fuzzy.ratio(a, "pointtalk") >= 0.77) from = i + 1;
            else if (i + 1 < w.length && (WAKE2.matcher(a + " " + Fuzzy.normalize(w[i + 1])).matches() || WAKE3.matcher(a + " " + Fuzzy.normalize(w[i + 1])).matches())) { from = i + 2; i++; }
        }
        if (from < 0) return null;
        return String.join(" ", Arrays.copyOfRange(w, from, w.length)).replaceFirst("^[,.:;!? ]+", "").trim();
    }

    /** What was said before "Talkpoint" in the same breath. */
    static String beforeWake(String raw) {
        String after = afterWake(raw);
        if (after == null) return "";
        String[] w = raw.trim().split("\\s+");
        int to = w.length - (after.isEmpty() ? 0 : after.split("\\s+").length) - 1;
        if (to < 1) return "";
        if (afterWake(w[to]) == null) to--;                      // its name is one word or two
        return String.join(" ", Arrays.copyOfRange(w, 0, to)).replaceFirst("[,.:;!? ]+$", "");
    }

    /** How long to wait after the last word, in ms: short when nothing could follow, longer when more words may come. */
    static long settle(String raw, World w) {
        OneShot o = parse(raw, w);
        if (o == null) return -1;
        switch (o.kind) {
            case MESSAGE: case SMS: case TYPE_SEND: case TEACH: return 1500;
            case NOTE: case LATER: return 1500;
            case REMIND: case STEPS: case CLASS: case LIST_ADD: return 1000;
            case BRIGHTNESS: return 600;
            case REMOTE: return RemoteSay.settle(o);                         // [feature: tv and fan remote]
            case BELOW: return o.app.equals("tap") && o.end.isEmpty() ? 500 : 850;                         // [feature: further down] "scroll to submit… and tap it"
            case ZOOM: return o.text.isEmpty() && o.end.isEmpty() && o.n < 0 ? 650 : 450;                 // [feature: zoom] "zoom in… on the top left"
            case SEEK: return is(raw, ".*\\d.*|.*(second|minute|sec|min)s?$") ? 500 : 900;                 // "rewind…": 30 seconds?
            case IMPORTANT: return 900;
            case SEARCH: case PLAY: case NAVIGATE: case NEARBY: case RIDE: return 800;
            case CHAT: case CALL: return o.who.matches(".*\\d.*") || w.person(o.who) >= 0.9 ? 650 : 1100;      // half a name so far, perhaps
            case RECORD_STOP: return o.app.isEmpty() && o.text.isEmpty() ? 1100 : 900;       // [feature: record action] "stop recording… and call it the usual"
            case RECORD: case RECORD_NAME: case REPLAY: return 900;
            case PICK: return PickSay.settle(o, w);                      // [feature: select several]
            case LOOK: return o.text.isEmpty() || !o.app.isEmpty() ? 900 : Math.max(900, settle(o.text, w));      // [feature: look at the screen] "look at the screen… and tap play"
            case VOLUME: return raw.trim().matches("(?i).*(%|percent|mute|unmute|full|max|maximum)$") || o.n < 0 && o.text.isEmpty() ? 450 : 800;
            default: return 450;                 // "pause", "take a photo", "what time is it"
        }
    }

    static final Pattern STOP = p("^(?:no|no no|nope|stop|stop it|cancel|cancel it|cancel that|wait|wait wait|hold on|don't|don't send(?: it)?|don't call|do not send|do not call|never mind|leave it|undo|ruko|ruk jao|nahi|nahin|mat bhejo|mat karo|rehne do)(?: .*)?$");
    static final Pattern GO = p("^(?:yes|yeah|yes send|yes send it|send|send it|send now|go|go ahead|do it|call|call now|yes call|haan|bhejo|bhej do|now)$");
}
