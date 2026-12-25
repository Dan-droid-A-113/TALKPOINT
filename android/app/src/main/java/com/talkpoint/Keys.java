package com.talkpoint;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keyboard commands: what was said, and what it does to a piece of text. Plain Java with no Android
 * in it, so every rule can be tested on a computer. Writer carries them out in the real text box.
 *
 * Most commands share one pattern: an action, an amount and a unit ("delete the last 3 words").
 */
final class Keys {

    enum Op {
        BACKSPACE, DELETE, DELETE_THAT, DELETE_PHRASE, DELETE_ALL, CLEAR_HINT,
        ENTER, NEWLINE, PARAGRAPH, SPACE, NEXT_BOX, PREVIOUS_BOX,
        SELECT, SELECT_THAT, SELECT_PHRASE, SELECT_ALL, SELECT_NONE,
        COPY, CUT, PASTE, REDO, REPLACE, MEANT,
        GO_START, GO_END, GO_BEFORE, GO_AFTER, GO_BY,
        SHOW_KEYBOARD, HIDE_KEYBOARD, START_TYPING, STOP_TYPING, SHOW_WORDS, HIDE_WORDS,
        TYPE_DETAIL, SAVE_DETAIL, SAY_DETAIL, FORGET_DETAIL,
        ALWAYS_FIX, STOP_FIXING, CLICKS_ON, CLICKS_OFF, TEACH_CLICK, FORGET_CLICK, OPEN_WRITING
    }

    enum Unit { LETTER, WORD, SENTENCE, LINE, PARAGRAPH, ALL, THAT }

    /** The person's saved details, by name. */
    interface Book { boolean has(String key); }

    final Op op;
    int n = 1;
    Unit unit = Unit.LETTER;
    boolean next;            // after the cursor instead of before it
    boolean here;            // "this word": the one the cursor is in
    boolean every;           // "replace all"
    boolean soft;            // only if its words are in the text; otherwise it means something else
    boolean pointer;         // "cursor left" is Talkpoint's pointer when that's on screen
    boolean bare;            // "go to the end", which could also mean scrolling
    String from = "", to = "";

    private Keys(Op o) { op = o; }

    @Override public String toString() {
        StringBuilder b = new StringBuilder(op.toString());
        if (n != 1) b.append(" n=").append(n);
        if (unit != Unit.LETTER) b.append(" ").append(unit.toString().toLowerCase(Locale.ROOT));
        if (next) b.append(" next");
        if (here) b.append(" here");
        if (every) b.append(" every");
        if (soft) b.append(" soft");
        if (bare) b.append(" bare");
        if (!from.isEmpty()) b.append(" from=").append(from);
        if (!to.isEmpty()) b.append(" to=").append(to);
        return b.toString();
    }

    /** These work without a text box. */
    boolean anywhere() {
        switch (op) {
            case SAVE_DETAIL: case SAY_DETAIL: case FORGET_DETAIL: case ALWAYS_FIX: case STOP_FIXING:
            case CLICKS_ON: case CLICKS_OFF: case TEACH_CLICK: case FORGET_CLICK: case OPEN_WRITING: case STOP_TYPING: case HIDE_KEYBOARD: return true;
            default: return false;
        }
    }

    // ------------------------------------------------------------------ what was said

    private static final String N = "(\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|a couple of|couple of|a few|few|to|too|for|tree|free|ate)";
    private static final String U = "(letter|character|char|word|sentence|line|paragraph)s?";
    private static final String SIDE = "(?: (last|previous|next|this|current))?";
    private static final String DEL = "(?:delete|erase|remove)";

    private static Pattern p(String s) { return Pattern.compile(s); }

