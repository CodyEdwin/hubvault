package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.FileId;

/** Result of re-downloading and verifying a file without writing it to disk. */
public final class VerificationReport {
    private final FileId fileId;
    private final String name;
    private final int chunkCount;
    private final long bytesVerified;
    private final String sha256;
    private final boolean encrypted;

    public VerificationReport(FileId fileId, String name, int chunkCount, long bytesVerified,
                              String sha256, boolean encrypted) {
        this.fileId = fileId;
        this.name = name;
        this.chunkCount = chunkCount;
        this.bytesVerified = bytesVerified;
        this.sha256 = sha256;
        this.encrypted = encrypted;
    }

    public FileId fileId() {
        return fileId;
    }

    public String name() {
        return name;
    }

    public int chunkCount() {
        return chunkCount;
    }

    public long bytesVerified() {
        return bytesVerified;
    }

    public String sha256() {
        return sha256;
    }

    public boolean encrypted() {
        return encrypted;
    }
}
