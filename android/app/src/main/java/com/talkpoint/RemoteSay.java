package com.talkpoint;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say to a TV or a fan: "turn on the TV", "TV volume up 5", "channel 205", "fan speed 3", "pankha band karo", and how a
 * remote is paired. Only asked when the phone has an infrared light. Plain Java, so it can be tested on a computer.
 * [feature: tv and fan remote]
 */
final class RemoteSay {

    private RemoteSay() {}

    private static Pattern p(String s) { return Pattern.compile(s); }

    private static final String TV = "(?:smart |android |led |big )?(?:tv|t v|tvs|telly|television|teevee|tee vee)(?: set| screen)?", FAN = "(?:ceiling |table |wall |pedestal |stand |standing )?(?:fan|fans|pankha|pankhe|pankhaa|punkha)";
    private static final Pattern HAS_TV = p(".*\\b" + TV + "\\b.*"), HAS_FAN = p(".*\\b" + FAN + "\\b.*"), BOTH = p("^(.*?)\\b(?:the |my )?(?:(tv|t v|television) and (?:also )?(?:the |my )?fan|(fan) and (?:also )?(?:the |my )?(?:tv|t v|television))\\b(.*)$");
    private static final String NUM = "(\\d{1,4}|(?:zero|one|two|to|too|three|tree|four|for|five|six|seven|eight|ate|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|hundred)(?: (?:zero|one|two|three|four|five|six|seven|eight|nine|hundred|and))*)";
    private static final String MUCH = "(?: (?:(?:by |up |down )?" + NUM + "(?: (?:steps?|points?|times|notch(?:es)?|levels?|percent))?|(a bit|a little|a little bit|slightly|thoda|thoda sa)|(a lot|much|way up|way down|bahut)|more|again))?";
    private static final String KARO = "(?: (?:karo|kar do|kar|kijiye|karna|please|now|for me))*";

    private static final Pattern ON = p("^(?:(?:turn|switch|power|put)(?: it)? on|on|start|start up|wake up|chalu|chalao|chala do|on it|lagao|laga do)" + KARO + "$");
    private static final Pattern OFF = p("^(?:(?:turn|switch|power|shut|put)(?: it)? off|off|stop|shut|shut down|close|band|bandh|bund)" + KARO + "$");
    private static final Pattern POWER = p("^(?:press |hit )?(?:the )?(?:power|power button|power on off|toggle|toggle power)$");
    private static final String VOLUME = "(?:the |its |ka |ki |ke )*(?:volume|sound|awaz|awaaz|aawaz|audio)";
    private static final Pattern LOUDER = p("^(?:(?:turn|put|bring|crank)(?: it| " + VOLUME + ")? up|(?:increase|raise|up)(?: it| " + VOLUME + ")?|(?:make )?(?:it )?louder|" + VOLUME + " (?:up|plus|increase|higher|louder|badhao|badha do|zyada|tez)|(?:turn|put) up " + VOLUME + ")" + MUCH + KARO + "$");
    private static final Pattern QUIETER = p("^(?:(?:turn|put|bring)(?: it| " + VOLUME + ")? down|(?:decrease|reduce|lower|down)(?: it| " + VOLUME + ")?|(?:make )?(?:it )?(?:quieter|softer|lower)|" + VOLUME + " (?:down|minus|decrease|lower|quieter|kam|ghatao|ghata do|dheere|dheemi)|(?:turn|put) down " + VOLUME + ")" + MUCH + KARO + "$");
    private static final Pattern EXACT = p("^(?:(?:set|put|turn|make|change|keep|bring)(?: it)? )?" + VOLUME + " (?:to |at |on )?" + NUM + "(?: percent)?$|^(?:set|put|turn|keep) " + VOLUME + " (?:to|at|on) (?:full|max|maximum|half)$");
    private static final Pattern MUTE = p("^(?:press |hit )?(?:mute|unmute|un mute|silence|silent|mute it|mute " + VOLUME + ")" + KARO + "$");
    private static final Pattern NEXT = p("^(?:(?:go to|go|change|switch|move)(?: to)? )?(?:the )?(?:next|channel up|channel plus|channel next|agla|up a) ?(?:channel)?" + MUCH + KARO + "$|^channel (?:up|plus|next|badlo|change)" + MUCH + "$|^change (?:the )?channel$");
    private static final Pattern PREVIOUS = p("^(?:(?:go to|go|change|switch|move)(?: back)?(?: to)? )?(?:the )?(?:previous|last|pichla|down a) ?channel" + KARO + "$|^channel (?:down|minus|previous|back)" + MUCH + "$");
    private static final Pattern CHANNEL = p("^(?:(?:go|switch|change|put|turn|play|open|tune|set|show|laga)(?: it)?(?: to| on| in)? )?(?:the )?channel (?:number |no |to |to number )?" + NUM + KARO + "$|^(?:(?:go|switch|change|tune|set)(?: it)? to |put on )(?:number )?(\\d{2,4})$");
    private static final Pattern INPUT = p("^(?:(?:change|switch|select|open|show|press|go to|set)(?: to)? )?(?:the |its )?(?:input|source|inputs|sources|input source|hdmi|av|a v)(?: (?:button|key|list|menu))?(?: (?:to )?(?:hdmi )?(?:\\d|one|two|three))?$|^(?:switch|change|go) to (?:the )?(?:hdmi|h d m i)(?: (?:\\d|one|two|three))?$");
    private static final Set<String> BUTTONS = new HashSet<>(Arrays.asList("up", "down", "left", "right", "ok", "okay", "enter", "select", "back", "home", "menu", "exit", "play", "pause", "info", "mute"));
    private static final Pattern PRESS = p("^(?:(?:press|hit|tap|push|click|go|move|then|and|scroll)(?: the)? )?(.+?)(?: (?:button|key))?$");