    private static final Pattern
            BACK = p("^(?:press |hit |tap |do )?(?:a |the )?back ?space(?: key| button)?(?: (?:by )?" + N + "(?: times?| letters?| characters?)?| (once|twice|thrice))?$"),
            BACKS = p("^" + N + " back ?spaces?$"),
            DELETE_UNIT = p("^(?:delete|erase|remove|clear|back ?space)(?: the| my)?" + SIDE + "(?: " + N + ")? " + U + "$"),
            THAT = p("^(?:(?:" + DEL + "|scratch|clear) (?:that|it|this|what i (?:just )?(?:said|typed|wrote))|delete|erase|(?:ise |isko |yeh )?(?:hata|mita) ?(?:do|dena)|(?:isko |ise )?(?:hatao|mitao))$"),
            ALL = p("^(?:(?:" + DEL + "|clear) (?:everything|all|all (?:of )?(?:it|that|text|the text)|(?:the )?(?:whole|entire) (?:text|thing|box|message)|(?:the )?text(?: box)?)|clear (?:the )?(?:box|message)|"
                    + "select all (?:and |then )?(?:press )?(?:back ?space|delete)(?: it)?|empty (?:the )?(?:text )?box|sab(?: kuch)? (?:hata|mita) ?(?:do|dena))$"),
            WORD_PHRASE = p("(?i)^(?:delete|erase|remove)(?: the)? words? (.+)$"),
            DELETE_SOFT = p("(?i)^(?:delete|erase|remove)(?: the)? (.+)$"),
            LINE = p("^(?:add |insert |press |go to |start )?(?:a |the )?(?:new ?line|next line|line break)$"),
            PARA = p("^(?:add |insert |start )?(?:a )?new paragraph$"),
            SPACES = p("^(?:press |hit |add |insert |put )?(?:a |the )?space(?: ?bar| key)?(?: " + N + " times?)?$"),
            BOX = p("^(?:go to |move to )?(?:the )?(next|previous|last) (?:text )?(?:box|field|input)$|^(?:press |hit )?(?:the )?tab(?: key)?$"),
            ENTERS = p("^(?:press |hit |tap )?(?:the )?(?:enter|return)(?: key| button)?$"),
            SEL_ALL = p("^select (?:all|everything)(?: (?:of )?(?:it|the text|text))?$|^sab select karo$"),
            SEL_THAT = p("^select (?:that|it|this|what i (?:just )?(?:said|typed))$"),
            SEL_NONE = p("^(?:unselect|deselect)(?: all| that| it| everything)?$|^select (?:none|nothing)$"),
            SEL_UNIT = p("^select(?: the| my)?" + SIDE + "(?: " + N + ")? " + U + "$"),
            SEL_PHRASE = p("(?i)^select(?: the)?(?: words?)? (.+)$"),
            CLIP = p("^(copy|cut)(?: (that|it|this|the selection|what i (?:just )?(?:said|typed)))?(?: karo| kar do)?$"),
            CLIP_ALL = p("^(copy|cut) (?:everything|all|all (?:of )?(?:it|that|text|the text)|(?:the )?(?:whole |entire )?(?:text|message))$"),
            CLIP_UNIT = p("^(copy|cut)(?: the| my)?" + SIDE + "(?: " + N + ")? " + U + "$"),
            CLIP_PHRASE = p("(?i)^(copy|cut)(?: the)?(?: words?)? (.+)$"),
            PASTES = p("^paste(?: (?:it|that|this))?(?: here| in)?(?: karo| kar do)?$"),
            REDOS = p("^redo(?: (?:it|that|this|typing))?$|^undo (?:the|my) undo$"),
            REPLACES = p("(?i)^(?:replace|swap|correct)(?: (all|every))?(?: the)?(?: words?)? (.+?) (?:with|by|for|to) (.+)$"),
            CHANGE = p("(?i)^change(?: (all|every))?(?: the)?(?: words?)? (.+?) (?:to|into) (.+)$"),
            NOT = p("(?i)^(?:no |sorry )*(?:it's|its|it is) (.+?),? not (.+)$"),
            MEANS = p("(?i)^(?:no,? |sorry,? |wait,? |oh,? )*i (?:meant|mean)(?: to (?:say|type|write))? (.+)$"),
            GO_EDGE = p("^(?:go|move|jump)(?: the)?(?: text)?(?: cursor)?(?: back)?(?: to)?(?: the)?(?: very)? (start|beginning|front|end)(?: of(?: the| my)? (text|message|box|line|sentence|paragraph))?$"),
            GO_WORD = p("(?i)^(?:go|move|jump)(?: the)?(?: cursor)?(?: to)?(?: right| just)? (before|after)(?: the word)? (.+)$"),
            GO_UNITS = p("^(?:go |move |jump )?(?:the )?(?:text )?(?:cursor )?(left|right|back|backwards?|forwards?|ahead)(?: by)?(?: " + N + ")? " + U + "$"),
            GO_CURSOR = p("^(?:move |go )?(?:the )?(?:text )?cursor (left|right|back|forward)(?: by)?(?: " + N + ")?(?: times?)?$"),
            KEYS_ON = p("^(?:show|open|bring up|pull up)(?: me)?(?: the| my)? keyboard$|^keyboard (?:on|up|dikhao|kholo)$"),
            KEYS_OFF = p("^(?:hide|close|dismiss|put away|remove)(?: the| my)? keyboard$|^keyboard (?:off|down|hatao|band karo)$"),
            TYPING_ON = p("^(?:(?:start|begin|keep) (?:typing|dictation|dictating|writing)|(?:turn on |start )?(?:typing|dictation) mode(?: on)?|type (?:everything|whatever|what) i say|type|dictate|(?:type|write|dictate) (?:something|(?:a |another )(?:long |whole |new |full |big )?(?:paragraph|text|message|letter|mail|email|note)|(?:a few |some |several |whole )?paragraphs)|(?:go on|carry on|continue|keep on|resume) (?:typing|writing|dictating|dictation)|(?:take|start) (?:a )?dictation)$"),
            TYPING_OFF = p("^(?:(?:stop|end|finish|quit) (?:typing|dictation|dictating|writing)|(?:turn off |stop |exit )?(?:typing|dictation) mode(?: off)?|(?:i'm |i am )?done (?:typing|writing)|typing (?:off|done|over))$"),
            WORDS_ON = p("^(?:show|number)(?: me)?(?: the| my)? words(?: numbers)?$|^(?:show )?word numbers$"),
            WORDS_OFF = p("^hide(?: the| my)? (?:words|word numbers)$"),
            SAVE = p("(?i)^(save|store|set|remember)(?: that)? my (.+?) (?:as|is|to be|=) (.+)$"),
            MY_IS = p("(?i)^my (.+?) is (.+)$"),
            TYPE_MY = p("^(?:type|write|enter|fill in|fill|put|insert|paste)(?: in)? my (.+)$"),
            SAY_MY = p("^(?:what's|whats|what is|tell me|show|show me) my (.+)$"),
            FORGET_MY = p("^(?:forget|delete|remove|erase) my (.+)$"),
            FIX_YES = p("^(?:yes )?always (?:fix|do|change|correct) (?:it|that|this)(?: for me)?$|^yes always$"),
            FIX_NO = p("(?i)^(?:stop|don't|never) (?:fixing|fix|changing|change|correcting) (.+)$"),
            CLICKS = p("^(?:turn |switch )?(on|off) (?:the )?(?:two |double )?(?:tongue )?clicks?$|^(?:the )?(?:tongue |double )clicks? (on|off)$"),
            TEACH = p("^(?:(?:teach|train|learn|save|record|set up)(?: you| talkpoint)?|(?:i want to |let me )?teach you) (?:my |the |a )?(?:own )?(?:tongue )?click(?:s|ing)?(?: sound)?$|^this is (?:my|how i) (?:tongue )?click$"),
            FORGET_CLICKS = p("^(?:forget|delete|remove) my (?:tongue )?click(?: sound)?$"),
            WRITING = p("^(?:open |show )?(?:my )?(?:details|saved details|learned fixes|fixes)$|^(?:open )?(?:the )?writing (?:screen|settings|page)$|^practi[cs]e (?:typing|writing)$");

