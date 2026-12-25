package com.talkpoint;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What a sentence means for one certain remote: which of its buttons, how far apart, and what's said about it. And how the right
 * remote is found: one after the other presses its volume button, or a fan's power button, until the person says that something
 * happened. Plain Java, so it can be tested with made-up TVs. RemoteControl is its light. [feature: tv and fan remote]
 */
final class RemotePlan {

    final List<String> keys = new ArrayList<>();             // one press each, one after the other. None when it can't be done
    String says = "";                                        // what was done, or why it can't be
    int apart = 250;                                         // milliseconds from one press to the next. Closer together, a TV takes two presses for one that's held
    int speed = -1;                                          // how fast the fan goes afterwards, -1 when that isn't known or doesn't change
    String back = "";                                        // the button that undoes it, as often as it was pressed. "" when there's none

    boolean can() { return !keys.isEmpty(); }

    private static RemotePlan no(String why) { RemotePlan p = new RemotePlan(); p.says = why; return p; }
    private RemotePlan and(String key, int times) { for (int i = 0; i < times; i++) keys.add(key); return this; }
    private static RemotePlan press(String says, String key, int times) { RemotePlan p = no(says).and(key, times); return p; }

    /** was: the speed it was last set to, 0 when that isn't known. */
    static RemotePlan of(OneShot o, Remotes.Remote r, int was) {
        RemotePlan p = r.kind.equals("tv") ? tv(o, r) : fan(o, r, was);
        if (!r.has(p.back)) p.back = "";
        return p;
    }

    private static RemotePlan tv(OneShot o, Remotes.Remote r) {
        switch (o.app) {
            case "on": case "off": case "power": {
                String k = r.first(o.app, "power", "off", "on");
                if (k == null || k.equals("on") && o.app.equals("off") || k.equals("off") && o.app.equals("on")) return no("This TV's remote has no button for that");
                RemotePlan p = press(k.equals("power") ? "Pressed the TV's power button" : "Turned the TV " + k, k, 1);
                p.back = k.equals("power") ? "power" : k.equals("on") ? "off" : "on";
                return p;
            }
            case "volup": case "voldown": {
                boolean up = o.app.equals("volup");
                int n = o.n < 1 ? 3 : Math.min(o.n, 30);
                RemotePlan p = press("TV volume " + (up ? "up " : "down ") + n, o.app, n);
                p.back = up ? "voldown" : "volup";
                return p;
            }
            case "exact": return no("A remote can't set an exact volume. Say “TV volume up 5”");
            case "mute": { if (!r.has("mute")) return no("This TV's remote has no mute button"); RemotePlan p = press("Pressed mute on the TV", "mute", 1); p.back = "mute"; return p; }
            case "chup": case "chdown": {
                if (!r.has(o.app)) return no("This TV's remote has no channel buttons");
                boolean up = o.app.equals("chup");
                int n = o.n < 1 ? 1 : Math.min(o.n, 20);
                RemotePlan p = press(n > 1 ? n + " channels " + (up ? "up" : "down") : up ? "TV, next channel" : "TV, previous channel", o.app, n);
                p.back = up ? "chdown" : "chup";
                p.apart = 400;
                return p;
            }
            case "channel": {
                if (o.n < 0) return no("Say the channel's number, like “channel 205”");
                RemotePlan p = no("TV channel " + o.n);
                for (char c : String.valueOf(o.n).toCharArray()) { if (!r.has(String.valueOf(c))) return no("This TV's remote has no number buttons"); p.and(String.valueOf(c), 1); }
                p.apart = 380;
                return p;
            }
            case "input": return r.has("input") ? press("Pressed the TV's input button. Say “TV down” and “TV OK” to choose", "input", 1) : no("This TV's remote has no input button");
            case "press": {
                RemotePlan p = no(o.text.contains(" ") ? "TV: " + o.text : "Pressed " + (o.text.equals("ok") ? "OK" : o.text) + " on the TV");
                p.apart = 450;                               // its menus take a moment
                for (String k : o.text.split(" ")) {
                    String has = k.equals("play") || k.equals("pause") ? r.first(k, "playpause", "play", "pause") : k.equals("exit") ? r.first("exit", "back") : k.equals("back") ? r.first("back", "exit") : k.equals("home") ? r.first("home", "menu") : r.first(k);
                    if (has == null) return no("This TV's remote has no “" + k + "” button");
                    p.and(has, 1);
                }
                return p;
            }
            default: return no("I can't do that with a TV");
        }
    }

