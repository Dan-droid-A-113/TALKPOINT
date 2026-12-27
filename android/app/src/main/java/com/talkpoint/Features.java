package com.talkpoint;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** One switch for each part of Talkpoint. Something that misbehaves can be turned off without a new version. */
final class Features {

    static final String MESSAGES = "messages", CALLS = "calls", FIND = "find", TRAVEL = "travel", SOUND = "sound", SCREEN = "screen", SWITCHES = "switches", CLOCK = "clock",
            CAMERA = "camera", NOTES = "notes", ALOUD = "aloud", AI = "ai", JOINED = "joined", FOLLOW = "follow", BUZZ = "buzz", POCKET = "pocket", TOUCH = "touch", IMPORTANT = "important", NUMBERS = "numbers", KILL = "kill", ULTRA = "ultra", OWNMIC = "ownmic", EYES = "eyes";
    static final String ISLAND = "island", GLASS = "glass", CLEAR = "clear", MOVES = "moves";
    static final String LOCK = "lock";
    static final String RECORD = "record";
    static final String REST = "rest";
    static final String LEARN = "learn";
    static final String LOOK = "look";                 // [feature: look at the screen]
    static final String PICK = "pick";                 // [feature: select several]
    static final String EAR = "ear";
    static final String KEEP = "keep";                 // [feature: keep typing]
    static final String ZOOM = "zoom";                 // [feature: zoom]
    static final String LAPTOP = "laptop";             // [feature: laptop]
    static final String REMOTE = "remote";             // [feature: tv and fan remote]
    static final String BELOW = "below";               // [feature: further down]
    static final String MEDIA = "media";               // [feature: media filter]

