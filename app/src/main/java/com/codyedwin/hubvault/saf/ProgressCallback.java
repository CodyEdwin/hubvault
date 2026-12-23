package com.codyedwin.hubvault.saf;

/** Progress text callback for folder import/export/scanning work on background threads. */
public interface ProgressCallback {
    void onProgress(String message);

    ProgressCallback NONE = message -> {};
}
