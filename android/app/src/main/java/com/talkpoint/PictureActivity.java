package com.talkpoint;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/**
 * For tests only: a screen that's one single drawing, like a game. Android lists none of its buttons, so only the text reader
 * can find them. It opens only while a test runs. [feature: text reader]
 */
public class PictureActivity extends Activity {

    private static final String[] BUTTONS = {"PLAY NOW", "Level 3", "Claim reward", "Exit"};

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!TestRun.active(this)) { finish(); return; }
        if (getIntent().getStringExtra("page") != null) { setContentView(LookPages.of(this, getIntent().getStringExtra("page"))); return; }        // [feature: look at the screen]
        setContentView(new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            RectF at(int i) { float w = getWidth(), h = getHeight(); return new RectF(w * .2f, h * (.3f + .15f * i), w * .8f, h * (.3f + .15f * i) + h * .09f); }
            @Override protected void onDraw(Canvas c) {
                c.drawColor(Color.rgb(24, 60, 90));
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(getWidth() * .05f);
                p.setColor(Color.WHITE);
                c.drawText("Fees are due on 5 January", getWidth() / 2f, getHeight() * .2f, p);
                for (int i = 0; i < BUTTONS.length; i++) {
                    RectF r = at(i);
                    p.setColor(Color.rgb(240, 180, 40));
                    c.drawRoundRect(r, 30, 30, p);
                    p.setColor(Color.BLACK);
                    c.drawText(BUTTONS[i], r.centerX(), r.centerY() + p.getTextSize() * .35f, p);
                }
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                if (e.getAction() != MotionEvent.ACTION_DOWN) return true;
                String hit = "nothing";
                for (int i = 0; i < BUTTONS.length; i++) if (at(i).contains(e.getX(), e.getY())) hit = BUTTONS[i];
                Log.i(TalkService.TAG, "PICTURE touched: " + hit);
                return true;
            }
        });
    }
}
