package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.chunk.BoundedPrefetch;
import com.codyedwin.hubvault.core.chunk.ChunkPlan;
import com.codyedwin.hubvault.core.chunk.ChunkReader;
import com.codyedwin.hubvault.core.chunk.ChunkSink;
import com.codyedwin.hubvault.core.chunk.ChunkSource;
import com.codyedwin.hubvault.core.chunk.Sha256;
import com.codyedwin.hubvault.core.crypto.ChunkCipher;
import com.codyedwin.hubvault.core.crypto.CryptoException;
import com.codyedwin.hubvault.core.crypto.KeyCheck;
import com.codyedwin.hubvault.core.crypto.KeyMaterial;
import com.codyedwin.hubvault.core.crypto.PassphraseDeriver;
import com.codyedwin.hubvault.core.github.GitCommit;
import com.codyedwin.hubvault.core.github.GitHubClient;
import com.codyedwin.hubvault.core.github.GitHubException;
import com.codyedwin.hubvault.core.github.GitTree;
import com.codyedwin.hubvault.core.github.GitTreeEntry;
import com.codyedwin.hubvault.core.github.RepoInfo;
import com.codyedwin.hubvault.core.github.RetryPolicy;
import com.codyedwin.hubvault.core.github.TreeUpdate;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.LayoutException;
import com.codyedwin.hubvault.core.layout.PathSafety;
import com.codyedwin.hubvault.core.layout.RepoLayout;
import com.codyedwin.hubvault.core.manifest.ChunkEntry;
import com.codyedwin.hubvault.core.manifest.EncryptionSpec;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.ManifestException;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Protocol orchestration over small interfaces: put (upload/resume), get
 * (streaming download), list, delete and verify.
 *
 * <p>Uploads create all chunk blobs (bounded concurrency 2-4), then publish
 * everything in one atomic commit: {@code tree(base_tree) -> commit -> ref}.
 * The manifest is the last tree entry so a partially uploaded file is never
 * listed. Non-fast-forward ref updates are retried by re-parenting the same
 * tree entries on the fresh head. Downloads stream chunk by chunk with one
 * chunk of prefetch, verify chunk SHA-256 + GCM tag + whole-file SHA-256 and
 * abort the sink on any failure. The service holds no mutable state and is
 * safe to call from multiple threads when the underlying client is.</p>
 */
public final class VaultService {
    public static final int DEFAULT_PUBLISH_ATTEMPTS = 5;
    public static final String BOOTSTRAP_MARKER = ".hubvault";
    /** Git's well-known empty tree SHA; GitHub returns 404 when it is fetched by SHA. */
    public static final String EMPTY_TREE_SHA =
            "4b825dc642cb6eb9a060e54bf8d69288fbee4904";
    private static final long MAX_PUBLISH_BACKOFF_MS = 2_000;
    private static final byte[] BOOTSTRAP_CONTENT =
            "{\"format\":\"hubvault/1\",\"kind\":\"bootstrap\"}\n"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private final GitHubClient client;
    private final int publishAttempts;
    private final RetryPolicy.Sleeper sleeper;
    private final Clock clock;

    public VaultService(GitHubClient client) {
        this(client, DEFAULT_PUBLISH_ATTEMPTS, Thread::sleep, Clock.systemUTC());
    }

