package com.talkpoint;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.function.Consumer;

/** Nothing of its own to see: it asks Android for one permission and says how that went. */
public class AllowActivity extends Activity {

    private static Consumer<Boolean> answer;

    static void ask(Context c, String permission, Consumer<Boolean> after) {
        answer = after;
        try {
            c.startActivity(new Intent(c, AllowActivity.class).putExtra("permission", permission)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (RuntimeException e) { done(false); }
    }

    private static void done(boolean ok) {
        Consumer<Boolean> a = answer;
        answer = null;
        if (a != null) new Handler(Looper.getMainLooper()).post(() -> a.accept(ok));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b == null) requestPermissions(new String[] {String.valueOf(getIntent().getStringExtra("permission"))}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] got) {
        finish();
        overridePendingTransition(0, 0);
        done(got.length > 0 && got[0] == PackageManager.PERMISSION_GRANTED);
    }
}
