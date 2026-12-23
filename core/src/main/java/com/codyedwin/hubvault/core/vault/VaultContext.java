package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.RepoLayout;
import com.codyedwin.hubvault.core.layout.VaultRef;

/** Vault coordinates plus the transient access token. Never log or persist this object. */
public final class VaultContext {
    private final VaultRef ref;
    private final String accessToken;

    public VaultContext(VaultRef ref, String accessToken) {
        if (ref == null) {
            throw new IllegalArgumentException("Vault coordinates are required");
        }
        if (accessToken == null || accessToken.trim().isEmpty()) {
            throw new IllegalArgumentException("Access token is required");
        }
        this.ref = ref;
        this.accessToken = accessToken.trim();
    }

    public VaultRef ref() {
        return ref;
    }

    public RepoLayout layout() {
        return ref.layout();
    }

    public String owner() {
        return ref.owner();
    }

    public String repo() {
        return ref.repo();
    }

    public String branch() {
        return ref.branch();
    }

    /** Package-private token access so it is not exposed through the public API. */
    String token() {
        return accessToken;
    }

    @Override
    public String toString() {
        return "VaultContext{" + ref + "}";
    }
}