    public VaultService(GitHubClient client, int publishAttempts,
                        RetryPolicy.Sleeper sleeper, Clock clock) {
        if (client == null) {
            throw new IllegalArgumentException("GitHub client is required");
        }
        if (publishAttempts < 1) {
            throw new IllegalArgumentException("publishAttempts must be at least 1");
        }
        this.client = client;
        this.publishAttempts = publishAttempts;
        this.sleeper = sleeper == null ? Thread::sleep : sleeper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    // ------------------------------------------------------------------ vault

    /**
     * Validates the vault repository: it must exist, the token must have push
     * permission and the repository must not be archived.
     */
    public RepoInfo checkRepository(VaultContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        RepoInfo info = client.getRepo(ctx.owner(), ctx.repo());
        if (!info.canPush()) {
            throw new GitHubException.Forbidden(
                    "The token can read " + ctx.ref().fullName()
                            + " but lacks push permission. Use a token with the 'repo' scope "
                            + "and write access to this repository.");
        }
        if (info.isArchived()) {
            throw new GitHubException.Forbidden(
                    "Repository " + ctx.ref().fullName() + " is archived. Unarchive it first.");
        }
        return info;
    }

    // ------------------------------------------------------------------- list

    /**
     * Lists every valid manifest and folder marker under the vault prefix.
     * Corrupt entries are reported in {@code skipped} instead of being trusted.
     * Folder markers are validated and must sit at their UUID-derived path.
     */
    public VaultContents contents(VaultContext ctx) {
        Scan scan = scan(ctx);
        return new VaultContents(scan.items, scan.folders, scan.skipped);
    }

    /** Backward-compatible item-only listing; invalid entries are reported in skipped. */
    public LibraryListing list(VaultContext ctx) {
        Scan scan = scan(ctx);
        return new LibraryListing(scan.items, scan.skipped);
    }

    /** Lists all valid folder markers (flat); build the tree from parentId. */
    public List<VaultFolder> listFolders(VaultContext ctx) {
        return new ArrayList<>(scan(ctx).folders);
    }

    private Scan scan(VaultContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        RepoLayout layout = ctx.layout();
        RepoSnapshot snapshot = loadSnapshot(ctx);
        if (snapshot == null) {
            return new Scan(null, new ArrayList<VaultItem>(), new ArrayList<VaultFolder>(),
                    new ArrayList<String>());
        }
        requireCompleteTree(snapshot.tree);
        List<GitTreeEntry> entries = new ArrayList<>(snapshot.tree.entries());
        entries.sort(Comparator.comparing(GitTreeEntry::path));
        List<VaultItem> items = new ArrayList<>();
        List<VaultFolder> folders = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (GitTreeEntry entry : entries) {
            if (!entry.isBlob()) {
                continue;
            }
            PathSafety.Classification c = PathSafety.classify(layout, entry.path());
            if (c.kind == PathSafety.Kind.MANIFEST && c.fileId != null) {
                // Never derive a path from tree/manifest data; compare against the
                // path derived from the validated UUID.
                if (!layout.manifestPath(c.fileId).equals(entry.path())) {
                    skipped.add(entry.path() + ": manifest path does not match its id");
                    continue;
                }
                try {
                    byte[] blob = client.getBlob(ctx.owner(), ctx.repo(), entry.sha());
                    VaultManifest manifest = ManifestCodec.decode(blob);
                    if (!manifest.id().equals(c.fileId)) {
                        skipped.add(entry.path() + ": manifest id does not match path");
                        continue;
                    }
                    items.add(VaultItem.fromManifest(ctx.ref(), manifest, entry.sha()));
                } catch (GitHubException.NotFound nf) {
                    skipped.add(entry.path() + ": manifest blob is missing");
                } catch (ManifestException | LayoutException | GitHubException.InvalidResponse e) {
                    skipped.add(entry.path() + ": invalid manifest (" + e.getMessage() + ")");
                }
            } else if (c.kind == PathSafety.Kind.FOLDER && c.fileId != null) {
                if (!layout.folderMarkerPath(c.fileId).equals(entry.path())) {
                    skipped.add(entry.path() + ": folder path does not match its id");
                    continue;
                }
                try {
                    byte[] blob = client.getBlob(ctx.owner(), ctx.repo(), entry.sha());
                    VaultFolder folder = FolderMarkerCodec.decode(blob);
                    if (!folder.id().equals(c.fileId)) {
                        skipped.add(entry.path() + ": folder id does not match path");
                        continue;
                    }
                    folders.add(folder);
                } catch (GitHubException.NotFound nf) {
                    skipped.add(entry.path() + ": folder marker blob is missing");
                } catch (VaultException | LayoutException | GitHubException.InvalidResponse e) {
                    skipped.add(entry.path() + ": invalid folder marker ("
                            + e.getMessage() + ")");
                }
            }
        }
        items.sort((a, b) -> {
            int byDate = b.createdAt().compareTo(a.createdAt());
            if (byDate != 0) {
                return byDate;
            }
            return a.fileId().toString().compareTo(b.fileId().toString());
        });
        folders.sort((a, b) -> {
            int byName = a.name().compareToIgnoreCase(b.name());
            return byName != 0 ? byName : a.id().toString().compareTo(b.id().toString());
        });
        return new Scan(snapshot, items, folders, skipped);
    }

    /** Fetches and validates one folder marker; throws ItemNotFoundException when absent. */
    public VaultFolder fetchFolder(VaultContext ctx, FileId folderId) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(folderId, "folderId");
        RepoSnapshot snapshot = loadSnapshot(ctx);
        if (snapshot == null) {
            throw new ItemNotFoundException("Folder " + folderId + " was not found: branch "
                    + ctx.ref().branch() + " has no commits yet.");
        }
        requireCompleteTree(snapshot.tree);
        String markerPath = ctx.layout().folderMarkerPath(folderId);
        GitTreeEntry entry = null;
        for (GitTreeEntry e : snapshot.tree.entries()) {
            if (e.isBlob() && markerPath.equals(e.path())) {
                entry = e;
                break;
            }
        }
        if (entry == null) {
            throw new ItemNotFoundException("Folder " + folderId + " was not found in "
                    + ctx.ref().fullName() + "@" + ctx.ref().branch() + " (" + markerPath + ")");
        }
        try {
            byte[] blob = client.getBlob(ctx.owner(), ctx.repo(), entry.sha());
            VaultFolder folder = FolderMarkerCodec.decode(blob);
            if (!folder.id().equals(folderId)) {
                throw new VaultException(VaultException.Code.INTEGRITY,
                        "Stored folder marker id does not match " + folderId);
            }
            return folder;
        } catch (GitHubException.NotFound e) {
            throw new ItemNotFoundException("Folder marker for " + folderId
                    + " is missing from the repository");
        }
    }

