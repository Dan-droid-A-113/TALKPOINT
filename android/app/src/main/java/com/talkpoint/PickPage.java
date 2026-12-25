package com.talkpoint;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What can be selected on a page: the messages of a chat, the pictures of a gallery, the rows of a list. It also knows how many
 * the app says are selected, and where the app's own buttons for them are.
 *
 * It goes by what WhatsApp calls its things where that's known, and otherwise by how a page is made: messages are the rows with
 * a time in them, pictures are things of about the same size next to each other.
 *
 * [feature: select several] Plain Java, so it can be tested on a computer. Picker fills in the Scene.
 */
final class PickPage {

    /** One that can be selected. */
    static final class Item {
        Scene.Thing t;                              // the row or the picture. Null for a picture that was only found by looking at the screen
        int left, top, right, bottom;
        int x = -1, y = -1;                         // where a finger touches it and nothing else, -1 when it's covered
        String key = "", brief = "", time = "";     // what tells it from others; its words, for the question; its time
        String side = "";                           // which side of a chat it's on, which says who wrote it
        boolean video, picture;
        boolean known;                              // whether it's a video is known for sure, so that tells two pictures apart
        boolean head, tail;                         // it goes on beyond the upper or the lower edge of the list, so not all of it is to be seen
        boolean skip;                               // something else than what's wanted: a video among photos, a text when it's about photos
        long when = NEVER;                          // when it's from, in seconds, as far as the page tells
        int at = -1;                                // its place in the app's own list, when the app says it
        int cx() { return (left + right) / 2; }
        int cy() { return (top + bottom) / 2; }
        int height() { return bottom - top; }
        boolean has(int px, int py) { return px >= left && px < right && py >= top && py < bottom; }

        Item copy() {
            Item i = new Item();
            i.t = t; i.left = left; i.top = top; i.right = right; i.bottom = bottom; i.x = x; i.y = y; i.key = key; i.brief = brief; i.time = time; i.side = side;
            i.video = video; i.picture = picture; i.known = known; i.head = head; i.tail = tail; i.skip = skip; i.when = when; i.at = at;
            return i;
        }

        /** The same one on another look at the page. Of one at the edge, only a part of what it says is listed. */
        boolean same(Item o) {
            if (known && o.known && video != o.video) return false;
            if (!time.isEmpty() && !o.time.isEmpty() && !time.equals(o.time) || !side.isEmpty() && !o.side.isEmpty() && !side.equals(o.side)) return false;
            if (key.equals(o.key)) return true;
            boolean cut = head || tail, his = o.head || o.tail;
            if (!cut && !his) return key.length() > 8 && o.key.length() > 8 && Fuzzy.ratio(key, o.key) >= 0.85;
            List<String> a = java.util.Arrays.asList(key.split("\\|")), b = java.util.Arrays.asList(o.key.split("\\|"));
            if (key.isEmpty() || o.key.isEmpty()) return key.isEmpty() ? cut : his;
            if (cut && b.containsAll(a) || his && a.containsAll(b)) return true;
            if (cut && his) for (String x : a) if (x.length() > 3 && b.contains(x)) return true;
            return false;
        }

        /** How far it moved since then, or MIN_VALUE when neither of its ends tells. */
        int moved(Item was) {
            if (!tail && !was.tail) return bottom - was.bottom;
            return !head && !was.head ? top - was.top : Integer.MIN_VALUE;
        }
        @Override public String toString() { return (brief.isEmpty() ? key : brief) + "@" + left + "," + top + "-" + right + "," + bottom; }
    }

    static final long NEVER = Long.MIN_VALUE;
    private static final long DAY = 86_400;

    final Scene c;
    final String what;                              // messages, chats, photos, videos, files, mails, items
    final LocalDate today;
    Scene.Thing list;                               // what holds them and scrolls
    boolean chat;                                   // messages, the newest at the bottom
    boolean grid;                                   // pictures next to each other
    boolean albums;                                 // it shows albums, and no single pictures
    private List<Item> items;
    private final List<List<Integer>> kids = new ArrayList<>();
    private final int W, H;

    /** chat: it's a chat for sure, because it was one a moment ago. Some apps put their buttons where the text box was. */
    PickPage(Scene c, String what, boolean chat, LocalDate today) {
        this.c = c;
        this.today = today;
        this.what = what.equals("them") ? "items" : what;
        W = c.width;
        H = c.height;
        for (int i = 0; i < c.all.size(); i++) kids.add(new ArrayList<>());
        for (Scene.Thing t : c.all) if (t.up >= 0) kids.get(t.up).add(t.at);
        list = theList();
        this.chat = list != null && (chat || isChat());
    }

    /** From the top to the bottom, and from left to right. */
    List<Item> items() {
        if (items != null) return items;
        read();
        print = 7;
        for (Item i : items) print = (print * 31 + i.top) * 1_000_003 + i.left * 31L + i.key.hashCode() + (i.video ? 7 : 0);
        return items;
    }

    private void read() {
        items = new ArrayList<>();
        if (chat && what.matches("messages|items|photos|videos")) messages();
        else if (what.matches("photos|videos")) cells();
        else if (!what.equals("messages")) {
            rows();
            // Files and "things" can be a list or a grid.
            if (what.matches("items|files")) { List<Item> r = items; items = new ArrayList<>(); cells(); if (items.size() < 4 && r.size() >= items.size()) { items = r; grid = false; } }
        }
    }

    /** One of those that are wanted is on the page. */
    boolean any() { for (Item i : items()) if (!i.skip) return true; return false; }

    /** Whether Android says of any of them that it's a video. Then nobody has to look at the pictures for that. */
    boolean tellsVideos() { for (Item i : items()) if (i.video) return true; return false; }

    /** Where the length of a video stands in the pictures themselves, found by reading them. */
    void lengths(List<int[]> places) {
        for (Item i : items()) for (int[] q : places) { int x = (q[0] + q[2]) / 2, y = (q[1] + q[3]) / 2; if (x > i.left && x < i.right && y > i.top && y < i.bottom) { i.video = true; i.picture = false; } }
        for (Item i : items()) i.skip = what.equals("photos") && i.video || what.equals("videos") && !i.video;
        sure();
    }

    /** What isn't marked as a video isn't one. Of those that are cut off at the edge that can't be said. */
    void sure() { if (grid) for (Item i : items()) i.known = !i.head && !i.tail; }

    /** "0:15", as it stands in the corner of a video's picture. */
    static boolean length(String s) { return LASTS.matcher(s.trim().replaceAll("^[^\\d]{1,2}(?=\\d)|(?<=\\d)[^\\d\\p{L}]$", "")).matches() && s.matches(".*\\d.*[:.\u2236].*\\d.*"); }

    /** Pictures that Android doesn't list, as rectangles that were found by looking at the screen. */
    void found(List<int[]> rects) {
        items = new ArrayList<>();
        for (int[] r : rects) {
            if (r[2] - r[0] < 0.06 * W || r[3] - r[1] < 0.06 * W) continue;
            Item i = new Item();
            i.left = r[0]; i.top = r[1]; i.right = r[2]; i.bottom = r[3];
            i.x = i.cx(); i.y = i.cy();
            items.add(i);
        }
        inOrder();
        grid = !items.isEmpty();
    }

    // ------------------------------------------------------------------ things in things

    private List<Scene.Thing> in(Scene.Thing t) { List<Scene.Thing> l = new ArrayList<>(); for (int i : kids.get(t.at)) l.add(c.all.get(i)); return l; }

    /** Itself, and everything in it. */
    List<Scene.Thing> whole(Scene.Thing t) { List<Scene.Thing> l = new ArrayList<>(); whole(t.at, l, 0); return l; }

