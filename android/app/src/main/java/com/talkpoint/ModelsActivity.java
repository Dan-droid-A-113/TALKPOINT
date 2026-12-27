package com.talkpoint;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Choosing which AI model Talkpoint uses: what's on the phone, what can be downloaded, and how good each one is here. */
public class ModelsActivity extends Page {

    private static final int PICK = 21;
    private List<Models.Found> found;                        // null while looking
    private String busy = "";                                // copying or checking
    private TextView state;
    private final Map<Models.Offer, TextView> waiting = new LinkedHashMap<>();
    private final Handler tick = new Handler(Looper.getMainLooper());
    private final Runnable second = new Runnable() { @Override public void run() { refresh(); tick.postDelayed(this, 1000); } };

    @Override protected void onResume() { super.onResume(); look(); tick.post(second); }
    @Override protected void onPause() { tick.removeCallbacks(second); super.onPause(); }

    private void look() {
        new Thread(() -> { List<Models.Found> f = Models.find(this); runOnUiThread(() -> { found = f; build(); goTo(); }); }).start();
    }

    /** Opened for one part of the page: goes there once. [feature: second listener] */
    private void goTo() {
        android.view.View v = places.get(String.valueOf(getIntent().getStringExtra("at")));
        getIntent().removeExtra("at");
        if (v != null) scroll.post(() -> scroll.smoothScrollTo(0, Math.max(0, v.getTop() - px(16))));
    }

    @Override void fill() {
        waiting.clear();
        title("AI model");
        add(text("Most commands never need the AI. It's only asked when no rule fits, and then it picks one of Talkpoint's own actions. "
                + "You can use any model in the .litertlm format, the one Google's Edge Gallery uses.", 15, GRAPHITE, false), 8);
        state = text("", 16, INK, true);
        add(state, 12);

        heading("On this phone", "");
        File using = TalkService.bestModel(this);
        boolean small = Needle.ready(this), smallNow = PhoneMind.needle(this);
        if (small) {                                      // [feature: Needle]
            String s = Models.smallScore(this);
            add(row("Talkpoint's own", Models.gb(Needle.model(this).length()) + ". Made for Talkpoint's commands, and plans whole tasks" + (s.isEmpty() ? "" : "\n" + s), smallNow ? "In use" : "Use", v -> {
                if (smallNow) return;
                Models.choose(this, null);
                TalkService.modelChanged(this);
                toast("Talkpoint's own is used from now on");
                build();
            }), 12);
            if (smallNow) add(button("Check how good it is", false, v -> check()), 6);
        }
        Models.Offer own = Models.small(this);
        if (own != null && !Needle.newest(this)) offer(own, small ? "A newer version of it" : own.about, false, 12);
        if (found == null) add(text("Looking…", 15, GRAPHITE, false), 4);
        else if (found.isEmpty() && small) add(text("To use another one, download it below or put a .litertlm file in Downloads.", 15, GRAPHITE, false), 8);
        else if (found.isEmpty()) add(text("No model yet. Download one below, or put a .litertlm file in Downloads.", 15, GRAPHITE, false), 4);
        else for (Models.Found f : found) {
            boolean now = !smallNow && f.file.equals(using), bad = Models.broken(this, f.file);
            String score = Models.score(this, f.file), warn = Models.own(this, f.file) ? "" : Models.warning(this, f.file.length());
            String under = Models.gb(f.file.length()) + (f.mine ? "" : ", in " + place(f.file)) + (score.isEmpty() ? "" : "\n" + score) + (bad ? "\nIt didn't work last time" : warn.isEmpty() ? "" : "\n" + warn);
            add(row(Models.name(this, f.file), under, now ? "In use" : bad ? "Try again" : "Use", v -> { if (!now) use(f); }), 12);
            if (now) add(button("Check how good it is", false, v -> check()), 6);
            if (f.mine && !now && (small || !f.file.equals(TalkService.trainedModelFile(this))))
                add(button("Delete " + Models.name(this, f.file) + ", frees " + Models.gb(f.file.length()), false, v -> delete(f.file)), 4);
        }

        second();                                         // [feature: second listener]

        heading("Find more", "find");
        if (Models.mayLook()) add(text("Talkpoint looks through your shared folders, such as Downloads, for .litertlm files.", 15, GRAPHITE, false), 4);
        else if (Build.VERSION.SDK_INT >= 30) {
            add(text("With “All files access”, Talkpoint finds models in Downloads and other shared folders by itself, and uses them where they are. It only looks for .litertlm files.", 15, GRAPHITE, false), 4);
            add(button("Let Talkpoint look", true, v -> {
                try { startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
                catch (RuntimeException e) { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            }), 10);
        }
        add(button("Pick a file instead", false, v -> {
            try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK); }
            catch (RuntimeException e) { toast("This phone has no file picker"); }
        }), 8);

        heading("Download", "get");
        add(text("From Hugging Face, where Edge Gallery gets its models too. No account needed. You have " + Models.gb(Models.free(this)) + " free.", 15, GRAPHITE, false), 4);
        for (Models.Offer o : Models.OFFERS) {
            boolean have = false;
            if (found != null) for (Models.Found f : found) have |= f.file.getName().equals(o.file);
            offer(o, o.about, have, 14);
        }

        heading("About Edge Gallery", "gallery");
        add(text("Android doesn't let any app read what another app keeps for itself, so models downloaded inside Edge Gallery can't be used here directly. "
                + "One file can serve both: download it in your browser from the page below, then import it in Edge Gallery and choose it here.", 15, GRAPHITE, false), 4);
        add(button("Open the model page", false, v -> web("https://huggingface.co/litert-community")), 10);
        add(button("Open Edge Gallery", false, v -> {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.google.ai.edge.gallery");
            if (i != null) startActivity(i); else web("https://play.google.com/store/apps/details?id=com.google.ai.edge.gallery");
        }), 8);
        refresh();
    }