    private static final Pattern SPEED = p("^(?:(?:set|put|turn|make|change|keep|run|move)(?: it)? )?(?:on )?(?:the |its |ka |ki )?(?:speed )?(?:to |at |on |number |level |is )*(?:speed |number |level )?(?:" + NUM + "|(full|maximum|max|highest|fastest|high|top)|(medium|middle|half|normal)|(minimum|min|lowest|slowest|low))(?: speed)?(?: (?:pe|par))?" + KARO + "$");
    private static final Pattern FASTER = p("^(?:(?:increase|raise|speed up|turn up|up)(?: it)?(?: (?:the |its |ka |ki )?speed)?|(?:make (?:it )?|go |run )?(?:a bit |a little |much |even )?faster|speed (?:up|badhao|badha do|increase|zyada|tez)|(?:the |its |ka |ki )?speed (?:up|badhao|badha do|zyada|tez)|tez|badhao|turn (?:it )?up)" + MUCH + KARO + "$");
    private static final Pattern SLOWER = p("^(?:(?:decrease|reduce|lower|slow down|turn down|down)(?: it)?(?: (?:the |its |ka |ki )?speed)?|(?:make (?:it )?|go |run )?(?:a bit |a little |much |even )?slower|speed (?:down|decrease|kam|ghatao)|(?:the |its |ka |ki )?speed (?:down|kam|ghatao|ghata do|dheere)|slow|kam|dheere|dheema|turn (?:it )?down)" + MUCH + KARO + "$");
    private static final Pattern TIMER = p("^(?:(?:set|start|put|turn on)(?: (?:a|the|its))? )?(?:timer|off timer|sleep timer)(?: (?:for|of|to|on))?(?: (\\d|one|two|three|four|six|eight)(?: hours?)?)?$|^(?:turn off|switch off|stop|off) (?:in|after) (\\d|one|two|three|four|six|eight) hours?$");
    private static final Pattern LIGHT = p("^(?:(?:turn|switch) (?:on|off) )?(?:the |its |ki )?(?:light|led|lamp|lights)(?: (?:on|off))?" + KARO + "$");
    private static final Pattern SWING = p("^(?:start |stop |turn on |turn off )?(?:the )?(?:swing|swinging|oscillate|oscillation|oscillating|rotate|rotation|rotating|turning)(?: (?:on|off|mode))?$");

    private static final String BRAND = "([a-z][a-z0-9]*(?: [a-z0-9]+)?)";
    private static final Pattern PAIR = p("^(?:(?:please |can you |i want to |let's )?(?:pair|repair|re pair|pear|bear|pay|connect|link|set up|setup|add|learn|find|configure|sync|program)(?: (?:with|to|up with|up))? (?:the |my |a |an |our |this |new )*(?:" + BRAND + " )??(?:" + TV + "|" + FAN + "|remote|remote control)(?: remote)?(?: control)?(?: again)?|(?:" + TV + "|" + FAN + ")(?: remote)? (?:pair|pairing|setup|set up)(?: karo| again)?)$");
    private static final Pattern OWN = p("^(?:(?:my|the|our) (" + TV + "|" + FAN + ") is (?:a |an |from |by |of )?" + BRAND + "(?: (?:one|" + TV + "|" + FAN + "|brand))?|(?:it's|it is|this is|i have|i've got|we have|i got|mine is) (?:a |an |the )?" + BRAND + " (" + TV + "|" + FAN + "))$");
    private static final Pattern FORGET = p("^(?:forget|unpair|un pair|remove|delete|disconnect) (?:the |my )?(" + TV + "|" + FAN + ")(?: remote)?(?: control)?$");

