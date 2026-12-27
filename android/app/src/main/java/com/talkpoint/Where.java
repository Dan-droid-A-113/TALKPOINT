package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which device a sentence is for. "open WhatsApp" is for this phone, "open WhatsApp on Blue PC" and
 * "Blue PC, open WhatsApp" are for the computer of that name. When in doubt it's this phone.
 * Plain Java, so it can be tested on a computer. [feature: laptop]
 */
final class Where {

    enum Device { PHONE, COMPUTER }

    final Device device;
    /** What to do there, without the name of the device. */
    final String text;
    /** False: the name was only nearly right, or it may be part of what's searched for. Ask first. */
    final boolean sure;

    /** No device was named, so it may have been talk in the room. The laptop then only does it when the exact name of something was said. */
    final boolean bare;

    private Where(Device device, String text, boolean sure) { this(device, text, sure, false); }
    private Where(Device device, String text, boolean sure, boolean bare) { this.device = device; this.text = text; this.sure = sure; this.bare = bare; }

    private static final String POLITE = "(?:(?:please|now|for me) ?)*";
    private static final Pattern LEAD = Pattern.compile("^(?:(?:hey|ok|okay|please) )*(?:(?:on|tell|ask|use) )?(?:(?:my|the|this) )?(.+)$");
    private static final Pattern THIS = Pattern.compile("^(.+?) (?:on|in|using) (?:my |the |this )?(?:phone|mobile|mobile phone|cell phone)(?: " + POLITE + ")?$");
    private static final Pattern COMPUTER = Pattern.compile("^(?:laptop|computer|pc|p c)$");
    /** "lock my laptop": the device is what it's done to. */
    private static final Pattern WHOLE = Pattern.compile("^(?:please )?(lock|mute|unmute|pause) (?:my |the )?(.+?)(?: " + POLITE + ")?$");

    /** Everything after these is somebody's words, so "…on my laptop" at the end belongs to them. */
    private static final Pattern WORDS = Pattern.compile("^(?:(?:please|can you|could you) )*(?:text|tell|message|msg|send|reply|respond|answer|type|write|note|say|remind|email|mail|ask|inform|let|whatsapp|call|dictate|add|save|forward|share|record|commit)\\b.*");
    private static final Pattern LOOKS = Pattern.compile("^(?:(?:please|can you|could you) )*(?:search|google|look|find|check|show me|what|what's|how|who|when|where|why|is|are|does|do|which)\\b.*");
    /** What's left of "turn on my laptop" once "on my laptop" is gone. */
    private static final Pattern HALF = Pattern.compile("^(?:please )?(?:turn|switch|power|put|log|sign|get|go|come|open|work|working|i'm|i am|it's|it is|start|keep|that's|stay|move)$");

    private static final double SURE = 0.8, NEARLY = 0.6;

    /** heard: as it was recognised. computer: what the computer calls itself, or null when none is paired. Null: nothing was said about a device. */
    static Where find(String heard, String computer) {
        String t = Fuzzy.normalize(heard);
        Matcher m = THIS.matcher(t);
        if (m.matches() && !WORDS.matcher(m.group(1)).matches() && !HALF.matcher(m.group(1)).matches()) return new Where(Device.PHONE, m.group(1), true);
        if (computer == null || Fuzzy.normalize(computer).isEmpty()) return null;

        // "lock my laptop"
        m = WHOLE.matcher(t);
        if (m.matches() && like(m.group(2), computer) >= SURE) return new Where(Device.COMPUTER, m.group(1).equals("lock") ? "lock the computer" : m.group(1), true);

        // "Blue PC, open WhatsApp": the name comes first, so what follows is for it, whatever it is
        m = LEAD.matcher(t);
        if (m.matches()) {
            String[] w = m.group(1).split(" ");
            int best = 0;
            double how = 0;
            for (int n = 1; n < w.length && n <= most(computer); n++) {
                double l = like(join(w, 0, n), computer);
                if (l > how) { how = l; best = n; }
            }
            // Only its own name, or "on my laptop, …". A sentence can begin with "computer science…".
            boolean own = best > 0 && !COMPUTER.matcher(join(w, 0, best)).matches(), said = t.matches("^(?:(?:hey|ok|okay|please) )*(?:on|tell|ask|use) .*");
            if (how >= SURE && (own || said)) {
                String rest = join(w, best, w.length).replaceFirst("^(?:to|and|please) ", "");
                if (!rest.isEmpty()) return new Where(Device.COMPUTER, rest, true);
            }
        }

        // "open WhatsApp on Blue PC"
        String end = t.replaceFirst("(?: (?:please|now|for me|too|also|as well))+$", "");
        int at = Math.max(end.lastIndexOf(" on "), Math.max(end.lastIndexOf(" in "), end.lastIndexOf(" using ")));
        if (at < 0) return null;
        String what = end.substring(0, at), name = end.substring(end.indexOf(' ', at + 1) + 1).replaceFirst("^(?:my|the|this) ", "");
        double how = like(name, computer);
        if (how < NEARLY || WORDS.matcher(what).matches() || HALF.matcher(what).matches()) return null;
        boolean own = !COMPUTER.matcher(name).matches();
        return new Where(Device.COMPUTER, what, how >= SURE && (own || !LOOKS.matcher(what).matches()));
    }