    private static RemotePlan fan(OneShot o, Remotes.Remote r, int was) {
        final int most = r.speeds();
        switch (o.app) {
            case "on": case "off": case "power": {
                String k = r.first(o.app, "power", "off", "on");
                if (k == null || k.equals("on") && o.app.equals("off") || k.equals("off") && o.app.equals("on")) return no("This fan's remote has no button for that");
                RemotePlan p = press(k.equals("power") ? "Pressed the fan's power button" : "Turned the fan " + k, k, 1);
                p.back = k.equals("power") ? "power" : k.equals("on") ? "off" : "on";
                return p;
            }
            case "speed": {
                if (most == 0) return r.has("speed") ? press("This fan has one button for all its speeds. I pressed it once", "speed", 1) : no(r.has("faster") ? "This fan only goes faster or slower. Say “fan faster”" : "This fan's remote has no speed buttons");
                int n = o.text.equals("max") ? most : o.text.equals("half") ? (most + 1) / 2 : Math.max(1, o.n);
                RemotePlan p = set(Math.min(n, most));
                if (n > most) p.says = "Its highest speed is " + most + ", so that's what it is now";
                return p;
            }
            case "faster": case "slower": {
                boolean up = o.app.equals("faster");
                int n = o.n < 1 ? 1 : Math.min(o.n, 9);
                if (r.has(o.app)) { RemotePlan p = press("Fan " + o.app + (n > 1 ? ", " + n + " times" : ""), o.app, n); p.back = r.has(up ? "slower" : "faster") ? up ? "slower" : "faster" : ""; return p; }
                if (most == 0) return r.has("speed") ? press("Pressed the fan's speed button", "speed", 1) : no("This fan's remote has no speed buttons");
                if (was < 1) return no("I don't know how fast it goes now. Say “fan speed 3”");
                RemotePlan p = set(Math.max(1, Math.min(most, was + (up ? n : -n))));
                if (p.speed == was) p.says = up ? "That's its highest speed already" : "That's its lowest speed already";
                return p;
            }
            case "boost": {
                if (r.has("boost")) return press("Fan boost", "boost", 1);
                if (most == 0) return no("This fan's remote has no boost button");
                RemotePlan p = set(most);
                p.says = "This fan has no boost, so it's at its highest speed, " + most;
                return p;
            }
            case "sleep": return r.has("sleep") ? press("Pressed the fan's sleep button", "sleep", 1) : no("This fan's remote has no sleep button");
            case "breeze": { String k = r.first("breeze", "mode"); return k == null ? no("This fan's remote has no button for that") : press(k.equals("mode") ? "Pressed the fan's mode button" : "Pressed the fan's breeze button", k, 1); }
            case "timer": {
                if (o.n > 0 && r.has("timer" + o.n)) return press("Fan timer: " + o.n + (o.n == 1 ? " hour" : " hours"), "timer" + o.n, 1);
                String k = r.first("timer", "timer2");
                if (k == null) return no("This fan's remote has no timer");
                return press(k.equals("timer") ? "Pressed the fan's timer button" + (o.n > 0 ? ". Every press goes one step further" : "") : "Fan timer: 2 hours", k, 1);
            }
            case "light": { if (!r.has("light")) return no("This fan's remote has no light button"); RemotePlan p = press("Pressed the fan's light button", "light", 1); p.back = "light"; return p; }
            case "swing": { if (!r.has("swing")) return no("This fan's remote has no swing button"); RemotePlan p = press("Pressed the fan's swing button", "swing", 1); p.back = "swing"; return p; }
            default: return no("I can't do that with a fan");
        }
    }

    private static RemotePlan set(int speed) { RemotePlan p = press("Fan speed " + speed, String.valueOf(speed), 1); p.speed = speed; return p; }

    // ------------------------------------------------------------------ finding the right remote

    /** What to do next: which button of which remote, what to show, and how long to wait for an answer before next() is asked. */
    static final class Step {
        Remotes.Remote remote;                               // null: nothing is sent now
        String key = "";
        int times;
        String title = "", detail = "";
        boolean asks;                                        // it waits for yes or no
        long ms, first;                                      // first: how long to wait before the button is pressed, because a TV that was just switched off is deaf for a moment
        boolean over;                                        // that was the last step
        Remotes.Remote found;                                // the right one, once it's over. Null when none was
    }