    /** What this is as a keyboard command, or null. */
    static Keys parse(String raw, Book book) {
        if (raw == null) return null;
        // s keeps the words as heard, for text that goes into the box. t is for matching.
        String s = raw.trim().replaceAll("[\\s.!?,]+$", "").replaceFirst("(?i)^(?:please |can you |could you |ok |okay )+", "").trim();
        String t = Fuzzy.normalize(s).replaceAll("( please| for me)+$", "");
        String now = t.replaceAll("( now| please)+$", "");
        if (t.isEmpty()) return null;
        Matcher m;
        Keys k;

        if ((m = BACK.matcher(now)).matches()) { k = new Keys(Op.BACKSPACE); k.n = m.group(2) != null ? times(m.group(2)) : count(m.group(1)); return ok(k); }
        if ((m = BACKS.matcher(now)).matches()) { k = new Keys(Op.BACKSPACE); k.n = count(m.group(1)); return ok(k); }
        if (ALL.matcher(now).matches()) return new Keys(Op.DELETE_ALL);
        if (now.equals("clear")) return new Keys(Op.CLEAR_HINT);
        if (THAT.matcher(now).matches()) return new Keys(Op.DELETE_THAT);
        if ((m = DELETE_UNIT.matcher(now)).matches()) return unit(Op.DELETE, m, 1);
        if (LINE.matcher(now).matches()) return new Keys(Op.NEWLINE);
        if (PARA.matcher(now).matches()) return new Keys(Op.PARAGRAPH);
        if ((m = SPACES.matcher(now)).matches()) { k = new Keys(Op.SPACE); k.n = count(m.group(1)); return ok(k); }
        if ((m = BOX.matcher(now)).matches()) return new Keys("previous".equals(m.group(1)) || "last".equals(m.group(1)) ? Op.PREVIOUS_BOX : Op.NEXT_BOX);
        if (ENTERS.matcher(now).matches()) return new Keys(Op.ENTER);

        if (SEL_ALL.matcher(now).matches()) { k = new Keys(Op.SELECT_ALL); return k; }
        if (SEL_THAT.matcher(now).matches()) return new Keys(Op.SELECT_THAT);
        if (SEL_NONE.matcher(now).matches()) return new Keys(Op.SELECT_NONE);
        if ((m = SEL_UNIT.matcher(now)).matches()) return unit(Op.SELECT, m, 1);
        if ((m = CLIP.matcher(now)).matches()) { k = new Keys(m.group(1).equals("cut") ? Op.CUT : Op.COPY); k.unit = Unit.THAT; return k; }
        if ((m = CLIP_ALL.matcher(now)).matches()) { k = new Keys(m.group(1).equals("cut") ? Op.CUT : Op.COPY); k.unit = Unit.ALL; return k; }
        if ((m = CLIP_UNIT.matcher(now)).matches()) return unit(m.group(1).equals("cut") ? Op.CUT : Op.COPY, m, 2);
        if (PASTES.matcher(now).matches()) return new Keys(Op.PASTE);
        if (REDOS.matcher(now).matches()) return new Keys(Op.REDO);

        if (KEYS_ON.matcher(now).matches()) return new Keys(Op.SHOW_KEYBOARD);
        if (KEYS_OFF.matcher(now).matches()) return new Keys(Op.HIDE_KEYBOARD);
        if (TYPING_OFF.matcher(now).matches() && !TYPING_ON.matcher(now).matches()) return new Keys(Op.STOP_TYPING);
        if (TYPING_ON.matcher(now).matches()) return new Keys(Op.START_TYPING);
        if (WORDS_ON.matcher(now).matches()) return new Keys(Op.SHOW_WORDS);
        if (WORDS_OFF.matcher(now).matches()) return new Keys(Op.HIDE_WORDS);
        if ((m = CLICKS.matcher(now)).matches()) return new Keys("on".equals(m.group(1) != null ? m.group(1) : m.group(2)) ? Op.CLICKS_ON : Op.CLICKS_OFF);
        if (TEACH.matcher(now).matches()) return new Keys(Op.TEACH_CLICK);
        if (FORGET_CLICKS.matcher(now).matches()) return new Keys(Op.FORGET_CLICK);
        if (WRITING.matcher(now).matches()) return new Keys(Op.OPEN_WRITING);

        if ((m = GO_EDGE.matcher(now)).matches()) {
            k = new Keys(m.group(1).equals("end") ? Op.GO_END : Op.GO_START);
            String of = m.group(2);
            k.unit = of == null || of.matches("text|message|box") ? Unit.ALL : unit(of);
            k.bare = of == null;
            return k;
        }
        if ((m = GO_UNITS.matcher(now)).matches()) {
            k = new Keys(Op.GO_BY);
            k.next = m.group(1).matches("right|forwards?|ahead");
            k.n = count(m.group(2));
            k.unit = unit(m.group(3));
            return ok(k);
        }
        if ((m = GO_CURSOR.matcher(now)).matches()) {
            k = new Keys(Op.GO_BY);
            k.next = m.group(1).matches("right|forward");
            k.n = count(m.group(2));
            k.pointer = true;
            return ok(k);
        }

        // Saved details. Only names it knows, or has: "my battery is low" is not one.
        if ((m = SAVE.matcher(s)).matches() && (known(key(m.group(2))) || m.group(1).toLowerCase(Locale.ROOT).startsWith("s") && !m.group(1).equalsIgnoreCase("set"))) return detail(Op.SAVE_DETAIL, m.group(2), m.group(3));
        if ((m = MY_IS.matcher(s)).matches() && known(key(m.group(1))) && plausible(key(m.group(1)), m.group(2))) return detail(Op.SAVE_DETAIL, m.group(1), m.group(2));
        if ((m = TYPE_MY.matcher(t)).matches() && mine(m.group(1), book)) return detail(Op.TYPE_DETAIL, m.group(1), "");
        if ((m = SAY_MY.matcher(t)).matches() && mine(m.group(1), book)) return detail(Op.SAY_DETAIL, m.group(1), "");
        if ((m = FORGET_MY.matcher(t)).matches() && book.has(key(m.group(1)))) return detail(Op.FORGET_DETAIL, m.group(1), "");
        if (FIX_YES.matcher(now).matches()) return new Keys(Op.ALWAYS_FIX);
        if ((m = FIX_NO.matcher(s)).matches()) { k = new Keys(Op.STOP_FIXING); k.from = m.group(1).trim(); k.soft = true; return k; }

        // Fixing words
        if ((m = REPLACES.matcher(s)).matches()) return swap(m.group(2), m.group(3), m.group(1) != null, false);
        if ((m = CHANGE.matcher(s)).matches()) return swap(m.group(2), m.group(3), m.group(1) != null, true);
        if ((m = MEANS.matcher(s)).matches() && !m.group(1).matches("(?i)(what|that|it|this|to|when|if|you|we|he|she|they)\\b.*") && m.group(1).trim().split(" ").length <= 5) { k = new Keys(Op.MEANT); k.to = m.group(1).trim(); return k; }
        if ((m = NOT.matcher(s)).matches()) return swap(m.group(2), m.group(1), false, true);
        if ((m = GO_WORD.matcher(s)).matches()) { k = new Keys(m.group(1).equalsIgnoreCase("before") ? Op.GO_BEFORE : Op.GO_AFTER); k.from = m.group(2).trim(); k.soft = true; return k; }
        if ((m = WORD_PHRASE.matcher(s)).matches()) { k = new Keys(Op.DELETE_PHRASE); k.from = m.group(1).trim(); return k; }
        // "delete tomorrow", "select tomorrow", "copy tomorrow": only when it's really in the text.
        if ((m = DELETE_SOFT.matcher(s)).matches()) { k = new Keys(Op.DELETE_PHRASE); k.from = m.group(1).trim(); k.soft = true; return k; }
        if ((m = SEL_PHRASE.matcher(s)).matches()) { k = new Keys(Op.SELECT_PHRASE); k.from = m.group(1).trim(); k.soft = true; return k; }
        if ((m = CLIP_PHRASE.matcher(s)).matches()) { k = new Keys(m.group(1).equalsIgnoreCase("cut") ? Op.CUT : Op.COPY); k.unit = Unit.THAT; k.from = m.group(2).trim(); k.soft = true; return k; }
        return null;
    }

