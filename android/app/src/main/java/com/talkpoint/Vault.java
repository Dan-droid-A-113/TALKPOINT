package com.talkpoint;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Keeps the person's own AI key, locked with a key that never leaves this phone's secure
 * hardware. It isn't in backups and never in the log. [feature: ultra mode]
 */
final class Vault {

    private static final String STORE = "AndroidKeyStore", ALIAS = "talkpoint-ai-key", PREFS = "vault";

    private Vault() {}

    private static SecretKey lock() throws GeneralSecurityException, java.io.IOException {
        KeyStore k = KeyStore.getInstance(STORE);
        k.load(null);
        KeyStore.Entry e = k.getEntry(ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        return g.generateKey();
    }

    static boolean has(Context c, String name) { return c.getSharedPreferences(PREFS, 0).contains(name); }

    /** An empty value forgets it. Returns false when the phone couldn't store it. */
    static boolean put(Context c, String name, String value) {
        if (value == null || value.trim().isEmpty()) { c.getSharedPreferences(PREFS, 0).edit().remove(name).commit(); return true; }
        try {
            Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
            x.init(Cipher.ENCRYPT_MODE, lock());
            String s = Base64.encodeToString(x.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(x.doFinal(value.trim().getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            return c.getSharedPreferences(PREFS, 0).edit().putString(name, s).commit();
        } catch (GeneralSecurityException | java.io.IOException e) { return false; }
    }

    static String get(Context c, String name) {
        String s = c.getSharedPreferences(PREFS, 0).getString(name, "");
        int i = s.indexOf(':');
        if (i < 0) return "";
        try {
            Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
            x.init(Cipher.DECRYPT_MODE, lock(), new GCMParameterSpec(128, Base64.decode(s.substring(0, i), Base64.NO_WRAP)));
            return new String(x.doFinal(Base64.decode(s.substring(i + 1), Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | java.io.IOException | IllegalArgumentException e) { return ""; }
    }
}
