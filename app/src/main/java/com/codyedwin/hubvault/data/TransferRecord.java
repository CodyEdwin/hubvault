package com.codyedwin.hubvault.data;

/** One durable transfer queue/history row. */
public final class TransferRecord {
    public enum Direction {
        UPLOAD, DOWNLOAD;

        public static Direction fromDb(String value) {
            return "DOWNLOAD".equals(value) ? DOWNLOAD : UPLOAD;
        }
    }

    public enum Status {
        QUEUED, RUNNING, PAUSED, FAILED, COMPLETED, INTERRUPTED;

        public static Status fromDb(String value) {
            try {
                return Status.valueOf(value);
            } catch (RuntimeException e) {
                return FAILED;
            }
        }

        public boolean isInFlightOrQueued() {
            return this == QUEUED || this == RUNNING;
        }
    }

    public long id;
    public Direction direction = Direction.UPLOAD;
    public long vaultId;
    public String fileId = "";
    public String name = "";
    public String mime = "application/octet-stream";
    public long size;
    public int chunkSize;
    public int chunkCount;
    public String manifestJson;
    public String sessionJson;
    public long progressBytes;
    public long totalBytes;
    public Status status = Status.QUEUED;
    public String error;
    public boolean encrypted;
    public String sourceUri;
    public String destUri;
    public String folderId;
    public String folderPath;
    public long createdAt;
    public long updatedAt;

    public int percent() {
        if (totalBytes <= 0) {
            return status == Status.COMPLETED ? 100 : 0;
        }
        long pct = progressBytes * 100L / totalBytes;
        return (int) Math.max(0, Math.min(100, pct));
    }
}