    /** id, name, what it does, other words for it */
    static final String[][] ALL = {
            {MESSAGES, "WhatsApp messages", "Texting, replying, chats and messages for later", "message|messages|messaging|whatsapp|text|texting|chat|chats"},
            {CALLS, "Calls", "Phone, WhatsApp and video calls", "call|calls|calling|phone"},
            {FIND, "Search, play and rewind", "YouTube, Spotify, Google and the music keys", "search|searching|play|music|video|media|rewind"},
            {TRAVEL, "Directions and rides", "Maps and cab apps", "directions|navigation|maps|rides"},
            {SOUND, "Volume and ringing", "All four volumes, silent and vibrate", "volume|sound|ringing|ringtone"},
            {SCREEN, "Brightness", "", "brightness"},
            {SWITCHES, "Torch, Wi-Fi and Bluetooth", "", "torch|flashlight|light|wifi|bluetooth"},
            {CLOCK, "Reminders, alarms and timers", "", "reminder|reminders|alarm|alarms|timer|timers|clock"},
            {CAMERA, "Camera", "Photos, selfies and videos", "camera|photo|photos|video recording"},
            {NOTES, "Notes and lists", "", "note|notes|list|lists"},
            {ALOUD, "Speaking answers", "Into headphones, unless the speaker is allowed", "speaking|speech|reading|voice|talking"},
            {AI, "AI helper", "Only wakes when no rule fits", "ai|a i|ai helper|brain"},
            {JOINED, "Two things in one sentence", "“Brightness 30% and start a 20-minute timer”", "joined commands|two things"},
            {FOLLOW, "Short follow-ups", "“Tell him I'm late”, “make it 40%”", "follow ups|follow up|followups"},
            {BUZZ, "Buzz answers", "One tick for understood, two for not", "buzz|buzzing|vibration|haptics"},
            {POCKET, "Pocket guard", "Ignores its name while the phone is in a dark pocket", "pocket|pocket guard|pocket mode"},
            {ISLAND, "Dynamic island", "The small circle of glass at the top opens into a big panel when something is recognised. Off: it stays small, and the words are in a small capsule of the same glass", "island|glass island|dynamic island|circle"},
            {CLEAR, "Clear glass", "The glass at the top is one even sheet of clear glass: no tint, and its edge bends the page behind it. “Set the glass to 70 percent” makes it more see-through, or less. Off: frosted glass", "clear glass|clear|clear edge|clear island|see through glass|transparent glass|liquid glass"},
            {GLASS, "See through the glass", "The page behind the glass is seen through it. Off: something plain is behind the words", "glass|blur|frosted glass|frost|see through"},
            {MOVES, "Soft movement", "The glass grows and shrinks softly, even when the phone's own animations are off. Off: it does as the phone does", "island moves|island motion|island movement|island animations?|motion|movement|animations?|moving island"},
            {TOUCH, "Touch the words at the top", "Swipe up to stop and hide them, tap to put them away, hold for silence", "touch|swipe"},
            {ULTRA, "Ultra mode", "One whole task, planned and done step by step", "ultra|ultra mode|task mode"},
            {NUMBERS, "Number mode", "Numbers stay on and follow you to every new screen", "number mode|numbers mode|numbers"},
            {OWNMIC, "Own microphone", "Hears quiet speech, and never misses the first word after a command. Android 13 and later", "own microphone|own mic|quiet speech|hearing"},
            {REST, "Rest in silence", "While nobody speaks, the phone's recognizer rests, which saves battery. Talkpoint's own microphone stays awake and wakes it at the first sound. Android 13 and later", "rest|resting|rest in silence|resting in silence|rests in silence"},          // [feature: rests in silence]
            {MEDIA, "Media filter", "While music, a reel or a video plays on the phone's own speaker, Talkpoint listens like in a phone call, where that sound is taken out of the microphone. Where a phone can't do that, say “Talkpoint” first while something plays. Needs Talkpoint's own microphone", "media filter|music filter|media filtering|sound filter|echo filter|filter the media|ignoring music|ignoring media"},          // [feature: media filter]
            {EAR, "Second listener", "When a number, a name or an app wasn't heard clearly, a small second recognizer listens to the same words again. Needs a file of 17 MB and Talkpoint's own microphone", "second listener|second ear|other listener|whistle|listening twice"},
            {EYES, "Text reader", "Reads buttons and pictures that Android doesn't list. The small AI calls it only when it's needed. Android 11 and later", "text reader|ocr|o c r|o cr|reading pictures|picture reader"},
            {LOCK, "Lock guard", "While the phone is locked, only harmless commands work, such as the torch, volume, music, time and answering calls. With the voice lock on, your voice can do everything", "lock guard|locked phone|lock screen guard"},
            {RECORD, "Record action", "“Record action”, do something once, give it a name. “Commit” and that name does it all again", "record action|record|recording|recordings|recorded actions|record mode"},
            {LEARN, "Learned words", "When something wasn't understood and you say it again, Talkpoint remembers what the first words meant", "learned words|learned word|learning|learned|corrections"},
            {LOOK, "Look at the screen", "“Look at the screen” says what's there and puts numbers on it, also on what Android doesn't list. Only when you ask. Never in payment apps or where a password goes", "look at the screen|look at screen|looking at the screen|screen look|scan the screen|scan screen|screen scan|scanning"},        // [feature: look at the screen]
            {PICK, "Select several", "“Select the last 5 messages”, “select the latest 3 photos”, then “two more”, “copy them” or “forward them to…”. It asks before anything is sent or deleted. Never in payment apps", "select several|select many|selecting several|selecting|multi select|multiple select|multi selection"},          // [feature: select several]
            {KEEP, "Keep typing", "After “type…” it goes on writing what you say, whole paragraphs, until you click your tongue once or say “stop typing”. Then it takes commands again. Off: one sentence at a time", "keep typing|keeps typing|typing on|paragraphs|dictation|tongue click|one click"},
            {ZOOM, "Zoom", "“Zoom in”, “zoom out a lot”, “zoom in on the top left”, then “more” or “too much”. In pictures, maps, web pages and the camera", "zoom|zooming|pinch"},
            {BELOW, "Further down", "“Tap submit” also works when the button is further down the page: Talkpoint goes there by itself. It asks first when the button sends, pays or deletes something. Also “scroll down to contact us”", "further down|below|scroll to a button|looking further down|look further down"},          // [feature: further down]
            {REMOTE, "TV and fan remote", "“Pair the TV” once, then “turn on the TV”, “TV volume up 5”, “channel 205”, “fan speed 3”. Through the infrared light some phones have at the top", "remote|tv remote|fan remote|remote control|infrared|ir|ir blaster|tv and fan"},
            {LAPTOP, "Laptop", "“Open WhatsApp on my laptop” opens it there. Pair it once: say “pair my laptop”", "laptop|computer|pc|my laptop"},
            {KILL, "Kill button", "A small button at the top left. One tap turns Talkpoint off", "kill button|kill switch|power button|off button"},
            {IMPORTANT, "Ask first for important people", "Teachers, sir, madam, doctors, and anyone you mark", "important people|vip|ask first"},
    };

