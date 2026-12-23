package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.FileId;

/** Result of a verified streaming download. */
public final class DownloadResult {
    private final FileId fileId;
    private final String name;
    private final long bytes;
    private final String sha256;
    private final int chunkCount;

    public DownloadResult(FileId fileId, String name, long bytes, String sha256,
                          int chunkCount) {
        this.fileId = fileId;
        this.name = name;
        this.bytes = bytes;
        this.sha256 = sha256;
        this.chunkCount = chunkCount;
    }

    public FileId fileId() {
        return fileId;
    }

    public String name() {
        return name;
    }

    public long bytes() {
        return bytes;
    }

    public String sha256() {
        return sha256;
    }

    public int chunkCount() {
        return chunkCount;
    }
}
