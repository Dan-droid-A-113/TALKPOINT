package com.talkpoint;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.TextView;

/**
 * An SMS written by voice, shown before anything happens to it. Talkpoint never sends an SMS: the
 * person opens it in their own SMS app, where the text is also ready to paste.
 */
public class DraftActivity extends Page {

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); scroll = null; build(); }

    @Override void fill() {
        final Intent i = getIntent();
        final String name = String.valueOf(i.getStringExtra("name")), phone = String.valueOf(i.getStringExtra("phone"));
        final String whatsapp = i.getStringExtra("whatsapp") == null ? "" : i.getStringExtra("whatsapp");
        title("SMS draft");
        add(text("To " + name, 20, INK, true), 0);
        add(text(phone, 16, GRAPHITE, false), 4);
        final EditText box = field(new EditText(this), 20);
        box.setText(i.getStringExtra("text") == null ? "" : i.getStringExtra("text"));
        box.setMinLines(3);
        box.setGravity(Gravity.TOP);
        box.setContentDescription("Message");
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        add(box, 16);
        add(text("Not sent yet. Your SMS app opens with the text copied, so you can paste it if it's missing. You press send there.", 15, GRAPHITE, false), 8);

        add(button("Open in Messages", true, v -> {
            String t = box.getText().toString();
            copy(t);
            try {
                startActivity(new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null)).putExtra("sms_body", t));
                finish();
            } catch (RuntimeException e) { ((TextView) v).setText("No SMS app found. Text copied"); }
        }), 24);
        add(button("Copy text", false, v -> { copy(box.getText().toString()); ((TextView) v).setText("Copied"); }), 12);
        if (!whatsapp.isEmpty()) add(button("Write it on WhatsApp instead", false, v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send?phone=" + whatsapp + "&text=" + Uri.encode(box.getText().toString()))).setPackage("com.whatsapp"));
                finish();
            } catch (RuntimeException e) { ((TextView) v).setText("Couldn't open WhatsApp"); }
        }), 12);
        add(button("Discard", false, v -> finish()), 12);
    }

    private void copy(String t) { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("SMS", t)); }

}
