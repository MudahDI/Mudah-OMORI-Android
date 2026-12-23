package com.cafeed28.omori;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.preference.PreferenceManager;

import java.nio.ByteBuffer;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SecureKeyStore {
    private static final String ANDROID_KEY_STORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "omori_runtime_key";
    private static final String ENCRYPTED_KEY = "runtime_key_encrypted";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static volatile String lastError = "Unknown error";

    static String getLastError() { return lastError; }

    private SecureKeyStore() {}

    private static SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEY_STORE);
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            java.security.Key existing = keyStore.getKey(KEY_ALIAS, null);
            if (existing instanceof SecretKey) return (SecretKey) existing;
            keyStore.deleteEntry(KEY_ALIAS);
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE);
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    static boolean save(Context context, String value) {
        if (value == null || value.isEmpty()) { lastError = "Empty key"; return false; }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ByteBuffer payload = ByteBuffer.allocate(iv.length + encrypted.length);
            payload.put(iv);
            payload.put(encrypted);

            SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
            boolean saved = preferences.edit()
                    .putString(ENCRYPTED_KEY, Base64.encodeToString(payload.array(), Base64.NO_WRAP))
                    .remove(context.getString(R.string.preference_key))
                    .commit();
            lastError = saved ? "" : "Preferences commit returned false";
            return saved;
        } catch (Exception error) {
            lastError = error.getClass().getSimpleName() + (error.getMessage() == null ? "" : ": " + error.getMessage());
            android.util.Log.e("omori", "SecureKeyStore.save failed", error);
            return false;
        }
    }

    static String get(Context context) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        String encoded = preferences.getString(ENCRYPTED_KEY, null);
        if (encoded == null || encoded.isEmpty()) return null;

        try {
            byte[] payload = Base64.decode(encoded, Base64.NO_WRAP);
            if (payload.length <= IV_LENGTH) return null;
            ByteBuffer buffer = ByteBuffer.wrap(payload);
            byte[] iv = new byte[IV_LENGTH];
            buffer.get(iv);
            byte[] encrypted = new byte[buffer.remaining()];
            buffer.get(encrypted);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(),
                    new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] decrypted = cipher.doFinal(encrypted);
            return new String(decrypted, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    static void clear(Context context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .remove(ENCRYPTED_KEY)
                .remove(context.getString(R.string.preference_key))
                .apply();
    }

    static boolean hasKey(Context context) {
        String key = get(context);
        return key != null && !key.isEmpty();
    }

    static void migrateLegacyKey(Context context) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        String legacy = preferences.getString(context.getString(R.string.preference_key), null);
        if (legacy != null && !legacy.isEmpty()) save(context, legacy);
    }
}