    private static final Set<String> NO_BRAND = new HashSet<>(Arrays.asList("the", "my", "new", "old", "big", "small", "smart", "android", "on", "off", "broken", "not", "too", "very", "working", "dead", "loud", "here", "there", "good", "bad", "remote", "ceiling", "table", "other", "second", "bluetooth", "wifi", "phone", "all", "still", "always"));

    /** t: the sentence, normalized. Null when it isn't about a TV or a fan, or nothing its remote can do. */
    static OneShot parse(String t, OneShot.World w) {
        if (!w.infrared()) return null;
        t = t.replaceFirst("^(?:(?:please|can you|could you|just) )+", "").replaceFirst("(?: (?:please|now|for me))+$", "");
        boolean tv = HAS_TV.matcher(t).matches(), fan = HAS_FAN.matcher(t).matches();
        Matcher m;
        if (tv && fan) {
            m = BOTH.matcher(t);
            if (!m.matches()) return null;
            OneShot a = parse((m.group(1) + "the tv" + m.group(4)).trim(), w), b = parse((m.group(1) + "the fan" + m.group(4)).trim(), w);
            if (a == null || b == null || !a.app.matches("on|off")) return null;
            OneShot o = new OneShot(OneShot.Kind.STEPS);
            o.steps.add("turn " + a.app + " the " + (m.group(2) != null ? "tv" : "fan"));
            o.steps.add("turn " + a.app + " the " + (m.group(2) != null ? "fan" : "tv"));
            return o;
        }
        if (t.matches("(?:pair|pear|set up|setup|add|connect) (?:the |a |my |new )*(?:remote|remote control)|(?:tv|fan) and (?:tv|fan)")) return make("", "pair", "", -1);
        if (tv || fan) {
            String kind = tv ? "tv" : "fan";
            if ((m = PAIR.matcher(t)).matches()) return make(kind, "pair", m.group(1) == null || NO_BRAND.contains(m.group(1)) ? "" : m.group(1), -1);
            if ((m = OWN.matcher(t)).matches()) { String b = m.group(2) != null ? m.group(2) : m.group(3); if (NO_BRAND.contains(b.split(" ")[0]) || b.length() < 2) return null; return make(kind, "pair", b, -1); }
            if (FORGET.matcher(t).matches()) return make(kind, "forget", "", -1);
            // What's left of the sentence without the TV or the fan: "turn … on". Of "volume up on the TV" the "on" goes with it, of "turn on the TV" it doesn't.
            for (String with : new String[] {"", "(?:on|of|for|in|from) "}) {
                String rest = (" " + t + " ").replaceFirst(" " + with + "(?:the |my |our |this |that )*" + (tv ? TV : FAN) + "(?:'s)? ", " ").trim().replaceFirst("^(?:ka|ki|ke|ko) (?=.)", "").replaceAll("\\s+", " ");
                OneShot o = rest.equals(t) ? null : tv ? tv(rest, w) : fan(rest, w);
                if (o != null) return o;
            }
            return null;
        }
        // Without the word TV only what nothing else on a phone has: channels. And only once a TV is paired.
        if (t.contains("channel") && w.remotes().contains("tv")) { OneShot o = tv(t, w); return o != null && o.app.matches("chup|chdown|channel") && !t.matches("change (?:the )?channel|.*youtube.*") ? o : null; }
        return null;
    }

    private static OneShot tv(String s, OneShot.World w) {
        Matcher m;
        if (ON.matcher(s).matches()) return make("tv", "on", "", -1);
        if (OFF.matcher(s).matches()) return make("tv", "off", "", -1);
        if (POWER.matcher(s).matches()) return make("tv", "power", "", -1);
        if (EXACT.matcher(s).matches()) return make("tv", "exact", "", -1);
        if ((m = LOUDER.matcher(s)).matches()) return make("tv", "volup", "", much(m));
        if ((m = QUIETER.matcher(s)).matches()) return make("tv", "voldown", "", much(m));
        if (MUTE.matcher(s).matches()) return make("tv", "mute", "", -1);
        if ((m = CHANNEL.matcher(s)).matches()) { int n = number(m.group(1) != null ? m.group(1) : m.group(2)); return n < 0 ? null : make("tv", "channel", "", n); }
        if ((m = PREVIOUS.matcher(s)).matches()) return make("tv", "chdown", "", -1);
        if ((m = NEXT.matcher(s)).matches()) return make("tv", "chup", "", -1);
        if (INPUT.matcher(s).matches()) return make("tv", "input", "", -1);
        List<String> keys = buttons(s);
        return keys == null ? null : make("tv", "press", String.join(" ", keys), -1);
    }

