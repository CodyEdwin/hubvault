package com.codyedwin.hubvault.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.vault.UploadSession;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.VaultItem;

import java.util.ArrayList;
import java.util.List;

/**
 * SQLite persistence: saved vaults, cached library items (offline cache) and
 * durable transfer records with per-chunk progress. Plain SQLiteOpenHelper,
 * no Room or annotation processors. Every public method is synchronized so
 * the UI, repository executor and transfer worker can share one instance.
 */
public final class VaultDatabase extends SQLiteOpenHelper {
    private static final String DB_NAME = "hubvault.db";
    private static final int DB_VERSION = 2;

    public static final class CachedItem {
        public final FileId fileId;
        public final String manifestJson;
        public final String manifestBlobSha;
        public final long cachedAt;

        CachedItem(FileId fileId, String manifestJson, String manifestBlobSha, long cachedAt) {
            this.fileId = fileId;
            this.manifestJson = manifestJson;
            this.manifestBlobSha = manifestBlobSha;
            this.cachedAt = cachedAt;
        }
    }

    public VaultDatabase(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE vaults ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "label TEXT NOT NULL,"
                + "owner TEXT NOT NULL,"
                + "repo TEXT NOT NULL,"
                + "branch TEXT NOT NULL,"
                + "prefix TEXT NOT NULL,"
                + "created_at INTEGER NOT NULL,"
                + "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE items ("
                + "vault_id INTEGER NOT NULL,"
                + "file_id TEXT NOT NULL,"
                + "manifest_json TEXT NOT NULL,"
                + "manifest_blob_sha TEXT NOT NULL,"
                + "cached_at INTEGER NOT NULL,"
                + "PRIMARY KEY (vault_id, file_id))");
        db.execSQL("CREATE TABLE transfers ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "direction TEXT NOT NULL,"
                + "vault_id INTEGER NOT NULL,"
                + "file_id TEXT NOT NULL DEFAULT '',"
                + "name TEXT NOT NULL,"
                + "mime TEXT NOT NULL,"
                + "size INTEGER NOT NULL,"
                + "chunk_size INTEGER NOT NULL,"
                + "chunk_count INTEGER NOT NULL,"
                + "manifest_json TEXT,"
                + "session_json TEXT,"
                + "progress_bytes INTEGER NOT NULL DEFAULT 0,"
                + "total_bytes INTEGER NOT NULL DEFAULT 0,"
                + "status TEXT NOT NULL,"
                + "error TEXT,"
                + "encrypted INTEGER NOT NULL DEFAULT 0,"
                + "source_uri TEXT,"
                + "dest_uri TEXT,"
                + "folder_id TEXT,"
                + "folder_path TEXT,"
                + "created_at INTEGER NOT NULL,"
                + "updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE folders ("
                + "vault_id INTEGER NOT NULL,"
                + "folder_id TEXT NOT NULL,"
                + "name TEXT NOT NULL,"
                + "parent_id TEXT,"
                + "created_at TEXT NOT NULL,"
                + "cached_at INTEGER NOT NULL,"
                + "PRIMARY KEY (vault_id, folder_id))");
        db.execSQL("CREATE INDEX idx_transfers_status ON transfers(status, id)");
        db.execSQL("CREATE INDEX idx_items_vault ON items(vault_id)");
        db.execSQL("CREATE INDEX idx_folders_vault ON folders(vault_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 1) {
            onCreate(db);
            return;
        }
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS folders ("
                    + "vault_id INTEGER NOT NULL,"
                    + "folder_id TEXT NOT NULL,"
                    + "name TEXT NOT NULL,"
                    + "parent_id TEXT,"
                    + "created_at TEXT NOT NULL,"
                    + "cached_at INTEGER NOT NULL,"
                    + "PRIMARY KEY (vault_id, folder_id))");
            addColumnIfMissing(db, "transfers", "folder_id", "TEXT");
            addColumnIfMissing(db, "transfers", "folder_path", "TEXT");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_folders_vault ON folders(vault_id)");
        }
    }

    private static void addColumnIfMissing(SQLiteDatabase db, String table, String column,
                                           String type) {
        boolean exists = false;
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIdx = c.getColumnIndex("name");
            while (c.moveToNext()) {
                if (nameIdx >= 0 && column.equals(c.getString(nameIdx))) {
                    exists = true;
                    break;
                }
            }
        }
        if (!exists) {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        }
    }

    // ------------------------------------------------------------------ vaults

    public synchronized long insertVault(SavedVault vault) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("label", vault.label);
        v.put("owner", vault.owner);
        v.put("repo", vault.repo);
        v.put("branch", vault.branch);
        v.put("prefix", vault.prefix);
        v.put("created_at", vault.createdAt);
        v.put("updated_at", vault.updatedAt);
        return db.insertOrThrow("vaults", null, v);
    }

    public synchronized void updateVault(SavedVault vault) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("label", vault.label);
        v.put("owner", vault.owner);
        v.put("repo", vault.repo);
        v.put("branch", vault.branch);
        v.put("prefix", vault.prefix);
        v.put("updated_at", vault.updatedAt);
        db.update("vaults", v, "id=?", new String[] {String.valueOf(vault.id)});
    }

    public synchronized void deleteVault(long vaultId) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            String[] args = {String.valueOf(vaultId)};
            db.delete("items", "vault_id=?", args);
            db.delete("folders", "vault_id=?", args);
            db.delete("transfers", "vault_id=?", args);
            db.delete("vaults", "id=?", args);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<SavedVault> listVaults() {
        List<SavedVault> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("vaults", null, null, null, null, null,
                "id ASC")) {
            while (c.moveToNext()) {
                out.add(readVault(c));
            }
        }
        return out;
    }

    public synchronized SavedVault getVault(long vaultId) {
        try (Cursor c = getReadableDatabase().query("vaults", null, "id=?",
                new String[] {String.valueOf(vaultId)}, null, null, null)) {
            return c.moveToFirst() ? readVault(c) : null;
        }
    }

    private static SavedVault readVault(Cursor c) {
        return new SavedVault(
                c.getLong(c.getColumnIndexOrThrow("id")),
                c.getString(c.getColumnIndexOrThrow("label")),
                c.getString(c.getColumnIndexOrThrow("owner")),
                c.getString(c.getColumnIndexOrThrow("repo")),
                c.getString(c.getColumnIndexOrThrow("branch")),
                c.getString(c.getColumnIndexOrThrow("prefix")),
                c.getLong(c.getColumnIndexOrThrow("created_at")),
                c.getLong(c.getColumnIndexOrThrow("updated_at")));
    }

    // ------------------------------------------------------------------- items

    /** Replaces the offline cache for a vault with a freshly fetched library. */
    public synchronized void replaceItems(long vaultId, List<VaultItem> items, long now) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("items", "vault_id=?", new String[] {String.valueOf(vaultId)});
            for (VaultItem item : items) {
                ContentValues v = itemValues(vaultId, item, now);
                db.insertWithOnConflict("items", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized void upsertItem(long vaultId, VaultItem item, long now) {
        getWritableDatabase().insertWithOnConflict("items", null,
                itemValues(vaultId, item, now), SQLiteDatabase.CONFLICT_REPLACE);
    }

    private static ContentValues itemValues(long vaultId, VaultItem item, long now) {
        ContentValues v = new ContentValues();
        v.put("vault_id", vaultId);
        v.put("file_id", item.fileId().toString());
        v.put("manifest_json", ManifestCodec.encode(item.manifest()));
        v.put("manifest_blob_sha", item.manifestBlobSha());
        v.put("cached_at", now);
        return v;
    }

    public synchronized void deleteItem(long vaultId, String fileId) {
        getWritableDatabase().delete("items", "vault_id=? AND file_id=?",
                new String[] {String.valueOf(vaultId), fileId});
    }

    public synchronized void clearItems(long vaultId) {
        getWritableDatabase().delete("items", "vault_id=?",
                new String[] {String.valueOf(vaultId)});
    }

    public synchronized List<CachedItem> listItems(long vaultId) {
        List<CachedItem> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("items", null, "vault_id=?",
                new String[] {String.valueOf(vaultId)}, null, null, "cached_at DESC")) {
            while (c.moveToNext()) {
                out.add(new CachedItem(
                        FileId.parse(c.getString(c.getColumnIndexOrThrow("file_id"))),
                        c.getString(c.getColumnIndexOrThrow("manifest_json")),
                        c.getString(c.getColumnIndexOrThrow("manifest_blob_sha")),
                        c.getLong(c.getColumnIndexOrThrow("cached_at"))));
            }
        }
        return out;
    }

    public synchronized int countItems(long vaultId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM items WHERE vault_id=?",
                new String[] {String.valueOf(vaultId)})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    // ----------------------------------------------------------------- folders

    /** Replaces the cached folder markers for a vault. */
    public synchronized void replaceFolders(long vaultId, List<VaultFolder> folders, long now) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("folders", "vault_id=?", new String[] {String.valueOf(vaultId)});
            for (VaultFolder folder : folders) {
                ContentValues v = new ContentValues();
                v.put("vault_id", vaultId);
                v.put("folder_id", folder.id().toString());
                v.put("name", folder.name());
                v.put("parent_id", folder.parentId() == null ? null : folder.parentId().toString());
                v.put("created_at", folder.createdAt());
                v.put("cached_at", now);
                db.insertWithOnConflict("folders", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized List<VaultFolder> listFolders(long vaultId) {
        List<VaultFolder> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("folders", null, "vault_id=?",
                new String[] {String.valueOf(vaultId)}, null, null, "name COLLATE NOCASE ASC")) {
            while (c.moveToNext()) {
                try {
                    FileId id = FileId.parse(c.getString(
                            c.getColumnIndexOrThrow("folder_id")));
                    String parentText = nullable(c, "parent_id");
                    FileId parent = parentText == null ? null : FileId.parse(parentText);
                    out.add(new VaultFolder(VaultFolder.FORMAT, id,
                            c.getString(c.getColumnIndexOrThrow("name")), parent,
                            c.getString(c.getColumnIndexOrThrow("created_at"))));
                } catch (RuntimeException ignored) {
                    // Skip corrupt cache rows; a refresh replaces the cache.
                }
            }
        }
        return out;
    }

    // --------------------------------------------------------------- transfers

    public synchronized long insertTransfer(TransferRecord r) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = transferValues(r);
        long id = db.insertOrThrow("transfers", null, v);
        r.id = id;
        return id;
    }

    public synchronized void updateTransfer(TransferRecord r) {
        ContentValues v = transferValues(r);
        getWritableDatabase().update("transfers", v, "id=?",
                new String[] {String.valueOf(r.id)});
    }

    private static ContentValues transferValues(TransferRecord r) {
        ContentValues v = new ContentValues();
        v.put("direction", r.direction.name());
        v.put("vault_id", r.vaultId);
        v.put("file_id", r.fileId == null ? "" : r.fileId);
        v.put("name", r.name);
        v.put("mime", r.mime);
        v.put("size", r.size);
        v.put("chunk_size", r.chunkSize);
        v.put("chunk_count", r.chunkCount);
        v.put("manifest_json", r.manifestJson);
        v.put("session_json", r.sessionJson);
        v.put("progress_bytes", r.progressBytes);
        v.put("total_bytes", r.totalBytes);
        v.put("status", r.status.name());
        v.put("error", r.error);
        v.put("encrypted", r.encrypted ? 1 : 0);
        v.put("source_uri", r.sourceUri);
        v.put("dest_uri", r.destUri);
        v.put("folder_id", r.folderId);
        v.put("folder_path", r.folderPath);
        v.put("created_at", r.createdAt);
        v.put("updated_at", r.updatedAt);
        return v;
    }

    /**
     * Durable per-chunk upload state update written by the core session store.
     * Runs inside the transfer worker thread; peer UI reads see it atomically.
     */
    public synchronized void updateUploadSession(long id, String fileId, String folderId,
                                                 String manifestJson, String sessionJson,
                                                 long progressBytes, long totalBytes,
                                                 String status, String error, long now) {
        ContentValues v = new ContentValues();
        v.put("file_id", fileId == null ? "" : fileId);
        v.put("folder_id", folderId);
        v.put("manifest_json", manifestJson);
        v.put("session_json", sessionJson);
        v.put("progress_bytes", progressBytes);
        v.put("total_bytes", totalBytes);
        v.put("status", status);
        v.put("error", error);
        v.put("updated_at", now);
        getWritableDatabase().update("transfers", v, "id=?", new String[] {String.valueOf(id)});
    }

    public synchronized void updateProgress(long id, long progressBytes, long totalBytes,
                                            long now) {
        ContentValues v = new ContentValues();
        v.put("progress_bytes", Math.max(0, progressBytes));
        v.put("total_bytes", Math.max(0, totalBytes));
        v.put("updated_at", now);
        getWritableDatabase().update("transfers", v, "id=?", new String[] {String.valueOf(id)});
    }

    /** Updates only lifecycle fields so per-chunk session state written earlier is preserved. */
    public synchronized void updateTransferStatus(long id, String status, String error, long now) {
        ContentValues v = new ContentValues();
        v.put("status", status);
        v.put("error", error);
        v.put("updated_at", now);
        getWritableDatabase().update("transfers", v, "id=?", new String[] {String.valueOf(id)});
    }

    public synchronized TransferRecord getTransfer(long id) {
        try (Cursor c = getReadableDatabase().query("transfers", null, "id=?",
                new String[] {String.valueOf(id)}, null, null, null)) {
            return c.moveToFirst() ? readTransfer(c) : null;
        }
    }

    public synchronized List<TransferRecord> listTransfers() {
        List<TransferRecord> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("transfers", null, null, null, null, null,
                "id DESC")) {
            while (c.moveToNext()) {
                out.add(readTransfer(c));
            }
        }
        return out;
    }

    public synchronized TransferRecord nextQueuedTransfer() {
        try (Cursor c = getReadableDatabase().query("transfers", null, "status=?",
                new String[] {TransferRecord.Status.QUEUED.name()}, null, null, "id ASC",
                "1")) {
            return c.moveToFirst() ? readTransfer(c) : null;
        }
    }

    public synchronized boolean hasQueuedTransfers() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM transfers WHERE status=?",
                new String[] {TransferRecord.Status.QUEUED.name()})) {
            return c.moveToFirst() && c.getInt(0) > 0;
        }
    }

    public synchronized int countActiveTransfers() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM transfers WHERE status IN (?, ?)",
                new String[] {TransferRecord.Status.QUEUED.name(),
                        TransferRecord.Status.RUNNING.name()})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    public synchronized void deleteTransfer(long id) {
        getWritableDatabase().delete("transfers", "id=?",
                new String[] {String.valueOf(id)});
    }

    public synchronized void clearCompleted() {
        getWritableDatabase().delete("transfers", "status=?",
                new String[] {TransferRecord.Status.COMPLETED.name()});
    }

    /** Process-death recovery: in-flight/queued rows become retryable INTERRUPTED records. */
    public synchronized int markInFlightInterrupted(String error, long now) {
        ContentValues v = new ContentValues();
        v.put("status", TransferRecord.Status.INTERRUPTED.name());
        v.put("error", error);
        v.put("updated_at", now);
        return getWritableDatabase().update("transfers", v, "status IN (?, ?)",
                new String[] {TransferRecord.Status.RUNNING.name(),
                        TransferRecord.Status.QUEUED.name()});
    }

    private static TransferRecord readTransfer(Cursor c) {
        TransferRecord r = new TransferRecord();
        r.id = c.getLong(c.getColumnIndexOrThrow("id"));
        r.direction = TransferRecord.Direction.fromDb(
                c.getString(c.getColumnIndexOrThrow("direction")));
        r.vaultId = c.getLong(c.getColumnIndexOrThrow("vault_id"));
        r.fileId = c.getString(c.getColumnIndexOrThrow("file_id"));
        r.name = c.getString(c.getColumnIndexOrThrow("name"));
        r.mime = c.getString(c.getColumnIndexOrThrow("mime"));
        r.size = c.getLong(c.getColumnIndexOrThrow("size"));
        r.chunkSize = c.getInt(c.getColumnIndexOrThrow("chunk_size"));
        r.chunkCount = c.getInt(c.getColumnIndexOrThrow("chunk_count"));
        r.manifestJson = nullable(c, "manifest_json");
        r.sessionJson = nullable(c, "session_json");
        r.progressBytes = c.getLong(c.getColumnIndexOrThrow("progress_bytes"));
        r.totalBytes = c.getLong(c.getColumnIndexOrThrow("total_bytes"));
        r.status = TransferRecord.Status.fromDb(
                c.getString(c.getColumnIndexOrThrow("status")));
        r.error = nullable(c, "error");
        r.encrypted = c.getInt(c.getColumnIndexOrThrow("encrypted")) != 0;
        r.sourceUri = nullable(c, "source_uri");
        r.destUri = nullable(c, "dest_uri");
        r.folderId = nullable(c, "folder_id");
        r.folderPath = nullable(c, "folder_path");
        r.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        r.updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"));
        return r;
    }

    private static String nullable(Cursor c, String column) {
        int index = c.getColumnIndexOrThrow(column);
        return c.isNull(index) ? null : c.getString(index);
    }

    /** Convenience used by the coordinator to keep session JSON parsing in one place. */
    public static UploadSession parseSession(String sessionJson) {
        return UploadSession.parse(sessionJson);
    }
}