    // ---------------------------------------------------------------- without "Talkpoint" in front

    /** What the laptop does when it's said without any name. The same list is in link.py. Anything else is talk in the room. */
    private static final Pattern ALONE = Pattern.compile("^(?:volume (?:up|down)|mute|unmute|play|pause|play pause|(?:next|previous) (?:song|track|tab)|new tab|refresh|reload|show (?:the )?desktop"
            + "|(?:minimize|maximize)(?: (?:this|the) window)?|lock (?:the|my) computer|(?:scroll|page) (?:up|down|left|right)(?: a (?:lot|bit|little))?)$");
    private static final Pattern OPENS = Pattern.compile("^(?:open|launch|start|switch to|go to)(?: up)?(?: (?:the|my))? (.+)$");
    /** "open it", "open your books", "open the door for him": nothing that's called that is on a laptop. */
    private static final Pattern NO_NAME = Pattern.compile("\\b(?:and|then|or|but|if|so|it|its|this|that|these|those|him|his|her|them|their|you|your|me|us|our|we|i|he|she|they|a|an|some|any|to|for|from|with|at|by|is|are|was|be|not"
            + "|laptop|computer|pc|phone|mobile|home|sleep|bed)\\b|(?:^| )(?:on|in|using|of|the|my|up)$|^(?:on|in|up|out)\\b");
    private static final Pattern A_NAME = Pattern.compile("(?:microsoft )?to do|phone link|on screen keyboard");
    private static final Pattern CALLED = Pattern.compile("^(?:(?:hey|ok|okay|please|and|also) )*(?:(?:on|tell|ask|use) )?(?:(?:my|the|this) )?(?:laptop|computer|pc|p c) (?:(?:to|and|please) )?(.+)$");
    private static final Pattern ASKED = Pattern.compile("^(?:(?:please|okay|ok|now|can you|could you|and|also) )*(.+?)(?: (?:please|now|for me|too|also|as well))*$");
    /** "can you mute", "please mute" is what people say to each other in a call. */
    private static final Pattern A_PERSON = Pattern.compile("^(?:.* )?(?:can|could) you .*|.*\\bplease\\b.*\\bmute\\b.*|.*\\bmute\\b.*\\bplease\\b.*");
    private static final Pattern MINE = Pattern.compile(".* (?:my|this) (?:phone|mobile|mobile phone|cell phone)\\b.*");
    /** "Blue PC is slow": about it, not to it. */
    private static final Pattern ABOUT = Pattern.compile("^(?:is|isn't|was|wasn't|has|hasn't|had|does|doesn't|did|didn't|can't|will|won't|would|and|or|but|with|from|laptops?|computer|gaming|keeps|got)\\b.*");

    /** The strict list. What it returns is what's sent, null when it isn't on the list. */
    static String strict(String said) {
        String all = Fuzzy.normalize(said);
        Matcher m = ASKED.matcher(all);
        if (!m.matches()) return null;
        String t = m.group(1).replace("minimise", "minimize").replace("maximise", "maximize")
                .replaceFirst("^(?:turn up|increase|raise) the volume$|^turn the volume up$|^volume higher$", "volume up")
                .replaceFirst("^(?:turn down|decrease|lower|reduce) the volume$|^turn the volume down$|^volume lower$", "volume down")
                .replaceFirst("^(play|pause) the (?:music|song|video)$", "$1").replaceFirst("^(?:open )?a? ?new tab$", "new tab");
        if (ALONE.matcher(t).matches()) return t.indexOf(' ') < 0 && A_PERSON.matcher(all).matches() ? null : t;
        // names that come as two words
        t = t.replaceAll("\\byou tube\\b", "youtube").replaceAll("\\bwhat'?s ?app\\b|\\bwhat s app\\b", "whatsapp").replaceAll("\\blinked in\\b", "linkedin").replaceAll("\\bface book\\b", "facebook")
                .replaceAll("\\binsta gram\\b", "instagram").replaceAll("\\bnote pad\\b", "notepad").replaceAll("\\bpower point\\b", "powerpoint");
        m = OPENS.matcher(t);
        return m.matches() && m.group(1).split(" ").length <= 4 && (A_NAME.matcher(m.group(1)).matches() || !NO_NAME.matcher(m.group(1)).find()) ? t : null;
    }

