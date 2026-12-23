package com.codyedwin.hubvault.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.codyedwin.hubvault.core.chunk.ChunkSize;

/** User settings stored in private SharedPreferences (never secrets). */
public final class SettingsStore {
    private static final String PREFS = "hubvault_settings";
    private static final String KEY_CHUNK_SIZE = "chunk_size";
    private static final String KEY_DEFAULT_ENCRYPT = "default_encrypt";
    private static final String KEY_REMEMBER_PASSPHRASE = "remember_passphrase";
    private static final String KEY_ACTIVE_VAULT = "active_vault_id";
    private static final String KEY_SORT_MODE = "library_sort_mode";

    public static final int SORT_NEWEST = 0;
    public static final int SORT_NAME = 1;
    public static final int SORT_LARGEST = 2;

    private final SharedPreferences prefs;

    public SettingsStore(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public int chunkSize() {
        int value = prefs.getInt(KEY_CHUNK_SIZE, ChunkSize.DEFAULT);
        return ChunkSize.isAllowed(value) ? value : ChunkSize.DEFAULT;
    }

    public void setChunkSize(int chunkSize) {
        ChunkSize.requireAllowed(chunkSize);
        prefs.edit().putInt(KEY_CHUNK_SIZE, chunkSize).apply();
    }

    public boolean defaultEncryption() {
        return prefs.getBoolean(KEY_DEFAULT_ENCRYPT, true);
    }

    public void setDefaultEncryption(boolean enabled) {
        prefs.edit().putBoolean(KEY_DEFAULT_ENCRYPT, enabled).apply();
    }

    public boolean rememberPassphrase() {
        return prefs.getBoolean(KEY_REMEMBER_PASSPHRASE, false);
    }

    public void setRememberPassphrase(boolean enabled) {
        prefs.edit().putBoolean(KEY_REMEMBER_PASSPHRASE, enabled).apply();
    }

    public long activeVaultId() {
        return prefs.getLong(KEY_ACTIVE_VAULT, -1L);
    }

    public void setActiveVaultId(long id) {
        prefs.edit().putLong(KEY_ACTIVE_VAULT, id).apply();
    }

    public int sortMode() {
        int value = prefs.getInt(KEY_SORT_MODE, SORT_NEWEST);
        return value >= SORT_NEWEST && value <= SORT_LARGEST ? value : SORT_NEWEST;
    }

    public void setSortMode(int mode) {
        prefs.edit().putInt(KEY_SORT_MODE, mode).apply();
    }
}
