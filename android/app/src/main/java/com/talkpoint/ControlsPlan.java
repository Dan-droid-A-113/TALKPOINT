package com.talkpoint;

/**
 * Everything on the Controls page, sorted by what it's for and not by how it's built. Every group says first what can be said. Plain Java, so a
 * computer can check that each switch has one place, and that the sentences shown there are really understood. [feature: controls page]
 */
final class ControlsPlan {

    /** One switch. id: that of Features, or with "@" in front one of the older options. what: a few words, the longer text comes when it's touched. */
    static final class Row {
        final String id, name, what;
        Row(String id, String name, String what) { this.id = id; this.name = name; this.what = what; }
    }

    static final class Group {
        final String id, name, under;
        final Row[] rows;
        final String[] say;
        Group(String id, String name, String under, Row[] rows, String... say) { this.id = id; this.name = name; this.under = under; this.rows = rows; this.say = say; }
    }

    private static Row r(String id, String name, String what) { return new Row(id, name, what); }
    private static Row[] rows(Row... r) { return r; }

    static final Group[] ALL = {
            new Group("hear", "Hearing you", "Over music, softly, in Indian English", rows(
                    r("ownmic", "Own microphone", "Soft speech, and the first word after a command"),
                    r("media", "Media filter", "Music, reels and videos aren't taken for your words"),
                    r("rest", "Rest in silence", "Saves battery while nobody speaks"),
                    r("learn", "Learned words", "Remembers what you meant"),
                    r("ear", "Second listener", "Hears unclear numbers and names twice"),
                    r("@indian", "Indian English", "Better with Indian accents and names"),
                    r("@wake", "Only after its name", "Say “Talkpoint, open WhatsApp”"),
                    r("joined", "Two things in one sentence", "“Brightness 30% and start a 20-minute timer”"),
                    r("follow", "Short follow-ups", "“Tell him I'm late”, “make it 40%”"),
                    r("buzz", "Buzz answers", "One tick for understood, two for not"),
                    r("@beep", "Beep when ready", "After each command, when it's listening again"),
                    r("@quiet", "Silence the listening beep", "Only for phones that beep again and again"),
                    r("@dark", "Listen when the screen is off", "Uses more battery"),
                    r("@segmented", "Fast continuous listening", "Being tried out")),
                    "go to sleep", "wake up", "turn off the media filter", "that was wrong", "learned words"),
            new Group("messages", "Messages and calls", "“Text Dad I'm on my way”", rows(
                    r("messages", "WhatsApp messages", "Texting, replying, and messages for later"),
                    r("@autosend", "Send without asking again", "After 4 seconds in which “stop” still works"),
                    r("calls", "Calls", "Phone, WhatsApp and video calls"),
                    r("@askcall", "Ask before calling", "Shows who it found and the number"),
                    r("important", "Ask first for important people", "Teachers, doctors, and anyone you mark"),
                    r("@sms", "SMS drafts", "Written for you to check, never sent")),
                    "text Rahul I'll be late", "reply on my way", "call Mum", "text Dad at 5 pm that I'm leaving", "read Dad's last message", "always ask before messaging Rahul"),
            new Group("screen", "On the screen", "“Tap submit”, “show numbers”, “zoom in”", rows(
                    r("numbers", "Number mode", "Numbers stay on and follow you"),
                    r("below", "Further down", "“Tap submit” when it's at the end of the page"),
                    r("zoom", "Zoom", "In pictures, maps, web pages and the camera"),
                    r("look", "Look at the screen", "Says what's there, only when you ask"),
                    r("pick", "Select several", "Messages, photos and videos"),
                    r("record", "Record action", "Do it once, then “commit” and its name"),
                    r("eyes", "Text reader", "Reads buttons that Android doesn't list")),
                    "tap submit", "show numbers", "scroll down", "zoom in on the top left", "look at the screen", "select the latest 3 photos", "record action"),
            new Group("writing", "Writing", "“Type…”, and one tongue click ends it", rows(
                    r("keep", "Keep typing", "Whole paragraphs, until you click or say “stop typing”")),
                    "type see you at five", "delete the last 3 words", "replace tomorrow with today", "new line", "undo"),
            new Group("music", "Music and sound", "“Next song”, “volume 40 percent”", rows(
                    r("find", "Search, play and rewind", "YouTube, Spotify, Google and the music keys"),
                    r("sound", "Volume and ringing", "All four volumes, silent and vibrate"),
                    r("aloud", "Speaking answers", "Into headphones"),
                    r("@speaker", "Speak on the phone's speaker", "Without headphones too")),
                    "play Arijit Singh on Spotify", "next song", "next reel", "rewind 30 seconds", "volume 40 percent", "alarm volume 80%"),
            new Group("phone", "The phone itself", "“Torch on”, “remind me at five”", rows(
                    r("switches", "Torch, Wi-Fi and Bluetooth", "“Turn on the torch”"),
                    r("screen", "Brightness", "“Brightness 40%”"),
                    r("clock", "Reminders, alarms and timers", "“Remind me to call Mum at 6 pm”"),
                    r("camera", "Camera", "Photos, selfies and videos"),
                    r("notes", "Notes and lists", "“Add milk to my list”"),
                    r("travel", "Directions and rides", "Maps and cab apps")),
                    "turn on the torch", "remind me to call Mum at 6 pm", "take a photo", "navigate to the airport", "battery level"),
            new Group("laptop", "Your laptop", "“Open WhatsApp on my laptop”", rows(
                    r("laptop", "Laptop", "“Open WhatsApp on my laptop” opens it there"),
                    r("@bare", "Without “Talkpoint”, for the laptop", "Then “open WhatsApp” alone opens it on the laptop")),
                    "open WhatsApp on my laptop", "laptop, open Spotify", "volume up on my laptop", "lock my laptop", "pair my laptop"),
            new Group("remote", "TV and fan", "“Pair the TV”, “fan speed three”", rows(
                    r("remote", "TV and fan remote", "With the infrared light of the phone")),
                    "pair the TV", "turn on the TV", "TV volume up 5", "fan speed 3"),
            new Group("glass", "The glass at the top", "“Set the glass to 70 percent”", rows(
                    r("island", "Dynamic island", "Opens into a big panel for your words"),
                    r("clear", "Clear glass", "No tint. Off: frosted"),
                    r("glass", "See through the glass", "The page behind it is seen"),
                    r("moves", "Soft movement", "It grows and shrinks softly"),
                    r("touch", "Touch the words at the top", "Swipe up to stop, hold for silence")),
                    "set the glass to 70 percent", "turn on the dynamic island"),
            new Group("safety", "Safety", "Lock guard, kill button, voice lock", rows(
                    r("lock", "Lock guard", "A locked phone does only harmless things"),
                    r("kill", "Kill button", "One tap at the top left turns Talkpoint off"),
                    r("pocket", "Pocket guard", "Ignores its name in a dark pocket")),
                    "panic", "I'm in class until 2 pm"),
            new Group("ai", "Task mode and the AI", "“Find the latest message and forward it”", rows(
                    r("@ultra", "Ultra mode", "Off: listens only after holding power"),
                    r("ultra", "Task mode", "One whole task, done step by step"),
                    r("ai", "AI helper", "Only wakes when no rule fits")),
                    "download AI model"),
            new Group("tools", "Tools", "Try a sentence, what went wrong, backup", rows(),
                    "make a backup", "check for updates"),
    };

    static Group of(String id) { for (Group g : ALL) if (g.id.equals(id)) return g; return null; }

    /** Where a switch is. */
    static Group with(String switchId) { for (Group g : ALL) for (Row r : g.rows) if (r.id.equals(switchId)) return g; return null; }
}