    private void whole(int i, List<Scene.Thing> l, int deep) {
        if (deep > 60 || l.size() > 1500) return;
        l.add(c.all.get(i));
        for (int k : kids.get(i)) whole(k, l, deep + 1);
    }

    private boolean holds(Scene.Thing outer, Scene.Thing t) { for (Scene.Thing u = t; u != null; u = u.up < 0 ? null : c.all.get(u.up)) if (u == outer) return true; return false; }

    private static String label(Scene.Thing t) { return bare(t.text.isEmpty() ? t.other : t.text); }
    /** Without the marks nobody sees that chat apps put around names and times. */
    private static String bare(String s) { return s.isEmpty() ? s : s.replaceAll("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]+", "").trim(); }

    private static final Pattern LISTS = Pattern.compile("ScrollView|LazyColumn|LazyVerticalGrid|.*(?:RecyclerView|ListView|GridView)");

    /** The large list on the page. Pages that can be swiped sideways hold it, so the innermost large one counts. */
    private Scene.Thing theList() {
        Scene.Thing best = null;
        for (Scene.Thing t : c.all) {
            if (t.up < 0 || t.box || !t.scroll && !LISTS.matcher(t.kind).matches() || t.width() < 0.5 * W || t.height() < 0.18 * H) continue;
            if (best == null || (holds(best, t) ? t.area() > 0.4 * best.area() && !kids.get(t.at).isEmpty() : t.area() > 1.1 * best.area() && t.win >= best.win)) best = t;
        }
        return best;
    }

    /** What the list is made of. A single thing that fills it is only a frame around them, unless it's one very long message. */
    private List<Scene.Thing> parts() {
        List<Scene.Thing> r = in(list);
        for (int deep = 0; deep < 4 && r.size() == 1 && r.get(0).height() > 0.5 * list.height() && kids.get(r.get(0).at).size() > 1 && times(r.get(0)) != 1; deep++) r = in(r.get(0));
        return r;
    }

    // ------------------------------------------------------------------ times and dates

    private static final Pattern TIME = Pattern.compile("(?i)\\d{1,2}[:.]\\d{2}(?::\\d{2})?\\s?(?:[ap]\\.?\\s?m\\.?)?");
    private static final Pattern TIME_IN = Pattern.compile("(?i)(?:^|[\\s,·•(])(\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s?[ap]\\.?m\\b\\.?)?)(?=$|[\\s,.;)])");
    private static final Pattern TIME_ID = Pattern.compile("(?:date|date_wrapper|(?:message_|msg_)?time(?:_?stamp)?|msg_date|message_date)");
    private static final Pattern DIVIDER_ID = Pattern.compile(".*(?:divider|separator|header|date_?label|unread|sticky).*");

    /** How many times of day stand in it by themselves. One for each message, so a frame around several has several. */
    private int times(Scene.Thing row) {
        int n = 0, last = Integer.MIN_VALUE;
        for (Scene.Thing t : whole(row)) if (!t.box && TIME.matcher(label(t)).matches() && !quoted(t, row)) { if (last == Integer.MIN_VALUE || Math.abs(t.top - last) > 4) n++; last = t.top; }
        return n;
    }

    private boolean quoted(Scene.Thing t, Scene.Thing row) { for (Scene.Thing u = t; u != null && u != row; u = u.up < 0 ? null : c.all.get(u.up)) if (u.id.contains("quote")) return true; return false; }

