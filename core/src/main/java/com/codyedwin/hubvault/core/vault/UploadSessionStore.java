package com.codyedwin.hubvault.core.vault;

/**
 * Durable sink for resumable upload state. The app implements this over
 * SQLite inside its transfer transaction; core calls it after session creation
 * and after every chunk/manifest/publish transition.
 */
public interface UploadSessionStore {
    /** Persists the session snapshot; must be durable when this method returns. */
    void save(UploadSession session);
}
