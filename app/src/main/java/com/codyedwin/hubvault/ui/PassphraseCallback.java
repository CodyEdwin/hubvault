package com.codyedwin.hubvault.ui;

/** Callback from the passphrase prompt dialog. */
public interface PassphraseCallback {
    /**
     * @param passphrase entered characters (never null when invoked)
     * @param remember   whether the user asked to remember it in the Keystore
     */
    void onPassphrase(char[] passphrase, boolean remember);
}
