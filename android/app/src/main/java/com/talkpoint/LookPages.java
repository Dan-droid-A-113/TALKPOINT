package com.talkpoint;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.Random;
import java.util.TreeSet;

/**
 * For tests only: pages that are one single drawing, so Android lists nothing of what's on them. A gallery with photos (all of them made up here,
 * some so dark that they can't be told from a dark page), a game with round buttons, a map that two fingers make bigger, and a box for a
 * password. One is a real list, like in a gallery app: photos and videos that can be selected. PictureActivity shows
 * them, and only while a test runs. [feature: look at the screen]
 */
final class LookPages {

    private LookPages() {}

    static View of(Activity a, String page) {
        if (page.equals("password")) {
            EditText e = new EditText(a);
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            e.setHint("Password");
            return e;
        }
        if (page.equals("map")) return map(a);
        if (page.equals("videos")) return videos(a);
        if (page.equals("form")) return form(a);                                    // [feature: further down]
        if (page.equals("rows")) return rows(a);                                    // [feature: further down]
        if (page.equals("web")) return web(a);                                      // [feature: further down]
        if (page.equals("webtaps")) return webTaps(a);                              // [feature: web taps]
        if (page.equals("say")) return MediaTest.page(a);                           // [feature: media filter]
        return new View(a) {
            final float d = getResources().getDisplayMetrics().density;
            final boolean dark = page.equals("dark"), game = page.equals("buttons");
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Bitmap[] photos;
            /** The photo with this number, from 1 on: four in a row, with a date after every three rows. */
            RectF at(int n) {
                int row = (n - 1) / 4, k = (n - 1) % 4;
                float gap = 2 * d, w = (getWidth() - 3 * gap) / 4, t = 130 * d + row * (w + gap) + (row / 3) * 48 * d;
                return new RectF(k * (w + gap), t, k * (w + gap) + w, t + w);
            }
            RectF button(int n) { float s = 72 * d, x = getWidth() * n / 4f; return new RectF(x - s / 2, getHeight() * .7f - s / 2, x + s / 2, getHeight() * .7f + s / 2); }
            @Override protected void onDraw(Canvas c) {
                if (photos == null) { photos = new Bitmap[24]; for (int i = 0; i < 24; i++) photos[i] = photo(i, dark && i % 3 != 0); }
                c.drawColor(game ? Color.rgb(30, 90, 60) : dark ? Color.BLACK : Color.WHITE);
                p.setTextSize(20 * d);
                p.setColor(dark || game ? Color.WHITE : Color.BLACK);
                if (game) {
                    c.drawBitmap(photo(3, false), null, new RectF(0, 0, getWidth(), getHeight() * .55f), p);
                    c.drawText("Round 2", 24 * d, getHeight() * .62f, p);
                    for (int i = 1; i <= 3; i++) { RectF r = button(i); p.setColor(Color.HSVToColor(new float[] {i * 90, .8f, .9f})); c.drawOval(r, p); }
                    return;
                }
                c.drawText("Today", 16 * d, 112 * d, p);
                for (int n = 1; n <= 24; n++) {
                    if (n % 12 == 1 && n > 1) c.drawText("Yesterday", 16 * d, at(n).top - 16 * d, p);
                    c.drawBitmap(photos[n - 1], null, at(n), null);
                }
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() != MotionEvent.ACTION_DOWN) return true;
                String hit = "nothing";
                if (game) { for (int i = 1; i <= 3; i++) if (button(i).contains(e.getX(), e.getY())) hit = "button " + i; }
                else for (int n = 1; n <= 24; n++) if (at(n).contains(e.getX(), e.getY())) hit = "photo " + n;
                Log.i(TalkService.TAG, "PICTURE touched: " + hit);
                return true;
            }
        };
    }

    /** A made-up map. Two fingers make it bigger and smaller, and the log says how much. */
    private static View map(Activity a) {
        return new View(a) {
            final float d = getResources().getDisplayMetrics().density;
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float by = 1, x, y, atX, atY;                            // how much bigger than at first, where its corner is, and where the fingers began
            final ScaleGestureDetector two = new ScaleGestureDetector(a, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector g) { atX = g.getFocusX(); atY = g.getFocusY(); return true; }
                @Override public boolean onScale(ScaleGestureDetector g) {
                    float now = Math.max(0.5f, Math.min(20, by * g.getScaleFactor())), k = now / by;
                    x = g.getFocusX() - (g.getFocusX() - x) * k;
                    y = g.getFocusY() - (g.getFocusY() - y) * k;
                    by = now;
                    invalidate();
                    return true;
                }
                @Override public void onScaleEnd(ScaleGestureDetector g) { Log.i(TalkService.TAG, String.format(Locale.US, "PICTURE zoomed: %.2f times, fingers first around %d,%d", by, Math.round(atX), Math.round(atY))); }
            });
            @Override protected void onDraw(Canvas c) {
                c.drawColor(Color.rgb(232, 234, 230));
                p.setStrokeWidth(10 * d * by);
                p.setColor(Color.WHITE);
                for (int i = 0; i < 14; i++) { float u = i * 90 * d * by; c.drawLine(x + u, y - 200 * d * by, x + u + 60 * d * by, y + 1200 * d * by, p); c.drawLine(x - 200 * d * by, y + u, x + 1200 * d * by, y + u - 40 * d * by, p); }
                p.setColor(Color.rgb(150, 200, 235));
                c.drawCircle(x + 300 * d * by, y + 420 * d * by, 70 * d * by, p);
                p.setColor(Color.DKGRAY);
                p.setTextSize(14 * d * by);
                for (int i = 0; i < 12; i++) c.drawText("Street " + (i + 1), x + (30 + i % 3 * 130) * d * by, y + (60 + i * 70) * d * by, p);
            }
            @Override public boolean onTouchEvent(MotionEvent e) { two.onTouchEvent(e); return true; }
        };
    }

    /** A list like a gallery app's: 60 pictures, every fourth or so a video with its length on it. Holding one begins to select. */
    private static View videos(Activity a) {
        final float d = a.getResources().getDisplayMetrics().density;
        final TreeSet<Integer> on = new TreeSet<>();
        final boolean[] film = new boolean[60];
        for (int i = 0; i < 60; i++) film[i] = i % 4 == 2 || i % 9 == 4;
        final LinearLayout all = new LinearLayout(a), bar = new LinearLayout(a);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setBackgroundColor(Color.WHITE);
        all.setPadding(0, Math.round(40 * d), 0, 0);
        final Button none = new Button(a);
        none.setText("Cancel");
        final TextView title = new TextView(a);
        title.setTextSize(20);
        title.setTextColor(Color.BLACK);
        title.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(none, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(56 * d)));
        bar.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Math.round(56 * d)));
        all.addView(bar);
        final GridView grid = new GridView(a);
        grid.setNumColumns(3);
        final int side = a.getResources().getDisplayMetrics().widthPixels / 3;
        final BaseAdapter list = new BaseAdapter() {
            @Override public int getCount() { return film.length; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View was, ViewGroup in) {
                FrameLayout f = new FrameLayout(a);
                f.setLayoutParams(new GridView.LayoutParams(side, side));
                ImageView v = new ImageView(a);
                v.setImageBitmap(photo(i, false));
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setPadding(2, 2, 2, 2);
                f.addView(v);
                f.setAlpha(on.contains(i) ? 0.4f : 1);
                if (film[i]) {
                    TextView t = new TextView(a);
                    t.setText("0:" + (10 + i % 50));
                    t.setTextColor(Color.WHITE);
                    t.setPadding(0, 0, Math.round(6 * d), Math.round(4 * d));
                    f.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
                }
                return f;
            }
        };
        final Runnable shows = () -> {
            title.setText(on.isEmpty() ? "Pictures" : on.size() + " selected");
            none.setVisibility(on.isEmpty() ? View.GONE : View.VISIBLE);
            list.notifyDataSetChanged();
            int videos = 0;
            for (int i : on) if (film[i]) videos++;
            Log.i(TalkService.TAG, "PICTURE selected: " + on + ", " + videos + " of them videos");
        };
        none.setOnClickListener(v -> { on.clear(); shows.run(); });
        grid.setAdapter(list);
        grid.setOnItemLongClickListener((g, v, i, id) -> { on.add(i); shows.run(); return true; });
        grid.setOnItemClickListener((g, v, i, id) -> { if (on.isEmpty()) return; if (!on.remove(i)) on.add(i); shows.run(); });
        title.setText("Pictures");
        none.setVisibility(View.GONE);
        all.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return all;
    }

    // [feature: further down] -------------------------------------------------- pages that are longer than the screen

    private static final int QUESTIONS = 26;

    private static Button button(Activity a, String name) {
        Button b = new Button(a);
        b.setText(name);
        b.setAllCaps(false);
        b.setOnClickListener(v -> Log.i(TalkService.TAG, "PICTURE pressed: " + name));
        return b;
    }

    private static TextView words(Activity a, String s) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(18);
        t.setTextColor(Color.BLACK);
        int d = Math.round(12 * a.getResources().getDisplayMetrics().density);
        t.setPadding(d, d, d, d);
        return t;
    }

    /** One long form, as most apps have it: all of it is there from the beginning, and its button is at the very end. */
    private static View form(Activity a) {
        final float d = a.getResources().getDisplayMetrics().density;
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(Color.WHITE);
        l.setPadding(Math.round(16 * d), Math.round(48 * d), Math.round(16 * d), Math.round(64 * d));
        l.setFocusableInTouchMode(true);
        for (int i = 1; i <= QUESTIONS; i++) {
            l.addView(words(a, "Question " + i));
            EditText e = new EditText(a);
            e.setHint("Answer " + i);
            l.addView(e);
            if (i == 14) l.addView(button(a, "Photo gallery"));
            if (i == 13 || i == 20) l.addView(button(a, "Add a file"));
        }
        l.addView(button(a, "Submit"));
        android.widget.ScrollView s = new android.widget.ScrollView(a);
        s.setBackgroundColor(Color.WHITE);
        s.addView(l);
        return s;
    }

    /** A long list, which only has the rows that can be seen. The last one is a button. */
    private static View rows(Activity a) {
        android.widget.ListView v = new android.widget.ListView(a);
        v.setBackgroundColor(Color.WHITE);
        v.setPadding(0, Math.round(40 * a.getResources().getDisplayMetrics().density), 0, 0);
        v.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return 60; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View was, ViewGroup in) { return i == 59 ? button(a, "Load more") : words(a, "Row " + (i + 1)); }
        });
        return v;
    }

    /** A web page that's kept in here, with a link and a button at its end. */
    private static View web(Activity a) {
        StringBuilder h = new StringBuilder("<h1>Application</h1>");
        for (int i = 1; i <= QUESTIONS; i++) h.append("<p>Question ").append(i).append("<br><input placeholder='Answer ").append(i).append("'></p>");
        return page(a, h.append("<p><a href='#top' onclick=\"p('Contact us');return false\">Contact us</a></p><p><button onclick=\"p('Submit')\">Submit</button></p>").toString());
    }

    /** What's hard to hit on a web page: a short headline, links broken over two lines, a button in a card, one that's half covered. [feature: web taps] */
    private static View webTaps(Activity a) {
        String link = "<a href='#top' onclick=\"p(this.innerText);return false\">";
        return page(a, "<h2>" + link + "Short news</a></h2><h2>" + link + "Lighthouse keeper finds a bottle with a letter from 1911 in it</a></h2>"
                + "<p>Some words that come first and fill the line, and then " + link + "the whole story about the old harbour</a> with a few more words behind it, and at the end of them " + link + "a map of the way there</a> once more.</p>"
                + "<div onclick=\"p('Parcel 12')\" style='border:1px solid;padding:16px;text-align:center'><div style='text-align:left'>Parcel 12</div><button onclick=\"event.stopPropagation();p('Track it')\" style='width:70%;height:60px'>Track it</button></div>"
                + "<p><label><input type=checkbox onchange=\"p('Remind me')\"> Remind me</label></p><p id=plain>Plain words</p><p><button onpointerdown=\"p('Open menu')\">Open menu</button></p>"
                + "<p><a href='#top' onclick=\"p('Blue house');return false\"><svg role=img aria-label='Blue house' width=120 height=70><rect width=120 height=70 fill=blue /></svg></a></p><p><input placeholder='Your name'></p>"
                + "<iframe style='width:90%;height:60px' srcdoc=\"<button onclick=console.log('Inner')>Inner button</button>\"></iframe>"
                + "<button onclick=\"p('Continue')\" style='position:fixed;left:0;bottom:24px;width:100%;height:72px'>Continue</button>"
                + "<div style='position:fixed;left:0;bottom:0;width:100%;height:64px;background:#ddd'><button onclick=\"p('Basket')\" style='width:60%;height:64px'>Basket</button></div>"
                + "<script>document.getElementById('plain').addEventListener('click',function(){p('Plain words')})</script>");
    }

    /** Whatever the page notices is written into the log. */
    private static View page(Activity a, String body) {
        android.webkit.WebView w = new android.webkit.WebView(a);
        w.getSettings().setJavaScriptEnabled(true);                   // only to say what was pressed
        w.getSettings().setBlockNetworkLoads(true);
        w.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage m) { String t = String.valueOf(m.message()); Log.i(TalkService.TAG, t.startsWith("~") ? "PICTURE web " + t.substring(1) : "PICTURE pressed: " + t); return true; }
        });
        w.loadDataWithBaseURL(null, "<html><head><meta name=viewport content='width=device-width'></head><body style='font-size:18px;padding:48px 16px 120px'><script>function p(x){console.log(x)}</script>" + body
                + "<script>['focusin','pointerdown','mousedown','click'].forEach(function(t){document.addEventListener(t,function(e){p('~'+t+' '+e.target.tagName)},true)});p('~ready')</script></body></html>", "text/html", "utf-8", null);
        return w;
    }

    /** Something with colours running into each other, a round thing in it and a bit of noise. */
    private static Bitmap photo(int seed, boolean dark) {
        Random r = new Random(seed);
        int s = 120, a = r.nextInt(1 << 24), b = r.nextInt(1 << 24), x = r.nextInt(s), y = r.nextInt(s), big = 10 + r.nextInt(30);
        int[] px = new int[s * s];
        for (int i = 0; i < px.length; i++) {
            int u = i % s, v = i / s, n = r.nextInt(9) - 4;
            boolean in = (u - x) * (u - x) + (v - y) * (v - y) < big * big;
            if (dark) { int k = Math.max(0, 3 + n / 2); px[i] = Color.rgb(k, k, k + 1); continue; }
            int q = in ? s - v : v;
            px[i] = Color.rgb(mix(a >> 16, b >> 16, q, s, n), mix(a >> 8, b >> 8, in ? s - q : q, s, n), mix(a, b, q, s, n));
        }
        return Bitmap.createBitmap(px, s, s, Bitmap.Config.ARGB_8888);
    }

    private static int mix(int a, int b, int at, int of, int noise) { return Math.max(0, Math.min(255, ((a & 255) * (of - at) + (b & 255) * at) / of + noise)); }
}