    private static final String IT = "(?:it|it's|its|that|that's|this|the (?:volume|tv|t v|fan|sound|light)(?:'s)?|volume|tv|fan|something)";
    static final Pattern YES = Pattern.compile("^(?:(?:yes|yeah|yep|yup|ya|yea|yah|ha|haa|haan|han|oh|ok|okay|um|hey) ?)*(?:yes|yeah|yep|yup|ya|yea|yah|haan|haa|han|ok|okay|correct|right|got it|perfect|there|now|bingo|this one|that one|that's it|thats it|that was it|that is it|it is|it did|it does|(?:it )?work(?:ed|s|ing)|"
            + IT + " (?:has |just |is |has just )?(?:work(?:ed|s|ing)|mov(?:ed|es|ing)|chang(?:ed|es|ing)|happened|reacted|react(?:s|ing)|went (?:up|down|on|off|higher)|go(?:es|ing) (?:up|down)|came on|start(?:ed|s|ing)|stopp(?:ed|ing)|stops|(?:turned|switched|is|shut) (?:on|off|up|down)|beep(?:ed|s|ing)|spins|spinning|slow(?:ed|ing) down|increased|decreased|increasing|got louder|louder)|louder|ho gaya|hogaya|chal gaya|chalu hua|band hua|hua)(?: (?:yes|yeah|now|this time|that one|one|please))*$");
    static final Pattern NO = Pattern.compile("^(?:(?:oh|um|okay|ok) )?(?:no|nope|nah|na|nahi|nahin|nai|not|nothing|wrong|next|skip|go on|continue|keep going|nothing happened|no change|didn't work|(?:no )*(?:it |that |this )?(?:didn't|did not|doesn't|does not|isn't|hasn't|is not)(?: .{1,24})?|(?:no|nope) .{1,30}|not (?:yet|that|this|it|working|really)(?: one)?|next one|nahi hua|kuch nahi)$");
    private static final Pattern AGAIN = Pattern.compile("^(?:try |do |press |send )?(?:it |that |this |the same )?(?:again|once more|one more time|repeat|same again|wait|hold on|slow down|phir se|fir se)(?: please)?$");
    private static final Pattern BEFORE = Pattern.compile("^(?:go |try )?(?:the )?(?:back|previous|previous one|last one|one before|the one before|one back)$");
    private static final Pattern STOP = Pattern.compile("^(?:please )?(?:stop|stop it|stop pairing|cancel|cancel it|cancel that|quit|exit|end|enough|never mind|nevermind|forget it|leave it|close|close it|ruko|bas|rehne do)(?: pairing| that| it)?$");

    /** Finds it by trying. The clock, the light and the page belong to whoever uses it. */
    static final class Pairing {
        private enum At { BEGINS, TRIES, AGAIN, POWER, OVER }

        final String kind;                                   // tv or fan
        private final String brand;
        private final boolean known;
        private final Remotes remotes;
        private final List<Remotes.Remote> all;
        private final List<Remotes.Remote> again = new ArrayList<>();
        private At at = At.BEGINS;
        private int tried = -1, one, silent;
        private final java.util.Map<Remotes.Remote, Integer> pressed = new java.util.HashMap<>();
        private boolean on = true, once;                     // whether the TV is on. Its power button has switched it once

        Pairing(Remotes remotes, String kind, String brand) {
            this.remotes = remotes; this.kind = kind; this.brand = brand;
            known = remotes.knows(kind, brand);
            all = remotes.tries(kind, brand);
        }

        boolean over() { return at == At.OVER; }
        private boolean tv() { return kind.equals("tv"); }
        private String it() { return tv() ? "the TV" : "the fan"; }
        private String moves() { return tv() ? "the volume moves" : "the fan switches off or on"; }

        private Step step(Remotes.Remote r, String key, int times, String title, String detail, boolean asks, long ms) {
            Step s = new Step();
            s.remote = r; s.key = key; s.times = times; s.title = title; s.detail = detail; s.asks = asks; s.ms = ms;
            return s;
        }

        private Step over(Remotes.Remote found, String title, String detail) { at = At.OVER; Step s = step(null, "", 0, title, detail, false, 0); s.over = true; s.found = found; return s; }

        Step begin() {
            String first = brand.isEmpty() ? "" : known ? "I'm starting with " + all.get(0).name() + ". " : "I don't know “" + brand + "”, so I'm trying all of them. ";
            return step(null, "", 0, "Point the top of the phone at " + it(), first + "Switch " + (tv() ? "the TV" : "it") + " on first. Say “yes” as soon as " + moves(), false, 4600);
        }

        /** Nothing was said for as long as the last step waits. */
        Step next() {
            switch (at) {
                case BEGINS: at = At.TRIES; return go();
                case TRIES: return go();
                case AGAIN: if (silent++ == 0) return ask(); return refused();
                case POWER: if (silent++ == 0) return step(null, "", 0, switched(), "Say yes or no", true, 12_000); return found(again.get(0));
                default: return null;
            }
        }