    // [feature: second listener]
    private void second() {
        Models.Offer o = Whistle.offer(this);
        if (o == null) return;
        heading("Second listener", "ear");
        add(text("When a number, a name or an app wasn't heard clearly, it listens to the same words again. What only it heard is asked about, never just done. "
                + "It's Whistle by Cactus Compute (Apache License 2.0). It runs on this phone, gets only what Talkpoint has heard anyway, and sends nothing anywhere.", 15, GRAPHITE, false), 4);
        if (!Whistle.there(this)) { offer(o, "Makes numbers, names and apps clearer", false, 12); return; }
        boolean on = Features.on(this, Features.EAR);
        add(row(o.name, Models.gb(o.size) + (on ? "" : ". Switched off"), on ? "In use" : "Turn on", v -> { if (!on) { Features.set(this, Features.EAR, true); build(); } }), 12);
        add(button("Delete it, frees " + Models.gb(o.size), false, v -> new AlertDialog.Builder(this).setTitle("Delete the second listener?").setMessage("Everything works as before, only without it. You can get it again later.")
                .setPositiveButton("Delete", (d, w) -> { Whistle.delete(this); build(); }).setNegativeButton("Cancel", null).show()), 6);
    }

    /** One that can be downloaded, and how far it is. */
    private void offer(Models.Offer o, String about, boolean have, int gap) {
        String going = Models.progress(this, o), warn = Models.warning(this, o.size);
        boolean busyNow = going.startsWith("downloading") || going.startsWith("waiting");
        add(row(o.name, Models.gb(o.size) + ". " + about + (warn.isEmpty() ? "" : "\n" + warn), have ? "" : busyNow ? "Stop" : "Get", v -> { if (busyNow) { Models.stopDownload(this, o); build(); } else get(o); }), gap);
        TextView p = text(going, 14, INK, true);
        add(p, 0);
        if (busyNow) waiting.put(o, p);
    }

    private void web(String url) { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (RuntimeException e) { toast("No browser found"); } }

    private static String place(File f) { String p = f.getParent() == null ? "" : f.getParent().replaceFirst("^/storage/emulated/\\d+/?", ""); return p.isEmpty() ? "your files" : p.equals("Download") ? "Downloads" : p; }

    private void refresh() {
        File f = TalkService.bestModel(this);
        String s = TalkService.brainState;
        if (busy.isEmpty() && PhoneMind.needle(this)) { state.setText("In use: Talkpoint's own" + (TalkService.smallAiAwake() ? ", awake" : ", asleep")); }
        else state.setText(!busy.isEmpty() ? busy : f == null ? "No model in use" : "In use: " + Models.name(this, f) + (s.startsWith("ready") ? ", awake" : s.startsWith("loading") ? ", waking up" : s.startsWith("failed") ? ". " + s : ", asleep"));
        for (Map.Entry<Models.Offer, TextView> w : waiting.entrySet()) {
            String p = Models.progress(this, w.getKey());
            if (!p.startsWith("downloading") && !p.startsWith("waiting")) {                         // finished or stopped
                if (w.getKey() == Whistle.offer(this)) { toast(w.getKey().name + (p.isEmpty() ? " is on your phone and in use" : " " + p)); waiting.clear(); look(); return; }       // [feature: second listener]
                boolean own = w.getKey() == Models.small(this);
                toast(w.getKey().name + (!p.isEmpty() ? " " + p : own && PhoneMind.needle(this) ? " is on your phone and in use" : " is on your phone. Tap “Use” to try it"));
                if (own && p.isEmpty()) TalkService.modelChanged(this);
                waiting.clear();
                look();
                return;
            }
            w.getValue().setText(p);
        }
    }

