package com.codyedwin.hubvault.transfer;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.codyedwin.hubvault.core.chunk.ChunkSink;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.chunk.ChunkSource;
import com.codyedwin.hubvault.core.github.GitHubRestClient;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.CancellationToken;
import com.codyedwin.hubvault.core.vault.DownloadResult;
import com.codyedwin.hubvault.core.vault.TransferCancelledException;
import com.codyedwin.hubvault.core.vault.TransferListener;
import com.codyedwin.hubvault.core.vault.UploadOptions;
import com.codyedwin.hubvault.core.vault.UploadResult;
import com.codyedwin.hubvault.core.vault.UploadSession;
import com.codyedwin.hubvault.core.vault.UploadSessionStore;
import com.codyedwin.hubvault.core.vault.VaultContext;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.core.vault.VaultService;
import com.codyedwin.hubvault.data.ErrorMessages;
import com.codyedwin.hubvault.data.SavedVault;
import com.codyedwin.hubvault.data.TransferRecord;
import com.codyedwin.hubvault.data.VaultDatabase;
import com.codyedwin.hubvault.data.VaultRepository;
import com.codyedwin.hubvault.saf.SafStreams;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Application-scoped transfer engine. Owns the durable SQLite queue, runs one
 * transfer at a time on a worker thread, supports pause/resume/cancel/retry,
 * keeps per-transfer passphrases only in memory (never persisted), and drives
 * the foreground {@link TransferService}.
 */
public final class TransferCoordinator {
    public interface Listener {
        void onTransfersChanged();
    }

    /** Active progress snapshot for the foreground notification. */
    public static final class ActiveProgress {
        public final long transferId;
        public final TransferRecord.Direction direction;
        public final String name;
        public final long progressBytes;
        public final long totalBytes;
        public final int chunkIndex;
        public final int chunkCount;
        public final String stage;

        ActiveProgress(long transferId, TransferRecord.Direction direction, String name,
                       long progressBytes, long totalBytes, int chunkIndex, int chunkCount,
                       String stage) {
            this.transferId = transferId;
            this.direction = direction;
            this.name = name;
            this.progressBytes = progressBytes;
            this.totalBytes = totalBytes;
            this.chunkIndex = chunkIndex;
            this.chunkCount = chunkCount;
            this.stage = stage;
        }

        public int percent() {
            if (totalBytes <= 0) {
                return stage != null && stage.contains("omplet") ? 100 : 0;
            }
            long pct = progressBytes * 100L / totalBytes;
            return (int) Math.max(0, Math.min(100, pct));
        }
    }

