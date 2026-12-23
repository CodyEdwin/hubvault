package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

/** Options for a new upload. The passphrase reference is never logged or persisted. */
public final class UploadOptions {
    public static final String DEFAULT_MIME = "application/octet-stream";
    public static final int DEFAULT_BLOB_CONCURRENCY = 3;

    private final String name;
    private final String mime;
    private final int chunkSize;
    private final boolean encrypt;
    private final char[] passphrase;
    private final int blobConcurrency;
    private final com.codyedwin.hubvault.core.layout.FileId folderId;

    public UploadOptions(String name, String mime, int chunkSize, boolean encrypt,
                         char[] passphrase, int blobConcurrency) {
        this(name, mime, chunkSize, encrypt, passphrase, blobConcurrency, null);
    }

    /** Full options including the destination folder ({@code null} = root). */
    public UploadOptions(String name, String mime, int chunkSize, boolean encrypt,
                         char[] passphrase, int blobConcurrency,
                         com.codyedwin.hubvault.core.layout.FileId folderId) {
        try {
            VaultManifest.validateName(name);
            String safeMime = mime == null || mime.trim().isEmpty() ? DEFAULT_MIME : mime.trim();
            VaultManifest.validateMime(safeMime);
            this.mime = safeMime;
        } catch (com.codyedwin.hubvault.core.manifest.ManifestException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        ChunkSize.requireAllowed(chunkSize);
        if (encrypt && (passphrase == null || passphrase.length == 0)) {
            throw new IllegalArgumentException(
                    "A passphrase is required to encrypt this upload");
        }
        if (blobConcurrency < 2 || blobConcurrency > 4) {
            throw new IllegalArgumentException("Blob concurrency must be between 2 and 4");
        }
        this.name = name;
        this.chunkSize = chunkSize;
        this.encrypt = encrypt;
        this.passphrase = passphrase;
        this.blobConcurrency = blobConcurrency;
        this.folderId = folderId;
    }

    public UploadOptions(String name, String mime, int chunkSize, boolean encrypt,
                         char[] passphrase) {
        this(name, mime, chunkSize, encrypt, passphrase, DEFAULT_BLOB_CONCURRENCY);
    }

    public String name() {
        return name;
    }

    public String mime() {
        return mime;
    }

    public int chunkSize() {
        return chunkSize;
    }

    public boolean encrypt() {
        return encrypt;
    }

    /** Caller retains ownership and should wipe the array after the upload returns. */
    public char[] passphrase() {
        return passphrase;
    }

    public int blobConcurrency() {
        return blobConcurrency;
    }

    /** Destination folder id, or null for the root folder. */
    public com.codyedwin.hubvault.core.layout.FileId folderId() {
        return folderId;
    }
}