        private Step go() {
            if (++tried >= all.size()) return over(null, "None of them fits", known || brand.isEmpty() ? "Hold the phone's top towards " + it() + ", from 1 to 3 metres away, and say “pair " + it() + "” again" + (brand.isEmpty() ? ", with its brand" : "") : "I don't have a remote for that brand yet");
            return send();
        }

        /** Its button that shows something. A fan with one button for on and one for off hears them in turn, because off does nothing twice. */
        private String key(Remotes.Remote r) {
            String k = Remotes.test(r);
            int n = pressed.merge(r, 1, Integer::sum);
            return k.equals("off") && r.has("on") && n % 2 == 0 ? "on" : k;
        }

        private Step send() {
            Remotes.Remote r = all.get(tried);
            return step(r, key(r), tv() ? 2 : 1, (tried + 1) + " of " + all.size() + ": " + r.name(), "Say “yes” as soon as " + moves(), false, (tried == all.size() - 1 ? 2600 : 0) + (tv() ? 1900 : 2900));
        }

        private Step ask() {
            Remotes.Remote r = again.get(one);
            return step(r, key(r), tv() ? 2 : 1, tv() ? "Did the volume move now?" : "Did the fan switch off or on now?", "Say yes or no. This is " + r.name(), true, 9_000);
        }

        private Step refused() {
            silent = 0;
            if (++one < again.size()) return ask();
            at = At.TRIES;                                   // it was something else that happened, so on with the others
            return go();
        }

        private Step found(Remotes.Remote r) {
            return over(r, "Paired with " + it() + ", " + r.name(), tv() ? "Try “TV volume up 5”, “turn off the TV” or “channel 205”" : r.speeds() > 0 ? "Try “fan speed 3” or “turn off the fan”" : "Try “turn off the fan” or “fan faster”");
        }

        private String switched() { return on ? "Did the TV switch off?" : "Did the TV switch on again?"; }

        /** Other TVs with the same volume button have another power button. The right one switches it off and on again. */
        private Step power(boolean waits) {
            silent = 0;
            Step s = step(again.get(one), "power", 1, switched(), "I'm pressing its power button. Say yes or no", true, 12_000);
            if (waits) { s.first = 3500; s.ms += 3500; }
            return s;
        }

        /** Null when it wasn't about this. */
        Step heard(String said) {
            if (over()) return null;
            String t = Fuzzy.normalize(said);
            if (STOP.matcher(t).matches()) return over(null, "Stopped", "Nothing was paired");
            boolean yes = YES.matcher(t).matches(), no = !yes && NO.matcher(t).matches();
            switch (at) {
                case BEGINS: return yes || t.matches("start|begin|go|ready|i'm ready|im ready|go on|continue|next") ? next() : null;
                case TRIES:
                    if (yes) {
                        // Seeing it, saying it and hearing it take two or three seconds, so it's most likely the one before.
                        again.clear();
                        for (int i : new int[] {tried - 1, tried, tried - 2, tried - 3}) if (i >= 0 && i < all.size()) again.add(all.get(i));
                        one = silent = 0;
                        at = At.AGAIN;
                        return ask();
                    }
                    if (no) return go();
                    if (AGAIN.matcher(t).matches()) return send();
                    if (BEFORE.matcher(t).matches()) { tried = Math.max(0, tried - 1); return send(); }
                    return null;
                case AGAIN:
                    if (yes) {
                        Remotes.Remote r = again.get(one);
                        List<Remotes.Remote> twins = tv() ? remotes.twins(r) : new ArrayList<>();
                        if (twins.isEmpty() || !r.has("power")) return found(r);
                        again.clear();
                        again.add(r);
                        again.addAll(twins);
                        one = 0;
                        on = true;
                        once = false;
                        at = At.POWER;
                        return power(false);
                    }
                    if (no) return refused();
                    return AGAIN.matcher(t).matches() ? ask() : null;
                case POWER:
                    if (yes) { on = !on; if (once) return found(again.get(one)); once = true; return power(true); }
                    if (no) { once = false; return ++one < again.size() ? power(false) : found(again.get(0)); }
                    return AGAIN.matcher(t).matches() ? power(false) : null;
                default: return null;
            }
        }

        /** How long live words have to stay the same before they count as an answer. -1 when they aren't one. */
        long settle(String said) {
            String t = Fuzzy.normalize(said);
            if (STOP.matcher(t).matches() || YES.matcher(t).matches()) return 200;
            return NO.matcher(t).matches() ? 450 : -1;
        }
    }
}
