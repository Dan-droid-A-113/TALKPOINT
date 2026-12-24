package com.talkpoint;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Buttons that are only a drawing. Android lists them by what they do ("More options"), people say what they look like
 * ("the three dots"). And a button without any name often gives itself away in the app's own name for it (btn_search).
 *
 * [feature: icons by name] Plain Java, so it can be tested on a computer.
 */
final class Icons {

    /** What it looks like, and what such a button is usually called, the most likely name first. */
    private static final String[][] LOOKS = {
            {"three dots|3 dots|three vertical dots|vertical dots|dots|dot menu|kebab( menu)?", "more options|more|options|menu|overflow menu|overflow|customize and control google chrome|customise and control google chrome"},
            {"three lines|3 lines|lines|hamburger( menu)?|burger( menu)?|side menu", "open navigation drawer|navigation drawer|navigation menu|open navigation menu|main menu|open menu|menu|drawer"},
            {"heart|love", "like|favourite|favorite|add to favourites|add to favorites|love|add to liked songs|save to liked songs|wishlist|add to wishlist|liked"},
            {"thumbs? up", "like|like this video|upvote"},
            {"thumbs? down", "dislike|dislike this video|downvote"},
            {"gear( wheel)?|cog( ?wheel)?|wheel", "settings|preferences|options|setting"},
            {"magnifying glass|magnifier|glass|looking glass", "search|find"},
            {"plus( sign)?|add sign", "add|create|new|compose|new chat|new post|new note|add new|create new|attach"},
            {"pencil|pen", "edit|compose|new chat|new message|write|rename|start chat|create"},
            {"(rubbish |trash |dust ?|waste )?(bin|can|basket)|trash|garbage", "delete|remove|trash|bin|move to trash|move to bin|discard|clear"},
            {"bell", "notifications|notification|activity|alerts|subscribe|reminders"},
            {"(paper )?(plane|aeroplane|airplane|rocket)|send arrow", "send|share|direct|direct message|direct messages|messenger|post|submit"},
            {"paper ?clip|clip", "attach|attachment|attach file|attach a file|add attachment"},
            {"(back|left) arrow|arrow( on the left| back)?|arrow pointing left", "navigate up|back|go back|previous|navigate back"},
            {"cross( mark)?|x|ex", "close|dismiss|cancel|clear|remove|clear query|clear text|exit|not now"},
            {"tick( mark)?|check ?mark|right mark", "done|ok|save|confirm|apply|select|submit"},
            {"(play )?triangle|play sign", "play|resume|play video"},
            {"two (lines|bars)|pause sign", "pause|pause video"},
            {"house", "home|home page"},
            {"person|man|face|(my |the |his |her )?(profile|account) (picture|photo|pic)|my (picture|photo|face)|dp|avatar|circle with my (face|picture|photo|initial)", "profile|account|you|me|your profile|profile picture|profile photo|avatar|google account|signed in as|my account"},
            {"bookmark|ribbon|flag", "save|bookmark|add bookmark|saved|add to saved|collections|save to playlist"},
            {"star", "favourite|favorite|star|starred|rate|add to favourites|add to favorites|bookmark"},
            {"(speech |chat |comment |message )?bubble", "comment|comments|chat|chats|message|messages|reply"},
            {"(curved|right|forward|share) arrow", "share|forward|next|send"},
            {"bag|shopping (bag|cart)|trolley|basket", "cart|bag|basket|shopping cart|shopping bag|checkout"},
            {"pad ?lock|lock", "lock|privacy|security"},
            {"clock|watch", "history|recent|recents|timer|alarm|schedule|watch later"},
            {"envelope|letter", "mail|email|inbox|message|messages"},
            {"receiver|handset|telephone", "call|voice call|audio call|phone|dial"},
            {"globe|world|earth", "language|languages|public|web|browser|website|translate"},
            {"eye", "show password|views|watch|preview|show|visibility"},
            {"smiley( face)?|smile|emoji", "emoji|emojis|stickers|emoji keyboard|reaction|react"},
            {"down arrow|arrow (pointing )?down", "download|expand|show more|more|scroll to bottom|collapse"},
            {"(round|circle|circular|reload) arrow", "refresh|reload|retry|replay|sync|try again"},
            {"(full screen )?(square|corners)", "full screen|fullscreen|enter full screen|enter fullscreen mode|expand"},
            {"speaker|loud ?speaker|horn", "volume|sound|mute|unmute|speaker"},
            {"funnel", "filter|filters|sort"},
            {"bulb|light bulb", "tips|ideas|suggestions|hint"},
    };

    private static final String WORDS = "btn|button|buttons|iv|img|image|images|imageview|icon|icons|ic|ib|fab|view|layout|container|wrapper|root|holder|frame|toolbar|action|actionbar|bar|menuitem|item|tab|tabs|tv|text|textview|rl|ll|cl|fl|cv|id|entry|floating|clickable|touch|area|group|stub|compose|appbar|nav|navigation|bottom|top";

    private Icons() {}

    private static String bare(String said) {
        return Fuzzy.normalize(said).replaceFirst("^(?:the|that|this|a|an) ", "").replaceFirst("^(?:(?:little|small|big|round|red|blue|green|yellow|white|black|grey|gray|orange|pink|purple) )+", "")
                .replaceFirst(" (?:icon|button|symbol|sign|logo|shape|thing|drawing)$", "").trim();
    }

    /** What a button that looks like this is usually called, or nothing when it isn't a drawing people describe. */
    static List<String> meanings(String said) {
        String s = Fuzzy.normalize(said).replaceFirst("^(?:the|that|this|a|an) ", ""), b = bare(said);
        for (String[] l : LOOKS) if (s.matches(l[0]) || b.matches(l[0])) return Arrays.asList(l[1].split("\\|"));
        return Collections.emptyList();
    }

    /** How well a label fits one of those names. They're short and common words, so they have to be the label, or begin it. */
    static double fits(String meaning, String label) {
        String l = Fuzzy.normalize(label);
        if (l.equals(meaning)) return 1;
        if (meaning.length() >= 4 && l.length() <= 34 && l.startsWith(meaning + " ")) return 0.92;
        return 0;
    }

    /** "com.app:id/btn_new_chat" is "new chat". Empty when it says nothing. */
    static String fromId(String id) {
        if (id == null) return "";
        String s = id.substring(id.lastIndexOf('/') + 1).replaceAll("([a-z])([A-Z])", "$1 $2").replaceAll("[^A-Za-z]+", " ").toLowerCase(Locale.ROOT).trim();
        StringBuilder b = new StringBuilder();
        for (String w : s.split(" ")) if (w.length() > 1 && !w.matches(WORDS)) b.append(b.length() == 0 ? "" : " ").append(w);
        return b.toString();
    }
}