    /** "down down ok", "press right 3 times then ok". Null when there's anything else in it. */
    private static List<String> buttons(String s) {
        Matcher m = PRESS.matcher(s);
        if (!m.matches()) return null;
        List<String> out = new ArrayList<>();
        String[] a = m.group(1).split(" ");
        for (int i = 0; i < a.length; i++) {
            if (a[i].matches("then|and|press|button|the|again")) { if (a[i].equals("again") && !out.isEmpty()) out.add(out.get(out.size() - 1)); continue; }
            if (BUTTONS.contains(a[i])) { out.add(a[i].matches("okay|enter|select") ? "ok" : a[i]); continue; }
            int n = a[i].equals("twice") ? 2 : a[i].equals("thrice") ? 3 : number(a[i]);
            boolean twice = a[i].matches("twice|thrice");
            if (out.isEmpty() || n < 1 || n > 15 || !twice && !(i + 1 < a.length && a[i + 1].matches("times?"))) return null;
            String last = out.get(out.size() - 1);
            for (int k = 1; k < n; k++) out.add(last);
            if (!twice) i++;
        }
        return out.isEmpty() || out.size() > 30 ? null : out;
    }

    private static OneShot fan(String s, OneShot.World w) {
        Matcher m;
        if ((m = TIMER.matcher(s)).matches()) return make("fan", "timer", "", m.group(1) != null ? number(m.group(1)) : m.group(2) != null ? number(m.group(2)) : -1);
        if (ON.matcher(s).matches()) return make("fan", "on", "", -1);
        if (OFF.matcher(s).matches()) return make("fan", "off", "", -1);
        if (POWER.matcher(s).matches()) return make("fan", "power", "", -1);
        if ((m = SPEED.matcher(s)).matches()) {
            if (m.group(2) != null) return make("fan", "speed", "max", -1);
            if (m.group(3) != null) return make("fan", "speed", "half", -1);
            if (m.group(4) != null) return make("fan", "speed", "", 1);
            int n = number(m.group(1));
            return n < 0 || n > 9 ? null : n == 0 ? make("fan", "off", "", -1) : make("fan", "speed", "", n);
        }
        if ((m = FASTER.matcher(s)).matches()) return make("fan", "faster", "", much(m));
        if ((m = SLOWER.matcher(s)).matches()) return make("fan", "slower", "", much(m));
        if (s.matches("(?:turn on |start |stop |turn off )?(?:the )?(?:boost|turbo)(?: mode| speed)?(?: on| off)?|boost it")) return make("fan", "boost", "", -1);
        if (s.matches("(?:turn on |start |set |put (?:it )?(?:on|in|to) |stop |turn off )?(?:the )?(?:sleep|night|quiet|silent)(?: mode)?(?: on| off)?")) return make("fan", "sleep", "", -1);
        if (s.matches("(?:turn on |start |set |put (?:it )?(?:on|in|to) |stop |turn off |change )?(?:the )?(?:breeze|natural|nature|natural wind|mode|wind mode)(?: mode)?(?: on| off)?")) return make("fan", "breeze", "", -1);
        if (LIGHT.matcher(s).matches()) return make("fan", "light", "", -1);
        if (SWING.matcher(s).matches()) return make("fan", "swing", "", -1);
        return null;
    }

    private static OneShot make(String kind, String what, String text, int n) {
        OneShot o = new OneShot(OneShot.Kind.REMOTE);
        o.who = kind; o.app = what; o.text = text; o.n = n;
        return o;
    }

    /** How many presses, or -1 when nothing was said about it. The three groups after each other: a number, a bit, a lot. */
    private static int much(Matcher m) {
        int g = m.groupCount();
        if (m.group(g - 2) != null) { int n = number(m.group(g - 2)); return n < 1 ? -1 : Math.min(n, 30); }
        return m.group(g - 1) != null ? 1 : m.group(g) != null ? 8 : -1;
    }

    static int number(String s) {
        if (s == null) return -1;
        if (s.matches("\\d{1,4}")) return Integer.parseInt(s);
        String t = s.replaceAll("\\b(?:to|too)\\b", "two").replaceAll("\\bfor\\b", "four").replaceAll("\\btree\\b", "three").replaceAll("\\bate\\b", "eight");
        // "two oh five", "one zero one": digits one after the other, as channels are said.
        if (t.matches("(?:(?:zero|one|two|three|four|five|six|seven|eight|nine)(?: |$)){2,4}")) { StringBuilder b = new StringBuilder(); for (String d : t.split(" ")) b.append(Fuzzy.number(d)); try { return Integer.parseInt(b.toString()); } catch (NumberFormatException e) { return -1; } }
        return t.equals("zero") ? 0 : Fuzzy.number(t);
    }

