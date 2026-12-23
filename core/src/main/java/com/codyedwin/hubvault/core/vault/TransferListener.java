package com.codyedwin.hubvault.core.vault;

/** Progress and stage callbacks for uploads, downloads, verification and deletion. */
public interface TransferListener {
    enum Stage { PREPARING, UPLOADING, PUBLISHING, DOWNLOADING, VERIFYING, DELETING, COMPLETED }

    default void onStage(Stage stage) {}

    /** Bytes processed so far out of the known total (plaintext bytes). */
    default void onProgress(long bytesDone, long totalBytes) {}

    /** One chunk finished (uploaded/reused, or downloaded/verified); zero-based index. */
    default void onChunk(int index, int chunkCount) {}

    /** A chunk was reused from a previous upload attempt during resume. */
    default void onChunkReused(int index, int chunkCount) {}

    TransferListener NONE = new TransferListener() {};
}
