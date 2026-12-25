package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What people say for something that's further down the page: "scroll down to contact us", "scroll until you see submit and tap it",
 * "submit the form", "look further down". Plain Java, so it can be tested on a computer. OneShot asks it. [feature: further down]
 */
final class BelowSay {

    private BelowSay() {}

    private static Pattern p(String s) { return Pattern.compile(s); }

    /** What's usually at the end of a page or a form. Only for these a page is scrolled to look for them: any other name may just have been misheard. */
    private static final Pattern USUAL = p("(?:the )?(?:submit(?: .+)?|send(?: .+)?|next(?: page| step)?|continue|save(?: .+)?|done|finish|apply(?: .+)?|confirm(?: .+)?|agree|i agree|accept(?: .+)?|proceed(?: .+)?|sign ?in|log ?in|sign ?up|log ?out|sign ?out|register(?: .+)?|create (?:an )?account|check ?out"
            + "|place (?:the |your |my )?order|pay(?: .+)?|buy now|add to (?:cart|bag|basket)|book(?: now)?|download(?: .+)?|upload(?: .+)?|post|publish|load more|(?:show|see|view|read) more|more results|contact(?: us)?|privacy policy|terms(?: .+)?|about(?: us)?|help|reset|update|delete(?: .+)?|comments?|reviews|related .+)(?: button)?");
    static boolean usual(String name) { return USUAL.matcher(name).matches() || !others(name).isEmpty(); }

    /** These end something, or begin something that isn't easily taken back. Together with what Guard asks about. */
    private static final Pattern FINAL = p("(?:.*\\b)?(?:register|sign ?up|create (?:an )?account|enrol+|finish|end (?:the )?(?:test|exam|quiz|attempt)|turn in|hand in|check ?out|reset|clear|discard|cancel|unsubscribe|subscribe|donate|withdraw|leave|install|uninstall|start (?:free )?trial)(?:\\b.*)?");
    static boolean ends(String label) { String l = Fuzzy.normalize(label); return l.split(" ").length <= 6 && FINAL.matcher(l).matches(); }

    /** What such a button may be called instead. The first word of each line is what's said. */
    private static final String[][] OTHERS = {{"submit|submit form", "send", "turn in", "hand in", "finish"}, {"summit|sumit|submits|submitted|sub mit|sub meet|some it", "submit"}, {"next|next page|next step", "continue", "proceed"}, {"continue|proceed", "next"}, {"log ?in", "sign in"}, {"sign ?in", "log in", "login"},
            {"sign ?up", "register", "create account", "create an account"}, {"register", "sign up", "create account"}, {"check ?out", "proceed to checkout", "proceed to buy"}, {"add to cart", "add to bag", "add to basket"}, {"contact(?: us)?", "contact", "get in touch"},
            {"load more|show more|see more|view more|more results", "load more", "show more", "see more", "view more", "more results"}, {"done|finish", "done", "finish", "submit"}, {"save", "save changes", "done"}, {"reviews", "customer reviews", "ratings and reviews"}};
    static List<String> others(String name) {
        String n = name.replaceFirst("^the ", "").replaceFirst(" button$", "");
        for (String[] o : OTHERS) if (n.matches(o[0])) { List<String> l = new ArrayList<>(); for (int i = 1; i < o.length; i++) if (!o[i].equals(n)) l.add(o[i]); return l; }
        return new ArrayList<>();
    }