    private static final String PREF = "off_features", PREF_ON = "on_features";
    /** Off until somebody switches them on. All the others are on until somebody switches them off. */
    private static final Set<String> ASKED_FOR = new HashSet<>(Arrays.asList(ISLAND));
    private static volatile Set<String> off;                // asked on every sentence, so kept in memory

    private Features() {}

    private static Set<String> off(Context c) {
        Set<String> s = off;
        if (s == null) {
            SharedPreferences p = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE);
            s = new HashSet<>(Arrays.asList(p.getString(PREF, "").split(",")));
            s.addAll(ASKED_FOR);
            s.removeAll(Arrays.asList(p.getString(PREF_ON, "").split(",")));
            off = s;
        }
        return s;
    }

    static boolean on(Context c, String id) { return !off(c).contains(id); }

    static void set(Context c, String id, boolean on) {
        Set<String> s = new HashSet<>(off(c));
        s.remove("");
        if (on) s.remove(id); else s.add(id);
        if (TestRun.active(c)) { off = s; TalkService.featuresChanged(); return; }         // forgotten when the test ends
        SharedPreferences.Editor e = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit();
        Set<String> no = new HashSet<>(s), yes = new HashSet<>(ASKED_FOR);
        no.removeAll(ASKED_FOR);
        yes.removeAll(s);
        if (no.isEmpty()) e.remove(PREF); else e.putString(PREF, String.join(",", no));
        if (yes.isEmpty()) e.remove(PREF_ON); else e.putString(PREF_ON, String.join(",", yes));
        e.commit();
        off = s;
        TalkService.featuresChanged();
    }

    /** After a restore or a test: what's really saved counts. */
    static void reload() { off = null; }

    static String name(String id) { for (String[] f : ALL) if (f[0].equals(id)) return f[1]; return id; }

    /** "camera", "the calls": which one is meant, or null. */
    static String named(String said) {
        String s = Fuzzy.normalize(said).replaceFirst("^(the|my) ", "");
        for (String[] f : ALL) if (f[0].equals(s) || Fuzzy.normalize(f[1]).equals(s) || s.matches(f[3])) return f[0];
        for (String[] f : ALL) if (Fuzzy.ratio(Fuzzy.normalize(f[1]), s) >= 0.8) return f[0];
        return null;
    }

    /** The switch in front of a request, or null when it can't be switched off. */
    static String of(OneShot.Kind k) {
        switch (k) {
            case MESSAGE: case CHAT: case TYPE_SEND: case LATER: case LAST_MESSAGE: return MESSAGES;
            case CALL: return CALLS;
            case SEARCH: case PLAY: case MEDIA: case SEEK: return FIND;
            case NAVIGATE: case NEARBY: case RIDE: return TRAVEL;
            case VOLUME: case RINGER: return SOUND;
            case BRIGHTNESS: return SCREEN;
            case SWITCH: return SWITCHES;
            case REMIND: return CLOCK;
            case PHOTO: return CAMERA;
            case NOTE: case NOTES: case LIST_ADD: case LIST_REMOVE: case LIST_READ: case LIST_CLEAR: return NOTES;
            case READ: return ALOUD;
            case RECORD: case RECORD_STOP: case REPLAY: case RECORDINGS: case RECORD_FORGET: case RECORD_NAME: return RECORD;       // [feature: record action]
            case LOOK: return LOOK;                                                                                     // [feature: look at the screen]
            case REMOTE: return REMOTE;                                                                                 // [feature: tv and fan remote]
            case BELOW: return BELOW;                                                                                   // [feature: further down]
            case ZOOM: return ZOOM;                                                                                     // [feature: zoom]
            case PICK: return PICK;                                                                                     // [feature: select several]
            default: return null;
        }
    }

    /** The same for the older rules and the AI. */
    static String of(String action, String detail) {
        switch (action) {
            case "send_whatsapp": return MESSAGES;
            case "call_contact": return CALLS;
            case "set_alarm": case "set_timer": return CLOCK;
            case "phone_setting": return detail.toLowerCase(Locale.ROOT).matches("(flashlight.*|wifi|bluetooth)") ? SWITCHES : null;
            default: return null;
        }
    }
}