    /**
     * Said without "Talkpoint": the laptop, if it's one of the few things it does, called by its name or not. "…on my phone"
     * is for the phone. Null: talk in the room. That goes nowhere, not even to the laptop.
     */
    static Where unnamed(String heard, String computer) {
        if (computer == null) return null;
        if (heard.codePoints().anyMatch(c -> c > 0x24F && Character.isLetter(c))) return null;             // normalize() would drop those words and keep the rest
        String t = Fuzzy.normalize(heard), does;
        if (like(t, computer) >= SURE) return null;                                    // only its name so far
        Matcher m = THIS.matcher(t);
        if (m.matches()) return !MINE.matcher(t).matches() || (does = strict(m.group(1))) == null ? null : new Where(Device.PHONE, does, true);
        m = CALLED.matcher(t);
        if (m.matches() && (does = strict(m.group(1))) != null) return new Where(Device.COMPUTER, does, true);
        Where w = find(t.replaceFirst("^(?:and|also) ", ""), computer);
        if (w != null) {
            if (w.device != Device.COMPUTER || !w.sure) return null;
            if ((does = strict(w.text)) != null) return new Where(Device.COMPUTER, does, true);
            // "Blue PC, …" was called by its own name, so it may say itself that it can't.
            if (!t.endsWith(" " + w.text) || ABOUT.matcher(w.text).matches()) return null;
            String name = t.substring(0, t.length() - w.text.length()).trim().replaceFirst(" (?:to|and|please)$", "").replaceFirst("^(?:(?:hey|ok|okay|please) )*(?:(?:on|tell|ask|use) )?", "");
            return !COMPUTER.matcher(name.replaceFirst("^(?:my|the|this) ", "")).matches() && like(name, computer) > 0.95 ? w : null;
        }
        return (does = strict(t)) == null ? null : new Where(Device.COMPUTER, does, true, true);
    }

    /** How long words without "Talkpoint" have to stay the same before they count. */
    long settle() {
        if (ALONE.matcher(text).matches()) return text.indexOf(' ') < 0 ? 900 : 600;           // "play…" may be the beginning of anything
        return VERB.matcher(text).matches() ? 1500 : 800;                              // "Blue PC, open…", "open visual…"
    }

    static long settleUnnamed(String heard, String computer) { Where w = unnamed(heard, computer); return w == null ? -1 : w.settle(); }

    private static final Pattern DOES = Pattern.compile("^(?:open|launch|start|run|show|switch to|go to|play|search|scroll|volume|mute|unmute|pause|next|previous|minimi[sz]e|maximi[sz]e|refresh|new tab)\\b.*");
    /** Nothing to do yet: the rest is still coming. */
    private static final Pattern VERB = Pattern.compile("^(?:open|launch|start|run|show|show me|switch|switch to|go|go to|play|search|search for|scroll|volume|turn|next|previous|new|lock|open the|open my)$");
    private static final Pattern ENDS = Pattern.compile("^(.+?) (?:on|in|using)(?: (?:my|the|this))?((?: [a-z0-9]+)*)$");

    /**
     * How long live words have to stay the same before they count, or -1 when this has nothing to say about it. Without it the
     * phone would act on "volume up" before "…on my laptop" was said.
     */
    static long settle(String heard, String computer) {
        if (computer == null) return -1;
        String t = Fuzzy.normalize(heard);
        if (like(t, computer) >= SURE) return 1500;                                    // "Blue PC…"
        Where w = find(heard, computer);
        if (w != null) return VERB.matcher(w.text).matches() ? 1500 : w.sure ? 600 : 1000;
        if (t.equals("volume up") || t.equals("volume down")) return 500;
        Matcher m = ENDS.matcher(t);
        if (!m.matches() || !DOES.matcher(m.group(1)).matches()) return -1;
        String begun = m.group(2).trim().replace(" ", "");                             // "open WhatsApp on…", "…on Dan…", "…on my lap…"
        return begun.isEmpty() || Fuzzy.normalize(computer).replace(" ", "").startsWith(begun) ? 1500 : -1;
    }

    /** 0 to 1. "blue p c", "blew pc" and "bluepc" are all Blue PC. "laptop" is whichever computer is paired. */
    static double like(String said, String computer) {
        if (COMPUTER.matcher(said).matches()) return 1;
        String a = said.replace(" ", ""), b = Fuzzy.normalize(computer).replace(" ", "");
        return Fuzzy.ratio(a, b);
    }

    /** A name of two words can come as five: "blue p c". */
    private static int most(String computer) { return Fuzzy.normalize(computer).split(" ").length + 3; }

    private static String join(String[] w, int from, int to) {
        List<String> l = new ArrayList<>();
        for (int i = from; i < to; i++) l.add(w[i]);
        return String.join(" ", l);
    }

    @Override public String toString() { return device + (sure ? ": " : "? ") + text; }
}