    /** Fetches and validates one manifest from the branch head. */
    public VaultManifest fetchManifest(VaultContext ctx, FileId id) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "fileId");
        RepoSnapshot snapshot = loadSnapshot(ctx);
        RepoLayout layout = ctx.layout();
        if (snapshot == null) {
            throw new ItemNotFoundException("File " + id + " was not found: branch "
                    + ctx.ref().branch() + " has no commits yet.");
        }
        requireCompleteTree(snapshot.tree);
        GitTreeEntry entry = null;
        String manifestPath = layout.manifestPath(id);
        for (GitTreeEntry e : snapshot.tree.entries()) {
            if (e.isBlob() && manifestPath.equals(e.path())) {
                entry = e;
                break;
            }
        }
        if (entry == null) {
            throw new ItemNotFoundException("File " + id + " was not found in "
                    + ctx.ref().fullName() + "@" + ctx.ref().branch() + " (" + manifestPath + ")");
        }
        try {
            byte[] blob = client.getBlob(ctx.owner(), ctx.repo(), entry.sha());
            VaultManifest manifest = ManifestCodec.decode(blob);
            if (!manifest.id().equals(id)) {
                throw new VaultException(VaultException.Code.INTEGRITY,
                        "Stored manifest id does not match " + id);
            }
            return manifest;
        } catch (GitHubException.NotFound e) {
            throw new ItemNotFoundException("Manifest blob for " + id + " is missing from the repository");
        } catch (ManifestException | LayoutException e) {
            throw new VaultException(VaultException.Code.INTEGRITY,
                    "Stored manifest for " + id + " is invalid: " + e.getMessage(), e);
        }
    }

    // ----------------------------------------------------------------- upload

    /** Starts a new upload (optionally encrypted) and returns the published item. */
    public UploadResult upload(VaultContext ctx, ChunkSource source, UploadOptions options,
                               UploadSessionStore store, TransferListener listener,
                               CancellationToken cancel) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(store, "store");
        TransferListener events = listener == null ? TransferListener.NONE : listener;
        CancellationToken token = cancel == null ? CancellationToken.NONE : cancel;
        token.throwIfCancelled();
        events.onStage(TransferListener.Stage.PREPARING);

        long size;
        try {
            size = source.size();
        } catch (RuntimeException e) {
            throw new VaultException(VaultException.Code.IO, "Cannot read source size", e);
        }
        if (size < 0) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Source size is invalid");
        }
        if (options.folderId() != null) {
            fetchFolder(ctx, options.folderId());
        }
        FileId id = FileId.random();
        byte[] salt = null;
        byte[] nonce = null;
        String verifier = null;
        if (options.encrypt()) {
            EncryptionSpec spec = EncryptionSpec.createRandom();
            salt = spec.salt();
            nonce = spec.noncePrefix();
            try (KeyMaterial key = PassphraseDeriver.derive(options.passphrase(), salt,
                    EncryptionSpec.ITERATIONS)) {
                verifier = KeyCheck.compute(key, id);
            }
        }
        UploadSession session = UploadSession.create(id, options.name(), options.mime(), size,
                options.chunkSize(), salt, nonce, verifier, clock.instant().toString(),
                options.folderId());
        store.save(session);
        return runUpload(ctx, source, session, options.passphrase(), options.blobConcurrency(),
                store, events, token);
    }

    /**
     * Resumes a persisted upload. Chunks already recorded in the session whose
     * remote blob still matches the deterministic ciphertext are reused; the
     * manifest is rebuilt from the same file id, salt, nonce prefix and
     * createdAt, so ciphertext stays byte-identical.
     */
    public UploadResult resumeUpload(VaultContext ctx, ChunkSource source, UploadSession session,
                                     char[] passphrase, int blobConcurrency,
                                     UploadSessionStore store, TransferListener listener,
                                     CancellationToken cancel) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(store, "store");
        if (blobConcurrency < 2 || blobConcurrency > 4) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Blob concurrency must be between 2 and 4");
        }
        if (source.size() != session.fileSize()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Source size does not match the saved upload session");
        }
        TransferListener events = listener == null ? TransferListener.NONE : listener;
        CancellationToken token = cancel == null ? CancellationToken.NONE : cancel;
        token.throwIfCancelled();
        if (session.isPublished()) {
            if (session.manifestJson() == null || session.manifestBlobSha() == null) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Completed session is missing its manifest");
            }
            VaultManifest manifest;
            try {
                manifest = ManifestCodec.decode(session.manifestJson());
            } catch (ManifestException e) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Completed session manifest is invalid", e);
            }
            VaultItem item = VaultItem.fromManifest(ctx.ref(), manifest,
                    session.manifestBlobSha());
            events.onStage(TransferListener.Stage.COMPLETED);
            return new UploadResult(item, session.commitSha(), 0, manifest.chunkCount());
        }
        return runUpload(ctx, source, session, passphrase, blobConcurrency, store, events, token);
    }

    private UploadResult runUpload(VaultContext ctx, ChunkSource source, UploadSession session,
                                   char[] passphrase, int blobConcurrency,
                                   UploadSessionStore store, TransferListener listener,
                                   CancellationToken cancel) {
        RepoLayout layout = ctx.layout();
        FileId id = session.fileId();
        ChunkPlan plan = ChunkPlan.forFile(session.fileSize(), session.chunkSize());
        boolean encrypted = session.encrypted();
        KeyMaterial key = null;
        if (encrypted) {
            if (passphrase == null || passphrase.length == 0) {
                throw new VaultException(VaultException.Code.ENCRYPTION,
                        "This upload is encrypted. Enter its passphrase to continue.");
            }
            key = PassphraseDeriver.derive(passphrase, session.salt(),
                    EncryptionSpec.ITERATIONS);
            if (!KeyCheck.matches(session.keyVerifier(), key, id)) {
                key.close();
                throw new VaultException(VaultException.Code.ENCRYPTION,
                        "Wrong passphrase for this encrypted upload "
                                + "(GCM authentication cannot succeed with a different key).");
            }
        }
        if (session.folderId() != null) {
            fetchFolder(ctx, session.folderId());
        }
        ExecutorService pool = null;
        try {
            // GitHub's Git Data API rejects blob/tree/commit writes on an empty
            // repository with 409 "Git Repository is empty."; create the branch's
            // first commit through the Contents API before uploading any blob.
            ensureBranch(ctx);
            listener.onStage(TransferListener.Stage.UPLOADING);
            int count = plan.chunkCount();
            int concurrency = Math.max(2, Math.min(4, blobConcurrency));
            final AtomicInteger threadNo = new AtomicInteger();
            pool = Executors.newFixedThreadPool(concurrency, r -> {
                Thread t = new Thread(r, "hubvault-upload-" + threadNo.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            Semaphore permits = new Semaphore(concurrency);
            List<Future<ChunkOutcome>> futures = new ArrayList<>(count);
            MessageDigest whole = newSha256();
            ChunkReader reader = new ChunkReader(source, plan);
            byte[] nonce = encrypted ? session.noncePrefix() : null;
            for (int i = 0; i < count; i++) {
                cancel.throwIfCancelled();
                byte[] plain;
                try {
                    plain = reader.next();
                } catch (IOException e) {
                    throw new VaultException(VaultException.Code.IO,
                            "Reading the source failed at chunk " + i + ": " + e.getMessage(), e);
                }
                whole.update(plain);
                String plainSha = Sha256.hash(plain);
                byte[] stored;
                String storedSha;
                if (encrypted) {
                    stored = ChunkCipher.encrypt(plain, key, nonce, id, i);
                    storedSha = Sha256.hash(stored);
                } else {
                    stored = plain;
                    storedSha = plainSha;
                }
                acquirePermit(permits, cancel);
                final int index = i;
                final byte[] payload = stored;
                final String plainHash = plainSha;
                final String storedHash = storedSha;
                try {
                    futures.add(pool.submit(() -> uploadOneChunk(ctx, session, index, plainHash,
                            storedHash, payload, store, cancel, permits)));
                } catch (RuntimeException e) {
                    permits.release();
                    throw e;
                }
            }
            try {
                reader.verifyEndOfSource();
            } catch (IOException e) {
                throw new VaultException(VaultException.Code.IO,
                        "Reading the source failed: " + e.getMessage(), e);
            }
            int uploaded = 0;
            int reused = 0;
            long doneBytes = 0;
            for (int i = 0; i < futures.size(); i++) {
                cancel.throwIfCancelled();
                ChunkOutcome outcome;
                try {
                    outcome = futures.get(i).get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new TransferCancelledException();
                } catch (ExecutionException e) {
                    throw rethrowUploadFailure(e.getCause());
                }
                if (outcome.reused) {
                    reused++;
                    listener.onChunkReused(i, count);
                } else {
                    uploaded++;
                }
                doneBytes += plan.sizeOf(i);
                listener.onChunk(i, count);
                listener.onProgress(doneBytes, plan.fileSize());
                cancel.throwIfCancelled();
            }

            String wholeSha = Sha256.hex(whole.digest());
            if (session.plaintextSha256() != null
                    && !session.plaintextSha256().equals(wholeSha)) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "The source file changed since this upload started "
                                + "(whole-file SHA-256 differs). Start a new upload.");
            }
            session.setPlaintextSha256(wholeSha);
            VaultManifest manifest;
            if (session.manifestJson() != null) {
                try {
                    manifest = ManifestCodec.decode(session.manifestJson());
                } catch (ManifestException e) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Saved upload manifest is invalid", e);
                }
                if (!manifest.id().equals(id) || !manifest.sha256().equals(wholeSha)
                        || manifest.chunkCount() != count) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Saved upload manifest does not match the current chunk states");
                }
            } else {
                manifest = session.buildManifest();
                session.setManifestJson(ManifestCodec.encode(manifest));
            }
            synchronized (session) {
                store.save(session);
            }

            listener.onStage(TransferListener.Stage.PUBLISHING);
            byte[] manifestBytes = ManifestCodec.encodeUtf8(manifest);
            String manifestBlob = session.manifestBlobSha();
            if (manifestBlob == null || !remoteBlobMatches(ctx, manifestBlob, manifestBytes)) {
                cancel.throwIfCancelled();
                manifestBlob = client.createBlob(ctx.owner(), ctx.repo(), manifestBytes);
                synchronized (session) {
                    session.setManifestBlobSha(manifestBlob);
                    store.save(session);
                }
            }

            List<TreeUpdate> updates = new ArrayList<>(count + 1);
            for (int i = 0; i < count; i++) {
                updates.add(TreeUpdate.put(layout.chunkPath(id, i), manifest.chunk(i).blob()));
            }
            // Manifest is always the last tree entry.
            updates.add(TreeUpdate.put(layout.manifestPath(id), manifestBlob));
            String commitSha = publish(ctx, "HubVault: upload " + id, updates, cancel);
            synchronized (session) {
                session.markPublished(commitSha);
                store.save(session);
            }
            VaultItem item = VaultItem.fromManifest(ctx.ref(), manifest, manifestBlob);
            listener.onStage(TransferListener.Stage.COMPLETED);
            return new UploadResult(item, commitSha, uploaded, reused);
        } finally {
            if (pool != null) {
                pool.shutdownNow();
                try {
                    pool.awaitTermination(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (key != null) {
                key.close();
            }
        }
    }

    private ChunkOutcome uploadOneChunk(VaultContext ctx, UploadSession session, int index,
                                        String plainSha, String storedSha, byte[] stored,
                                        UploadSessionStore store, CancellationToken cancel,
                                        Semaphore permits) {
        try {
            cancel.throwIfCancelled();
            UploadSession.ChunkState state = session.chunkState(index);
            if (state.blob != null
                    && (!storedSha.equals(state.storedSha256) || !plainSha.equals(state.sha256))) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "The source file changed since this upload session started (chunk "
                                + index + " differs). Start a new upload instead of resuming.");
            }
            String blobSha = null;
            boolean reused = false;
            if (state.blob != null && storedSha.equals(state.storedSha256)) {
                try {
                    byte[] remote = client.getBlob(ctx.owner(), ctx.repo(), state.blob);
                    if (remote != null && remote.length == stored.length
                            && storedSha.equals(Sha256.hash(remote))) {
                        blobSha = state.blob;
                        reused = true;
                    }
                } catch (GitHubException.NotFound ignored) {
                    // Unreferenced blob was garbage-collected: upload it again.
                }
            }
            if (blobSha == null) {
                cancel.throwIfCancelled();
                blobSha = client.createBlob(ctx.owner(), ctx.repo(), stored);
            }
            synchronized (session) {
                session.markChunkUploaded(index, plainSha, storedSha, blobSha);
                store.save(session);
            }
            return new ChunkOutcome(reused);
        } finally {
            permits.release();
        }
    }

    private boolean remoteBlobMatches(VaultContext ctx, String blobSha, byte[] expected) {
        if (blobSha == null) {
            return false;
        }
        try {
            byte[] remote = client.getBlob(ctx.owner(), ctx.repo(), blobSha);
            return remote != null && remote.length == expected.length
                    && Sha256.hash(remote).equals(Sha256.hash(expected));
        } catch (GitHubException.NotFound e) {
            return false;
        }
    }

    private static void acquirePermit(Semaphore permits, CancellationToken cancel) {
        try {
            while (!permits.tryAcquire(200, TimeUnit.MILLISECONDS)) {
                cancel.throwIfCancelled();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransferCancelledException();
        }
        cancel.throwIfCancelled();
    }

    private static RuntimeException rethrowUploadFailure(Throwable cause) {
        if (cause instanceof RuntimeException) {
            return (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        return new VaultException(VaultException.Code.IO,
                "Upload failed: " + (cause == null ? "unknown error" : cause.getMessage()), cause);
    }

    // --------------------------------------------------------------- download

    /**
     * Streams, decrypts and verifies a file into {@code sink}. On any failure
     * the sink is aborted (partial output discarded) and a typed exception is
     * thrown.
     */
    public DownloadResult download(VaultContext ctx, FileId id, ChunkSink sink, char[] passphrase,
                                   TransferListener listener, CancellationToken cancel) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "fileId");
        Objects.requireNonNull(sink, "sink");
        TransferListener events = listener == null ? TransferListener.NONE : listener;
        CancellationToken token = cancel == null ? CancellationToken.NONE : cancel;
        token.throwIfCancelled();
        events.onStage(TransferListener.Stage.DOWNLOADING);
        try {
            VaultManifest manifest = fetchManifest(ctx, id);
            StreamOutcome outcome = streamPlaintext(ctx, manifest, passphrase, sink, events, token);
            try {
                sink.finish();
            } catch (IOException e) {
                throw new VaultException(VaultException.Code.IO,
                        "Could not finish writing the output file: " + e.getMessage(), e);
            }
            events.onStage(TransferListener.Stage.COMPLETED);
            return new DownloadResult(id, manifest.name(), outcome.bytes, outcome.sha256,
                    manifest.chunkCount());
        } catch (RuntimeException e) {
            sink.abort();
            throw e;
        } catch (Error e) {
            sink.abort();
            throw e;
        }
    }

    /**
     * Re-downloads and verifies everything (chunk SHA-256, GCM tags and
     * whole-file SHA-256) without writing any output.
     */
    public VerificationReport verify(VaultContext ctx, FileId id, char[] passphrase,
                                     TransferListener listener, CancellationToken cancel) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "fileId");
        TransferListener events = listener == null ? TransferListener.NONE : listener;
        CancellationToken token = cancel == null ? CancellationToken.NONE : cancel;
        token.throwIfCancelled();
        events.onStage(TransferListener.Stage.VERIFYING);
        VaultManifest manifest = fetchManifest(ctx, id);
        StreamOutcome outcome = streamPlaintext(ctx, manifest, passphrase, null, events, token);
        events.onStage(TransferListener.Stage.COMPLETED);
        return new VerificationReport(id, manifest.name(), manifest.chunkCount(), outcome.bytes,
                outcome.sha256, manifest.isEncrypted());
    }

    private StreamOutcome streamPlaintext(VaultContext ctx, VaultManifest manifest,
                                          char[] passphrase, ChunkSink sink,
                                          TransferListener listener, CancellationToken cancel) {
        final KeyMaterial key;
        if (manifest.isEncrypted()) {
            if (passphrase == null || passphrase.length == 0) {
                throw new VaultException(VaultException.Code.ENCRYPTION,
                        "This file is encrypted. Enter its passphrase to decrypt it.");
            }
            key = PassphraseDeriver.deriveForSpec(passphrase, manifest.encryption());
        } else {
            key = null;
        }
        int count = manifest.chunkCount();
        BoundedPrefetch<byte[]> prefetch = new BoundedPrefetch<>(count, 1,
                index -> loadPlainChunk(ctx, manifest, index, key, cancel));
        try {
            MessageDigest whole = newSha256();
            long done = 0;
            listener.onProgress(0, manifest.size());
            for (int i = 0; i < count; i++) {
                cancel.throwIfCancelled();
                byte[] plain;
                try {
                    plain = prefetch.next();
                } catch (Exception e) {
                    throw rethrowPrefetchFailure(e);
                }
                if (plain.length != manifest.chunk(i).size()) {
                    throw new IntegrityException("Chunk " + i + " length mismatch: expected "
                            + manifest.chunk(i).size() + " bytes but got " + plain.length);
                }
                if (sink != null) {
                    try {
                        sink.write(plain, 0, plain.length);
                    } catch (IOException e) {
                        throw new VaultException(VaultException.Code.IO,
                                "Writing the output failed at chunk " + i + ": "
                                        + e.getMessage(), e);
                    }
                }
                whole.update(plain);
                done += plain.length;
                listener.onChunk(i, count);
                listener.onProgress(done, manifest.size());
                cancel.throwIfCancelled();
            }
            String computed = Sha256.hex(whole.digest());
            if (!Sha256.constantTimeEquals(computed, manifest.sha256())) {
                throw new IntegrityException("Whole-file SHA-256 mismatch: manifest records "
                        + manifest.sha256() + " but the assembled data hashes to " + computed
                        + ". The file is corrupted or was modified.");
            }
            return new StreamOutcome(done, computed);
        } finally {
            prefetch.close();
            if (key != null) {
                key.close();
            }
        }
    }

    private byte[] loadPlainChunk(VaultContext ctx, VaultManifest manifest, int index,
                                  KeyMaterial key, CancellationToken cancel) {
        cancel.throwIfCancelled();
        ChunkEntry entry = manifest.chunk(index);
        byte[] raw;
        try {
            raw = client.getBlob(ctx.owner(), ctx.repo(), entry.blob());
        } catch (GitHubException.NotFound e) {
            throw new IntegrityException("Chunk " + index + " is missing from the repository "
                    + "(blob " + entry.blob() + " not found)");
        }
        long expectedStored = manifest.storedChunkSize(index);
        if (raw == null || raw.length != expectedStored) {
            throw new IntegrityException("Chunk " + index + " stored size mismatch: expected "
                    + expectedStored + " bytes but got " + (raw == null ? 0 : raw.length));
        }
        byte[] plain = raw;
        if (manifest.isEncrypted()) {
            try {
                plain = ChunkCipher.decrypt(raw, key, manifest.encryption().noncePrefix(),
                        manifest.id(), index);
            } catch (CryptoException e) {
                throw new VaultException(VaultException.Code.ENCRYPTION,
                        "Chunk " + index + ": " + e.getMessage(), e);
            }
            if (plain.length != entry.size()) {
                throw new IntegrityException("Chunk " + index + " plaintext size mismatch after "
                        + "decryption: expected " + entry.size() + " bytes but got "
                        + plain.length);
            }
        }
        String hash = Sha256.hash(plain);
        if (!Sha256.constantTimeEquals(hash, entry.sha256())) {
            throw new IntegrityException("Chunk " + index + " SHA-256 mismatch: manifest records "
                    + entry.sha256() + " but the data hashes to " + hash
                    + ". The stored data is corrupted or tampered.");
        }
        return plain;
    }

    private static RuntimeException rethrowPrefetchFailure(Throwable cause) {
        if (cause instanceof RuntimeException) {
            return (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        return new VaultException(VaultException.Code.IO,
                "Download failed: " + (cause == null ? "unknown error" : cause.getMessage()),
                cause);
    }

    // ---------------------------------------------------------------- folders

    /** Creates a folder marker under {@code parentId} (null = root) in one atomic commit. */
    public VaultFolder createFolder(VaultContext ctx, FileId parentId, String name) {
        Objects.requireNonNull(ctx, "ctx");
        String normalized = VaultFolder.normalizeName(name);
        if (parentId != null) {
            fetchFolder(ctx, parentId);
        }
        FileId id = FileId.random();
        VaultFolder folder = new VaultFolder(VaultFolder.FORMAT, id, normalized, parentId,
                clock.instant().toString());
        String blob = client.createBlob(ctx.owner(), ctx.repo(),
                FolderMarkerCodec.encodeUtf8(folder));
        publish(ctx, "HubVault: create folder " + id,
                Collections.singletonList(TreeUpdate.put(
                        ctx.layout().folderMarkerPath(id), blob)),
                CancellationToken.NONE);
        return folder;
    }

    /** Renames a folder marker in one atomic commit. */
    public VaultFolder renameFolder(VaultContext ctx, FileId id, String newName) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "folderId");
        String normalized = VaultFolder.normalizeName(newName);
        VaultFolder current = fetchFolder(ctx, id);
        VaultFolder updated = current.withName(normalized);
        String blob = client.createBlob(ctx.owner(), ctx.repo(),
                FolderMarkerCodec.encodeUtf8(updated));
        publish(ctx, "HubVault: rename folder " + id,
                Collections.singletonList(TreeUpdate.put(
                        ctx.layout().folderMarkerPath(id), blob)),
                CancellationToken.NONE);
        return updated;
    }

    /**
     * Moves a folder under {@code newParentId} (null = root) in one atomic
     * commit. Refuses to move a folder into itself or any of its descendants,
     * which prevents cycles.
     */
    public VaultFolder moveFolder(VaultContext ctx, FileId id, FileId newParentId) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "folderId");
        Scan scan = scan(ctx);
        if (scan.snapshot == null) {
            throw new ItemNotFoundException("Folder " + id + " was not found: branch has no commits");
        }
        Map<FileId, VaultFolder> byId = new HashMap<>();
        for (VaultFolder f : scan.folders) {
            byId.put(f.id(), f);
        }
        VaultFolder folder = byId.get(id);
        if (folder == null) {
            throw new ItemNotFoundException("Folder " + id + " was not found");
        }
        if (id.equals(newParentId)) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Cannot move a folder into itself");
        }
        if (newParentId != null) {
            VaultFolder parent = byId.get(newParentId);
            if (parent == null) {
                throw new ItemNotFoundException("Destination folder " + newParentId
                        + " was not found");
            }
            Set<FileId> seen = new HashSet<>();
            VaultFolder cursor = parent;
            while (cursor != null) {
                if (cursor.id().equals(id)) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Cannot move folder '" + folder.name() + "' into itself or its "
                                    + "descendant '" + parent.name() + "'");
                }
                if (!seen.add(cursor.id())) {
                    break; // pre-existing corrupt cycle in repo; stop walking safely
                }
                cursor = cursor.parentId() == null ? null : byId.get(cursor.parentId());
            }
        }
        if (Objects.equals(folder.parentId(), newParentId)) {
            return folder;
        }
        VaultFolder updated = folder.withParent(newParentId);
        String blob = client.createBlob(ctx.owner(), ctx.repo(),
                FolderMarkerCodec.encodeUtf8(updated));
        publish(ctx, "HubVault: move folder " + id,
                Collections.singletonList(TreeUpdate.put(
                        ctx.layout().folderMarkerPath(id), blob)),
                CancellationToken.NONE);
        return updated;
    }

    /**
     * Deletes a folder. Non-recursive deletion is refused when the folder has
     * child folders or files. Recursive deletion removes the folder, every
     * descendant folder marker and every file (manifest + all chunks) inside
     * them in one atomic commit. Files in other folders are untouched.
     */
    public FolderDeleteResult deleteFolder(VaultContext ctx, FileId id, boolean recursive) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "folderId");
        RepoLayout layout = ctx.layout();
        Scan scan = scan(ctx);
        if (scan.snapshot == null) {
            throw new ItemNotFoundException("Folder " + id + " was not found: branch has no commits");
        }
        Map<FileId, VaultFolder> byId = new HashMap<>();
        for (VaultFolder f : scan.folders) {
            byId.put(f.id(), f);
        }
        if (!byId.containsKey(id)) {
            throw new ItemNotFoundException("Folder " + id + " was not found");
        }
        // Collect the target + all descendants (cycle-safe).
        Set<FileId> affectedFolders = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<FileId> queue = new java.util.ArrayDeque<>();
        queue.add(id);
        affectedFolders.add(id);
        while (!queue.isEmpty()) {
            FileId current = queue.removeFirst();
            for (VaultFolder f : scan.folders) {
                if (current.equals(f.parentId()) && affectedFolders.add(f.id())) {
                    queue.addLast(f.id());
                }
            }
        }
        List<VaultItem> affectedItems = new ArrayList<>();
        Set<FileId> affectedItemIds = new HashSet<>();
        for (VaultItem item : scan.items) {
            if (item.folderId() != null && affectedFolders.contains(item.folderId())) {
                affectedItems.add(item);
                affectedItemIds.add(item.fileId());
            }
        }
        if (!recursive && (affectedFolders.size() > 1 || !affectedItems.isEmpty())) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Folder '" + byId.get(id).name() + "' is not empty ("
                            + (affectedFolders.size() - 1) + " subfolder(s), "
                            + affectedItems.size() + " file(s) inside). "
                            + "Delete is refused unless recursive.");
        }
        // Never trust manifest paths: derive every deleted path from validated ids.
        java.util.TreeSet<String> deletedPaths = new java.util.TreeSet<>();
        Set<String> deletedSet = new HashSet<>();
        for (GitTreeEntry entry : scan.snapshot.tree.entries()) {
            if (!entry.isBlob()) {
                continue;
            }
            PathSafety.Classification c = PathSafety.classify(layout, entry.path());
            if ((c.kind == PathSafety.Kind.CHUNK || c.kind == PathSafety.Kind.MANIFEST)
                    && c.fileId != null && affectedItemIds.contains(c.fileId)) {
                deletedPaths.add(entry.path());
                deletedSet.add(entry.path());
            } else if (c.kind == PathSafety.Kind.FOLDER && c.fileId != null
                    && affectedFolders.contains(c.fileId)
                    && layout.folderMarkerPath(c.fileId).equals(entry.path())) {
                deletedPaths.add(entry.path());
                deletedSet.add(entry.path());
            }
        }
        if (deletedPaths.isEmpty()) {
            throw new ItemNotFoundException("Folder " + id + " marker is missing from the tree");
        }
        List<TreeUpdate> updates = new ArrayList<>(deletedPaths.size() + 1);
        for (String path : deletedPaths) {
            updates.add(TreeUpdate.delete(path));
        }
        // GitHub create-tree 404s when the update empties the tree; keep the marker.
        boolean otherBlobRemains = false;
        for (GitTreeEntry entry : scan.snapshot.tree.entries()) {
            if (entry.isBlob() && !deletedSet.contains(entry.path())) {
                otherBlobRemains = true;
                break;
            }
        }
        if (!otherBlobRemains) {
            String markerPath = layout.prefix() + "/" + BOOTSTRAP_MARKER;
            String markerBlob = client.createBlob(ctx.owner(), ctx.repo(), BOOTSTRAP_CONTENT);
            updates.add(TreeUpdate.put(markerPath, markerBlob));
        }
        String commitSha = publish(ctx, "HubVault: delete folder " + id
                + (recursive ? " (recursive)" : ""), updates, CancellationToken.NONE);
        return new FolderDeleteResult(updates.size(), affectedFolders.size(),
                affectedItems.size(), commitSha);
    }

    /**
     * Moves a file into {@code folderId} (null = root) by rewriting only its
     * manifest (new folderId, same chunks/hashes/encryption) in one atomic commit.
     */
    public VaultItem moveItem(VaultContext ctx, FileId fileId, FileId folderId) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(fileId, "fileId");
        RepoLayout layout = ctx.layout();
        Scan scan = scan(ctx);
        if (scan.snapshot == null) {
            throw new ItemNotFoundException("File " + fileId + " was not found: branch has no commits");
        }
        VaultItem item = null;
        for (VaultItem candidate : scan.items) {
            if (candidate.fileId().equals(fileId)) {
                item = candidate;
                break;
            }
        }
        if (item == null) {
            throw new ItemNotFoundException("File " + fileId + " was not found");
        }
        if (folderId != null) {
            boolean found = false;
            for (VaultFolder f : scan.folders) {
                if (f.id().equals(folderId)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new ItemNotFoundException("Destination folder " + folderId
                        + " was not found");
            }
        }
        if (Objects.equals(item.folderId(), folderId)) {
            return item;
        }
        VaultManifest updated = item.manifest().withFolderId(folderId);
        String manifestBlob = client.createBlob(ctx.owner(), ctx.repo(),
                ManifestCodec.encodeUtf8(updated));
        publish(ctx, "HubVault: move " + fileId,
                Collections.singletonList(TreeUpdate.put(layout.manifestPath(fileId),
                        manifestBlob)),
                CancellationToken.NONE);
        return VaultItem.fromManifest(ctx.ref(), updated, manifestBlob);
    }

    // ----------------------------------------------------------------- delete

    /** Deletes a file's manifest and chunks in one atomic commit (manifest + chunks removed together). */
    public DeleteResult delete(VaultContext ctx, FileId id) {
        return delete(ctx, id, TransferListener.NONE, CancellationToken.NONE);
    }

    public DeleteResult delete(VaultContext ctx, FileId id, TransferListener listener,
                               CancellationToken cancel) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(id, "fileId");
        TransferListener events = listener == null ? TransferListener.NONE : listener;
        CancellationToken token = cancel == null ? CancellationToken.NONE : cancel;
        token.throwIfCancelled();
        events.onStage(TransferListener.Stage.DELETING);
        RepoLayout layout = ctx.layout();
        String manifestPath = layout.manifestPath(id);
        for (int attempt = 1; attempt <= publishAttempts; attempt++) {
            token.throwIfCancelled();
            RepoSnapshot snapshot = loadSnapshot(ctx);
            if (snapshot == null) {
                return DeleteResult.empty();
            }
            requireCompleteTree(snapshot.tree);
            List<String> chunks = new ArrayList<>();
            boolean manifestPresent = false;
            for (GitTreeEntry e : snapshot.tree.entries()) {
                if (!e.isBlob()) {
                    continue;
                }
                PathSafety.Classification c = PathSafety.classify(layout, e.path());
                if (c.fileId == null || !c.fileId.equals(id)) {
                    continue;
                }
                if (c.kind == PathSafety.Kind.CHUNK) {
                    chunks.add(e.path());
                } else if (c.kind == PathSafety.Kind.MANIFEST && manifestPath.equals(e.path())) {
                    manifestPresent = true;
                }
            }
            if (chunks.isEmpty() && !manifestPresent) {
                return DeleteResult.empty();
            }
            chunks.sort(Comparator.naturalOrder());
            List<TreeUpdate> updates = new ArrayList<>(chunks.size() + 2);
            for (String path : chunks) {
                updates.add(TreeUpdate.delete(path));
            }
            if (manifestPresent) {
                updates.add(TreeUpdate.delete(manifestPath));
            }
            // GitHub's create-tree endpoint answers 404 when a tree update would
            // leave a completely empty tree. If this delete removes the last blob
            // in the repository, keep the vault marker in the same commit.
            Set<String> removed = new HashSet<>(chunks);
            if (manifestPresent) {
                removed.add(manifestPath);
            }
            boolean otherBlobRemains = false;
            for (GitTreeEntry e : snapshot.tree.entries()) {
                if (e.isBlob() && !removed.contains(e.path())) {
                    otherBlobRemains = true;
                    break;
                }
            }
            if (!otherBlobRemains) {
                String markerPath = layout.prefix() + "/" + BOOTSTRAP_MARKER;
                String markerBlob = client.createBlob(ctx.owner(), ctx.repo(), BOOTSTRAP_CONTENT);
                updates.add(TreeUpdate.put(markerPath, markerBlob));
            }
            try {
                String baseTree = EMPTY_TREE_SHA.equals(snapshot.commit.treeSha())
                        ? null : snapshot.commit.treeSha();
                String treeSha = client.createTree(ctx.owner(), ctx.repo(), baseTree, updates);
                String commitSha = client.createCommit(ctx.owner(), ctx.repo(),
                        "HubVault: delete " + id, treeSha,
                        Collections.singletonList(snapshot.headSha));
                client.updateRef(ctx.owner(), ctx.repo(), ctx.branch(), commitSha);
                events.onStage(TransferListener.Stage.COMPLETED);
                return new DeleteResult(updates.size(), manifestPresent, commitSha);
            } catch (GitHubException.Conflict conflict) {
                if (attempt == publishAttempts) {
                    throw conflict;
                }
                backoff(attempt, token);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    // ---------------------------------------------------------------- publish

    private String publish(VaultContext ctx, String message, List<TreeUpdate> updates,
                           CancellationToken cancel) {
        for (int attempt = 1; attempt <= publishAttempts; attempt++) {
            cancel.throwIfCancelled();
            String head = ensureBranch(ctx);
            RepoSnapshot snapshot = loadSnapshot(ctx, head);
            if (snapshot == null) {
                throw new GitHubException.Conflict("Branch disappeared while publishing", 409);
            }
            try {
                String baseTree = EMPTY_TREE_SHA.equals(snapshot.commit.treeSha())
                        ? null : snapshot.commit.treeSha();
                String treeSha = client.createTree(ctx.owner(), ctx.repo(), baseTree, updates);
                String commitSha = client.createCommit(ctx.owner(), ctx.repo(), message, treeSha,
                        Collections.singletonList(snapshot.headSha));
                client.updateRef(ctx.owner(), ctx.repo(), ctx.branch(), commitSha);
                return commitSha;
            } catch (GitHubException.Conflict conflict) {
                if (attempt == publishAttempts) {
                    throw conflict;
                }
                backoff(attempt, cancel);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    /**
     * Returns the branch head commit SHA, bootstrapping an empty repository
     * through the Contents API when no ref exists yet. The bootstrap commit
     * contains a small marker file {@code <prefix>/.hubvault}; it is not a
     * manifest and is ignored by listing. Once any commit exists, the Git Data
     * API works normally.
     */
    private String ensureBranch(VaultContext ctx) {
        String head = client.getRef(ctx.owner(), ctx.repo(), ctx.branch());
        if (head != null) {
            return head;
        }
        String markerPath = ctx.layout().prefix() + "/" + BOOTSTRAP_MARKER;
        try {
            client.createFile(ctx.owner(), ctx.repo(), ctx.branch(), markerPath,
                    BOOTSTRAP_CONTENT, "HubVault: initialize vault storage");
        } catch (GitHubException.Conflict conflict) {
            // Another writer created the branch at the same moment.
            String retry = client.getRef(ctx.owner(), ctx.repo(), ctx.branch());
            if (retry != null) {
                return retry;
            }
            throw conflict;
        }
        String created = client.getRef(ctx.owner(), ctx.repo(), ctx.branch());
        if (created == null) {
            throw new GitHubException.InvalidResponse(
                    "Repository bootstrap did not create a branch", 0, null);
        }
        return created;
    }

    private void backoff(int failedAttempt, CancellationToken cancel) {
        long delay = Math.min(MAX_PUBLISH_BACKOFF_MS, 200L << Math.min(failedAttempt - 1, 10));
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TransferCancelledException();
        }
        cancel.throwIfCancelled();
    }

    // ---------------------------------------------------------------- snapshot

    private RepoSnapshot loadSnapshot(VaultContext ctx) {
        return loadSnapshot(ctx, client.getRef(ctx.owner(), ctx.repo(), ctx.branch()));
    }

    private RepoSnapshot loadSnapshot(VaultContext ctx, String head) {
        if (head == null) {
            return null;
        }
        GitCommit commit = client.getCommit(ctx.owner(), ctx.repo(), head);
        GitTree tree;
        if (EMPTY_TREE_SHA.equals(commit.treeSha())) {
            // GitHub's GET /git/trees/{sha} answers 404 for the canonical empty tree.
            tree = new GitTree(EMPTY_TREE_SHA, Collections.<GitTreeEntry>emptyList(), false);
        } else {
            tree = client.getTree(ctx.owner(), ctx.repo(), commit.treeSha(), true);
        }
        return new RepoSnapshot(head, commit, tree);
    }

    private static void requireCompleteTree(GitTree tree) {
        if (tree.isTruncated()) {
            throw new VaultException(VaultException.Code.STORAGE,
                    "GitHub truncated the recursive tree listing; the repository has too many "
                            + "entries to list safely. Use a dedicated repository or smaller prefix.");
        }
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static final class Scan {
        final RepoSnapshot snapshot;
        final List<VaultItem> items;
        final List<VaultFolder> folders;
        final List<String> skipped;

        Scan(RepoSnapshot snapshot, List<VaultItem> items, List<VaultFolder> folders,
             List<String> skipped) {
            this.snapshot = snapshot;
            this.items = items;
            this.folders = folders;
            this.skipped = skipped;
        }
    }

    private static final class RepoSnapshot {
        final String headSha;
        final GitCommit commit;
        final GitTree tree;

        RepoSnapshot(String headSha, GitCommit commit, GitTree tree) {
            this.headSha = headSha;
            this.commit = commit;
            this.tree = tree;
        }
    }

    private static final class ChunkOutcome {
        final boolean reused;

        ChunkOutcome(boolean reused) {
            this.reused = reused;
        }
    }

    private static final class StreamOutcome {
        final long bytes;
        final String sha256;

        StreamOutcome(long bytes, String sha256) {
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }
}