    /** Thrown when resuming an encrypted transfer without a passphrase available. */
    public static final class PassphraseRequiredException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public PassphraseRequiredException() {
            super("This encrypted transfer needs its passphrase to resume.");
        }
    }

    private enum Interrupt { PAUSE, CANCEL }

    private final Context app;
    private final VaultDatabase db;
    private final VaultRepository repo;
    private final ExecutorService worker;
    private final Handler mainHandler;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Long, char[]> passphrases = new ConcurrentHashMap<>();
    private final Map<Long, AtomicBoolean> activeFlags = new ConcurrentHashMap<>();
    private final Map<Long, Interrupt> interrupts = new ConcurrentHashMap<>();
    private volatile boolean processing;
    private volatile ActiveProgress current;

    public TransferCoordinator(Context context, VaultDatabase db, VaultRepository repo) {
        this.app = context.getApplicationContext();
        this.db = db;
        this.repo = repo;
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "hubvault-transfer");
            t.setDaemon(true);
            return t;
        });
    }

    // ---------------------------------------------------------------- listeners

    public void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        Runnable dispatch = () -> {
            for (Listener l : listeners) {
                try {
                    l.onTransfersChanged();
                } catch (RuntimeException ignored) {
                    // A UI listener must never break transfer processing.
                }
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run();
        } else {
            mainHandler.post(dispatch);
        }
    }

    /** Called once when the application process starts. */
    public void recoverInterrupted() {
        db.markInFlightInterrupted(
                "Interrupted when the app was closed. Tap Retry to resume.", System.currentTimeMillis());
    }

    // ------------------------------------------------------------------ enqueue

    public long enqueueUpload(SavedVault vault, Uri sourceUri, String name, String mime,
                              long size, int chunkSize, boolean encrypt, char[] passphrase)
            {
        return enqueueUpload(vault, sourceUri, name, mime, size, chunkSize, encrypt, passphrase,
                null, null);
    }

    public long enqueueUpload(SavedVault vault, Uri sourceUri, String name, String mime,
                              long size, int chunkSize, boolean encrypt, char[] passphrase,
                              com.codyedwin.hubvault.core.layout.FileId folderId,
                              String folderPath) {
        UploadOptions options = new UploadOptions(name, mime, chunkSize, encrypt, passphrase,
                UploadOptions.DEFAULT_BLOB_CONCURRENCY, folderId);
        if (size < 0) {
            throw new IllegalArgumentException("Could not determine the size of " + name);
        }
        int chunkCount = ChunkSize.chunkCount(size, chunkSize);
        long now = System.currentTimeMillis();
        TransferRecord r = new TransferRecord();
        r.direction = TransferRecord.Direction.UPLOAD;
        r.vaultId = vault.id;
        r.fileId = "";
        r.name = options.name();
        r.mime = options.mime();
        r.size = size;
        r.chunkSize = chunkSize;
        r.chunkCount = chunkCount;
        r.progressBytes = 0;
        r.totalBytes = size;
        r.status = TransferRecord.Status.QUEUED;
        r.encrypted = encrypt;
        r.sourceUri = sourceUri.toString();
        r.folderId = folderId == null ? null : folderId.toString();
        r.folderPath = folderPath;
        r.createdAt = now;
        r.updatedAt = now;
        long id = db.insertTransfer(r);
        if (encrypt) {
            passphrases.put(id, passphrase.clone());
        }
        notifyListeners();
        TransferService.start(app);
        return id;
    }

    public long enqueueDownload(SavedVault vault, VaultItem item, Uri destUri, char[] passphrase) {
        return enqueueDownload(vault, item, destUri, passphrase, null);
    }

    public long enqueueDownload(SavedVault vault, VaultItem item, Uri destUri, char[] passphrase,
                                String folderPath) {
        if (item.encrypted() && (passphrase == null || passphrase.length == 0)) {
            throw new IllegalArgumentException("A passphrase is required for this encrypted file");
        }
        long now = System.currentTimeMillis();
        TransferRecord r = new TransferRecord();
        r.direction = TransferRecord.Direction.DOWNLOAD;
        r.vaultId = vault.id;
        r.fileId = item.fileId().toString();
        r.name = item.name();
        r.mime = item.mime();
        r.size = item.size();
        r.chunkSize = item.chunkSize();
        r.chunkCount = item.chunkCount();
        r.manifestJson = ManifestCodec.encode(item.manifest());
        r.progressBytes = 0;
        r.totalBytes = item.size();
        r.status = TransferRecord.Status.QUEUED;
        r.encrypted = item.encrypted();
        r.destUri = destUri.toString();
        r.folderId = item.folderId() == null ? null : item.folderId().toString();
        r.folderPath = folderPath;
        r.createdAt = now;
        r.updatedAt = now;
        long id = db.insertTransfer(r);
        if (item.encrypted()) {
            passphrases.put(id, passphrase.clone());
        }
        notifyListeners();
        TransferService.start(app);
        return id;
    }

    // ------------------------------------------------------------------ control

    public void pause(long id) {
        TransferRecord r = db.getTransfer(id);
        if (r == null) {
            return;
        }
        AtomicBoolean flag = activeFlags.get(id);
        if (flag != null) {
            interrupts.put(id, Interrupt.PAUSE);
            flag.set(true);
            return;
        }
        if (r.status == TransferRecord.Status.QUEUED) {
            r.status = TransferRecord.Status.PAUSED;
            r.updatedAt = System.currentTimeMillis();
            db.updateTransfer(r);
            notifyListeners();
        }
    }

    public void cancel(long id) {
        AtomicBoolean flag = activeFlags.get(id);
        if (flag != null) {
            interrupts.put(id, Interrupt.CANCEL);
            flag.set(true);
            return;
        }
        db.deleteTransfer(id);
        wipePassphrase(id);
        notifyListeners();
    }

    /** True when resume/retry needs no passphrase prompt. */
    public boolean canResumeWithoutPassphrase(long id) {
        TransferRecord r = db.getTransfer(id);
        if (r == null || !r.encrypted) {
            return true;
        }
        char[] p = passphrases.get(id);
        if (p != null && p.length > 0) {
            return true;
        }
        return repo.hasRememberedPassphrase();
    }

    /**
     * Resumes a paused/interrupted/failed transfer by re-queueing it.
     *
     * @param passphrase optional passphrase for encrypted transfers when none is
     *                   cached in memory or remembered in the Keystore
     * @throws PassphraseRequiredException when an encrypted transfer has no passphrase
     */
    public void resume(long id, char[] passphrase) {
        TransferRecord r = db.getTransfer(id);
        if (r == null || r.status == TransferRecord.Status.COMPLETED) {
            return;
        }
        if (r.encrypted) {
            char[] chosen = null;
            if (passphrase != null && passphrase.length > 0) {
                chosen = passphrase.clone();
            } else {
                char[] cached = passphrases.get(id);
                if (cached != null && cached.length > 0) {
                    chosen = cached;
                } else {
                    char[] remembered = repo.getRememberedPassphrase();
                    if (remembered != null && remembered.length > 0) {
                        chosen = remembered;
                    }
                }
            }
            if (chosen == null || chosen.length == 0) {
                throw new PassphraseRequiredException();
            }
            passphrases.put(id, chosen);
        }
        r.status = TransferRecord.Status.QUEUED;
        r.error = null;
        r.updatedAt = System.currentTimeMillis();
        db.updateTransfer(r);
        notifyListeners();
        TransferService.start(app);
    }

    public void clearCompleted() {
        db.clearCompleted();
        notifyListeners();
    }

    public void kick() {
        synchronized (this) {
            if (processing) {
                return;
            }
            processing = true;
        }
        worker.execute(this::drainQueue);
    }

    public boolean hasPendingWork() {
        return processing || db.hasQueuedTransfers();
    }

    public ActiveProgress currentProgress() {
        return current;
    }

    public List<TransferRecord> listTransfers() {
        return db.listTransfers();
    }

    public TransferRecord getTransfer(long id) {
        return db.getTransfer(id);
    }

    // ------------------------------------------------------------------ worker

    private void drainQueue() {
        try {
            while (true) {
                TransferRecord next = db.nextQueuedTransfer();
                if (next == null) {
                    break;
                }
                runTransfer(next);
            }
        } finally {
            synchronized (this) {
                processing = false;
            }
            current = null;
            notifyListeners();
            if (db.hasQueuedTransfers()) {
                kick();
            }
        }
    }

    private void runTransfer(TransferRecord r) {
        SavedVault vault = repo.getVault(r.vaultId);
        String token = repo.getToken(r.vaultId);
        if (vault == null || token == null || token.isEmpty()) {
            fail(r, "This vault or its access token is missing. Re-enter the token and retry.");
            return;
        }
        AtomicBoolean flag = new AtomicBoolean(false);
        activeFlags.put(r.id, flag);
        interrupts.remove(r.id);
        CancellationToken cancel = flag::get;
        r.status = TransferRecord.Status.RUNNING;
        r.error = null;
        r.updatedAt = System.currentTimeMillis();
        db.updateTransfer(r);
        current = new ActiveProgress(r.id, r.direction, r.name, r.progressBytes, r.totalBytes, 0,
                r.chunkCount,
                r.direction == TransferRecord.Direction.UPLOAD ? "Uploading" : "Downloading");
        notifyListeners();
        try {
            char[] pass = r.encrypted ? passphrases.get(r.id) : null;
            if (r.encrypted && (pass == null || pass.length == 0)) {
                throw new PassphraseRequiredException();
            }
            VaultContext ctx = repo.contextFor(vault, token);
            try (GitHubRestClient client = new GitHubRestClient(token)) {
                VaultService service = new VaultService(client);
                if (r.direction == TransferRecord.Direction.UPLOAD) {
                    runUpload(r, ctx, service, pass, cancel);
                } else {
                    runDownload(r, ctx, service, pass, cancel);
                }
            }
        } catch (Throwable t) {
            handleFailure(r, t, flag);
        } finally {
            activeFlags.remove(r.id);
            interrupts.remove(r.id);
            current = null;
            notifyListeners();
        }
    }

    private void runUpload(TransferRecord r, VaultContext ctx, VaultService service, char[] pass,
                           CancellationToken cancel) throws Exception {
        Uri sourceUri = r.sourceUri == null ? null : Uri.parse(r.sourceUri);
        if (sourceUri == null) {
            throw new com.codyedwin.hubvault.core.vault.VaultException(
                    com.codyedwin.hubvault.core.vault.VaultException.Code.IO,
                    "The source document is no longer available");
        }
        DatabaseSessionStore store = new DatabaseSessionStore(r);
        TransferListener listener = new TransferListener() {
            @Override
            public void onStage(Stage stage) {
                String label;
                switch (stage) {
                    case PREPARING:
                        label = "Preparing upload";
                        break;
                    case UPLOADING:
                        label = "Uploading";
                        break;
                    case PUBLISHING:
                        label = "Committing to GitHub";
                        break;
                    case COMPLETED:
                        label = "Completed";
                        break;
                    default:
                        label = "Uploading";
                        break;
                }
                current = new ActiveProgress(r.id, r.direction, r.name, r.progressBytes,
                        r.totalBytes, 0, r.chunkCount, label);
                notifyListeners();
            }

            @Override
            public void onChunk(int index, int chunkCount) {
                ActiveProgress p = current;
                current = new ActiveProgress(r.id, r.direction, r.name, r.progressBytes,
                        r.totalBytes, index + 1, chunkCount,
                        p == null ? "Uploading" : p.stage);
            }
        };
        UploadResult result;
        try (ChunkSource source = SafStreams.openSource(app, sourceUri, r.size)) {
            if (r.sessionJson != null && !r.sessionJson.isEmpty()) {
                UploadSession saved = UploadSession.parse(r.sessionJson);
                result = service.resumeUpload(ctx, source, saved, pass,
                        UploadOptions.DEFAULT_BLOB_CONCURRENCY, store, listener, cancel);
            } else {
                com.codyedwin.hubvault.core.layout.FileId folderId = null;
                if (r.folderId != null && !r.folderId.isEmpty()) {
                    folderId = com.codyedwin.hubvault.core.layout.FileId.parse(r.folderId);
                }
                UploadOptions options = new UploadOptions(r.name, r.mime, r.chunkSize,
                        r.encrypted, pass, UploadOptions.DEFAULT_BLOB_CONCURRENCY, folderId);
                result = service.upload(ctx, source, options, store, listener, cancel);
            }
        }
        long now = System.currentTimeMillis();
        r.fileId = result.item().fileId().toString();
        r.manifestJson = ManifestCodec.encode(result.manifest());
        r.sessionJson = null;
        r.chunkCount = result.manifest().chunkCount();
        r.progressBytes = r.size;
        r.totalBytes = r.size;
        r.status = TransferRecord.Status.COMPLETED;
        r.error = null;
        r.updatedAt = now;
        db.updateTransfer(r);
        repo.cacheItem(r.vaultId, result.item());
        wipePassphrase(r.id);
    }

    private void runDownload(TransferRecord r, VaultContext ctx, VaultService service, char[] pass,
                             CancellationToken cancel) throws Exception {
        if (r.manifestJson == null || r.destUri == null) {
            throw new com.codyedwin.hubvault.core.vault.VaultException(
                    com.codyedwin.hubvault.core.vault.VaultException.Code.INVALID_INPUT,
                    "Download record is incomplete");
        }
        VaultManifest manifest = ManifestCodec.decode(r.manifestJson);
        Uri destUri = Uri.parse(r.destUri);
        ChunkSink sink = SafStreams.openSink(app, destUri);
        TransferListener listener = new TransferListener() {
            @Override
            public void onStage(Stage stage) {
                if (stage == Stage.DOWNLOADING || stage == Stage.VERIFYING) {
                    current = new ActiveProgress(r.id, r.direction, r.name, r.progressBytes,
                            r.totalBytes, 0, r.chunkCount,
                            stage == Stage.VERIFYING ? "Verifying" : "Downloading");
                    notifyListeners();
                }
            }

            @Override
            public void onChunk(int index, int chunkCount) {
                ActiveProgress p = current;
                current = new ActiveProgress(r.id, r.direction, r.name, r.progressBytes,
                        r.totalBytes, index + 1, chunkCount,
                        p == null ? "Downloading" : p.stage);
            }

            @Override
            public void onProgress(long bytesDone, long totalBytes) {
                r.progressBytes = bytesDone;
                r.totalBytes = totalBytes;
                long now = System.currentTimeMillis();
                r.updatedAt = now;
                db.updateProgress(r.id, bytesDone, totalBytes, now);
                ActiveProgress p = current;
                current = new ActiveProgress(r.id, r.direction, r.name, bytesDone, totalBytes,
                        p == null ? 0 : p.chunkIndex, r.chunkCount,
                        p == null ? "Downloading" : p.stage);
                notifyListeners();
            }
        };
        DownloadResult result = service.download(ctx, manifest.id(), sink, pass, listener, cancel);
        long now = System.currentTimeMillis();
        r.progressBytes = result.bytes();
        r.totalBytes = r.size;
        r.status = TransferRecord.Status.COMPLETED;
        r.error = null;
        r.sessionJson = null;
        r.updatedAt = now;
        db.updateTransfer(r);
        wipePassphrase(r.id);
    }

    private void handleFailure(TransferRecord r, Throwable t, AtomicBoolean flag) {
        Interrupt requested = interrupts.get(r.id);
        if (t instanceof TransferCancelledException || flag.get()) {
            if (requested == Interrupt.CANCEL) {
                db.deleteTransfer(r.id);
                wipePassphrase(r.id);
            } else {
                r.status = TransferRecord.Status.PAUSED;
                r.error = null;
                r.updatedAt = System.currentTimeMillis();
                db.updateTransferStatus(r.id, r.status.name(), null, r.updatedAt);
            }
            return;
        }
        r.status = TransferRecord.Status.FAILED;
        r.error = ErrorMessages.describe(t);
        r.updatedAt = System.currentTimeMillis();
        db.updateTransferStatus(r.id, r.status.name(), r.error, r.updatedAt);
    }

    private void fail(TransferRecord r, String error) {
        r.status = TransferRecord.Status.FAILED;
        r.error = error;
        r.updatedAt = System.currentTimeMillis();
        db.updateTransferStatus(r.id, r.status.name(), error, r.updatedAt);
        notifyListeners();
    }

    private void wipePassphrase(long id) {
        char[] p = passphrases.remove(id);
        if (p != null) {
            java.util.Arrays.fill(p, '\0');
        }
    }

    /** Durable per-chunk session store backed by SQLite transfer rows. */
    private final class DatabaseSessionStore implements UploadSessionStore {
        private final TransferRecord record;

        DatabaseSessionStore(TransferRecord record) {
            this.record = record;
        }

        @Override
        public void save(UploadSession session) {
            long now = System.currentTimeMillis();
            String fileId = session.fileId().toString();
            String manifestJson = session.manifestJson();
            String sessionJson = session.toJson();
            long plainProgress = session.uploadedPlaintextBytes();
            long total = session.fileSize();
            int count = session.chunkCount();
            record.fileId = fileId;
            record.folderId = session.folderId() == null ? null : session.folderId().toString();
            record.manifestJson = manifestJson;
            record.sessionJson = sessionJson;
            record.progressBytes = plainProgress;
            record.totalBytes = total;
            record.chunkCount = count;
            record.updatedAt = now;
            db.updateUploadSession(record.id, fileId, record.folderId, manifestJson, sessionJson,
                    plainProgress, total, TransferRecord.Status.RUNNING.name(), null, now);
            ActiveProgress p = current;
            current = new ActiveProgress(record.id, record.direction, record.name, plainProgress,
                    total, session.uploadedChunks(), count,
                    p == null ? "Uploading" : p.stage);
            notifyListeners();
        }
    }
}
