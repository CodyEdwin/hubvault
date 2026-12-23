package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.manifest.VaultManifest;

/** Result of a finished upload (new or resumed). */
public final class UploadResult {
    private final VaultItem item;
    private final String commitSha;
    private final int uploadedChunks;
    private final int reusedChunks;

    public UploadResult(VaultItem item, String commitSha, int uploadedChunks, int reusedChunks) {
        this.item = item;
        this.commitSha = commitSha;
        this.uploadedChunks = uploadedChunks;
        this.reusedChunks = reusedChunks;
    }

    public VaultItem item() {
        return item;
    }

    public VaultManifest manifest() {
        return item.manifest();
    }

    public String commitSha() {
        return commitSha;
    }

    public int uploadedChunks() {
        return uploadedChunks;
    }

    public int reusedChunks() {
        return reusedChunks;
    }
}
