package com.codyedwin.hubvault.core.vault;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.chunk.ChunkSink;
import com.codyedwin.hubvault.core.chunk.ChunkSources;
import com.codyedwin.hubvault.core.chunk.Sha256;
import com.codyedwin.hubvault.core.github.GitHubException;
import com.codyedwin.hubvault.core.github.InMemoryGitHubClient;
import com.codyedwin.hubvault.core.github.RepoInfo;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class VaultServiceTest {
    private static final String OWNER = "CodyEdwin";
    private static final String REPO = "hubvault";
    private static final int CHUNK = ChunkSize.MIN;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private InMemoryGitHubClient gh;
    private VaultRef ref;
    private VaultContext ctx;
    private MemoryUploadSessionStore store;
    private List<Long> sleeps;
    private VaultService service;

    @Before
    public void setUp() {
        gh = new InMemoryGitHubClient();
        gh.addRepo(OWNER, REPO, true);
        ref = VaultRef.of("Test Vault", OWNER, REPO, null, null);
        ctx = new VaultContext(ref, "ghp_unit_test_secret");
        store = new MemoryUploadSessionStore();
        sleeps = new ArrayList<>();
        service = new VaultService(gh, 4, sleeps::add,
                Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private UploadResult uploadBytes(byte[] data, String name, int chunkSize, boolean encrypt,
                                     char[] pass, int concurrency) {
        UploadOptions opts = new UploadOptions(name, "application/octet-stream", chunkSize,
                encrypt, pass, concurrency);
        return service.upload(ctx, ChunkSources.of(data), opts, store, TransferListener.NONE,
                CancellationToken.NONE);
    }

    private UploadResult uploadPlain(byte[] data, String name, int chunkSize) {
        return uploadBytes(data, name, chunkSize, false, null,
                UploadOptions.DEFAULT_BLOB_CONCURRENCY);
    }

    private UploadResult uploadEncrypted(byte[] data, String name, int chunkSize, char[] pass) {
        return uploadBytes(data, name, chunkSize, true, pass,
                UploadOptions.DEFAULT_BLOB_CONCURRENCY);
    }

    private static final class RecordingSink implements ChunkSink {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean finished;
        boolean aborted;
        int writes;
        boolean failOnWrite;

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            if (aborted || finished) {
                throw new IOException("closed");
            }
            writes++;
            if (failOnWrite) {
                throw new IOException("disk full");
            }
            bytes.write(buffer, offset, length);
        }

        @Override
        public void finish() {
            finished = true;
        }

        @Override
        public void abort() {
            aborted = true;
            bytes.reset();
        }
    }

    @Test
    public void plainUploadPublishesOneCommitWithManifestLastThenListDownloadVerifyDelete() throws Exception {
        byte[] data = randomBytes(CHUNK * 3 + 777, 42);
        UploadResult result = uploadPlain(data, "report.bin", CHUNK);

        VaultItem item = result.item();
        VaultManifest manifest = item.manifest();
        assertEquals("hubvault/1", manifest.format());
        assertEquals("report.bin", manifest.name());
        assertEquals(data.length, manifest.size());
        assertEquals(Sha256.hash(data), manifest.sha256());
        assertEquals(CHUNK, manifest.chunkSize());
        assertEquals(4, manifest.chunkCount());
        assertFalse(manifest.isEncrypted());
        assertEquals(777, manifest.chunk(3).size());
        assertNotNull(manifest.chunk(0).blob());
        assertEquals(4, result.uploadedChunks());
        assertEquals(0, result.reusedChunks());

        // Happy path: one tree, one commit, one ref update; no commit per chunk.
        assertEquals(1, gh.createCommitCalls.get());
        assertEquals(1, gh.updateRefCalls.get());
        assertEquals(0, gh.createRefCalls.get());
        assertEquals(1, gh.createFileCalls.get()); // empty-repo bootstrap marker
        assertEquals(1, gh.createTreeCalls.get());
        List<String> initialHistory = gh.commitHistory(OWNER, REPO, "main");
        assertEquals(2, initialHistory.size()); // bootstrap commit + upload commit
        assertEquals(result.commitSha(), initialHistory.get(1));
        assertEquals(Collections.singletonList(initialHistory.get(0)),
                gh.getCommit(OWNER, REPO, result.commitSha()).parentShas());
        // Manifest is the last tree entry.
        List<String> updates = gh.lastTreeUpdatePaths;
        assertEquals(5, updates.size());
        assertEquals(item.manifestPath(), updates.get(updates.size() - 1));
        for (int i = 0; i < 4; i++) {
            assertEquals(ref.layout().chunkPath(item.fileId(), i), updates.get(i));
        }
        // Layout on the repository.
        List<String> paths = gh.paths(OWNER, REPO, "main");
        assertTrue(paths.contains(item.manifestPath()));
        assertTrue(paths.contains(ref.layout().chunkPath(item.fileId(), 0)));
        assertTrue(paths.contains(ref.layout().chunkPath(item.fileId(), 3)));
        // Plain upload stores plaintext bytes as blobs.
        assertArrayEquals(Arrays.copyOfRange(data, 0, CHUNK),
                gh.readPath(OWNER, REPO, "main", ref.layout().chunkPath(item.fileId(), 0)));
        // No encryption metadata on a plaintext manifest.
        JSONObject raw = new JSONObject(ManifestCodec.encode(manifest));
        assertTrue(raw.isNull("encryption"));

        // List.
        LibraryListing listing = service.list(ctx);
        assertEquals(1, listing.items().size());
        assertTrue(listing.skipped().isEmpty());
        VaultItem listed = listing.items().get(0);
        assertEquals(item.fileId(), listed.fileId());
        assertEquals("report.bin", listed.name());
        assertEquals(data.length, listed.size());
        assertEquals(data.length, listed.storedSize());
        assertEquals(4, listed.chunkCount());
        assertEquals(manifest.createdAt(), listed.createdAt());
        assertFalse(listed.encrypted());
        assertEquals("hubvault/files/" + item.fileId() + "/manifest.json",
                listed.manifestPath());

        // Download to a real file sink and compare byte-for-byte.
        File out = tmp.newFile("restored.bin");
        DownloadResult dl = service.download(ctx, item.fileId(), new ChunkSink.FileSink(out),
                null, TransferListener.NONE, CancellationToken.NONE);
        assertEquals(data.length, dl.bytes());
        assertEquals(Sha256.hash(data), dl.sha256());
        assertEquals("report.bin", dl.name());
        assertArrayEquals(data, java.nio.file.Files.readAllBytes(out.toPath()));

        // Verify without writing.
        VerificationReport report = service.verify(ctx, item.fileId(), null,
                TransferListener.NONE, CancellationToken.NONE);
        assertEquals(data.length, report.bytesVerified());
        assertEquals(Sha256.hash(data), report.sha256());
        assertEquals(4, report.chunkCount());
        assertFalse(report.encrypted());

        // Delete atomically removes chunks + manifest in one commit.
        int commitsBefore = gh.totalCommits();
        DeleteResult deleted = service.delete(ctx, item.fileId());
        assertEquals(5, deleted.removedEntries());
        assertTrue(deleted.manifestRemoved());
        assertFalse(deleted.nothingToDelete());
        assertNotNull(deleted.commitSha());
        assertEquals(commitsBefore + 1, gh.totalCommits());
        assertFalse(gh.paths(OWNER, REPO, "main").contains(item.manifestPath()));
        for (int i = 0; i < 4; i++) {
            assertFalse(gh.paths(OWNER, REPO, "main")
                    .contains(ref.layout().chunkPath(item.fileId(), i)));
        }
        assertTrue(service.list(ctx).items().isEmpty());
        int commitsAfterDelete = gh.totalCommits();
        DeleteResult again = service.delete(ctx, item.fileId());
        assertTrue(again.nothingToDelete());
        assertEquals(0, again.removedEntries());
        assertNull(again.commitSha());
        assertEquals(commitsAfterDelete, gh.totalCommits());
    }

    @Test
    public void encryptedUploadRoundTripDetectsWrongPassphraseMissingPassphraseAndTamper()
            throws Exception {
        byte[] data = randomBytes(CHUNK + 1234, 7);
        char[] pass = "correct horse battery staple".toCharArray();
        UploadResult result = uploadEncrypted(data, "secret.bin", CHUNK, pass);
        VaultItem item = result.item();
        VaultManifest manifest = item.manifest();
        assertTrue(manifest.isEncrypted());
        assertEquals(2, manifest.chunkCount());
        assertEquals(CHUNK + 16, manifest.storedChunkSize(0));
        assertEquals(1234 + 16, manifest.storedChunkSize(1));
        assertEquals("AES-256-GCM", manifest.encryption().alg());
        assertEquals("PBKDF2WithHmacSHA256", manifest.encryption().kdf());
        assertEquals(210000, manifest.encryption().iterations());
        assertEquals(16, manifest.encryption().salt().length);
        assertEquals(8, manifest.encryption().noncePrefix().length);
        assertEquals(128, manifest.encryption().tagBits());
        assertEquals(data.length + 32, item.storedSize());

        // Stored chunk blobs are ciphertext + tag, not plaintext.
        byte[] stored0 = gh.readPath(OWNER, REPO, "main",
                ref.layout().chunkPath(item.fileId(), 0));
        assertEquals(CHUNK + 16, stored0.length);
        assertFalse(Arrays.equals(Arrays.copyOf(data, CHUNK),
                Arrays.copyOf(stored0, CHUNK)));

        RecordingSink sink = new RecordingSink();
        DownloadResult dl = service.download(ctx, item.fileId(), sink, pass,
                TransferListener.NONE, CancellationToken.NONE);
        assertArrayEquals(data, sink.bytes.toByteArray());
        assertTrue(sink.finished);
        assertFalse(sink.aborted);
        assertEquals(Sha256.hash(data), dl.sha256());
        VerificationReport report = service.verify(ctx, item.fileId(), pass,
                TransferListener.NONE, CancellationToken.NONE);
        assertTrue(report.encrypted());
        assertEquals(Sha256.hash(data), report.sha256());

        // Wrong passphrase: clear GCM error and aborted sink (no partial file).
        char[] wrong = "wrong passphrase".toCharArray();
        RecordingSink badSink = new RecordingSink();
        VaultException wrongEx = expectVault(VaultException.Code.ENCRYPTION,
                () -> service.download(ctx, item.fileId(), badSink, wrong,
                        TransferListener.NONE, CancellationToken.NONE));
        assertTrue(wrongEx.getMessage().contains("Wrong passphrase"));
        assertTrue(wrongEx.getMessage().contains("GCM authentication failed"));
        assertTrue(badSink.aborted);
        assertFalse(badSink.finished);
        assertFalse(wrongEx.getMessage().contains("wrong passphrase"));
        expectVault(VaultException.Code.ENCRYPTION,
                () -> service.verify(ctx, item.fileId(), wrong, TransferListener.NONE,
                        CancellationToken.NONE));

        // Missing passphrase.
        VaultException missing = expectVault(VaultException.Code.ENCRYPTION,
                () -> service.download(ctx, item.fileId(), new RecordingSink(), null,
                        TransferListener.NONE, CancellationToken.NONE));
        assertTrue(missing.getMessage().contains("encrypted"));
        expectVault(VaultException.Code.ENCRYPTION,
                () -> service.download(ctx, item.fileId(), new RecordingSink(), new char[0],
                        TransferListener.NONE, CancellationToken.NONE));

        // Tampered ciphertext in chunk 1 (last chunk) fails GCM authentication.
        String chunk1Path = ref.layout().chunkPath(item.fileId(), 1);
        gh.corruptBlobAt(OWNER, REPO, "main", chunk1Path, 5);
        RecordingSink tamperedSink = new RecordingSink();
        VaultException tampered = expectVault(VaultException.Code.ENCRYPTION,
                () -> service.download(ctx, item.fileId(), tamperedSink, pass,
                        TransferListener.NONE, CancellationToken.NONE));
        assertTrue(tampered.getMessage().contains("Chunk 1"));
        assertTrue(tampered.getMessage().contains("Wrong passphrase or tampered data"));
        assertTrue(tamperedSink.aborted);
        assertFalse(tamperedSink.finished);
    }

    @Test
    public void plainTamperMissingBlobSizeMismatchAndWholeFileMismatchAreDetected() throws Exception {
        byte[] data = randomBytes(CHUNK * 2 + 99, 11);
        UploadItem item = new UploadItem(uploadPlain(data, "plain.bin", CHUNK));
        String chunk1 = ref.layout().chunkPath(item.id, 1);

        // Corrupt one plaintext chunk byte -> chunk SHA-256 mismatch; sink aborted.
        byte[] originalChunk1 = gh.readPath(OWNER, REPO, "main", chunk1);
        gh.corruptBlobAt(OWNER, REPO, "main", chunk1, 17);
        RecordingSink sink = new RecordingSink();
        VaultException corrupt = expectVault(VaultException.Code.INTEGRITY,
                () -> service.download(ctx, item.id, sink, null, TransferListener.NONE,
                        CancellationToken.NONE));
        assertTrue(corrupt.getMessage().contains("Chunk 1 SHA-256 mismatch"));
        assertTrue(sink.aborted);
        assertFalse(sink.finished);
        // Earlier chunk 0 was already written before the failure; abort discards all of it.
        assertTrue(sink.bytes.size() == 0);
        expectVault(VaultException.Code.INTEGRITY,
                () -> service.verify(ctx, item.id, null, TransferListener.NONE,
                        CancellationToken.NONE));

        // Restore content, then truncate a blob -> stored size mismatch.
        gh.seedFile(OWNER, REPO, "main", chunk1, originalChunk1, "restore");
        gh.truncateBlobAt(OWNER, REPO, "main", chunk1, 10);
        VaultException size = expectVault(VaultException.Code.INTEGRITY,
                () -> service.verify(ctx, item.id, null, TransferListener.NONE,
                        CancellationToken.NONE));
        assertTrue(size.getMessage().contains("Chunk 1 stored size mismatch"));

        // Missing blob -> clear integrity error.
        gh.truncateBlobAt(OWNER, REPO, "main", chunk1, 0);
        gh.deleteBlobAt(OWNER, REPO, "main", chunk1);
        VaultException missing = expectVault(VaultException.Code.INTEGRITY,
                () -> service.verify(ctx, item.id, null, TransferListener.NONE,
                        CancellationToken.NONE));
        assertTrue(missing.getMessage().contains("Chunk 1 is missing"));

        // Restore valid chunk bytes and manifest, then tamper the whole-file hash in the manifest.
        gh.seedFile(OWNER, REPO, "main", chunk1, originalChunk1, "restore chunk");
        VaultManifest good = service.fetchManifest(ctx, item.id);
        List<com.codyedwin.hubvault.core.manifest.ChunkEntry> entries =
                new ArrayList<>(good.chunks());
        VaultManifest badWhole = new VaultManifest(VaultManifest.FORMAT, good.id(), good.name(),
                good.mime(), good.size(), "0".repeat(64), good.chunkSize(), good.chunkCount(),
                good.createdAt(), entries, null);
        gh.seedFile(OWNER, REPO, "main", item.item.manifestPath(),
                ManifestCodec.encodeUtf8(badWhole), "tamper whole hash");
        RecordingSink wholeSink = new RecordingSink();
        VaultException whole = expectVault(VaultException.Code.INTEGRITY,
                () -> service.download(ctx, item.id, wholeSink, null, TransferListener.NONE,
                        CancellationToken.NONE));
        assertTrue(whole.getMessage().contains("Whole-file SHA-256 mismatch"));
        assertTrue(wholeSink.aborted);

        // Invalid stored manifest JSON is skipped by list and rejected by fetch/verify.
        gh.seedFile(OWNER, REPO, "main", item.item.manifestPath(),
                "{not valid manifest".getBytes(StandardCharsets.UTF_8), "corrupt manifest");
        LibraryListing listing = service.list(ctx);
        assertTrue(listing.items().isEmpty());
        assertEquals(1, listing.skipped().size());
        assertTrue(listing.skipped().get(0).contains("invalid manifest"));
        expectVault(VaultException.Code.INTEGRITY,
                () -> service.verify(ctx, item.id, null, TransferListener.NONE,
                        CancellationToken.NONE));
    }

    @Test
    public void emptyFileAndUnicodeNamesRoundTripPlainAndEncrypted() throws Exception {
        byte[] empty = new byte[0];
        String shaEmpty = Sha256.hash(empty);
        for (boolean enc : new boolean[] {false, true}) {
            char[] pass = enc ? "empty file pass".toCharArray() : null;
            String name = enc ? "空のファイル 🚀.bin" : "фото-файл-家族.bin";
            UploadResult r = uploadBytes(empty, name, CHUNK, enc, pass,
                    UploadOptions.DEFAULT_BLOB_CONCURRENCY);
            VaultManifest m = r.manifest();
            assertEquals(0, m.size());
            assertEquals(1, m.chunkCount());
            assertEquals(0, m.chunk(0).size());
            assertEquals(shaEmpty, m.sha256());
            assertEquals(shaEmpty, m.chunk(0).sha256());
            assertEquals(name, m.name());
            assertEquals(enc, m.isEncrypted());
            String chunkPath = ref.layout().chunkPath(r.item().fileId(), 0);
            int storedLen = gh.readPath(OWNER, REPO, "main", chunkPath).length;
            assertEquals(enc ? 16 : 0, storedLen);

            RecordingSink sink = new RecordingSink();
            DownloadResult dl = service.download(ctx, r.item().fileId(), sink, pass,
                    TransferListener.NONE, CancellationToken.NONE);
            assertEquals(0, dl.bytes());
            assertEquals(0, sink.bytes.size());
            assertEquals(shaEmpty, dl.sha256());
            assertEquals(name, dl.name());
            assertTrue(sink.finished);
            assertEquals(enc ? 16 : 0, r.item().storedSize());
        }
        LibraryListing listing = service.list(ctx);
        assertEquals(2, listing.items().size());
        List<String> names = Arrays.asList(listing.items().get(0).name(),
                listing.items().get(1).name());
        assertTrue(names.contains("空のファイル 🚀.bin"));
        assertTrue(names.contains("фото-файл-家族.bin"));
    }

    @Test
    public void resumedUploadReusesUploadedChunksAndKeepsCiphertextIdentical() {
        int count = 5;
        byte[] data = randomBytes(CHUNK * count, 99);
        char[] pass = "resume passphrase".toCharArray();
        gh.failBlobOnCall = 4; // fourth blob upload fails once
        gh.failBlobTimes = 1;
        UploadOptions opts = new UploadOptions("resume.bin", "application/octet-stream", CHUNK,
                true, pass, 2);
        try {
            service.upload(ctx, ChunkSources.of(data), opts, store, TransferListener.NONE,
                    CancellationToken.NONE);
            fail("Expected simulated mid-upload failure");
        } catch (GitHubException.Server expected) {
            assertTrue(expected.getMessage().contains("simulated"));
        }
        assertEquals(0, gh.createCommitCalls.get());
        assertEquals(1, store.size());
        String idText = store.fileIds().iterator().next();
        UploadSession saved = store.load(idText);
        int uploadedBefore = saved.uploadedChunks();
        assertTrue("Expected at least one chunk uploaded before failure, got " + uploadedBefore,
                uploadedBefore >= 1 && uploadedBefore < count);
        assertFalse(saved.isPublished());
        assertNull(saved.manifestJson());
        com.codyedwin.hubvault.core.layout.FileId id = saved.fileId();
        assertTrue(saved.encrypted());
        assertNull(saved.plaintextSha256());
        List<String> blobBefore = new ArrayList<>(Collections.nCopies(count, (String) null));
        List<byte[]> bytesBefore = new ArrayList<>(Collections.nCopies(count, (byte[]) null));
        // Determine uploaded indexes and record their blob shas + ciphertext bytes.
        List<Integer> uploadedIndexes = new ArrayList<>();
        // Read the persisted snapshot JSON to capture chunk blob shas.
        JSONObject snap = new JSONObject(saved.toJson());
        org.json.JSONArray chunks = snap.getJSONArray("chunks");
        for (int i = 0; i < count; i++) {
            JSONObject c = chunks.getJSONObject(i);
            if (!c.isNull("blob")) {
                uploadedIndexes.add(i);
                String blobSha = c.getString("blob");
                blobBefore.set(i, blobSha);
                bytesBefore.set(i, gh.getBlob(OWNER, REPO, blobSha));
            }
        }
        assertEquals(uploadedBefore, uploadedIndexes.size());
        // The bootstrap commit exists, but no chunk or manifest path is published yet.
        for (int i = 0; i < count; i++) {
            assertFalse(gh.paths(OWNER, REPO, "main")
                    .contains(ref.layout().chunkPath(id, i)));
        }
        assertFalse(gh.paths(OWNER, REPO, "main").contains(ref.layout().manifestPath(id)));
        assertEquals(1, gh.commitHistory(OWNER, REPO, "main").size()); // bootstrap only
        // Salt and nonce prefix are persisted for resume.
        assertNotNull(saved.salt());
        assertNotNull(saved.noncePrefix());
        assertNotNull(saved.keyVerifier());

        // Wrong passphrase is rejected before any network work on resume.
        int blobCallsBeforeWrong = gh.createBlobCalls.get();
        expectVault(VaultException.Code.ENCRYPTION,
                () -> service.resumeUpload(ctx, ChunkSources.of(data), saved,
                        "wrong".toCharArray(), 2, store, TransferListener.NONE,
                        CancellationToken.NONE));
        assertEquals(blobCallsBeforeWrong, gh.createBlobCalls.get());

        // Resume with the right passphrase and the persisted session JSON (simulates restart).
        UploadSession reloaded = store.load(idText);
        List<String> events = new ArrayList<>();
        TransferListener listener = new TransferListener() {
            @Override
            public void onChunkReused(int index, int chunkCount) {
                events.add("reused:" + index);
            }
        };
        UploadResult result = service.resumeUpload(ctx, ChunkSources.of(data), reloaded, pass, 2,
                store, listener, CancellationToken.NONE);
        assertEquals(id, result.item().fileId());
        assertEquals(uploadedIndexes.size(), result.reusedChunks());
        assertEquals(count - uploadedIndexes.size(), result.uploadedChunks());
        assertEquals(uploadedIndexes.size(), events.size());
        assertEquals(1, gh.createCommitCalls.get());
        assertEquals(1, gh.createTreeCalls.get());
        // Reused chunks kept the exact same blob SHA and ciphertext bytes.
        for (int i : uploadedIndexes) {
            String chunkPath = ref.layout().chunkPath(id, i);
            assertArrayEquals("Ciphertext changed for chunk " + i,
                    bytesBefore.get(i), gh.readPath(OWNER, REPO, "main", chunkPath));
            assertEquals(blobBefore.get(i), result.manifest().chunk(i).blob());
        }
        // Decryptable with the original passphrase.
        RecordingSink sink = new RecordingSink();
        service.download(ctx, id, sink, pass, TransferListener.NONE, CancellationToken.NONE);
        assertArrayEquals(data, sink.bytes.toByteArray());
        // Resuming a published session is a no-op.
        int blobsAfter = gh.createBlobCalls.get();
        int commitsAfter = gh.createCommitCalls.get();
        UploadSession published = store.load(idText);
        assertTrue(published.isPublished());
        UploadResult again = service.resumeUpload(ctx, ChunkSources.of(data), published, pass, 2,
                store, TransferListener.NONE, CancellationToken.NONE);
        assertEquals(count, again.reusedChunks());
        assertEquals(0, again.uploadedChunks());
        assertEquals(result.commitSha(), again.commitSha());
        assertEquals(blobsAfter, gh.createBlobCalls.get());
        assertEquals(commitsAfter, gh.createCommitCalls.get());
    }

    @Test
    public void resumeAfterPublishOutageReusesAllChunksAndDetectsChangedSource() {
        byte[] data = randomBytes(CHUNK * 2 + 10, 5);
        gh.seedFile(OWNER, REPO, "main", "README.md",
                "seed".getBytes(StandardCharsets.UTF_8), "initial commit");
        gh.failUpdateRefWithServerOnce = true;
        try {
            uploadPlain(data, "publish-fail.bin", CHUNK);
            fail("Expected simulated publish outage");
        } catch (GitHubException.Server expected) {
        }
        assertEquals(1, store.size());
        String idText = store.fileIds().iterator().next();
        UploadSession session = store.load(idText);
        assertTrue(session.uploadedChunks() == 3);
        assertNotNull(session.manifestJson());
        assertNotNull(session.manifestBlobSha());
        assertFalse(session.isPublished());
        assertEquals(Sha256.hash(data), session.plaintextSha256());
        int blobsBefore = gh.createBlobCalls.get();

        // Changed source of the same size is detected via the persisted whole-file hash.
        byte[] changed = data.clone();
        changed[0] ^= 0x7f;
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.resumeUpload(ctx, ChunkSources.of(changed), session, null, 2,
                        store, TransferListener.NONE, CancellationToken.NONE));

        // Original source resumes, reuses every chunk and manifest blob, publishes once.
        UploadResult result = service.resumeUpload(ctx, ChunkSources.of(data), session, null, 2,
                store, TransferListener.NONE, CancellationToken.NONE);
        assertEquals(0, result.uploadedChunks());
        assertEquals(3, result.reusedChunks());
        assertEquals(blobsBefore, gh.createBlobCalls.get());
        assertTrue(service.list(ctx).items().stream()
                .anyMatch(i -> i.fileId().equals(session.fileId())));
    }

    @Test
    public void conflictOnUpdateRefRebasesOnFreshHeadAndPreservesConcurrentData() throws Exception {
        gh.seedFile(OWNER, REPO, "main", "README.md",
                "seed".getBytes(StandardCharsets.UTF_8), "initial commit");
        gh.conflictOnceOnUpdateRef = true;
        byte[] data = randomBytes(CHUNK * 2 + 3, 123);
        UploadResult result = uploadPlain(data, "conflict.bin", CHUNK);

        // Attempt 1 built an orphan commit, saw the concurrent writer, and retried.
        assertEquals(1, sleeps.size());
        assertEquals(Long.valueOf(200), sleeps.get(0));
        // seed + orphan + concurrent + rebased final commit
        assertEquals(4, gh.createCommitCalls.get());
        List<String> history = gh.commitHistory(OWNER, REPO, "main");
        assertEquals(3, history.size());
        assertEquals(result.commitSha(), history.get(history.size() - 1));
        String head = gh.getRef(OWNER, REPO, "main");
        assertEquals(result.commitSha(), head);
        com.codyedwin.hubvault.core.github.GitCommit commit =
                gh.getCommit(OWNER, REPO, result.commitSha());
        assertEquals(Collections.singletonList(history.get(1)), commit.parentShas());
        assertTrue(gh.paths(OWNER, REPO, "main").contains("README.md"));

        // The concurrent writer's file survived and our item is listed + download-verified.
        List<String> paths = gh.paths(OWNER, REPO, "main");
        assertTrue(paths.stream().anyMatch(p -> p.startsWith("concurrent/")));
        assertTrue(paths.contains(result.item().manifestPath()));
        LibraryListing listing = service.list(ctx);
        boolean found = false;
        for (VaultItem item : listing.items()) {
            if (item.fileId().equals(result.item().fileId())) {
                found = true;
                RecordingSink sink = new RecordingSink();
                service.download(ctx, item.fileId(), sink, null, TransferListener.NONE,
                        CancellationToken.NONE);
                assertArrayEquals(data, sink.bytes.toByteArray());
            }
        }
        assertTrue(found);
    }

    @Test
    public void emptyRepositoryBootstrapAndUpdateRefConflictAreHandled() {
        // First upload into a repo with no commits bootstraps the branch through
        // the Contents API, then publishes the file as the next commit.
        byte[] first = randomBytes(CHUNK + 1, 1);
        UploadResult r1 = uploadPlain(first, "first.bin", CHUNK);
        assertEquals(1, gh.createFileCalls.get());
        assertEquals(0, gh.createRefCalls.get());
        assertEquals(1, gh.updateRefCalls.get());
        assertEquals(2, gh.commitHistory(OWNER, REPO, "main").size());
        List<String> h1 = gh.commitHistory(OWNER, REPO, "main");
        assertEquals(r1.commitSha(), h1.get(1));
        assertEquals(Collections.singletonList(h1.get(0)),
                gh.getCommit(OWNER, REPO, r1.commitSha()).parentShas());
        assertTrue(gh.paths(OWNER, REPO, "main")
                .contains(ref.layout().prefix() + "/" + VaultService.BOOTSTRAP_MARKER));
        assertEquals(1, service.list(ctx).items().size());

        // A second upload on the same non-empty repo does not bootstrap again.
        uploadPlain(randomBytes(CHUNK, 2), "second.bin", CHUNK);
        assertEquals(1, gh.createFileCalls.get());
        assertEquals(2, gh.updateRefCalls.get());
        assertEquals(3, gh.commitHistory(OWNER, REPO, "main").size());

        // Bootstrap followed by a ref conflict: retry re-parents on the fresh head.
        InMemoryGitHubClient gh2 = new InMemoryGitHubClient();
        gh2.addRepo(OWNER, REPO, true);
        VaultService svc2 = new VaultService(gh2, 4, m -> { },
                Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));
        gh2.conflictOnceOnUpdateRef = true;
        UploadResult r2 = svc2.upload(ctx, ChunkSources.of(first),
                new UploadOptions("race.bin", null, CHUNK, false, null, 2), store,
                TransferListener.NONE, CancellationToken.NONE);
        assertEquals(1, gh2.createFileCalls.get());
        assertEquals(2, gh2.updateRefCalls.get()); // one conflict + one success
        List<String> history = gh2.commitHistory(OWNER, REPO, "main");
        assertEquals(3, history.size()); // bootstrap, concurrent, rebased upload
        assertEquals(r2.commitSha(), gh2.getRef(OWNER, REPO, "main"));
        assertEquals(Collections.singletonList(history.get(1)),
                gh2.getCommit(OWNER, REPO, r2.commitSha()).parentShas());
        List<String> paths = gh2.paths(OWNER, REPO, "main");
        assertTrue(paths.stream().anyMatch(p -> p.startsWith("concurrent/")));
        assertTrue(paths.contains(r2.item().manifestPath()));
        // List still finds the uploaded file after the race (bootstrap marker ignored).
        assertEquals(1, svc2.list(ctx).items().size());

        // Publish exhaustion surfaces the Conflict.
        InMemoryGitHubClient gh3 = new InMemoryGitHubClient();
        gh3.addRepo(OWNER, REPO, true);
        gh3.conflictOnceOnUpdateRef = true;
        VaultService oneAttempt = new VaultService(gh3, 1, m -> { },
                Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));
        try {
            oneAttempt.upload(ctx, ChunkSources.of(first),
                    new UploadOptions("x.bin", null, CHUNK, false, null, 2), store,
                    TransferListener.NONE, CancellationToken.NONE);
            fail("Expected conflict");
        } catch (GitHubException.Conflict expected) {
        }
    }

    @Test
    public void blobUploadsAreBoundedAndNoCommitPerChunk() {
        gh.blobDelayMs = 25;
        byte[] data = randomBytes(CHUNK * 6, 31);
        UploadResult result = uploadBytes(data, "bounded.bin", CHUNK, false, null, 3);
        assertEquals(6, result.manifest().chunkCount());
        assertTrue("Expected concurrent uploads, max was " + gh.maxConcurrentBlobCalls,
                gh.maxConcurrentBlobCalls >= 2);
        assertTrue("Concurrency must stay bounded, max was " + gh.maxConcurrentBlobCalls,
                gh.maxConcurrentBlobCalls <= 3);
        assertEquals(1, gh.createCommitCalls.get());
        assertEquals(1, gh.updateRefCalls.get());
        assertEquals(0, gh.createRefCalls.get());
        assertEquals(1, gh.createFileCalls.get()); // empty-repo bootstrap marker
        assertEquals(1, gh.createTreeCalls.get());
        List<String> initialHistory = gh.commitHistory(OWNER, REPO, "main");
        assertEquals(2, initialHistory.size()); // bootstrap commit + upload commit
        assertEquals(result.commitSha(), initialHistory.get(1));
        assertEquals(Collections.singletonList(initialHistory.get(0)),
                gh.getCommit(OWNER, REPO, result.commitSha()).parentShas());

        // A second upload with concurrency 2 (upload + manifest blob) stays bounded
        // and uses a fast-forward ref update on the existing branch.
        gh.maxConcurrentBlobCalls = 0;
        uploadBytes(randomBytes(CHUNK * 4, 32), "bounded2.bin", CHUNK, false, null, 2);
        assertTrue(gh.maxConcurrentBlobCalls <= 2);
        assertEquals(2, gh.createCommitCalls.get());
        assertEquals(2, gh.updateRefCalls.get());
        assertEquals(0, gh.createRefCalls.get());
        assertEquals(1, gh.createFileCalls.get());
    }

    @Test
    public void deleteIsScopedToTheRequestedIdAndKeepsOtherFiles() throws Exception {
        byte[] a = randomBytes(CHUNK + 10, 101);
        byte[] b = randomBytes(CHUNK + 20, 102);
        UploadResult ra = uploadPlain(a, "a.bin", CHUNK);
        UploadResult rb = uploadEncrypted(b, "b.bin", CHUNK, "b-pass".toCharArray());
        assertEquals(2, service.list(ctx).items().size());

        // Delete a non-existent id: no commit.
        int commitsBefore = gh.totalCommits();
        DeleteResult none = service.delete(ctx, FileId.random());
        assertTrue(none.nothingToDelete());
        assertEquals(commitsBefore, gh.totalCommits());

        DeleteResult da = service.delete(ctx, ra.item().fileId());
        assertTrue(da.manifestRemoved());
        assertEquals(3, da.removedEntries()); // 2 chunks + manifest
        LibraryListing remaining = service.list(ctx);
        assertEquals(1, remaining.items().size());
        assertEquals(rb.item().fileId(), remaining.items().get(0).fileId());
        for (int i = 0; i < 3; i++) {
            assertFalse(gh.paths(OWNER, REPO, "main").contains(ref.layout().chunkPath(
                    ra.item().fileId(), i)));
        }
        // The other file still downloads untouched.
        RecordingSink sink = new RecordingSink();
        service.download(ctx, rb.item().fileId(), sink, "b-pass".toCharArray(),
                TransferListener.NONE, CancellationToken.NONE);
        assertArrayEquals(b, sink.bytes.toByteArray());

        // Delete on an empty repository is a no-op.
        InMemoryGitHubClient empty = new InMemoryGitHubClient();
        empty.addRepo(OWNER, REPO, true);
        VaultService emptySvc = new VaultService(empty);
        DeleteResult emptyResult = emptySvc.delete(ctx, FileId.random());
        assertTrue(emptyResult.nothingToDelete());
        assertEquals(0, empty.totalCommits());
    }

    @Test
    public void manifestIdsAreNeverTrustedForPathsOrDeletion() throws Exception {
        byte[] a = randomBytes(CHUNK + 5, 201);
        byte[] b = randomBytes(CHUNK + 6, 202);
        UploadResult ra = uploadPlain(a, "a.bin", CHUNK);
        UploadResult rb = uploadPlain(b, "b.bin", CHUNK);

        // Replace a's manifest content with a valid manifest claiming b's id.
        VaultManifest ma = service.fetchManifest(ctx, ra.item().fileId());
        VaultManifest lying = new VaultManifest(ma.format(), rb.item().fileId(), ma.name(),
                ma.mime(), ma.size(), ma.sha256(), ma.chunkSize(), ma.chunkCount(),
                ma.createdAt(), ma.chunks(), null);
        gh.seedFile(OWNER, REPO, "main", ra.item().manifestPath(),
                ManifestCodec.encodeUtf8(lying), "path-confusion manifest");

        LibraryListing listing = service.list(ctx);
        assertEquals(1, listing.items().size());
        assertEquals(rb.item().fileId(), listing.items().get(0).fileId());
        assertEquals(1, listing.skipped().size());
        assertTrue(listing.skipped().get(0).contains("manifest id does not match path"));
        expectVault(VaultException.Code.INTEGRITY,
                () -> service.fetchManifest(ctx, ra.item().fileId()));

        // Deleting a by its real path id must not delete b's files even though the
        // manifest at a's path claims b's id.
        DeleteResult deleted = service.delete(ctx, ra.item().fileId());
        assertTrue(deleted.manifestRemoved());
        assertEquals(3, deleted.removedEntries());
        LibraryListing after = service.list(ctx);
        assertEquals(1, after.items().size());
        assertEquals(rb.item().fileId(), after.items().get(0).fileId());
        RecordingSink sink = new RecordingSink();
        service.download(ctx, rb.item().fileId(), sink, null, TransferListener.NONE,
                CancellationToken.NONE);
        assertArrayEquals(b, sink.bytes.toByteArray());
        for (int i = 0; i < 2; i++) {
            assertTrue(gh.paths(OWNER, REPO, "main").contains(
                    ref.layout().chunkPath(rb.item().fileId(), i)));
        }
    }

    @Test
    public void emptyTreeHeadIsHandledWithoutFetchingTheCanonicalEmptyTree() throws Exception {
        InMemoryGitHubClient emptyTree = new InMemoryGitHubClient();
        emptyTree.addRepo(OWNER, REPO, true);
        emptyTree.createFile(OWNER, REPO, "main", "temp.txt", new byte[] {1}, "seed");
        emptyTree.commitEmptyTree(OWNER, REPO, "main", "delete everything");
        VaultService svc = new VaultService(emptyTree, 5, m -> { },
                Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));

        // Fake mirrors GitHub: getTree(EMPTY_TREE_SHA) is a 404, so listing must not call it.
        int treeCallsBefore = emptyTree.getTreeCalls.get();
        LibraryListing listed = svc.list(ctx);
        assertTrue(listed.items().isEmpty());
        assertTrue(listed.skipped().isEmpty());
        assertEquals(treeCallsBefore, emptyTree.getTreeCalls.get());
        assertTrue(svc.delete(ctx, FileId.random()).nothingToDelete());
        expectVault(VaultException.Code.NOT_FOUND, () -> svc.fetchManifest(ctx, FileId.random()));

        // Next upload uses no base tree for the empty tree and parents on the empty commit.
        String emptyHead = emptyTree.getRef(OWNER, REPO, "main");
        byte[] b = randomBytes(CHUNK + 9, 302);
        UploadResult rb = svc.upload(ctx, ChunkSources.of(b),
                new UploadOptions("after-empty.bin", null, CHUNK, false, null, 2), store,
                TransferListener.NONE, CancellationToken.NONE);
        assertEquals(Collections.singletonList(emptyHead),
                emptyTree.getCommit(OWNER, REPO, rb.commitSha()).parentShas());
        LibraryListing after = svc.list(ctx);
        assertEquals(1, after.items().size());
        assertEquals("after-empty.bin", after.items().get(0).name());
        RecordingSink sink = new RecordingSink();
        svc.download(ctx, rb.item().fileId(), sink, null, TransferListener.NONE,
                CancellationToken.NONE);
        assertArrayEquals(b, sink.bytes.toByteArray());
    }

    @Test
    public void verifyRepositoryPushPermissionAndArchivedState() {
        RepoInfo ok = service.checkRepository(ctx);
        assertTrue(ok.canPush());

        InMemoryGitHubClient readOnly = new InMemoryGitHubClient();
        readOnly.addRepo(OWNER, REPO, false);
        GitHubException.Forbidden noPush = expectThrows(GitHubException.Forbidden.class,
                () -> new VaultService(readOnly).checkRepository(ctx));
        assertTrue(noPush.getMessage().contains("push permission"));

        InMemoryGitHubClient archived = new InMemoryGitHubClient();
        archived.addRepo(new RepoInfo(OWNER, REPO, "main", true, true, true, true));
        GitHubException.Forbidden arch = expectThrows(GitHubException.Forbidden.class,
                () -> new VaultService(archived).checkRepository(ctx));
        assertTrue(arch.getMessage().contains("archived"));

        GitHubException.NotFound missing = expectThrows(GitHubException.NotFound.class,
                () -> new VaultService(new InMemoryGitHubClient()).checkRepository(ctx));
        assertNotNull(missing);
    }

    @Test
    public void transferCancellationAndSinkFailuresAbortCleanly() throws Exception {
        CancellationToken cancelled = () -> true;
        int blobsBefore = gh.createBlobCalls.get();
        expectThrows(TransferCancelledException.class,
                () -> service.upload(ctx, ChunkSources.of(randomBytes(10, 1)),
                        new UploadOptions("x.bin", null, CHUNK, false, null, 2), store,
                        TransferListener.NONE, cancelled));
        assertEquals(blobsBefore, gh.createBlobCalls.get());

        UploadResult r = uploadPlain(randomBytes(CHUNK + 3, 2), "cancel.bin", CHUNK);
        expectThrows(TransferCancelledException.class,
                () -> service.verify(ctx, r.item().fileId(), null, TransferListener.NONE,
                        cancelled));
        expectThrows(TransferCancelledException.class,
                () -> service.delete(ctx, r.item().fileId(), TransferListener.NONE, cancelled));
        assertEquals(1, service.list(ctx).items().size());

        // Output write failure aborts the sink and reports VaultException.IO.
        RecordingSink failingSink = new RecordingSink();
        failingSink.failOnWrite = true;
        VaultException io = expectVault(VaultException.Code.IO,
                () -> service.download(ctx, r.item().fileId(), failingSink, null,
                        TransferListener.NONE, CancellationToken.NONE));
        assertTrue(io.getMessage().contains("Writing the output failed"));
        assertTrue(failingSink.aborted);

        // File sink deletes partial output when a download fails mid-way.
        byte[] full = gh.readPath(OWNER, REPO, "main",
                ref.layout().chunkPath(r.item().fileId(), 1));
        gh.corruptBlobAt(OWNER, REPO, "main",
                ref.layout().chunkPath(r.item().fileId(), 1), 0);
        File partial = new File(tmp.getRoot(), "partial-out.bin");
        ChunkSink.FileSink fileSink = new ChunkSink.FileSink(partial);
        expectVault(VaultException.Code.INTEGRITY,
                () -> service.download(ctx, r.item().fileId(), fileSink, null,
                        TransferListener.NONE, CancellationToken.NONE));
        assertFalse("Partial output must be deleted", partial.exists());
        // Restore for sanity.
        gh.seedFile(OWNER, REPO, "main",
                ref.layout().chunkPath(r.item().fileId(), 1), full, "restore");
        service.verify(ctx, r.item().fileId(), null, TransferListener.NONE,
                CancellationToken.NONE);
    }

    @Test
    public void uploadSessionSerializationAndOptionsValidation() {
        byte[] data = randomBytes(CHUNK + 1, 3);
        UploadResult r = uploadPlain(data, "session.bin", CHUNK);
        UploadSession published = store.load(r.item().fileId().toString());
        assertNotNull(published);
        assertTrue(published.isPublished());
        assertEquals(r.commitSha(), published.commitSha());
        assertEquals(2, published.uploadedChunks());
        assertEquals(data.length, published.uploadedStoredBytes());
        String json = published.toJson();
        UploadSession parsed = UploadSession.parse(json);
        assertEquals(json, parsed.toJson());
        assertEquals(published.fileId(), parsed.fileId());
        assertEquals(published.name(), parsed.name());
        assertEquals(published.mime(), parsed.mime());
        assertEquals(published.fileSize(), parsed.fileSize());
        assertEquals(published.chunkSize(), parsed.chunkSize());
        assertEquals(published.chunkCount(), parsed.chunkCount());
        assertEquals(published.createdAt(), parsed.createdAt());
        assertEquals(published.encrypted(), parsed.encrypted());
        assertEquals(published.manifestJson(), parsed.manifestJson());
        assertEquals(published.manifestBlobSha(), parsed.manifestBlobSha());
        assertEquals(published.commitSha(), parsed.commitSha());

        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(""));
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse("not json"));
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse("{}"));
        JSONObject badFormat = new JSONObject(json);
        badFormat.put("format", "hubvault-upload/2");
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(badFormat.toString()));
        JSONObject badCount = new JSONObject(json);
        badCount.put("chunkCount", 9);
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(badCount.toString()));
        JSONObject badChunk = new JSONObject(json);
        badChunk.getJSONArray("chunks").getJSONObject(0).put("size", 99);
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(badChunk.toString()));
        JSONObject partial = new JSONObject(json);
        partial.getJSONArray("chunks").getJSONObject(0).put("blob", JSONObject.NULL);
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(partial.toString()));
        JSONObject badSha = new JSONObject(json);
        badSha.getJSONArray("chunks").getJSONObject(0).put("sha256", "xyz");
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(badSha.toString()));
        JSONObject encMissing = new JSONObject(json);
        encMissing.put("encrypted", true);
        expectVault(VaultException.Code.INVALID_INPUT, () -> UploadSession.parse(encMissing.toString()));
        JSONObject plainWithSalt = new JSONObject(json);
        plainWithSalt.put("salt", "AAAAAAAAAAAAAAAAAAAAAA");
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> UploadSession.parse(plainWithSalt.toString()));

        // Options validation.
        expectIllegal(() -> new UploadOptions("", null, CHUNK, false, null, 3));
        expectIllegal(() -> new UploadOptions("a\nb", null, CHUNK, false, null, 3));
        expectIllegal(() -> new UploadOptions("a", null, 12345, false, null, 3));
        expectIllegal(() -> new UploadOptions("a", null, CHUNK, true, null, 3));
        expectIllegal(() -> new UploadOptions("a", null, CHUNK, true, new char[0], 3));
        expectIllegal(() -> new UploadOptions("a", null, CHUNK, false, null, 1));
        expectIllegal(() -> new UploadOptions("a", null, CHUNK, false, null, 5));
        assertTrue(new UploadOptions("a", null, CHUNK, false, null, 4).mime()
                .equals("application/octet-stream"));
        // Empty / mismatched session source is rejected.
        UploadSession fresh = UploadSession.create(FileId.random(), "f.bin", "x/y", 10, CHUNK,
                null, null, null, "2026-12-23T12:00:00Z");
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.resumeUpload(ctx, ChunkSources.of(new byte[11]), fresh, null, 2,
                        store, TransferListener.NONE, CancellationToken.NONE));
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.resumeUpload(ctx, ChunkSources.of(new byte[10]), fresh, null, 1,
                        store, TransferListener.NONE, CancellationToken.NONE));
        assertTrue(store.size() == 1); // failed uploads that never created a session did not add
    }

    // ------------------------------------------------------------------ helpers

    private static final class UploadItem {
        final FileId id;
        final VaultItem item;

        UploadItem(UploadResult r) {
            this.id = r.item().fileId();
            this.item = r.item();
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static VaultException expectVault(VaultException.Code code, ThrowingRunnable r) {
        try {
            r.run();
            fail("Expected VaultException " + code);
            return null;
        } catch (VaultException e) {
            assertEquals("Unexpected message: " + e.getMessage(), code, e.code());
            return e;
        } catch (Exception e) {
            throw new AssertionError("Expected VaultException " + code + " but got " + e, e);
        }
    }

    private static <T extends Throwable> T expectThrows(Class<T> type, ThrowingRunnable r) {
        try {
            r.run();
            fail("Expected " + type.getSimpleName());
            return null;
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
            throw new AssertionError("Expected " + type.getSimpleName() + " but got " + t, t);
        }
    }

    private static void expectIllegal(Runnable r) {
        try {
            r.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
