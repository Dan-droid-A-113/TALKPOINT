package com.talkpoint;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * An SMS written by voice, shown before anything happens to it. Talkpoint never sends an SMS: the
 * person opens it in their own SMS app, where the text is also ready to paste.
 */
public class DraftActivity extends Activity {

    private static final int INK = 0xFF111111, GRAPHITE = 0xFF5A5A5A, PAPER = 0xFFFFFFFF, MIST = 0xFFF1F1F1;
    private float dp;
    private LinearLayout page;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        build(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); build(i); }

    private void build(Intent i) {
        final String name = String.valueOf(i.getStringExtra("name")), phone = String.valueOf(i.getStringExtra("phone"));
        final String whatsapp = i.getStringExtra("whatsapp") == null ? "" : i.getStringExtra("whatsapp");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAPER);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(24), px(56), px(24), px(40));
        scroll.addView(page);

        add(text("SMS to " + name, 28, INK, true), 0);
        add(text(phone, 16, GRAPHITE, false), 4);
        final EditText box = new EditText(this);
        box.setText(i.getStringExtra("text") == null ? "" : i.getStringExtra("text"));
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        box.setTextColor(INK);
        box.setMinLines(3);
        box.setGravity(Gravity.TOP);
        box.setContentDescription("Message");
        box.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        add(text("Message", 16, GRAPHITE, true), 24);
        add(box, 4);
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
        setContentView(scroll);
    }

    private void copy(String t) { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("SMS", t)); }

    private int px(float v) { return Math.round(v * dp); }

    private void add(View v, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        page.addView(v, lp);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    private View button(String s, boolean filled, View.OnClickListener go) {
        TextView t = text(s, 17, filled ? PAPER : INK, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(px(52));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(12));
        bg.setColor(filled ? INK : MIST);
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(go);
        return t;
    }
}