    private static final String MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)";
    private static final Pattern
            DAY_MONTH = Pattern.compile("\\b(\\d{1,2})(?:st|nd|rd|th)?[ .-]*(?:of )?" + MONTH + "\\b\\.?(?:[ ,.-]*(\\d{4}))?"),
            MONTH_DAY = Pattern.compile("\\b" + MONTH + "\\b\\.?[ .-]*(\\d{1,2})(?:st|nd|rd|th)?\\b(?!:)(?:[ ,.-]*(\\d{4}))?"),
            MONTH_YEAR = Pattern.compile("\\b" + MONTH + "\\b\\.?[ ,]*(\\d{4})\\b"),
            YMD = Pattern.compile("\\b(20\\d{2})[-/.](\\d{1,2})[-/.](\\d{1,2})\\b"),
            DMY = Pattern.compile("\\b(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{4}|\\d{2})\\b"),
            NAMED = Pattern.compile("(?:^|\\D)(20\\d{2})(0[1-9]|1[0-2])([0-3]\\d)(?:[-_ ]?([0-2]\\d)([0-5]\\d)([0-5]\\d))?"),
            CLOCK = Pattern.compile("\\b(\\d{1,2})[:.](\\d{2})(?:[:.](\\d{2}))?(?:\\s?([ap])\\.?\\s?m)?\\b"),
            WEEKDAY = Pattern.compile("\\b(mon|tues|wednes|thurs|fri|satur|sun)day\\b|^(mon|tue|wed|thu|fri|sat|sun)\\b"),
            TODAY = Pattern.compile("\\btoday\\b|\\bjust now\\b|\\b(?:minutes?|mins?|hours?) ago\\b"), YESTERDAY = Pattern.compile("\\byesterday\\b"),
            DATE_AT_ALL = Pattern.compile("\\d|today|yesterday|now|day|^(?:mon|tue|wed|thu|fri|sat|sun)");

    /** When that is, in seconds since 1970, or NEVER. Without a year it's the last time that date was. */
    static long when(String said, LocalDate today) {
        if (said.isEmpty() || said.length() > 300) return NEVER;
        String s = said.toLowerCase(Locale.ROOT).replace('\u202f', ' ').replace('\u00a0', ' ');
        if (!DATE_AT_ALL.matcher(s).find()) return NEVER;
        LocalDate d = null;
        Matcher m;
        int hour = -1, minute = 0, second = 0;
        try {
            if ((m = YMD.matcher(s)).find()) d = LocalDate.of(num(m.group(1)), num(m.group(2)), num(m.group(3)));
            else if ((m = DAY_MONTH.matcher(s)).find()) d = date(m.group(3), month(m.group(2)), num(m.group(1)), today);
            else if ((m = MONTH_DAY.matcher(s)).find()) d = date(m.group(3), month(m.group(1)), num(m.group(2)), today);
            else if ((m = MONTH_YEAR.matcher(s)).find()) d = LocalDate.of(num(m.group(2)), month(m.group(1)), 1);
            else if ((m = DMY.matcher(s)).find()) {
                int a = num(m.group(1)), b = num(m.group(2)), y = num(m.group(3));
                if (b > 12) { int x = a; a = b; b = x; }
                d = LocalDate.of(y < 100 ? 2000 + y : y, b, a);
            } else if ((m = NAMED.matcher(s)).find()) {                         // IMG_20261224_132345.jpg
                d = LocalDate.of(num(m.group(1)), num(m.group(2)), num(m.group(3)));
                if (m.group(4) != null) { hour = num(m.group(4)); minute = num(m.group(5)); second = num(m.group(6)); }
            } else if (TODAY.matcher(s).find()) d = today;
            else if (YESTERDAY.matcher(s).find()) d = today.minusDays(1);
            else if ((m = WEEKDAY.matcher(s)).find()) {
                String w = (m.group(1) != null ? m.group(1) : m.group(2)).substring(0, 3);
                for (int i = 1; i <= 7 && d == null; i++) if (today.minusDays(i).getDayOfWeek().toString().toLowerCase(Locale.ROOT).startsWith(w)) d = today.minusDays(i);
            }
            if (hour < 0 && (m = CLOCK.matcher(s)).find() && num(m.group(1)) < 24 && num(m.group(2)) < 60) {
                hour = num(m.group(1));
                minute = num(m.group(2));
                if (m.group(3) != null) second = num(m.group(3));
                if (m.group(4) != null) hour = hour % 12 + (m.group(4).equals("p") ? 12 : 0);
                if (d == null) d = today;                                       // a time alone is from today
            }
        } catch (java.time.DateTimeException | NumberFormatException e) { return NEVER; }
        return d == null ? NEVER : d.toEpochDay() * DAY + (hour < 0 ? 0 : hour * 3600 + minute * 60 + second);
    }

    private static int num(String s) { return Integer.parseInt(s); }
    private static int month(String m) { return "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(m.substring(0, 3)) / 3 + 1; }

    private static LocalDate date(String year, int month, int day, LocalDate today) {
        if (year != null) return LocalDate.of(num(year), month, day);
        LocalDate d = LocalDate.of(today.getYear(), month, month == 2 && day == 29 && !today.isLeapYear() ? 28 : day);
        return d.isAfter(today.plusDays(1)) ? d.minusYears(1) : d;
    }

    private static final Pattern DATES = Pattern.compile("(?:(?:today|yesterday|(?:mon|tues|wednes|thurs|fri|satur|sun)day|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun|" + MONTH + "|\\d{1,2}(?:st|nd|rd|th)?|\\d{4}|of|at|am|pm|this week|last week|this month|last month|earlier|older)(?: |$))+");

    /** Only a date or a time, and nothing else: "Today", "Thu, 24 December", "Today at 12:34". */
    static boolean dateOnly(String s) {
        if (s.isEmpty() || s.length() > 40) return false;
        String t = Fuzzy.normalize(s);
        // "0:12" is how long a video is, and "12:34" a message's time.
        return DATES.matcher(t).matches() && (t.matches(".*[a-z]{3}.*") || YMD.matcher(s).find() || DMY.matcher(s).find());
    }

    // ------------------------------------------------------------------ messages

    /** A list with a box to write in under it, or WhatsApp's own names. */
    private boolean isChat() {
        for (Scene.Thing t : c.all) {
            if (t.id.equals("conversation_contact_name") || t.id.equals("entry")) return true;
            if (t.box && t.cy() > list.top + 0.5 * list.height() && t.top >= list.bottom - 0.2 * H && !Fuzzy.normalize(t.other + " " + t.id).matches(".*(?:search|caption).*")) return true;       // the page where WhatsApp shows photos before they go has a box as well
        }
        return false;
    }

    private static final Pattern DELETED = Pattern.compile("(?i).{0,3}(?:(?:this|the) message was deleted.*|you deleted this message.*|this message has been deleted.*|message (?:deleted|unsent|removed)|deleted message|you unsent a message|.{1,40} (?:deleted this message|unsent a message)|waiting for this message.*)");
    private static final Pattern NOTICE = Pattern.compile("(?i).*(?:end-to-end encrypt|unread message|new messages?$|(?:created|joined|left|added|removed) .{0,60}(?:group|community|link)|created group|security code|disappearing messages|tap to (?:learn|find out) more|tap for more|missed (?:voice|video|group).{0,12} call|is a contact|blocked this contact|changed (?:the|this|to|their)|now an admin).*");
    /** What changes while nobody does anything: ticks, a download, a reaction. */
    private static final Pattern PASSING_ID = Pattern.compile(".*(?:status|reaction|progress|download|upload|control|forward|divider|unread|selection|check|tick|starred).*");
    private static final Pattern PASSING = Pattern.compile("(?i)sent|delivered|read|seen|pending|edited|sending|not sent|\\d{1,3} ?%|[\\d.,]+ ?[kmg]b.{0,14}|starred|selected|not selected|checked|not checked|unchecked|cancel|retry|download.*|upload.*");
    private static final Pattern PICTURE_ID = Pattern.compile("image|thumb|thumbnail|photo|picture|media_container|album.*|image_.*|.*_image|.*_photo|.*thumb.*");
    private static final Pattern PICTURE = Pattern.compile("(?i).*\\b(?:photo|image|picture|screenshot|selfie|gif)\\b.*"), VIDEO = Pattern.compile("(?i).*\\b(?:video|movie|clip)\\b.*");
    private static final Pattern VIDEO_ID = Pattern.compile(".*(?:play_button|video|play_icon).*"), LENGTH_ID = Pattern.compile(".*(?:duration|media|info|size).*"), NAME_ID = Pattern.compile(".*(?:name|sender|author|title).*");
    private static final Pattern LENGTH = Pattern.compile("\\d{1,2}(?::\\d{2}){1,2}");
    /** How long a video in a gallery is, in all the ways galleries write that: "0:15", "15s", "1 min 5 sec", "Duration 15 seconds". */
    private static final Pattern LASTS = Pattern.compile("(?i)(?:(?:video|duration|length|lasts)[:,]? )?(?:\\d{1,2}(?:[:.\u2236]\\d{2}){1,2}|\\d{1,2}['\u2032] ?\\d{1,2}(?:\"|\u2033|'')?|(?:\\d{1,2} ?h(?:ours?|rs?)?,? ?)?(?:\\d{1,3} ?m(?:in(?:ute)?s?)?,? ?)?\\d{1,3} ?s(?:ec(?:ond)?s?)?|\\d{1,3} ?min(?:ute)?s?)\\.?");
    private static final Pattern PLAYS_ID = Pattern.compile("(?i).*(?:video|play|movie|duration).*");
    private static final Pattern NOT_PICTURE_ID = Pattern.compile(".*(?:avatar|contact|icon|emoji|sticker|reaction|status|profile|logo|btn|button|badge|link|preview|quoted|forward).*");
    private static final Pattern WORDS_ID = Pattern.compile("message_text|caption|text_and_date|conversation_text_row");

    /** One row of a chat, before it's known whether it's a message. */
    private static final class Row { Scene.Thing r, time; final List<Scene.Thing> own = new ArrayList<>(); boolean known, deleted, notice, words, picture; }

    private void messages() {
        List<Row> rows = new ArrayList<>();
        int timed = 0;
        for (Scene.Thing r : parts()) {
            Row w = new Row();
            w.r = r;
            w.time = time(r);
            // What belongs to the message, without the "Today" or "3 unread messages" that an app may draw into the same row.
            for (Scene.Thing t : whole(r)) {
                String l = label(t);
                boolean text = WORDS_ID.matcher(t.id).matches();
                if (!text && (DIVIDER_ID.matcher(t.id).matches() || t != w.time && !l.isEmpty() && dateOnly(l))) continue;
                w.known |= text;
                w.deleted |= DELETED.matcher(l).matches();
                w.notice |= l.length() < 300 && NOTICE.matcher(l).matches();
                w.words |= !l.isEmpty() && t != w.time && !PASSING.matcher(l).matches();
                w.picture |= picture(t, l);
                if (t != r || !l.isEmpty()) w.own.add(t);
            }
            if (w.time == r && !w.known) w.words = label(r).replaceAll("(?i)\\d{1,2}:\\d{2}(?: ?[ap]m)?", "").trim().length() > 0 && !dateOnly(label(r));       // all of it in one description
            // "12:34" or "Today at 12:34" alone is a heading, a photo with its time isn't.
            if (w.time != null && !w.known && !w.words && !w.picture && !holdable(r)) w.time = null;
            if (w.time != null && !w.deleted) timed++;
            rows.add(w);
        }
        for (Row w : rows) {
            // Without a time it's a heading, or a message whose end is below the edge. In an app that writes no times, what can be held is one.
            if (w.time == null && !w.known && !(timed == 0 && (w.words || w.picture) && holdable(w.r) && !w.notice)) continue;
            if (w.deleted || w.notice && !w.known && !(w.time != null && holdable(w.r))) continue;
            Item i = new Item();
            i.t = w.r;
            i.time = w.time == null ? "" : clock(label(w.time));
            message(i, w.r, w.own, w.time);
            if (i.bottom - i.top < 4) continue;
            i.tail = w.time == null && w.r.bottom >= list.bottom - 2;
            i.head = w.r.top <= list.top + 2;
            i.skip = what.equals("photos") && !i.picture || what.equals("videos") && !i.video;
            i.at = w.r.row;
            items.add(i);
        }
        items.sort((a, b) -> a.top != b.top ? a.top - b.top : a.left - b.left);
    }

    private boolean holdable(Scene.Thing r) { for (Scene.Thing t : whole(r)) if (t.hold) return true; return false; }

    private Scene.Thing time(Scene.Thing row) {
        Scene.Thing named = null, plain = null, frame = null;
        List<Scene.Thing> in = whole(row);
        for (Scene.Thing t : in) {
            if (t.box || quoted(t, row)) continue;
            String l = label(t);
            boolean id = TIME_ID.matcher(t.id).matches();
            if (id && !l.isEmpty()) { if (named == null || t.bottom >= named.bottom) named = t; }
            else if (id) { if (frame == null || t.bottom >= frame.bottom) frame = t; }
            else if (TIME.matcher(l).matches() && (plain == null || t.bottom >= plain.bottom)) plain = t;
        }
        if (named != null || frame != null || plain != null) return named != null ? named : plain != null ? plain : frame;
        for (Scene.Thing t : in) if (t.text.isEmpty() && t.other.length() > 4 && TIME_IN.matcher(label(t)).find()) return t;            // "Gokul, see you there, 12:34 pm"
        return null;
    }

    private static String clock(String l) { Matcher m = TIME_IN.matcher(l); String at = ""; while (m.find()) at = m.group(1); return Fuzzy.normalize(at.isEmpty() && l.length() < 12 ? l : at); }

    private boolean picture(Scene.Thing t, String l) {
        if (t.width() <= 0.25 * W || t.height() <= 0.12 * W || NOT_PICTURE_ID.matcher(t.id).matches()) return false;
        return PICTURE_ID.matcher(t.id).matches() || t.kind.endsWith("ImageView") && kids.get(t.at).isEmpty() || t.text.isEmpty() && l.length() < 80 && PICTURE.matcher(l).matches();
    }

    private void message(Item i, Scene.Thing r, List<Scene.Thing> own, Scene.Thing time) {
        int l = r.right, rt = r.left, top = r.bottom, bottom = r.top, sl = r.right, sr = r.left;
        StringBuilder key = new StringBuilder();
        String longest = "";
        boolean named = false;
        for (Scene.Thing t : own) {
            String w = label(t);
            boolean leaf = kids.get(t.at).isEmpty();
            if (t != r && (leaf || !w.isEmpty())) {
                if (t.width() < 0.97 * W) { l = Math.min(l, t.left); rt = Math.max(rt, t.right); }
                if (t.width() < 0.97 * W && !t.check && (t.width() > 0.1 * W || !t.text.isEmpty())) { sl = Math.min(sl, t.left); sr = Math.max(sr, t.right); }
                top = Math.min(top, t.top); bottom = Math.max(bottom, t.bottom);
            }
            i.picture |= picture(t, w);
            i.video |= VIDEO_ID.matcher(t.id).matches() || t != time && LENGTH.matcher(w).matches() && LENGTH_ID.matcher(t.id).matches() || t.text.isEmpty() && w.length() < 80 && t.width() > 0.25 * W && VIDEO.matcher(w).matches();
            if (w.isEmpty() || PASSING_ID.matcher(t.id).matches() || PASSING.matcher(w).matches() || t == time && TIME.matcher(w).matches()) continue;
            if (key.length() < 300) key.append(Spot.cut(plain(w), 160)).append('|');
            if (WORDS_ID.matcher(t.id).matches() && !quoted(t, r)) { longest = w; named = true; }
            else if (!named && w.length() > longest.length() && !TIME.matcher(w).matches() && !NAME_ID.matcher(t.id).matches()) longest = w;
        }
        if (i.video) i.picture = false;
        if (l >= rt) { l = r.left; rt = r.right; }
        if (top >= bottom) { top = r.top; bottom = r.bottom; }
        i.left = r.left; i.right = r.right;
        i.top = Math.max(top, list.top); i.bottom = Math.min(bottom, list.bottom);
        if (sl < sr) i.side = r.right - sr < 0.05 * W && sl - r.left > 0.12 * W ? "R" : sl - r.left < 0.05 * W && r.right - sr > 0.12 * W ? "L" : "";
        i.key = key.toString();
        i.brief = longest;
        spot(i, r, l, rt, time);
    }

    /** Beside what's written, because links, photos and play buttons react by themselves. */
    private void spot(Item i, Scene.Thing r, int left, int right, Scene.Thing time) {
        int blankL = left - r.left, blankR = r.right - right;
        List<Integer> xs = new ArrayList<>(), ys = new ArrayList<>();
        if (time != null && time != r && time.height() < 0.1 * H) ys.add(time.cy());
        ys.add((i.top + i.bottom) / 2);
        ys.add(i.top + (i.bottom - i.top) / 4);
        ys.add(i.bottom - (i.bottom - i.top) / 4);
        if (blankR >= blankL && blankR > 0.05 * W) xs.add(r.right - blankR / 2);
        if (blankL > 0.05 * W) xs.add(r.left + blankL / 2);
        if (blankR < blankL && blankR > 0.05 * W) xs.add(r.right - blankR / 2);
        if (time != null && time != r && time.width() < 0.5 * W) xs.add(time.cx());
        if (blankR > 0.07 * W) xs.add(r.right - W / 22);
        if (blankL > 0.07 * W) xs.add(r.left + W / 22);
        xs.add((left + right) / 2);
        xs.add(left + (right - left) / 8);
        xs.add(right - (right - left) / 8);
        for (int x : xs) for (int y : ys) if (free(r, x, y)) { i.x = x; i.y = y; return; }
    }

    /** Whether a finger there reaches this row, and nothing small in it that does something of its own. */
    private boolean free(Scene.Thing r, int x, int y) {
        if (x < 0.02 * W || x > 0.98 * W || !r.has(x, y) || list != null && !list.has(x, y) || c.keys >= 0 && y >= c.keys) return false;
        Scene.Thing h = c.at(x, y);
        if (h == null || h == r || holds(h, r)) return h == null || h.win == r.win;
        return holds(r, h) && (!h.does() || h.width() > 0.85 * r.width() && h.height() > 0.4 * r.height());
    }

    /** Another place on it, for when the first one did nothing. */
    int[] another(Item i, int n) {
        if (i.t == null) return new int[] {i.x, i.y};
        Scene.Thing time = chat ? time(i.t) : null;
        int[][] p = chat ? new int[][] {{time != null ? time.cx() : i.cx(), time != null ? time.cy() : i.cy()}, {i.cx(), i.cy()}, {i.right - W / 14, i.cy()}, {i.left + W / 14, i.cy()}}
                : new int[][] {{i.left + (i.right - i.left) / 3, i.cy()}, {i.cx(), i.top + i.height() / 3}, {i.cx(), i.cy()}};
        List<int[]> ok = new ArrayList<>();
        for (int[] q : p) if (free(i.t, q[0], q[1]) && (Math.abs(q[0] - i.x) > 8 || Math.abs(q[1] - i.y) > 8)) ok.add(q);
        return ok.isEmpty() ? new int[] {i.x, i.y} : ok.get(n % ok.size());
    }

    /** The one that's under this place, or null. */
    Item under(int x, int y) { for (Item i : items()) if (i.has(x, y)) return i; return null; }

    // ------------------------------------------------------------------ pictures

    private static final Pattern MEDIA = Pattern.compile("(?i)(?:.{0,24}\\b)?(?:photo|image|picture|video|movie|screenshot|selfie|panorama|gif|animation|motion photo)\\b.*");
    private static final Pattern CAMERA = Pattern.compile("(?i)(?:open |launch |use )?(?:the )?camera|take (?:a )?(?:new )?(?:photo|picture|video).*|capture.*|new (?:photo|album|folder)|create.*|add (?:photos?|new|album|more).*|\\+|see all|view all|more|show (?:all|more)");
    private static final Pattern HOW_MANY = Pattern.compile("(?i)\\d[\\d,. ]*(?:\\s?(?:items?|photos?|pictures?|images?|videos?|files?))?(?:,? .{0,20}\\d+ (?:videos?|items?))?");

    private void cells() {
        List<Scene.Thing> from = list == null ? c.all : whole(list), may = new ArrayList<>();
        for (Scene.Thing t : from) {
            if (t == list || t.up < 0 || t.box || t.scroll || list != null && t.win != list.win) continue;
            if (t.width() < 0.09 * W || t.height() < 0.03 * W || t.height() > 0.6 * H) continue;
            boolean media = t.text.isEmpty() && MEDIA.matcher(label(t)).matches();
            if (t.width() > 0.72 * W && !media || !(t.tap || t.hold || t.check || t.kind.endsWith("ImageView") || media)) continue;
            may.add(t);
        }
        // A frame around several isn't one of them, and what's in one isn't another.
        List<Scene.Thing> out = new ArrayList<>();
        for (Scene.Thing t : may) if (!frame(t, may)) out.add(t);
        for (int k = out.size() - 1; k >= 0; k--) for (Scene.Thing u : out) if (u != out.get(k) && holds(u, out.get(k))) { out.remove(k); break; }
        if (what.matches("photos|videos")) { List<Scene.Thing> all = new ArrayList<>(out); out.removeIf(t -> !album(t) && !shot(t, all)); }
        // The size most of them have.
        Scene.Thing size = null;
        int many = 0;
        for (Scene.Thing t : out) {
            int n = 0;
            for (Scene.Thing u : out) if (alike(t, u)) n++;
            if (n > many || n == many && size != null && t.area() > size.area()) { many = n; size = t; }
        }
        int album = 0, taken = 0;
        List<Scene.Thing> heads = new ArrayList<>();
        for (Scene.Thing t : from) if (t.height() < 0.12 * H && dateOnly(label(t))) heads.add(t);
        heads.sort((a, b) -> a.bottom - b.bottom);
        for (Scene.Thing t : out) {
            boolean media = MEDIA.matcher(label(t)).matches(), row = false;
            for (Scene.Thing u : out) if (many > 1 && u != t && alike(u, size) && Math.abs(u.top - t.top) < 6 && Math.abs(u.bottom - t.bottom) < 6) row = true;
            boolean edge = many > 1 && list != null && (t.top <= list.top + 2 || t.bottom >= list.bottom - 2) && Math.abs(t.width() - size.width()) < 0.03 * W && t.height() < size.height();
            boolean only = out.size() == 1 && t.width() > 0.15 * W && t.height() > 0.5 * t.width() && t.height() < 2 * t.width() && (t.hold || t.kind.endsWith("ImageView"));
            if (!(alike(t, size) && many > 1 || media || row || edge || only)) continue;
            Item i = cell(t, size);
            if (i == null) continue;
            if (album(t)) { album++; continue; }
            taken++;
            i.skip = what.equals("photos") && i.video || what.equals("videos") && !i.video;
            // Without a date of its own it's from the day that stands above it, or that stays at the top while the page moves.
            if (i.when == NEVER) for (Scene.Thing h : heads) if (h.bottom <= t.top + 4 || h.top <= (list == null ? 0 : list.top) + 0.03 * H) i.when = when(label(h), today);
            items.add(i);
        }
        albums = album > 0 && album >= taken;
        if (albums) items.clear();
        inOrder();
        grid = !items.isEmpty();
    }

    private static final Pattern FACE = Pattern.compile("(?i).*\\b(?:profile|contact|group|avatar|account|cover)\\b.*"), FACE_ID = Pattern.compile("(?i).*(?:avatar|contact|profile|icon|logo|badge|emoji|sticker).*"),
            FILE = Pattern.compile("(?i).*\\.(?:jpe?g|png|gif|webp|hei[cf]|bmp|mp4|mkv|mov|3gp|webm|avi)\\b.*|(?:img|vid|dsc|pxl|screenshot|photo|image)[-_ ]?\\d.*");

    /**
     * It's a photo or a video, and not an app's icon, somebody's picture in front of a chat, or a button that's called "Choose photo".
     * Either something in it says so, or it has no words in it and none next to it.
     */
    private boolean shot(Scene.Thing t, List<Scene.Thing> all) {
        if (FACE_ID.matcher(t.id).matches() || FACE.matcher(label(t)).matches() || !bare(t.text).isEmpty() && !LASTS.matcher(bare(t.text)).matches()) return false;
        boolean named = false;
        for (Scene.Thing u : whole(t)) {
            String l = label(u);
            if (MEDIA.matcher(l).matches() || FILE.matcher(l).matches() || LASTS.matcher(l).matches()) return true;
            named |= name(l);
        }
        if (named) return false;
        for (Scene.Thing u : c.all) {
            if (u.win != t.win || u.up < 0 || u.cy() <= t.top || u.cy() >= t.bottom || u.left < t.right - 4 && u.right > t.left + 4 || !name(bare(u.text))) continue;
            boolean anothers = false;
            for (Scene.Thing o : all) if (o != t && holds(o, u)) anothers = true;
            if (!anothers) return false;
        }
        return true;
    }

    /** Words that name something, and not a date, how long a video is, or that it's selected. */
    private static boolean name(String l) { return l.matches("(?s).*\\p{L}{2}.*") && !dateOnly(l) && !LASTS.matcher(l).matches() && !HOW_MANY.matcher(l).matches() && !BADGE.matcher(l).matches() && !PASSING.matcher(l).matches() && when(l, LocalDate.of(2026, 1, 1)) == NEVER; }

    /** Several things next to each other in it that could each be one. */
    private boolean frame(Scene.Thing t, List<Scene.Thing> may) {
        List<Scene.Thing> in = new ArrayList<>();
        for (Scene.Thing u : may) {
            if (u == t || u.area() < 0.02 * t.area() || u.width() < 0.12 * W || !holds(t, u)) continue;
            boolean apart = true;
            for (Scene.Thing v : in) if (v.left < u.right && u.left < v.right && v.top < u.bottom && u.top < v.bottom) apart = false;
            if (apart) in.add(u);
            if (in.size() > 1) return true;
        }
        return false;
    }

    private static boolean alike(Scene.Thing a, Scene.Thing b) { return b != null && Math.abs(a.width() - b.width()) <= Math.max(6, 0.05 * b.width()) && Math.abs(a.height() - b.height()) <= Math.max(6, 0.05 * b.height()); }

    private Item cell(Scene.Thing t, Scene.Thing size) {
        Item i = new Item();
        i.t = t;
        i.left = t.left; i.top = t.top; i.right = t.right; i.bottom = t.bottom;
        StringBuilder key = new StringBuilder();
        for (Scene.Thing u : whole(t)) {
            String l = label(u);
            if (u.id.toLowerCase(Locale.ROOT).contains("camera") || CAMERA.matcher(l).matches()) return null;
            if (l.isEmpty()) { if (u != t && u.width() < 0.6 * t.width() && PLAYS_ID.matcher(u.id).matches()) i.video = true; continue; }
            String s = plain(l);
            if (LASTS.matcher(l).matches() || VIDEO.matcher(l).matches() && !l.toLowerCase(Locale.ROOT).startsWith("photo") || u != t && u.width() < 0.6 * t.width() && PLAYS_ID.matcher(u.id).matches()) i.video = true;
            if (PICTURE.matcher(l).matches()) i.picture = true;
            if (i.when == NEVER && !LENGTH.matcher(l).matches()) i.when = when(l, today);
            if (!s.isEmpty() && key.length() < 200) key.append(s).append('|');
        }
        // Some galleries lay the length over the picture instead of into it.
        if (!i.video) for (Scene.Thing u : c.all) if (u.win == t.win && u.up >= 0 && u.width() < 0.6 * t.width() && u.height() < 0.5 * t.height() && t.has(u.cx(), u.cy()) && (LASTS.matcher(label(u)).matches() || PLAYS_ID.matcher(u.id).matches())) { i.video = true; break; }
        i.key = key.toString();
        if (list != null && t.height() < 0.97 * size.height()) { i.head = t.top <= list.top + 2; i.tail = t.bottom >= list.bottom - 2; }
        i.at = t.row < 0 ? -1 : t.row * 64 + Math.max(0, t.col);
        int[] p = t.height() < 0.35 * size.height() ? null : c.touch(t, 0.5f, 0.5f);
        if (p != null) { i.x = p[0]; i.y = p[1]; }
        return i;
    }

    /** What it says about itself, without what changes when it's selected. */
    private static String plain(String l) {
        return l.toLowerCase(Locale.ROOT).replaceAll("\\b(?:not selected|unselected|selected|not checked|unchecked|checked|tick(?:ed)?|double[- ]tap.*|long[- ]?press.*|tap (?:and|to).*|button|checkbox|check box)\\b", "").replaceAll("[\\s,.]+", " ").trim();
    }

    private static final Pattern IS_ALBUM = Pattern.compile("(?i).*\\b(?:album|folder)\\b.*|.*\\p{L}.*,? [\\d,.]+ (?:items?|photos|images|pictures)\\b.*"), BADGE = Pattern.compile("(?i)gif|raw|hdr|live|new|4k");

    /** A name and how many are in it: that's an album. */
    private boolean album(Scene.Thing t) {
        boolean name = false, many = false;
        for (Scene.Thing u : whole(t)) {
            String l = label(u);
            if (l.isEmpty()) continue;
            if (LASTS.matcher(l).matches()) continue;
            if (HOW_MANY.matcher(l).matches() && !u.text.isEmpty()) many = true;
            else if (!u.text.isEmpty() && l.matches(".*\\p{L}{2}.*") && !dateOnly(l) && !BADGE.matcher(l).matches()) name = true;
            else if (IS_ALBUM.matcher(l).matches()) return true;
        }
        return name && many;
    }

    /** Row by row. Things in one row aren't always exactly level. */
    private void inOrder() {
        List<Item> all = items, line = new ArrayList<>();
        all.sort((a, b) -> a.top != b.top ? a.top - b.top : a.left - b.left);
        items = new ArrayList<>();
        for (Item i : all) {
            if (!line.isEmpty() && i.top > line.get(0).top + Math.max(4, Math.min(i.height(), line.get(0).height()) / 2)) { line.sort((a, b) -> a.left - b.left); items.addAll(line); line.clear(); }
            line.add(i);
        }
        line.sort((a, b) -> a.left - b.left);
        items.addAll(line);
    }

    // ------------------------------------------------------------------ rows: chats, mails, files

    private static final Pattern NOT_ROWS = Pattern.compile("(?i)archived.*|locked chats|search.*|see all|view all|show all|sponsored|ads?|tap and hold.*|new (?:community|group|chat|folder)|add .*|filter.*|all|unread|groups|favou?rites|sort.*|name|date|size|type|suggest.*");
    private static final Pattern ROW_NAME = Pattern.compile(".*(?:contact_name|title|file_name|name|subject|sender).*"), A_FILE = Pattern.compile("(?i).*\\b[\\d.,]+ ?(?:[kmgt]?b|bytes)\\b.*|.*\\bmodified\\b.*");

    private void rows() {
        if (list == null) return;
        for (Scene.Thing r : parts()) {
            if (r.width() < 0.6 * W || r.height() < 0.025 * H || r.height() > 0.4 * H) continue;
            boolean does = false, wa = false, name = false;
            String first = "";
            StringBuilder key = new StringBuilder();
            Item i = new Item();
            for (Scene.Thing t : whole(r)) {
                does |= t.hold || t.tap || t.check;
                wa |= t.id.equals("conversations_row_contact_name") || t.id.equals("conversations_row_date");
                String l = label(t);
                if (l.isEmpty() || PASSING.matcher(l).matches()) continue;
                if (first.isEmpty()) first = l;
                if (!name && !t.text.isEmpty() && ROW_NAME.matcher(t.id).matches()) { name = true; i.brief = l; }
                // Only what's nothing but a time or a date, or what stands with a file's size. "See you at 5:30" is somebody's message.
                if (dateOnly(l) || TIME.matcher(l).matches() || A_FILE.matcher(l).matches()) { long w = when(l, today); if (w > i.when) i.when = w; }
                if (key.length() < 200) key.append(plain(l)).append('|');
            }
            if (i.brief.isEmpty()) i.brief = first;
            if (!does || first.isEmpty() || NOT_ROWS.matcher(first).matches() || dateOnly(first)) continue;
            // A chat has a time or a day in its row. What has none there is a suggestion, or a notice.
            if (what.equals("chats") && !wa && i.when == NEVER) continue;
            i.t = r;
            i.left = r.left; i.top = Math.max(r.top, list.top); i.right = r.right; i.bottom = Math.min(r.bottom, list.bottom);
            i.key = key.toString();
            i.at = r.row;
            int[] p = c.touch(r, 0.45f, 0.5f);
            if (p != null) { i.x = p[0]; i.y = p[1]; }
            items.add(i);
        }
        inOrder();
    }

    // ------------------------------------------------------------------ which end is the newest

    static final int TOP = 1, BOTTOM = -1, UNKNOWN = 0, NO_ORDER = 2;

    /** Where the newest are, as far as the dates on the page tell. */
    int newest() {
        if (chat) return BOTTOM;
        int down = 0, up = 0;
        Item was = null;
        for (Item i : items()) {
            if (i.when == NEVER) continue;
            if (was != null && i.when != was.when) { if (i.when < was.when) down++; else up++; }
            was = i;
        }
        if (down > 0 && up == 0 || down > 3 && down >= 4 * up) return TOP;
        if (up > 0 && down == 0 || up > 3 && up >= 4 * down) return BOTTOM;
        return up + down > 0 ? NO_ORDER : UNKNOWN;
    }

    /** The first or the last of them is from today or yesterday. */
    boolean fresh(boolean top) {
        if (items().isEmpty()) return false;
        Item i = items.get(top ? 0 : items.size() - 1);
        return i.when != NEVER && i.when >= (today.toEpochDay() - 1) * DAY;
    }

    boolean canLess() { return list != null && list.less; }
    boolean canMore() { return list != null && list.more; }

    /** What the page is made of, for the log, without a word of what's written there: "24x ImageView#thumb 270x270 tap hold says". */
    String describe() {
        java.util.Map<String, Integer> n = new java.util.LinkedHashMap<>();
        for (Scene.Thing t : list == null ? c.all : whole(list)) {
            if (t.up < 0 || t.width() < 0.05 * W) continue;
            String k = t.kind + (t.id.isEmpty() ? "" : "#" + t.id) + " " + t.width() / 10 * 10 + "x" + t.height() / 10 * 10 + (t.tap ? " tap" : "") + (t.hold ? " hold" : "") + (t.check ? " check" : "") + (t.text.isEmpty() ? "" : " words") + (t.other.isEmpty() ? "" : " says") + (t.row >= 0 ? " placed" : "");
            n.put(k, n.getOrDefault(k, 0) + 1);
        }
        StringBuilder b = new StringBuilder(c.front + ", " + c.all.size() + " things, " + items().size() + " " + what + (chat ? ", chat" : "") + (albums ? ", albums" : "") + ", list " + (list == null ? "none" : list.kind + "#" + list.id + " " + list.width() + "x" + list.height() + (list.less ? " less" : "") + (list.more ? " more" : "")));
        n.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).limit(14).forEach(e -> b.append("; ").append(e.getValue()).append("x ").append(e.getKey()));
        return b.toString();
    }

    /** Different as soon as one of them is somewhere else. */
    long print() { items(); return print; }
    private long print;

    // ------------------------------------------------------------------ what the app says is selected

    /** How many are selected, as the app writes it. */
    static final class Count {
        int n;
        String id = "", kind = "";
        int left, top, x, y;
        boolean sure;                               // it says "selected", so it's no other number
        boolean still;                              // touching it does nothing
        boolean same(Count o) { return o != null && id.equals(o.id) && kind.equals(o.kind) && Math.abs(top - o.top) < 60 && (!id.isEmpty() || Math.abs(left - o.left) < 200); }
        @Override public String toString() { return n + (sure ? " selected" : "") + " " + id + "@" + left + "," + top; }
    }

    private static final String THINGS = "(?:items?|photos?|pictures?|images?|videos?|files?|messages?|chats?|conversations?|mails?|e-?mails?|things?|media|elements?)";
    private static final Pattern SURE = Pattern.compile("(?i)(\\d{1,4})(?: ?/ ?\\d{1,5}| of \\d{1,5})?(?: " + THINGS + ")? (?:selected|marked|chosen|picked)\\b.{0,20}|(?:selected|marked|chosen):? ?\\(?(\\d{1,4})\\)?(?: ?/ ?\\d{1,5})?(?: " + THINGS + ")?");
    private static final Pattern NONE = Pattern.compile("(?i)(?:please )?select (?:the )?" + THINGS + "|no(?:ne|thing| " + THINGS + ") selected|0 selected|select (?:some|one or more).*");
    private static final Pattern BARE = Pattern.compile("(\\d{1,4})(?: ?/ ?\\d{1,5})?");

    List<Count> counts() {
        List<Count> out = new ArrayList<>();
        for (Scene.Thing t : c.all) {
            boolean top = t.bottom < 0.24 * H;
            if (t.box || t.up < 0 || !top && t.top < 0.78 * H || t.text.isEmpty() && t.other.isEmpty() || list != null && holds(list, t)) continue;
            for (String s : new String[] {t.text, t.other}) {
                String l = bare(s);
                if (l.isEmpty() || l.length() > 48) continue;
                Matcher m = SURE.matcher(l);
                Count k = new Count();
                if (m.matches()) { k.n = num(m.group(1) != null ? m.group(1) : m.group(2)); k.sure = true; }
                else if (NONE.matcher(l).matches()) { k.n = 0; k.sure = true; }
                else if (top && (m = BARE.matcher(l)).matches()) k.n = num(m.group(1));
                else continue;
                k.id = t.id;
                k.kind = t.kind;
                k.left = t.left;
                k.top = t.top;
                k.x = t.cx();
                k.y = t.cy();
                k.still = top && !react(t) && !under(t);
                out.add(k);
                break;
            }
        }
        return out;
    }

    /** Something that can be tapped lies where that stands. */
    private boolean under(Scene.Thing t) { Scene.Thing h = c.at(t.cx(), t.cy()); return h != null && h != t && h.does() && h.area() < 0.3 * W * H; }

    private static final Pattern ON = Pattern.compile("(?i)(?:.*[,.;:] ?)?(?:selected|checked|ticked)(?:[,.;] ?.*)?"), OFF = Pattern.compile("(?i).*\\b(?:not|un) ?-?(?:selected|checked|ticked).*");

    /** The marks in and on it that say it's selected, each with where in it that is. */
    Set<String> marks(Item i) {
        if (i == null || i.t == null) return Collections.emptySet();
        Set<String> out = new HashSet<>();
        for (Scene.Thing t : whole(i.t)) {
            String at = (t == i.t ? "self" : "in") + "|" + t.id + "|" + t.kind + "|";
            if (t.picked) out.add(at + "picked");
            if (t.check && t.on) out.add(at + "on");
            for (String s : new String[] {t.other, t.state}) if (!s.isEmpty() && ON.matcher(s).matches() && !OFF.matcher(s).matches()) out.add(at + "says");
        }
        return out;
    }

    // ------------------------------------------------------------------ the app's own buttons

    /** What a button is called for, what its id may look like, and what may stand on it. */
    private static final Object[][] KEYS = {
            key("forward", "(?:menuitem_|action_|btn_|menu_)?forward(?:_.*)?", "forward(?: (?:messages?|selected.*|to.*))?"),
            key("share", "(?:menuitem_|action_|btn_|menu_|bottom_)?(?:share|send_to)(?:_.*)?", "share(?: (?:items?|photos?|images?|files?|via|selected.*|with.*|to.*))?|send(?: to.*)?"),
            key("delete", "(?:menuitem_|action_|btn_|menu_|bottom_)?(?:delete|trash|recycle|remove)(?:_.*)?", "delete(?: (?:messages?|items?|photos?|images?|files?|chats?|selected.*|\\d+.*))?|(?:move )?(?:to )?(?:the )?(?:trash|bin|recycle bin)|trash|remove"),
            key("star", "(?:menuitem_|action_|btn_|menu_)?(?:star|favou?rite)(?:_.*)?", "star(?: (?:messages?|selected.*))?|(?:add to )?favou?rites?|mark as favou?rite|keep"),
            key("copy", "(?:menuitem_|action_|btn_|menu_)?copy(?:_.*)?", "copy(?: (?:text|messages?|selected.*))?"),
            key("save", "(?:menuitem_|action_|btn_|menu_)?(?:save|download)(?:_.*)?", "(?:save|download)(?: (?:to .*|items?|photos?|images?|media|\\d+.*))?"),
            key("more", "(?:menuitem_|action_|btn_|menu_|bottom_)?(?:overflow|more)(?:_.*)?", "more(?: options| actions)?|options|menu"),
            key("all", "(?:menuitem_|action_|btn_|menu_|cb_)?(?:select_all|check_all)(?:_.*)?", "(?:select|choose|mark|check) all|all"),
            key("close", "action_mode_close_button|(?:.*_)?(?:close|cancel)(?:_.*)?", "close(?: selection.*)?|cancel(?: selection.*)?|clear(?: selection)?|(?:deselect|unselect|clear) all|exit selection.*"),
            key("several", "(?:menuitem_|action_)?(?:multi_?select|select)(?:_.*)?", "select(?: (?:messages?|more|items?|multiple|several|chats?|photos?))?|multi ?select|multiple select(?:ion)?|select multiple"),
            key("send", "(?:.*_)?send(?:_.*)?", "send(?: .{0,20})?"),
            key("search", "my_search_bar|search_bar|menuitem_search(?:_.*)?|search_text.*|search(?:_button|_icon|_src_text)?|action_search", "search|ask meta ai or search|search .{0,24}"),
            key("end", "(?:scroll_bottom|jump_to_bottom|scroll_to_bottom).*", "(?:scroll|jump|go) to (?:the )?(?:bottom|latest|end|last).*"),
    };
    private static Object[] key(String name, String id, String label) { return new Object[] {name, Pattern.compile(id), Pattern.compile(label)}; }

    /** The app's own button for that, or null. Never something in the list: in a chat somebody may have written "Forward". */
    Scene.Thing key(String name) {
        for (Object[] k : KEYS) {
            if (!k[0].equals(name)) continue;
            Scene.Thing best = null;
            int score = 0;
            boolean any = name.matches("close|search|end|send|more");               // these have other words on them, too: "Done" on the arrow that ends selecting
            for (Scene.Thing t : c.all) {
                if (t.up < 0 || t.off || t.box && !name.equals("search") || t.id.isEmpty() && t.text.isEmpty() && t.other.isEmpty() || t.width() > 0.98 * W && t.height() > 0.3 * H) continue;
                String w = Fuzzy.normalize(label(t));
                boolean id = !t.id.isEmpty() && ((Pattern) k[1]).matcher(t.id.toLowerCase(Locale.ROOT)).matches(), said = !w.isEmpty() && w.length() < 40 && ((Pattern) k[2]).matcher(w).matches();
                if (!id && !said || name.equals("share") && chat && w.startsWith("send") || !name.equals("end") && list != null && t != list && holds(list, t)) continue;
                boolean does = react(t);
                if (id && !said && !does && t.kind.endsWith("Layout")) continue;
                int v = (id ? 2 : 0) + (said ? 3 : id && !any && w.matches(".*[a-z].*") ? -1 : 0) + (does ? 1 : 0);
                if (v > score || v == score && best != null && t.win < best.win) { score = v; best = t; }
            }
            return best;
        }
        return null;
    }

    /** It can be tapped, itself or what it's in. */
    private boolean react(Scene.Thing t) { Scene.Thing u = t; for (int up = 0; up < 4 && u != null; up++) { if (u.tap) return true; u = u.up < 0 ? null : c.all.get(u.up); } return false; }

    /** Its buttons for what's selected are there, next to each other as in a bar. */
    boolean bar() {
        List<Scene.Thing> l = new ArrayList<>();
        for (String n : new String[] {"forward", "share", "delete", "star", "copy"}) { Scene.Thing t = key(n); if (t != null && !l.contains(t)) l.add(t); }
        for (Scene.Thing a : l) for (Scene.Thing b : l) if (a != b && Math.abs(a.cy() - b.cy()) < 0.02 * H && Math.abs(a.cx() - b.cx()) > 0.05 * W && (a.cy() < 0.2 * H || a.cy() > 0.75 * H)) return true;
        return false;
    }

    private static final Pattern MENU = Pattern.compile("reply|forward|copy(?: text| message)?|delete(?: message| photo| image)?|unsend|share|edit|pin|react|star|report|info|details|rename|move(?: to.*)?|remove|save(?: image| photo)?|open(?: with.*)?|download(?: image| video)?|hide|select|mark as (?:un)?read|cut|properties|set as.*|add to.*");

    /** A menu with what can be done with the one that was held, one line under the other. */
    boolean menu() {
        List<Scene.Thing> l = new ArrayList<>();
        for (Scene.Thing t : c.all) if (t.up >= 0 && !t.box && !label(t).isEmpty() && label(t).length() < 40 && MENU.matcher(Fuzzy.normalize(label(t))).matches() && !(list != null && holds(list, t))) l.add(t);
        for (Scene.Thing a : l) for (Scene.Thing b : l) if (a != b && Math.abs(a.left - b.left) < 0.05 * W && Math.abs(a.cy() - b.cy()) > 0.02 * H) return true;
        return false;
    }

    /** How many windows lie over each other: the little bar with emojis is one of its own. */
    int windows() { int n = 0; for (Scene.Thing t : c.all) if (t.up < 0) n++; return n; }

    // ------------------------------------------------------------------ who gets them

    private static final Pattern PERSON_ID = Pattern.compile(".*(?:contactpicker_row_name|contact_name|row_name)"), TO = Pattern.compile("(?:forward|send|share)(?: (?:to|with))?.{0,12}");

    /** A list of people to choose from. */
    boolean people() {
        if (list == null) return false;
        for (Scene.Thing t : c.all) if (t.id.equals("contactpicker_row_name")) return true;
        if (chat) return false;
        for (Scene.Thing t : c.all) if (!t.text.isEmpty() && t.bottom < 0.25 * H && TO.matcher(Fuzzy.normalize(t.text)).matches()) return true;
        return false;
    }

    /** The row of that person, or null. fits says how well a name fits, 0 to 1. */
    Scene.Thing person(String name, java.util.function.BiFunction<String, String, Double> fits) {
        Scene.Thing best = null;
        double score = 0.74;
        boolean ids = false;
        for (Scene.Thing t : c.all) if (!t.id.isEmpty() && PERSON_ID.matcher(t.id).matches()) ids = true;
        for (Scene.Thing t : c.all) {
            if (t.box || t.text.isEmpty() || t.text.length() > 60 || (ids ? !PERSON_ID.matcher(t.id).matches() : list == null || !holds(list, t))) continue;
            String l = bare(t.text);
            if (l.isEmpty() || Fuzzy.normalize(name).length() * 5 < Fuzzy.normalize(l).length() * 2) continue;         // "and" is inside "Artistic and…", but that isn't the chat's name
            double v = fits.apply(name, l);
            if (v > score + 0.02) { score = v; best = t; }
        }
        return best;
    }

    /** An app on the phone's own page for sharing. */
    Scene.Thing app(String name) {
        Scene.Thing best = null;
        for (Scene.Thing t : c.all) if (t.up >= 0 && !t.box && Fuzzy.normalize(label(t)).equals(name) && (best == null || !best.tap && t.tap)) best = t;
        return best;
    }

    /** The box to write in, where names are looked for. */
    Scene.Thing box() {
        Scene.Thing best = null;
        for (Scene.Thing t : c.all) if (t.box && !t.id.equals("entry") && !t.secret && (best == null || t.focus && !best.focus)) best = t;
        return best;
    }

    /** What stands at the top: the name of the chat. */
    String title() {
        for (Scene.Thing t : c.all) if (t.id.equals("conversation_contact_name") && !t.text.isEmpty()) return bare(t.text);
        return "";
    }

    private static final Pattern LOCKED = Pattern.compile("(?:your )?\\w+(?: business)?(?: is)? locked|unlock(?: (?:whatsapp|app|with .*|to .*))?|touch the fingerprint sensor|(?:use|scan|place|verify|confirm|touch)(?: your)? (?:fingerprint|finger|face|pin|pattern|password)\\b.*");

    /** The app itself is locked and waits for a finger, as WhatsApp can. A page with more on it than that only talks about it. */
    boolean locked() {
        if (chat) return false;
        int words = 0;
        boolean says = false;
        for (Scene.Thing t : c.all) { String l = Fuzzy.normalize(label(t)); if (l.isEmpty()) continue; if (++words > 14) return false; says |= LOCKED.matcher(l).matches(); }
        return says && items().isEmpty();
    }

    private static final Pattern ANSWER = Pattern.compile("delete for (?:me|everyone).*|delete|delete .{0,20}|move to (?:the )?(?:bin|trash).*|remove|cancel|ok|yes|no|allow");

    /** The answers the app offers, when it asks something itself: "Delete for me", "Cancel". */
    List<String> answers() {
        List<String> out = new ArrayList<>();
        for (Scene.Thing t : c.all) {
            if (t.up < 0 || t.box || t.width() > 0.95 * W && t.height() > 0.3 * H) continue;
            String l = label(t);
            if (!l.isEmpty() && l.length() < 40 && ANSWER.matcher(Fuzzy.normalize(l)).matches() && react(t) && !(list != null && holds(list, t)) && !out.contains(l)) out.add(l);
        }
        return out;
    }

    /** Where photos are shown one by one, when the page shows albums or something else. */
    Scene.Thing photosTab() {
        for (String want : new String[] {"all photos|all items|timeline|recents?|all", "photos|pictures|images|gallery"})
            for (Scene.Thing t : c.all) if (t.up >= 0 && !t.box && !label(t).isEmpty() && t.area() < 0.12 * W * H && Fuzzy.normalize(label(t)).matches("(?:" + want + ")(?: tab)?(?: tab \\d+ of \\d+| \\d+ of \\d+)?") && react(t)) return t;
        return null;
    }
}
