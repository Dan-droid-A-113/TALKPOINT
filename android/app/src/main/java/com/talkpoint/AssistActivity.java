package com.talkpoint;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

/**
 * Lets the person choose Talkpoint as the phone's digital assistant, in Android's own settings. Holding the power button, or
 * swiping in from a bottom corner, then calls it, just as if its name had been said.
 *
 * There's nothing to see here. It isn't Android's larger "voice interaction service" on purpose: whoever has that one also
 * becomes the phone's speech recognizer, and Talkpoint uses the one the phone has.
 *
 * [feature: digital assistant]
 */
public class AssistActivity extends Activity {

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Not on in Accessibility: Talkpoint's first page says how to turn it on.
        if (!TalkService.assist()) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
        overridePendingTransition(0, 0);
    }

    /** Whether it's Talkpoint that the phone calls right now. */
    static boolean chosen(Context c) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager r = c.getSystemService(RoleManager.class);
            return r != null && r.isRoleHeld(RoleManager.ROLE_ASSISTANT);
        }
        String now = Settings.Secure.getString(c.getContentResolver(), "assistant");
        return now != null && now.startsWith(c.getPackageName() + "/");
    }

    /** Android's page for choosing it, because no app may choose itself. Not every phone has the first one. */
    static void choose(Context c) {
        for (String page : new String[] {Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS}) {
            try { c.startActivity(new Intent(page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; }
            catch (RuntimeException ignored) {}
        }
    }
}