    private static Keys ok(Keys k) { return k.n >= 1 ? k : null; }

    private static Keys unit(Op op, Matcher m, int g) {
        Keys k = new Keys(op);
        String side = m.group(g);
        k.next = "next".equals(side);
        k.here = "this".equals(side) || "current".equals(side);
        k.n = count(m.group(g + 1));
        k.unit = unit(m.group(g + 2));
        return ok(k);
    }

    private static Keys swap(String from, String to, boolean every, boolean soft) {
        Keys k = new Keys(Op.REPLACE);
        k.from = from.trim(); k.to = to.trim(); k.every = every; k.soft = soft;
        return k.from.isEmpty() || k.to.isEmpty() ? null : k;
    }

    private static Unit unit(String u) {
        switch (u) {
            case "word": return Unit.WORD;
            case "sentence": return Unit.SENTENCE;
            case "line": return Unit.LINE;
            case "paragraph": return Unit.PARAGRAPH;
            default: return Unit.LETTER;
        }
    }

    private static int times(String s) { return s.equals("twice") ? 2 : s.equals("thrice") ? 3 : 1; }

    private static int count(String s) {
        if (s == null) return 1;
        if (s.endsWith("couple of")) return 2;
        if (s.endsWith("few")) return 3;
        return Fuzzy.number(s);
    }

