package com.talkpoint;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Everything that has been recorded, step by step in plain words: to do it again, take steps out, give it another name, or
 * pass it on as a file. A file from somebody else is shown with all its steps before it's kept.
 *
 * [feature: record action]
 */
public class RecordingsActivity extends Page {

    private static final int SAVE = 1, OPEN = 2;
    private String open = "";                          // whose steps are showing
    private Recording saving;

    @Override protected void onCreate(Bundle b) { super.onCreate(b); take(getIntent()); }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); build(); take(i); }

    @Override protected void onResume() { super.onResume(); build(); }

    /** A file that a computer put into Talkpoint's own folder. */
    private void take(Intent i) {
        String f = i == null ? null : i.getStringExtra("file");
        if (f == null) return;
        i.removeExtra("file");
        try { offer(RecordMode.fromFile(new File(getExternalFilesDir(null), "recordings/" + new File(f).getName()))); }
        catch (IOException | IllegalArgumentException e) { toast(e.getMessage() == null ? "Couldn't read that file" : e.getMessage()); }
    }

    @Override void fill() {
        add(text("Recorded actions", 28, INK, true), 0);
        add(text("Say “record action”, do something once, then say “stop recording” and give it a name. “Commit” and that name does it all again.", 16, INK, false), 8);
        add(text("While it records there's a thin red frame and a red mark at the top, and the page follows a moment after your finger. Hold the red mark for a moment to stop by hand. "
                + "Passwords are never kept, and nothing is recorded in banking and payment apps.", 15, GRAPHITE, false), 8);
        add(button("Record something now", true, v -> {
            if (!TalkService.record()) { toast("Turn on Talkpoint first"); return; }
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }), 14);
        List<Recording> all = RecordMode.all(this);
        if (all.isEmpty()) add(text("Nothing recorded yet.", 16, INK, false), 20);
        for (Recording r : all) one(r);
        heading("From a file", "file");
        add(text("Add a recording that somebody sent you. You see everything it does before it's kept.", 15, GRAPHITE, false), 4);
        add(button("Add from a file", false, v -> pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)), 10);
    }

    private void one(Recording r) {
        heading(r.name, r.name);
        add(text(r.size(), 15, GRAPHITE, false), 2);
        add(button("Do it again", true, v -> { if (!TalkService.replay(r.name)) toast("Turn on Talkpoint first"); }), 10);
        final boolean shown = open.equals(r.name);
        add(button(shown ? "Hide the steps" : "Show the steps", false, v -> { open = shown ? "" : r.name; build(); }), 8);
        if (!shown) return;
        boolean money = false;
        for (int i = 0; i < r.steps.size(); i++) {
            final int at = i;
            Recording.Step s = r.steps.get(i);
            if (s.spot != null && Recording.reaches(s.spot.label, s.spot.id).equals("money")) money = true;
            add(row((i + 1) + ". " + Recording.say(s), "", "Remove", v -> {
                final Recording old = Recording.read(r.write());
                r.steps.remove(at);
                if (r.steps.isEmpty()) RecordMode.remove(this, r.name); else RecordMode.put(this, r);
                toast("Taken out: " + Recording.say(old.steps.get(at)));
                build();
            }), i == 0 ? 12 : 4);
        }
        if (money) add(toggle("Ask before it orders or pays", r.asks, on -> { r.asks = on; RecordMode.put(this, r); }), 10);
        add(button("Another name", false, v -> rename(r)), 12);
        add(button("Save as a file", false, v -> { saving = r; pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, r.name + ".txt"), SAVE); }), 8);
        add(button("Delete", false, v -> new AlertDialog.Builder(this).setTitle("Delete “" + r.name + "”?").setPositiveButton("Delete", (d, w) -> { RecordMode.remove(this, r.name); build(); }).setNegativeButton("Cancel", null).show()), 8);
    }

    private void rename(Recording r) {
        final EditText in = new EditText(this);
        in.setText(r.name);
        in.setSingleLine(true);
        in.setInputType(InputType.TYPE_CLASS_TEXT);
        in.setContentDescription("New name");
        new AlertDialog.Builder(this).setTitle("Another name").setView(in).setPositiveButton("Save", (d, w) -> {
            String is = in.getText().toString().trim();
            if (Recording.key(is).isEmpty()) return;
            if (!Recording.key(is).equals(Recording.key(r.name)) && RecordMode.get(this, is) != null) { toast("There's one called “" + is + "” already"); return; }
            RecordMode.remove(this, r.name);
            if (open.equals(r.name)) open = is;
            r.name = is;
            RecordMode.put(this, r);
            build();
        }).setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------------ files

    private void pick(Intent i, int code) { try { startActivityForResult(i, code); } catch (RuntimeException e) { toast("This phone has no file picker"); } }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Uri u = data == null ? null : data.getData();
        if (result != RESULT_OK || u == null) return;
        if (code == SAVE) {
            if (saving == null) return;
            try (OutputStream out = getContentResolver().openOutputStream(u, "wt")) { out.write(saving.write().getBytes(StandardCharsets.UTF_8)); toast("Saved"); }
            catch (IOException | RuntimeException e) { toast("Couldn't save it: " + e.getMessage()); }
            return;
        }
        try (InputStream in = getContentResolver().openInputStream(u)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) { all.write(b, 0, n); if (all.size() > 500_000) throw new IllegalArgumentException("That file is too big to be a recording"); }
            offer(Recording.read(new String(all.toByteArray(), StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException e) { toast(e.getMessage() == null ? "Couldn't read that file" : e.getMessage()); }
    }

    /** Everything it would do, and only kept after a yes. */
    private void offer(Recording r) {
        r.asks = true;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < r.steps.size(); i++) b.append(i + 1).append(". ").append(Recording.say(r.steps.get(i))).append('\n');
        boolean there = RecordMode.get(this, r.name) != null;
        new AlertDialog.Builder(this).setTitle("Add “" + r.name + "”?").setMessage("When you say “commit " + r.name + "”, Talkpoint does this:\n\n" + b + (there ? "\nIt replaces the one you have with that name." : ""))
                .setPositiveButton(there ? "Replace" : "Add", (d, w) -> { RecordMode.put(this, r); toast("Added. Say “commit " + r.name + "”"); open = r.name; build(); })
                .setNegativeButton("Cancel", null).show();
    }
}