    private static final String TAP = "(?:tap|click|press|hit|select|open|choose)", IT = "(?: on)?(?: it| that| this)?", THEN = "( (?:and|then|and then) " + TAP + IT + ")?";
    private static final Pattern SUBMIT = p("(?:submit|send)(?: (?:the|this|that|my|our)(?: (?:whole|entire|google|web|online))? (?:form|page|answers?|assignment|application|response|responses|quiz|survey|test|exam|paper|registration|request|feedback|details|entry))(?: now)?|submit(?: (?:it|this|that|now|form|answers?))*");
    private static final Pattern TO = p("(?:scroll|swipe|move|go|keep scrolling|keep going|continue scrolling)((?: all the way| further| down| up)*) (?:to|till|until|unless)(?: (?:you|we|i) (?:can )?(?:see|find|get to|reach|come to|hit))?(?: the| a| an)? (.+?)(?: button| link| section| part| heading| option)?" + THEN);
    private static final Pattern LOOK = p("(?:look|search|find|go|scroll)(?: for)?(?: the| a| an)? (.+?)(?: button| link| section| option)? (?:further down|down below|lower down|down there|further below|below|(?:at|on) the bottom)(?: (?:of|on|in) (?:the|this) (?:page|screen|form|site|website|app))?" + THEN);
    /** After "Couldn't find …": the same thing once more, but beyond what's visible. */
    private static final Pattern MORE = p("(?:look|search|find it|check|keep looking|go|scroll)(?: for it)? (?:further|further down|down below|below|lower down|lower)(?: (?:and|then) .+)?|(?:it's|it is|its|that's|the button is|that is) (?:further |somewhere |right |all the way )?(?:down|below|down below|down there|further down|lower|lower down|at the bottom|(?:at|on) the (?:very )?(?:bottom|end)(?: of (?:the|this) (?:page|form|screen))?)|scroll (?:down )?(?:and|to) (?:look for|find|search for|look for|search) it" + THEN + "|keep looking|look (?:in|on|through) the (?:whole|rest of the|entire) (?:page|form)");
    /** These say where to scroll, not what to look for. */
    private static final Pattern PLACE = p("(?:very )?(?:top|bottom|end|start|beginning|last|first|middle|centre|center|side|left|right|up|down)(?: .*)?|(?:next|previous|last|first|other) .+|sleep|home|back|a bit|a little|a lot|it|there|here|this|that|you|me|.*\\b(?:percent|times|seconds?|minutes?|pages?|screens?|scroll|lines?)|\\d+.*");

    /** t: the sentence, normalized. The request has the name in text, "tap" or "show" in app, and end is "alone" when only the word "submit" was said. */
    static OneShot parse(String t) {
        if (SUBMIT.matcher(t).matches()) return made("submit", "tap", t.equals("submit") ? "alone" : "");
        if (!t.matches(".*\\b(?:to|till|until|unless|down|below|bottom|lower|further|looking|end|page|form|it)\\b.*")) return null;
        if (MORE.matcher(t).matches()) return made("", "", "");
        Matcher m = TO.matcher(t);
        if (m.matches()) {
            // "Go to settings" opens the settings. With "down" it's about this page.
            if (t.matches("(?:go|move|swipe) .*") && !m.group(1).contains("down") && !m.group(1).contains("further")) return null;
            return name(m.group(2)) ? made(m.group(2), m.group(3) != null ? "tap" : "show", "") : null;
        }
        m = LOOK.matcher(t);
        return m.matches() && name(m.group(1)) && !(t.startsWith("go ") || t.startsWith("scroll ")) ? made(m.group(1), m.group(2) != null ? "tap" : "show", "") : null;
    }

    private static boolean name(String s) { return s.length() > 1 && s.split(" ").length <= 7 && !PLACE.matcher(s).matches(); }

    private static OneShot made(String name, String what, String end) {
        OneShot o = new OneShot(OneShot.Kind.BELOW);
        o.text = name; o.app = what; o.end = end;
        return o;
    }

    /** "Scroll down until…": what is still to come. */
    static boolean unfinished(String t) { return t.matches("(?:scroll|keep scrolling|keep going)(?: all the way| further| down| up)* (?:to|till|until|unless)(?: (?:you|we|i)(?: can)?(?: (?:see|find|get to|reach|come to|hit))?)?(?: the| a| an)?|(?:submit|send) (?:the|this|my)"); }

    static String plain(OneShot o) { return o.text.isEmpty() ? "Look further down the page for it" : (o.app.equals("tap") ? "Find “" + o.text + "” on the page and press it" : "Scroll to “" + o.text + "”"); }
}
