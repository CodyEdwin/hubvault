package com.codyedwin.hubvault.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Small AES-256-GCM wrapper over the Android Keystore. Secrets (GitHub PATs and
 * the optional remembered passphrase) are encrypted with a non-exportable
 * Keystore key and stored as opaque ciphertext in a private SharedPreferences
 * file. Nothing is ever logged; decryption failures remove the unreadable
 * entry so the UI can ask the user to enter the secret again.
 */
public final class KeystoreSecretStore {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "hubvault.secrets.v1";
    private static final String PREFS = "hubvault_secrets";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_BYTES = 12;

    private final SharedPreferences prefs;

    public KeystoreSecretStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stores (or replaces) a secret. Returns false if the Keystore is unavailable. */
    public synchronized boolean put(String name, String value) {
        if (value == null || value.isEmpty()) {
            prefs.edit().remove(name).commit();
            return true;
        }
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            String encoded = "v1:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(ciphertext, Base64.NO_WRAP);
            return prefs.edit().putString(name, encoded).commit();
        } catch (Exception e) {
            return false;
        }
    }

    /** Returns the secret, or null when absent or undecryptable. */
    public synchronized String get(String name) {
        String encoded = prefs.getString(name, null);
        if (encoded == null) {
            return null;
        }
        String[] parts = encoded.split(":", 3);
        if (parts.length != 3 || !"v1".equals(parts[0])) {
            prefs.edit().remove(name).commit();
            return null;
        }
        try {
            byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
            byte[] ciphertext = Base64.decode(parts[2], Base64.NO_WRAP);
            if (iv.length != IV_BYTES) {
                throw new IllegalArgumentException("bad IV");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            // Key invalidated or ciphertext corrupted: drop it and report absent.
            prefs.edit().remove(name).commit();
            return null;
        }
    }

    public synchronized boolean has(String name) {
        return prefs.contains(name);
    }

    public synchronized void remove(String name) {
        prefs.edit().remove(name).commit();
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance(ANDROID_KEYSTORE);
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = keyStore.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }
}