    private static final Pattern UNFINISHED = p("^(?:(?:delete|erase|remove|select|copy|cut|clear)(?: the| my)?(?: last| previous| next)?(?: " + N + ")?|(?:replace|change|swap|correct)(?: .+)?|"
            + "(?:replace|swap) .+ (?:with|for|by)|change .+ (?:to|into)|i (?:meant|mean)(?: to(?: say| type)?)?|(?:go|move)(?: the)?(?: cursor)?(?: to)?(?: before| after)?(?: the)?|"
            + "back ?space by|(?:save|set|store) my.*|type my|start|stop|show|hide|always)$");

    /** How long the words must stay the same before acting, or -1 if this isn't a keyboard command. */
    static long settle(String raw, Book book) {
        String t = Fuzzy.normalize(raw);
        Keys k = parse(raw, book);
        if (k == null) return UNFINISHED.matcher(t).matches() ? 1600 : -1;
        switch (k.op) {
            case REPLACE: case MEANT: case GO_BEFORE: case GO_AFTER: return 1000;
            case SAVE_DETAIL: return 1800;
            case DELETE_PHRASE: case SELECT_PHRASE: return k.soft ? 1200 : 900;
            case BACKSPACE: return k.n == 1 && !t.matches(".*(once|one)( times?)?") ? 650 : 450;      // "…5 times" may follow
            case DELETE_THAT: return t.equals("delete") || t.equals("erase") ? 1200 : 450;
            case COPY: case CUT: return !k.from.isEmpty() ? 1200 : t.equals("copy") || t.equals("cut") ? 900 : 450;
            case SELECT_ALL: return 700;            // "…and backspace" may follow
            case SPACE: case PASTE: case CLEAR_HINT: return 700;
            case START_TYPING: return t.matches("type|dictate") ? 2400 : t.matches("(type|write|dictate) .*") ? 1300 : 450;       // "type…" mostly goes on
            case GO_END: case GO_START: return k.bare ? 700 : 450;
            default: return 450;
        }
    }

