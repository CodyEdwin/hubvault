package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

/** Library entry derived from a validated manifest found in the repository. */
public final class VaultItem {
    private final VaultRef ref;
    private final VaultManifest manifest;
    private final String manifestBlobSha;

    private VaultItem(VaultRef ref, VaultManifest manifest, String manifestBlobSha) {
        this.ref = ref;
        this.manifest = manifest;
        this.manifestBlobSha = manifestBlobSha;
    }

    public static VaultItem fromManifest(VaultRef ref, VaultManifest manifest,
                                         String manifestBlobSha) {
        if (ref == null || manifest == null || manifestBlobSha == null) {
            throw new IllegalArgumentException("Vault item requires ref, manifest and blob SHA");
        }
        return new VaultItem(ref, manifest, manifestBlobSha);
    }

    public VaultRef vault() {
        return ref;
    }

    public VaultManifest manifest() {
        return manifest;
    }

    public String manifestBlobSha() {
        return manifestBlobSha;
    }

    public com.codyedwin.hubvault.core.layout.FileId fileId() {
        return manifest.id();
    }

    public String name() {
        return manifest.name();
    }

    public String mime() {
        return manifest.mime();
    }

    public long size() {
        return manifest.size();
    }

    /** Stored size in the repository (plaintext + GCM tags when encrypted). */
    public long storedSize() {
        return manifest.size() + (manifest.isEncrypted()
                ? (long) manifest.chunkCount() * 16 : 0);
    }

    public String sha256() {
        return manifest.sha256();
    }

    public int chunkSize() {
        return manifest.chunkSize();
    }

    public int chunkCount() {
        return manifest.chunkCount();
    }

    public String createdAt() {
        return manifest.createdAt();
    }

    public boolean encrypted() {
        return manifest.isEncrypted();
    }

    /** Folder id, or null when in the root folder. */
    public FileId folderId() {
        return manifest.folderId();
    }

    public String manifestPath() {
        return ref.layout().manifestPath(manifest.id());
    }

    public String chunkPath(int index) {
        return ref.layout().chunkPath(manifest.id(), index);
    }

    public String fileDir() {
        return ref.layout().fileDir(manifest.id());
    }

    @Override
    public String toString() {
        return "VaultItem{" + manifest + " path=" + manifestPath() + "}";
    }
}
