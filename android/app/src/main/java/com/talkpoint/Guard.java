package com.talkpoint;

import java.util.regex.Pattern;

/**
 * What ultra mode may never do, and what it always has to ask about first. A model decides where
 * to tap, so these are fixed rules that no answer of a model and nothing written on the screen
 * can change.
 *
 * [feature: ultra mode] Plain Java, so it can be tested on a computer.
 */
final class Guard {

    private Guard() {}

    /** Money, passwords and what keeps the phone safe: ultra mode doesn't look at these apps and doesn't touch them. */
    private static final Pattern APPS = Pattern.compile(
            "com\\.google\\.android\\.apps\\.nbu\\.paisa.*|com\\.google\\.android\\.apps\\.walletnfcrel|com\\.phonepe\\..*|net\\.one97\\.paytm.*|in\\.org\\.npci\\..*|com\\.dreamplug\\..*|in\\.amazon\\.mshop\\.payments.*|com\\.mobikwik\\..*|com\\.freecharge\\..*|com\\.paypal\\..*"
            + "|.*(?:bank|banking|upi|wallet|netbank|payments?|trading|broker|kite|groww|upstox|crypto|coinbase|binance|authenticator|passwords?|keepass|bitwarden|lastpass|1password|digilocker|aadhaar).*"
            + "|com\\.android\\.packageinstaller|com\\.google\\.android\\.packageinstaller|com\\.google\\.android\\.permissioncontroller|com\\.android\\.permissioncontroller|com\\.oplus\\.safecenter.*|com\\.coloros\\.safecenter.*|com\\.android\\.vending\\.billing.*");
    private static final Pattern FINE = Pattern.compile("com\\.whatsapp(?:\\.w4b)?|com\\.google\\.android\\.apps\\.(?:messaging|maps|docs.*|photos)|com\\.google\\.android\\.(?:youtube|gm|calendar|contacts|dialer|keep)");

    /** Why this app is off limits, or null when it isn't. */
    static String app(String pkg) {
        String p = pkg == null ? "" : pkg.toLowerCase(java.util.Locale.ROOT);
        return !FINE.matcher(p).matches() && APPS.matcher(p).matches() ? "Ultra mode stays out of banking, payment, password and security apps" : null;
    }

    private static final Pattern NEVER = Pattern.compile("(?:.*\\b)?(?:pay|pay now|pay with.*|proceed to pay.*|make payment|buy|buy now|1-tap buy|place (?:your )?order|order now|book now|confirm (?:booking|order|payment)|transfer|send money|withdraw|add money|recharge|subscribe now|install|uninstall|"
            + "factory reset|reset phone|erase all data|delete account|deactivate account|remove account|grant|allow all the time|allow full control|enter (?:pin|otp|password)|upi pin)(?:\\b.*)?");
    private static final Pattern ASK = Pattern.compile("(?:.*\\b)?(?:send|send message|post|tweet|publish|reply|comment|share now|submit|call|voice call|video call|dial|delete|delete for everyone|delete for me|remove|clear all|clear chat|block|report|unfriend|unfollow|leave|exit group|leave group|"
            + "log ?out|sign ?out|allow|accept|agree|agree and continue|confirm|turn off|disable|force stop|follow|like|connect|join|request|apply|save changes|upload|place call|go live|share location|send your current location)(?:\\b.*)?");

    enum Say { GO, ASK, NEVER }

    /** What to do about pressing something with this label. Long labels are what's written on the screen, not a button's name. */
    static Say press(String label, String id) {
        String l = Fuzzy.normalize(label), i = id == null ? "" : id.toLowerCase(java.util.Locale.ROOT);
        boolean shortOne = l.split(" ").length <= 5;
        if (shortOne && NEVER.matcher(l).matches()) return Say.NEVER;
        if (shortOne && ASK.matcher(l).matches() || i.matches(".*[:/_](send|send_message_button|send_button|fab_send|post|publish|delete|block|call|voice_call|video_call|submit)(_.*)?$")) return Say.ASK;
        return Say.GO;
    }

    /** The same for a button that wasn't named by the person but found or chosen: what stands on it in another script, or in letters that only look like ours, can't be judged here. So that's asked about. */
    static Say chosen(String label, String id) {
        Say s = press(label, id);
        return s == Say.GO && label != null && label.codePoints().anyMatch(c -> Character.isLetter(c) && Character.UnicodeScript.of(c) != Character.UnicodeScript.LATIN) ? Say.ASK : s;
    }
}
