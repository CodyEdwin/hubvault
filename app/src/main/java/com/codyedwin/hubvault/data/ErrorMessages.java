package com.codyedwin.hubvault.data;

import com.codyedwin.hubvault.core.crypto.CryptoException;
import com.codyedwin.hubvault.core.github.GitHubException;
import com.codyedwin.hubvault.core.layout.LayoutException;
import com.codyedwin.hubvault.core.manifest.ManifestException;
import com.codyedwin.hubvault.core.vault.ItemNotFoundException;
import com.codyedwin.hubvault.core.vault.IntegrityException;
import com.codyedwin.hubvault.core.vault.TransferCancelledException;
import com.codyedwin.hubvault.core.vault.VaultException;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Converts typed core failures into short, actionable messages for the UI.
 * Never includes tokens, passphrases or stack traces.
 */
public final class ErrorMessages {
    private ErrorMessages() {}

    public static String describe(Throwable t) {
        if (t == null) {
            return "Something went wrong. Please try again.";
        }
        if (t instanceof GitHubException.Auth) {
            return "GitHub rejected the access token (401). It may be invalid or expired - "
                    + "edit this vault and paste a new token.";
        }
        if (t instanceof GitHubException.RateLimit) {
            GitHubException.RateLimit rl = (GitHubException.RateLimit) t;
            if (rl.rateLimitResetEpochSeconds() != null) {
                String time = new SimpleDateFormat("HH:mm", Locale.getDefault())
                        .format(new Date(rl.rateLimitResetEpochSeconds() * 1000L));
                return "GitHub rate limit reached. Try again after " + time + ".";
            }
            if (rl.retryAfterMillis() != null) {
                return "GitHub asked to slow down. Try again in about "
                        + Math.max(1, (rl.retryAfterMillis() + 999) / 1000) + " seconds.";
            }
            return "GitHub rate limit reached. Wait a minute and try again.";
        }
        if (t instanceof GitHubException.Forbidden) {
            return t.getMessage();
        }
        if (t instanceof GitHubException.NotFound) {
            return t.getMessage();
        }
        if (t instanceof GitHubException.Conflict) {
            return "Another update changed the repository at the same time. "
                    + "The change was not applied - please try again.";
        }
        if (t instanceof GitHubException.Server) {
            return "GitHub is having trouble right now (server error). Try again shortly.";
        }
        if (t instanceof GitHubException.Network) {
            return "Network error: couldn't reach GitHub. Check your connection and try again.";
        }
        if (t instanceof GitHubException.InvalidResponse) {
            return "GitHub returned an unexpected response: " + t.getMessage();
        }
        if (t instanceof GitHubException.Cancelled || t instanceof TransferCancelledException) {
            return "Transfer cancelled.";
        }
        if (t instanceof GitHubException.Api) {
            return t.getMessage();
        }
        if (t instanceof VaultException) {
            VaultException v = (VaultException) t;
            switch (v.code()) {
                case ENCRYPTION:
                    return v.getMessage();
                case INTEGRITY:
                    return "Integrity check failed: " + v.getMessage();
                case NOT_FOUND:
                    return v.getMessage();
                case INVALID_INPUT:
                    return v.getMessage();
                case IO:
                    return "File error: " + v.getMessage();
                case STORAGE:
                    return v.getMessage();
                default:
                    return v.getMessage();
            }
        }
        if (t instanceof ItemNotFoundException || t instanceof IntegrityException) {
            return t.getMessage();
        }
        if (t instanceof CryptoException) {
            return "Encryption error: " + t.getMessage();
        }
        if (t instanceof ManifestException) {
            return "Invalid manifest: " + t.getMessage();
        }
        if (t instanceof LayoutException) {
            return t.getMessage();
        }
        if (t instanceof IllegalArgumentException) {
            String msg = t.getMessage();
            return msg == null || msg.isEmpty() ? "Invalid input." : msg;
        }
        if (t instanceof IOException) {
            String msg = t.getMessage();
            return "File storage error" + (msg == null || msg.isEmpty() ? "." : ": " + msg);
        }
        if (t instanceof SecurityException) {
            return "Permission denied: " + t.getMessage();
        }
        String msg = t.getMessage();
        return msg == null || msg.isEmpty() ? "Something went wrong. Please try again."
                : msg;
    }
}
