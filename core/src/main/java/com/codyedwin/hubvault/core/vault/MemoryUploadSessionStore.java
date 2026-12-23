package com.codyedwin.hubvault.core.vault;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory {@link UploadSessionStore} for headless E2E runs and tests. */
public final class MemoryUploadSessionStore implements UploadSessionStore {
    private final Map<String, String> snapshots = new ConcurrentHashMap<>();

    @Override
    public void save(UploadSession session) {
        snapshots.put(session.fileId().toString(), session.toJson());
    }

    /** Reloads a session snapshot (fresh object, as after process death). */
    public UploadSession load(String fileId) {
        String json = snapshots.get(fileId);
        return json == null ? null : UploadSession.parse(json);
    }

    public void remove(String fileId) {
        snapshots.remove(fileId);
    }

    public boolean contains(String fileId) {
        return snapshots.containsKey(fileId);
    }

    public int size() {
        return snapshots.size();
    }

    public java.util.Set<String> fileIds() {
        return new java.util.HashSet<>(snapshots.keySet());
    }
}