    // ------------------------------------------------------------------ saved details

    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList("name", "full name", "email", "phone number", "roll number", "register number", "registration number",
            "address", "college", "department", "hostel", "room number", "date of birth", "birthday", "website", "github", "linkedin", "instagram", "upi id", "blood group"));

    /** One name for the same thing: "email id", "mail" and "email address" are all "email". */
    static String key(String s) {
        String k = Fuzzy.normalize(s);
        if (k.matches("(e ?)?mail( id| address)?|gmail( id)?|college (e ?)?mail( id)?")) return k.startsWith("college") ? "college email" : "email";
        if (k.matches("(phone|mobile|cell|whatsapp)( number| no)?")) return "phone number";
        if (k.matches("roll( number| no)?")) return "roll number";
        if (k.matches("reg(ister|istration)? (number|no)")) return "register number";
        if (k.matches("home address|full address")) return "address";
        if (k.matches("dob|birth date")) return "date of birth";
        return k;
    }

    static boolean known(String key) { return KNOWN.contains(key) || key.equals("college email"); }
    private static boolean mine(String said, Book b) { String k = key(said); return known(k) || b.has(k); }

    /** Things that must never be kept in a plain list. */
    static boolean secret(String key) {
        return (" " + key + " ").matches(".* (passwords?|passcode|pin|cvv|cvc|otp|card( number)?|credit|debit|aadhaa?r|pan( card| number)?|passport( number)?|account number|bank account|atm|secret|token|api key) .*");
    }

    /** "My phone is dead" and "my name is Kumar" are just talk. Saying "save my…" always works. */
    private static boolean plausible(String key, String value) {
        if (key.equals("name") || key.equals("full name") || value.matches("(?i)from .+")) return false;
        if (key.endsWith("number")) return value.matches(".*\\d.*\\d.*");
        if (key.endsWith("email") || key.equals("upi id")) return spoken(key, value.trim()).contains("@");
        return true;
    }

    private static Keys detail(Op op, String key, String value) {
        Keys k = new Keys(op);
        k.from = key(key);
        k.to = value.isEmpty() ? "" : spoken(k.from, value.trim());
        return k.from.isEmpty() || k.from.split(" ").length > 4 ? null : k;
    }

    /** "asha at gmail dot com" is an address, and "c h 22 0 10" is a roll number. */
    static String spoken(String key, String v) {
        if (key.matches(".*(email|upi id|website|github|linkedin|instagram).*")) {
            return v.toLowerCase(Locale.ROOT).replaceAll(" at the rate(?: of)? | at (?=\\S+ dot |\\S+\\.)| @ ?", "@").replaceAll("(?<=^\\S{1,40}) at (?=\\S+$)", "@")
                    .replaceAll(" dot ", ".").replaceAll(" underscore ", "_").replaceAll(" (?:dash|hyphen) ", "-").replaceAll(" slash ", "/").replaceAll("\\s+", "");
        }
        if (key.matches(".*(roll|register|registration) number")) return v.replaceAll("(?i) dot ", ".").replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (key.equals("phone number")) return v.replaceAll("(?i)plus ", "+").replaceAll("(?<=\\d)[\\s-]+(?=\\d)", "");
        return v;
    }

    // ------------------------------------------------------------------ text

    /** A text box's content and its cursor (a = b) or selection. */
    static final class Edit {
        final String text;
        final int a, b;
        Edit(String t, int a, int b) { text = t; this.a = clamp(t, Math.min(a, b)); this.b = clamp(t, Math.max(a, b)); }
        private static int clamp(String t, int i) { return Math.max(0, Math.min(t.length(), i)); }
        boolean selected() { return b > a; }
        @Override public String toString() { return text.substring(0, a) + (selected() ? "[" + text.substring(a, b) + "]" : "|") + text.substring(b); }
        @Override public boolean equals(Object o) { return o instanceof Edit && ((Edit) o).text.equals(text) && ((Edit) o).a == a && ((Edit) o).b == b; }
        @Override public int hashCode() { return text.hashCode() * 31 + a; }
    }

    private static boolean space(char c) { return Character.isWhitespace(c) || c == '\u00A0'; }

    /** The part of the text an amount and a unit stand for, next to the cursor. Null if there is none. */
    static int[] range(Edit e, Unit u, int n, boolean next, boolean here) {
        String t = e.text;
        int from = e.a, to = e.b;
        if (u == Unit.ALL) return t.isEmpty() ? null : new int[] {0, t.length()};
        if (here) {
            int l = Math.min(e.a, t.length()), r = l;
            while (l > 0 && !edge(t, l - 1, u)) l--;
            while (r < t.length() && !edge(t, r, u)) r++;
            if (u == Unit.SENTENCE && r < t.length() && ".!?".indexOf(t.charAt(r)) >= 0) r++;
            while (l < r && space(t.charAt(l))) l++;
            return l == r ? range(e, u, 1, false, false) : new int[] {l, r};
        }
        for (int i = 0; i < n; i++) {
            int was = next ? to : from;
            if (next) to = step(t, to, u, true); else from = step(t, from, u, false);
            if ((next ? to : from) == was) break;
        }
        if (next) { from = e.b; if (u != Unit.LETTER) while (from < to && space(t.charAt(from))) from++; } else to = e.a;
        return from == to ? null : new int[] {from, to};
    }

    private static boolean edge(String t, int i, Unit u) {
        char c = t.charAt(i);
        switch (u) {
            case LINE: return c == '\n';
            case PARAGRAPH: return c == '\n' && (i + 1 < t.length() && t.charAt(i + 1) == '\n' || i > 0 && t.charAt(i - 1) == '\n');
            case SENTENCE: return c == '\n' || ".!?".indexOf(c) >= 0 && (i + 1 >= t.length() || space(t.charAt(i + 1)));
            default: return space(c);
        }
    }

    /** One unit further from i. Whole emoji and accented letters count as one letter. */
    private static int step(String t, int i, Unit u, boolean ahead) {
        int len = t.length();
        if (u == Unit.LETTER) {
            if (ahead ? i >= len : i <= 0) return i;
            BreakIterator bi = BreakIterator.getCharacterInstance(Locale.ROOT);
            bi.setText(t);
            int j = ahead ? bi.following(i) : bi.preceding(i);
            return whole(t, j == BreakIterator.DONE ? (ahead ? len : 0) : j, ahead);
        }
        if (ahead) {
            while (i < len && (space(t.charAt(i)) || u != Unit.WORD && edge(t, i, u))) i++;
            while (i < len && !edge(t, i, u)) i++;
            if (u == Unit.SENTENCE && i < len && t.charAt(i) != '\n') i++;
            return i;
        }
        while (i > 0 && (space(t.charAt(i - 1)) || u != Unit.WORD && edge(t, i - 1, u))) i--;
        while (i > 0 && !edge(t, i - 1, u)) i--;
        while (i < len && u != Unit.WORD && space(t.charAt(i))) i++;
        return i;
    }

    /** Never between the two halves of an emoji, or inside one joined from several (family, flags, skin tones). */
    private static int whole(String t, int i, boolean ahead) {
        while (i > 0 && i < t.length()) {
            char c = t.charAt(i), before = t.charAt(i - 1);
            boolean inside = Character.isLowSurrogate(c) && Character.isHighSurrogate(before)
                    || c == '\u200D' || before == '\u200D' || c == '\uFE0F'
                    || c == '\uD83C' && i + 1 < t.length() && t.charAt(i + 1) >= '\uDFFB' && t.charAt(i + 1) <= '\uDFFF';
            if (!inside) break;
            i += ahead ? 1 : -1;
        }
        return i;
    }

    /** Deletes a range and the one space it would leave behind. */
    static Edit cut(Edit e, int from, int to, boolean tidy) {
        String t = e.text;
        if (tidy) {
            boolean endsHere = to >= t.length() || space(t.charAt(to)) || ",.!?;:".indexOf(t.charAt(to)) >= 0;
            if (from > 0 && t.charAt(from - 1) == ' ' && endsHere) from--;
            else if (to < t.length() && t.charAt(to) == ' ' && (from == 0 || space(t.charAt(from - 1)))) to++;
        }
        return new Edit(t.substring(0, from) + t.substring(to), from, from);
    }

    /** Puts words in at the cursor the way a person would: spaces where needed, a capital to start a sentence. */
    static Edit insert(Edit e, String words) {
        String before = e.text.substring(0, e.a), after = e.text.substring(e.b), add = words;
        if (!add.startsWith("\n") && !add.equals(" ")) add = add.trim();
        if (add.isEmpty()) return e;
        String seen = visible(before);
        boolean start = seen.trim().isEmpty() || seen.trim().matches("(?s).*[.!?]") || seen.endsWith("\n");
        if (start) add = capital(add);
        boolean joins = ",.!?;:)".indexOf(add.charAt(0)) >= 0 || space(add.charAt(0));
        if (!seen.isEmpty() && !space(seen.charAt(seen.length() - 1)) && !seen.endsWith("(") && !joins) add = " " + add;
        if (!after.isEmpty() && Character.isLetterOrDigit(after.codePointAt(0)) && !add.endsWith("\n") && !add.endsWith(" ")) add += " ";
        String t = before + add + after;
        int at = before.length() + add.length();
        return new Edit(t, at, at);
    }

    static String visible(String s) { return s.replaceAll("[\\u200B-\\u200C\\u2060\\uFEFF]", ""); }

    static String capital(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) return i > 0 && !s.substring(0, i).trim().isEmpty() ? s : s.substring(0, i) + Character.toUpperCase(s.charAt(i)) + s.substring(i + 1);
        return s;
    }

    /** "how are you question mark" is a question. "the word comma" is the word. */
    static String punctuate(String s) {
        String keep = s.replaceAll("(?i)\\bthe words? (comma|full stop|question mark|exclamation (?:mark|point)|new line|new paragraph)\\b", "\u0001$1\u0002");
        String out = keep.replaceAll("(?i)(?<!\u0001)[ ,.]*\\bquestion mark\\b[.,]?", "?").replaceAll("(?i)(?<!\u0001)[ ,.]*\\bexclamation (?:mark|point)\\b[.,]?", "!")
                .replaceAll("(?i)(?<!\u0001)[ ,.]*\\bfull stop\\b[.,]?", ".").replaceAll("(?i)(?<!\u0001)[ ,.]*\\bcomma\\b[.,]?", ",")
                .replaceAll("(?i)(?<!\u0001) *\\bnew paragraph\\b *", "\n\n").replaceAll("(?i)(?<!\u0001) *\\bnew line\\b *", "\n")
                .replace("\u0001", "").replace("\u0002", "");
        // A capital after each full stop, question or exclamation mark and new line it made.
        Matcher m = p("([.!?] +|\\n)(\\p{Ll})").matcher(out);
        StringBuffer b = new StringBuffer();
        if (!out.equals(s)) { while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(m.group(1) + m.group(2).toUpperCase(Locale.ROOT))); m.appendTail(b); out = b.toString(); }
        return out;
    }

    /** The words of a text: where each starts and ends, without the punctuation around it. */
    static List<int[]> words(String t) {
        List<int[]> out = new ArrayList<>();
        int i = 0;
        while (i < t.length()) {
            while (i < t.length() && space(t.charAt(i))) i++;
            int s = i;
            while (i < t.length() && !space(t.charAt(i))) i++;
            int a = s, b = i;
            while (a < b && !letter(t, a)) a++;
            while (b > a && !letter(t, b - 1)) b--;
            if (a == b) { a = s; b = i; }          // "…", ":)" or an emoji on its own
            if (a < b) out.add(new int[] {a, b});
        }
        return out;
    }

    private static boolean letter(String t, int i) {
        char c = t.charAt(i);
        return Character.isLetterOrDigit(c) || Character.isSurrogate(c) || Character.getType(c) == Character.NON_SPACING_MARK || Character.getType(c) == Character.COMBINING_SPACING_MARK;
    }

    private static String plain(String s) { return Fuzzy.normalize(s).replace("'", ""); }

    /** Every place these words stand in the text, ignoring capitals and punctuation. */
    static List<int[]> find(String t, String phrase) {
        List<int[]> out = new ArrayList<>(), w = words(t);
        String want = plain(phrase);
        int n = want.isEmpty() ? 0 : want.split(" ").length;
        if (n == 0) {                                 // not letters this can compare, such as Tamil or an emoji
            for (int i = t.indexOf(phrase); i >= 0 && !phrase.isEmpty(); i = t.indexOf(phrase, i + phrase.length())) out.add(new int[] {i, i + phrase.length()});
            return out;
        }
        for (int i = 0; i + n <= w.size(); i++) {
            int a = w.get(i)[0], b = w.get(i + n - 1)[1];
            if (plain(t.substring(a, b)).equals(want)) out.add(new int[] {a, b});
        }
        return out;
    }

    /** How words sound, roughly, for Indian names in English letters: "Laxmi", "Lakshmi" and "luck shmi" come out close. */
    static String sound(String s) {
        String k = plain(s).replace(" ", "");
        k = k.replace("x", "ks").replace("ph", "f").replace("ck", "k").replace("q", "k").replaceAll("c(?=[eiy])", "s").replaceAll("ch", "C").replace("c", "k")
                .replace("sh", "s").replace("z", "s").replace("w", "v").replaceAll("(?<=[bdgjklprt])h", "").replaceAll("ee|ea|ie|y", "i").replaceAll("oo|ou", "u").replaceAll("au|aw|o", "o").replaceAll("a+h?", "a");
        return k.replaceAll("(.)\\1+", "$1");
    }

    static double alike(String a, String b) {
        String x = plain(a).replace(" ", ""), y = plain(b).replace(" ", "");
        if (x.isEmpty() || y.isEmpty()) return 0;
        String i = sound(a), j = sound(b);
        double r = Math.max(Fuzzy.ratio(x, y), 0.97 * Fuzzy.ratio(i, j));
        // The same consonants in the same order count for a lot: vowels are what gets misheard.
        String c = i.replaceAll("[aeiou]", ""), d = j.replaceAll("[aeiou]", "");
        if (c.length() >= 2 && d.length() >= 2) r = Math.max(r, 0.5 * r + 0.45 * Fuzzy.ratio(c, d));
        return r;
    }

    static final double CLOSE = 0.5;

    /** The words in the text that sound most like these, or null. Newer words win a tie. */
    static int[] closest(String t, String meant) {
        List<int[]> w = words(t);
        int want = Math.max(1, plain(meant).split(" ").length), from = Math.max(0, w.size() - 60);
        double best = CLOSE;
        int[] out = null;
        for (int i = from; i < w.size(); i++) for (int n = Math.max(1, want - 1); n <= Math.min(want + 2, 4) && i + n <= w.size(); n++) {
            int a = w.get(i)[0], b = w.get(i + n - 1)[1];
            String s = t.substring(a, b);
            if (s.indexOf('\n') >= 0 || plain(s).equals(plain(meant))) continue;
            double v = alike(s, meant) - 0.04 * Math.abs(n - want);
            if (v >= best) { best = v; out = new int[] {a, b}; }
        }
        return out;
    }

    /** Swaps a range for other words, keeping a capital that was there. */
    static Edit swap(Edit e, int from, int to, String words) {
        String was = e.text.substring(from, to), w = words.trim();
        if (!was.isEmpty() && Character.isUpperCase(was.charAt(0)) && !(was.length() == 1 && was.equals("I"))) w = capital(w);
        String t = e.text.substring(0, from) + w + e.text.substring(to);
        // The cursor stays where the person was writing.
        int at = e.b >= to ? e.b + w.length() - (to - from) : e.b <= from ? e.b : from + w.length();
        return new Edit(t, at, at);
    }

    /** What to change to get from one text to the other: {from, to} in the old one, and the new words between. */
    static int[] diff(String old, String now) {
        int a = 0, max = Math.min(old.length(), now.length());
        while (a < max && old.charAt(a) == now.charAt(a)) a++;
        int x = old.length(), y = now.length();
        while (x > a && y > a && old.charAt(x - 1) == now.charAt(y - 1)) { x--; y--; }
        // Not through the middle of an emoji
        if (a > 0 && (a < old.length() && Character.isLowSurrogate(old.charAt(a)) || a < now.length() && Character.isLowSurrogate(now.charAt(a)))) a--;
        if (x < old.length() && Character.isLowSurrogate(old.charAt(x)) && x < old.length()) { x++; y++; }
        return new int[] {a, x, y};
    }

    // ------------------------------------------------------------------ learned fixes

    /** Puts right the words a person has asked to always have fixed. */
    static String fix(String words, Map<String, String> fixes) {
        for (Map.Entry<String, String> f : fixes.entrySet()) {
            List<int[]> at = find(words, f.getKey());
            for (int i = at.size() - 1; i >= 0; i--) words = words.substring(0, at.get(i)[0]) + f.getValue() + words.substring(at.get(i)[1]);
        }
        return words;
    }

    /** Whether a correction is a mishearing worth learning, rather than a change of mind ("tomorrow" to "today"). */
    static boolean misheard(String from, String to) {
        return !plain(from).isEmpty() && !plain(from).equals(plain(to)) && alike(from, to) >= 0.6 && plain(from).length() >= 3;
    }
}
