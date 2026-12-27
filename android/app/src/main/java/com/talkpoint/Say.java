package com.talkpoint;

/** What a request would do, in plain words, for the screen where sentences are tried out. Plain Java. */
final class Say {

    private Say() {}

    static String what(OneShot o) {
        String app = o.app.isEmpty() ? "" : cap(o.app), amount = o.n >= 0 ? " to " + o.n + "%" : (o.app.startsWith("up") ? " up" : " down") + (o.text.isEmpty() ? "" : " by " + o.text + (o.app.endsWith("steps") ? " steps" : "%"));
        switch (o.kind) {
            case MESSAGE: return "WhatsApp to " + o.who + ": “" + o.text + "”";
            case SMS: return "SMS draft to " + o.who + (o.text.isEmpty() ? "" : ": “" + o.text + "”");
            case CHAT: return "Open the WhatsApp chat with " + o.who;
            case CALL: return "Call " + o.who + (o.app.equals("phone") ? "" : o.app.equals("video") ? ", with video" : " on WhatsApp") + ", after asking";
            case SEARCH: return "Search " + (app.isEmpty() ? "" : app + " ") + "for “" + o.text + "”";
            case PLAY: return "Play “" + o.text + "” on " + app;
            case NAVIGATE: return "Directions to " + o.text;
            case NEARBY: return "Find " + o.text + " nearby";
            case RIDE: return app + " to " + o.text;
            case MEDIA: return cap(o.app) + (o.text.isEmpty() ? " what's playing" : " " + o.text);
            case SEEK: return "Go " + (o.app.equals("back") ? "back " : "ahead ") + span(o.n) + " in what's playing";
            case VOLUME: return (o.who.isEmpty() || o.who.equals("media") ? "Volume" : o.who.equals("all") ? "All volumes" : cap(o.who) + " volume") + amount;
            case BRIGHTNESS: return "Brightness" + amount;
            case RINGER: return o.app.equals("ring") ? "Let the phone ring" : "Put the phone on " + o.app;
            case INFO: return o.app.equals("sum") ? "Answer: " + o.text : "Tell you the " + o.app;
            case REMIND: return "Reminder " + time(o) + ": " + o.text;
            case PHOTO: return o.app.equals("video") ? "Record a video" : o.app.equals("selfie") ? "Take a selfie" : "Take a photo";
            case SITE: return "Open " + o.text;
            case CLOSE_APPS: return "Close all apps";
            case CLEAR_NOTIFICATIONS: return "Clear all notifications";
            case SWITCH: return "Turn " + (o.app.equals("wifi") ? "Wi-Fi" : "Bluetooth") + (o.on ? " on" : " off");
            case TYPE_SEND: return "Write “" + o.text + "” in the open chat and send it";
            case READ: return "Read " + (o.app.equals("notifications") ? "your notifications" : "the screen") + " aloud";
            case STEPS: return o.steps.size() + " things: " + String.join(", then ", o.steps);
            case TEACH: return "Learn “" + o.text + "”: " + String.join(", then ", o.steps);
            case FORGET: return "Forget the shortcut “" + o.text + "”";
            case LIST: return "Show your shortcuts";
            case AGAIN: return "Do the last thing again";
            case CLASS: return o.app.equals("weekly") ? "Add a class to your timetable" : o.app.equals("clear") ? "Clear your timetable" : o.app.equals("off") ? "End class mode"
                    : (o.app.equals("exam") ? "Exam mode " : "Class mode ") + (o.n > 0 ? "for " + span(o.n * 60) : "until " + clock(o));
            case UNDO: return "Undo " + (o.n > 1 ? "the last " + o.n + " things" : "the last thing");
            case HISTORY: return "Show what you asked";
            case LATER: return "WhatsApp to " + o.who + " " + time(o) + ": “" + o.text + "”";
            case LATER_CLEAR: return "Cancel all messages for later";
            case NOTE: return "Note: " + o.text;
            case NOTES: return o.app.equals("clear") ? "Clear your notes" : o.app.equals("last") ? "Delete the last note" : "Read your notes";
            case LIST_ADD: return "Add " + o.text + " to your " + o.app + " list";
            case LIST_REMOVE: return "Remove " + o.text + " from your " + o.app + " list";
            case LIST_READ: return "Read your " + o.app + " list";
            case LIST_CLEAR: return "Clear your " + o.app + " list";
            case LAST_MESSAGE: return "Read the last message from " + o.who;
            case PANIC: return "Silence everything and turn the microphone off";
            case IMPORTANT: return o.on ? "Always ask before anything goes to " + o.who : "Stop asking twice about " + o.who;
            case FEATURE: return "Switch “" + o.text + "” " + (o.on ? "on" : "off");
            case WRONG: return "Keep the last sentence as one it got wrong";
            case CONTROLS: return "Open Controls";
            case ASSISTANT: return "Open the page where you choose the phone's digital assistant";       // [feature: digital assistant]
            // [feature: record action]
            case RECORD: return "Record what you do" + (o.text.isEmpty() ? "" : " as “" + o.text + "”");
            case RECORD_STOP: return o.app.equals("drop") ? "Throw the recording away" : o.app.equals("step") ? "Take back the last step of the recording" : o.app.equals("pause") || o.app.equals("resume") ? cap(o.app) + " the recording" : "End the recording" + (o.text.isEmpty() ? "" : " and call it “" + o.text + "”");
            case REPLAY: return o.app.equals("none") ? "Nothing. There's no recording called “" + o.text + "”" : "Do “" + o.text + "” again, step by step";
            case RECORDINGS: return "Show what you've recorded";
            case CLOSE_APP: return "Close " + (o.app.equals("this") ? "this app" : o.app);
            case RECORD_FORGET: return "Delete the recording “" + o.text + "”";
            case RECORD_NAME: return "Call the recording “" + o.who + "” “" + o.text + "”";
            // [feature: look at the screen]
            case LOOK: return "Look at the screen" + (o.app.equals("find") ? " for “" + o.text + "”" : o.app.equals("ask") ? " and answer: " + o.text : o.text.isEmpty() ? ", say what's there and put numbers on it" : ", then: " + o.text);
            case REMOTE: return RemoteSay.plain(o);                                                     // [feature: tv and fan remote]
            case ZOOM: return ZoomSay.plain(o);                                                         // [feature: zoom]
            case BELOW: return BelowSay.plain(o);                                                       // [feature: further down]
            case PICK: return PickSay.plain(o);                                                         // [feature: select several]
            case NOTHING: return "Nothing. It understood that you don't want something done";
            default: return o.toString();
        }
    }

    static String span(int seconds) {
        if (seconds % 3600 == 0) return seconds / 3600 + (seconds == 3600 ? " hour" : " hours");
        if (seconds % 60 == 0) return seconds / 60 + (seconds == 60 ? " minute" : " minutes");
        return seconds + (seconds == 1 ? " second" : " seconds");
    }

    private static String clock(OneShot o) { return (o.hour % 12 == 0 ? 12 : o.hour % 12) + ":" + (o.minute < 10 ? "0" : "") + o.minute + (o.on || o.hour > 12 ? o.hour < 12 ? " am" : " pm" : ""); }

    private static String time(OneShot o) { return o.n > 0 ? "in " + span(o.n * 60) : (o.app.equals("tomorrow") ? "tomorrow " : "") + "at " + clock(o); }

    private static String cap(String s) { return s.isEmpty() ? s : s.equals("youtube") ? "YouTube" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