    // ------------------------------------------------------------------ using, checking, removing

    private void use(Models.Found f) {
        Models.setBroken(this, f.file, false);
        boolean own = !Needle.ready(this) && f.file.equals(TalkService.trainedModelFile(this));
        Models.choose(this, own ? null : f.file);
        TalkService.modelChanged(this);
        toast(Models.name(this, f.file) + " is used from now on");
        build();
        if (Models.score(this, f.file).isEmpty()) check();
    }

    /** Asks it the fixed sentences, so choosing a model isn't guesswork. */
    private void check() {
        if (!busy.isEmpty()) return;
        if (!TalkService.isOn()) { toast("Turn on Talkpoint first"); return; }
        busy = "Checking it with 10 sentences. This can take a minute…";
        refresh();
        TalkService.checkModel(say -> runOnUiThread(() -> { busy = ""; if (!isFinishing()) { build(); toast(say); } }));
    }

    private void delete(File f) {
        new AlertDialog.Builder(this).setTitle("Delete " + Models.name(this, f) + "?").setMessage("Frees " + Models.gb(f.length()) + ". You can download it again later.")
                .setPositiveButton("Delete", (d, w) -> { if (!f.delete()) toast("Couldn't delete it"); look(); }).setNegativeButton("Cancel", null).show();
    }

    private void get(Models.Offer o) {
        boolean ear = o == Whistle.offer(this);           // [feature: second listener]
        long room = o == Models.small(this) || ear ? 60_000_000L : 500_000_000L;
        if (Models.free(this) < o.size + room) { toast("Not enough space. It needs " + Models.gb(o.size + room) + ", and you have " + Models.gb(Models.free(this)) + " free"); return; }
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        boolean mobile = cm != null && cm.isActiveNetworkMetered();
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Download " + o.name + "?")
                .setMessage(Models.gb(o.size) + (mobile ? ". You're on mobile data." : ".") + (Models.warning(this, o.size).isEmpty() ? "" : " " + Models.warning(this, o.size) + ", so it may be slow or not work.")
                        + (o == Models.small(this) || ear ? "" : " Talkpoint keeps using the current model until you choose this one."))
                .setPositiveButton(mobile ? "Wait for Wi-Fi" : "Download", (d, w) -> { if (ear) Whistle.get(this, false); else Models.download(this, o, false); build(); }).setNegativeButton("Cancel", null);
        if (mobile) b.setNeutralButton("Use mobile data", (d, w) -> { if (ear) Whistle.get(this, true); else Models.download(this, o, true); build(); });
        b.show();
    }

    // ------------------------------------------------------------------ a file picked by hand is copied in

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        final Uri u = data == null ? null : data.getData();
        if (code != PICK || result != RESULT_OK || u == null) return;
        String name = "";
        long size = 0;
        try (android.database.Cursor k = getContentResolver().query(u, null, null, null, null)) {
            if (k != null && k.moveToFirst()) { name = k.getString(k.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)); size = k.getLong(k.getColumnIndexOrThrow(OpenableColumns.SIZE)); }
        } catch (RuntimeException ignored) {}
        if (name == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".litertlm")) { toast("That isn't a .litertlm model"); return; }
        if (Models.free(this) < size + 300_000_000L) { toast("Not enough space to copy it. Use “Let Talkpoint look” instead: then nothing is copied"); return; }
        final File to = new File(Models.folder(this), name.replaceAll("[^A-Za-z0-9._-]", "_")), part = new File(to.getPath() + ".part");
        final long all = size;
        busy = "Copying…";
        refresh();
        new Thread(() -> {
            String say = null;
            Models.folder(this).mkdirs();
            try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = new FileOutputStream(part)) {
                byte[] b = new byte[1 << 20];
                long done = 0;
                for (int n; (n = in.read(b)) > 0; ) { out.write(b, 0, n); done += n; if (all > 0) busy = "Copying, " + 100 * done / all + "%"; }
            } catch (IOException | RuntimeException e) { say = "Couldn't copy it: " + e.getMessage(); }
            if (say == null && !Models.real(part)) say = "That file isn't a working model. The download may be incomplete";
            if (say == null && !part.renameTo(to)) say = "Couldn't save it";
            if (say == null) Models.byHand(this, to);
            if (say != null) part.delete();
            final String s = say == null ? "Copied. You can delete the original to save space" : say;
            runOnUiThread(() -> { busy = ""; toast(s); look(); });
        }).start();
    }
}
