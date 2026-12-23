package com.codyedwin.hubvault.security;

/** Typed access to Keystore-encrypted vault tokens and the optional remembered passphrase. */
public final class TokenStore {
    private static final String TOKEN_PREFIX = "vault_token_";
    private static final String REMEMBERED_PASSPHRASE = "remembered_passphrase";

    private final KeystoreSecretStore secrets;

    public TokenStore(KeystoreSecretStore secrets) {
        this.secrets = secrets;
    }

    /** Saves a vault PAT; returns false if Keystore encryption failed. */
    public boolean saveToken(long vaultId, String token) {
        if (token == null || token.trim().isEmpty()) {
            clearToken(vaultId);
            return true;
        }
        return secrets.put(TOKEN_PREFIX + vaultId, token.trim());
    }

    public String getToken(long vaultId) {
        return secrets.get(TOKEN_PREFIX + vaultId);
    }

    public boolean hasToken(long vaultId) {
        return secrets.has(TOKEN_PREFIX + vaultId);
    }

    public void clearToken(long vaultId) {
        secrets.remove(TOKEN_PREFIX + vaultId);
    }

    public boolean saveRememberedPassphrase(String passphrase) {
        if (passphrase == null || passphrase.isEmpty()) {
            clearRememberedPassphrase();
            return true;
        }
        return secrets.put(REMEMBERED_PASSPHRASE, passphrase);
    }

    public String getRememberedPassphrase() {
        return secrets.get(REMEMBERED_PASSPHRASE);
    }

    public boolean hasRememberedPassphrase() {
        return secrets.has(REMEMBERED_PASSPHRASE);
    }

    public void clearRememberedPassphrase() {
        secrets.remove(REMEMBERED_PASSPHRASE);
    }
}