    private static final Pattern MORE = p("^(?:and |then |now |just |still )*(?:(?:a |just a )?(?:(bit|little|little bit)|(lot|whole lot)) |(?:(much|way) )|even |some )?(?:(more|again|once more|one more time|one more|and again|same again|further|go on|keep going)|(louder|higher|up|up more|faster|quicker|too (?:quiet|soft|low|slow))|(quieter|softer|lower|down|down more|slower|less|too (?:loud|high|fast|much)))(?: (?:please|now|again))*$");

    /** What was changed last with a remote, and which way: "TV volume up", then "a bit more", "too loud". Null when that isn't about it. on: "volume", "channel" or "speed". */
    static String more(String t, String on, boolean up) {
        t = t.replaceFirst("^(?:(?:that's|thats|it's|its|that is|it is|the tv is|the fan is|make it|turn it|go|still) )+(?=(?:a bit |a little |a lot |much )?(?:too|louder|quieter|softer|faster|slower|higher|lower|up|down|more|less))", "").replaceFirst("^(?:a bit|a little|much|way) (?=too )", "");
        if (on.equals("channel")) return t.matches("(?:and |then |the )*(?:more|again|next|next one|once more|one more|and again|another|another one|go on|same again)(?: please)?") ? up ? "tv next channel" : "tv previous channel" : t.matches("(?:the )?(?:previous one|one before|last one|one back)") ? up ? "tv previous channel" : "tv next channel" : null;
        Matcher m = MORE.matcher(t);
        if (!m.matches()) return null;
        boolean fan = on.equals("speed"), less = m.group(6) != null && m.group(6).matches("less|too much");
        boolean way = m.group(4) != null ? up : less ? !up : m.group(5) != null;
        if (m.group(5) != null && m.group(5).matches(fan ? "louder|too (?:quiet|soft)" : "faster|quicker|too slow") || m.group(6) != null && m.group(6).matches(fan ? "quieter|softer|too loud" : "slower|too fast")) return null;
        if (fan) return "fan " + (way ? "faster" : "slower");
        int n = m.group(1) != null ? 1 : m.group(2) != null || m.group(3) != null && m.group(6) == null ? 8 : 0;
        return "tv volume " + (way ? "up" : "down") + (n > 0 ? " " + n : "");
    }

    static boolean unfinished(String t, OneShot.World w) { return w.infrared() && t.matches("(?:pair|pear|connect|set up|setup|forget)(?: the| my)?|(?:the |my )?(?:tv|t v|fan)(?: volume| channel| speed| timer)?(?: to| up by| down by| by)?|(?:go to |switch to |change to )?(?:tv )?channel(?: number)?|(?:my|the) (?:tv|fan) is(?: a| an)?|(?:turn|switch|set|put) (?:the |my )?(?:tv|t v|fan)(?: to| on speed| speed(?: to)?)?|turn (?:on|off) the"); }

    static long settle(OneShot o) {
        switch (o.app) {
            case "channel": return 1000;                                    // "channel two… zero five"
            case "press": return 800;
            case "volup": case "voldown": case "faster": case "slower": return o.n < 0 ? 700 : 450;
            case "pair": return 1000;
            default: return 550;
        }
    }

    private static String device(String kind) { return kind.equals("tv") ? "TV" : "fan"; }

    /** What it's about to do, in words. */
    static String plain(OneShot o) {
        String d = device(o.who), times = o.n > 1 ? " " + o.n + " times" : "";
        switch (o.app) {
            case "pair": return o.who.isEmpty() ? "Pair a TV or a fan" : "Pair the " + d + (o.text.isEmpty() ? "" : ", a " + o.text);
            case "forget": return "Forget the " + d + "'s remote";
            case "on": case "off": return "Turn the " + d + " " + o.app;
            case "volup": return d + " louder" + times;
            case "voldown": return d + " quieter" + times;
            case "channel": return d + " channel " + o.n;
            case "chup": return d + ", next channel";
            case "chdown": return d + ", previous channel";
            case "press": return d + ": " + o.text;
            case "speed": return "Fan speed " + (o.n > 0 ? String.valueOf(o.n) : o.text);
            case "exact": return "Say that a remote can't set an exact volume";
            default: return d + ": " + o.app + times;
        }
    }
}
