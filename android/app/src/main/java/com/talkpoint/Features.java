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
    static final String ISLAND = "island", GLASS = "glass";
    static final String LOCK = "lock";
    static final String RECORD = "record";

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
            {ISLAND, "Glass island", "A small circle at the top that opens when something is recognised. Off: a plain black pill", "island|glass island|dynamic island|circle"},
            {GLASS, "Blur behind the glass", "What's behind the open island is blurred. Off: the glass is denser and nothing is blurred", "glass|blur|frosted glass|frost"},
            {TOUCH, "Touch the words at the top", "Swipe up to stop and hide them, tap to put them away, hold for silence", "touch|swipe"},
            {ULTRA, "Ultra mode", "One whole task, planned and done step by step", "ultra|ultra mode|task mode"},
            {NUMBERS, "Number mode", "Numbers stay on and follow you to every new screen", "number mode|numbers mode|numbers"},
            {OWNMIC, "Own microphone", "Hears quiet speech, and never misses the first word after a command. Android 13 and later", "own microphone|own mic|quiet speech|hearing"},
            {EYES, "Text reader", "Reads buttons and pictures that Android doesn't list. The small AI calls it only when it's needed. Android 11 and later", "text reader|ocr|o c r|o cr|reading pictures|picture reader"},
            {LOCK, "Lock guard", "While the phone is locked, only harmless commands work, such as the torch, volume, music, time and answering calls. With the voice lock on, your voice can do everything", "lock guard|locked phone|lock screen guard"},
            {RECORD, "Record action", "“Record action”, do something once, give it a name. “Commit” and that name does it all again", "record action|record|recording|recordings|recorded actions|record mode"},
            {KILL, "Kill button", "A small button at the top left. One tap turns Talkpoint off", "kill button|kill switch|power button|off button"},
            {IMPORTANT, "Ask first for important people", "Teachers, sir, madam, doctors, and anyone you mark", "important people|vip|ask first"},
    };

    private static final String PREF = "off_features";
    private static volatile Set<String> off;                // asked on every sentence, so kept in memory

    private Features() {}

    private static Set<String> off(Context c) {
        Set<String> s = off;
        if (s == null) off = s = new HashSet<>(Arrays.asList(c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).getString(PREF, "").split(",")));
        return s;
    }

    static boolean on(Context c, String id) { return !off(c).contains(id); }

    static void set(Context c, String id, boolean on) {
        Set<String> s = new HashSet<>(off(c));
        s.remove("");
        if (on) s.remove(id); else s.add(id);
        if (TestRun.active(c)) { off = s; TalkService.featuresChanged(); return; }         // forgotten when the test ends
        SharedPreferences.Editor e = c.getSharedPreferences(TalkService.PREFS, Context.MODE_PRIVATE).edit();
        if (s.isEmpty()) e.remove(PREF); else e.putString(PREF, String.join(",", s));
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
