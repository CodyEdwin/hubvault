package com.codyedwin.hubvault.core.e2e;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.chunk.ChunkSink;
import com.codyedwin.hubvault.core.chunk.ChunkSources;
import com.codyedwin.hubvault.core.chunk.Sha256;
import com.codyedwin.hubvault.core.github.GitCommit;
import com.codyedwin.hubvault.core.github.GitHubClient;
import com.codyedwin.hubvault.core.github.GitHubException;
import com.codyedwin.hubvault.core.github.GitHubRestClient;
import com.codyedwin.hubvault.core.github.GitTree;
import com.codyedwin.hubvault.core.github.GitTreeEntry;
import com.codyedwin.hubvault.core.github.RepoInfo;
import com.codyedwin.hubvault.core.github.TreeUpdate;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.RepoLayout;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.ChunkEntry;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.CancellationToken;
import com.codyedwin.hubvault.core.vault.DownloadResult;
import com.codyedwin.hubvault.core.vault.FolderDeleteResult;
import com.codyedwin.hubvault.core.vault.LibraryListing;
import com.codyedwin.hubvault.core.vault.MemoryUploadSessionStore;
import com.codyedwin.hubvault.core.vault.TransferListener;
import com.codyedwin.hubvault.core.vault.UploadOptions;
import com.codyedwin.hubvault.core.vault.UploadResult;
import com.codyedwin.hubvault.core.vault.UploadSession;
import com.codyedwin.hubvault.core.vault.VaultFolder;
import com.codyedwin.hubvault.core.vault.VaultContents;
import com.codyedwin.hubvault.core.vault.VaultContext;
import com.codyedwin.hubvault.core.vault.VaultException;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.core.vault.VaultService;
import com.codyedwin.hubvault.core.vault.VerificationReport;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Random;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Headless end-to-end verification against a real private GitHub repository.
 *
 * <p>Skipped unless {@code HUBVAULT_E2E_TOKEN}, {@code HUBVAULT_E2E_REPO} and
 * (optionally) {@code HUBVAULT_E2E_BRANCH} are set. {@code scripts/e2e.sh}
 * creates the private repository if needed, reads the token from
 * {@code gh auth token} into the environment (never echoed or committed) and
 * runs this test with {@code --rerun-tasks}. Every uploaded item and helper
 * file is deleted in a finally block; no token or passphrase is printed.</p>
 */
public class RealGitHubE2ETest {
    private static final int MIB = 1024 * 1024;
    private static final int BIG_PLAIN_BYTES = 10 * MIB;       // 8-12 MB plain round-trip
    private static final int BIG_ENC_BYTES = 8 * MIB + 123;   // 8-12 MB encrypted round-trip

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private String token;
    private String owner;
    private String repo;
    private String branch;
    private String prefix;
    private GitHubRestClient rawClient;
    private VaultRef ref;
    private VaultContext ctx;
    private VaultService service;
    private File outDir;

    private final Set<FileId> uploadedIds = new LinkedHashSet<>();
    private String concurrentPath;
    private byte[] concurrentContent;
    private Throwable testFailure;

    @Before
    public void setUp() throws Exception {
        token = System.getenv("HUBVAULT_E2E_TOKEN");
        String repoSpec = System.getenv("HUBVAULT_E2E_REPO");
        String branchEnv = System.getenv("HUBVAULT_E2E_BRANCH");
        Assume.assumeTrue("HUBVAULT_E2E_TOKEN is not set; skipping real-GitHub E2E",
                token != null && !token.trim().isEmpty());
        Assume.assumeTrue("HUBVAULT_E2E_REPO is not set; skipping real-GitHub E2E",
                repoSpec != null && !repoSpec.trim().isEmpty());
        int slash = repoSpec.indexOf('/');
        assertTrue("HUBVAULT_E2E_REPO must be owner/repo", slash > 0 && slash < repoSpec.length() - 1);
        owner = repoSpec.substring(0, slash).trim();
        repo = repoSpec.substring(slash + 1).trim();
        branch = branchEnv == null || branchEnv.trim().isEmpty() ? "main" : branchEnv.trim();
        String runId = Long.toHexString(System.currentTimeMillis()) + "-"
                + Integer.toHexString(new SecureRandom().nextInt(0x10000));
        prefix = "e2e-" + runId;
        outDir = tmp.newFolder("e2e-out");
        rawClient = new GitHubRestClient(token);
    }

    @After
    public void tearDown() throws Exception {
        Throwable cleanupFailure = null;
        if (rawClient != null && ref != null) {
            try {
                cleanupAllUnderPrefix();
            } catch (Throwable t) {
                cleanupFailure = t;
            }
        }
        if (rawClient != null) {
            try {
                rawClient.close();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        if (testFailure != null && cleanupFailure != null) {
            testFailure.addSuppressed(cleanupFailure);
            System.out.println("E2E cleanup also failed: " + cleanupFailure);
        } else if (testFailure == null && cleanupFailure != null) {
            System.out.println("E2E cleanup failed: " + cleanupFailure);
            if (cleanupFailure instanceof RuntimeException) {
                throw (RuntimeException) cleanupFailure;
            }
            if (cleanupFailure instanceof Error) {
                throw (Error) cleanupFailure;
            }
            throw new IOException("E2E cleanup failed", cleanupFailure);
        }
    }

    private interface Step {
        void run() throws Exception;
    }

    private void step(String name, Step action) throws Exception {
        long start = System.currentTimeMillis();
        System.out.println("E2E step: " + name);
        try {
            action.run();
        } catch (Exception e) {
            testFailure = e;
            throw e;
        } catch (Error e) {
            testFailure = e;
            throw e;
        }
        System.out.println("E2E PASS: " + name + " (" + (System.currentTimeMillis() - start) + " ms)");
    }

    @Test
    public void fullLifecycleAgainstRealGitHub() throws Exception {
        try {
            step("validate private repository and push permission", this::ensureRepo);
            step("10 MiB plaintext binary: upload, list, download, verify",
                    this::bigPlainRoundTrip);
            step("8 MiB encrypted binary: upload, wrong passphrase, download, verify",
                    this::bigEncryptedRoundTrip);
            step("encrypted tamper detection + cleanup", this::encryptedTamper);
            step("plaintext tamper detection + cleanup", this::plainTamper);
            step("empty files and Unicode names (plain + encrypted)", this::emptyAndUnicode);
            step("mid-upload failure and resume with identical ciphertext",
                    this::midUploadFailureAndResume);
            step("nested folders: create, upload mp3s, move item, reassemble, delete",
                    this::folderScenario);
            step("concurrent upload conflict retry (real non-fast-forward)",
                    this::concurrentUploadConflict);
            step("list, verify and delete everything", this::listVerifyDeleteAll);
            step("cleanup leaves no test items in the repository", this::verifyClean);
        } finally {
            if (testFailure != null) {
                System.out.println("E2E FAILURE: " + testFailure);
            }
        }
    }

    // ------------------------------------------------------------------- steps

    private void ensureRepo() throws Exception {
        RepoInfo info;
        try {
            info = rawClient.getRepo(owner, repo);
        } catch (GitHubException.NotFound notFound) {
            info = rawClient.createPrivateRepo(repo, "HubVault real-GitHub E2E (private)");
            if (!owner.equals(info.owner()) || !repo.equals(info.name())) {
                fail("Could not create " + owner + "/" + repo
                        + " under the authenticated account (got " + info.fullName() + ")");
            }
        }
        assertTrue("E2E repository must be private: " + owner + "/" + repo, info.isPrivate());
        assertTrue("E2E token needs push permission on " + owner + "/" + repo, info.canPush());
        assertFalse("E2E repository must not be archived", info.isArchived());
        ref = VaultRef.of("E2E " + prefix, owner, repo, branch, prefix);
        ctx = new VaultContext(ref, token);
        service = new VaultService(rawClient);
        RepoInfo checked = service.checkRepository(ctx);
        assertTrue(checked.canPush());
        System.out.println("E2E repo: " + checked.fullName() + " branch=" + branch
                + " private=" + checked.isPrivate() + " prefix=" + prefix);
    }

    private void bigPlainRoundTrip() throws Exception {
        byte[] data = randomBytes(BIG_PLAIN_BYTES, 1001L);
        String sha = Sha256.hash(data);
        UploadResult result = service.upload(ctx, ChunkSources.of(data),
                new UploadOptions("e2e-10mb-plain.bin", "application/octet-stream",
                        ChunkSize.DEFAULT, false, null, 3),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(result.item().fileId());
        VaultManifest m = result.manifest();
        assertEquals(BIG_PLAIN_BYTES, m.size());
        assertEquals(sha, m.sha256());
        assertEquals(10, m.chunkCount());
        assertEquals(ChunkSize.DEFAULT, m.chunkSize());
        assertFalse(m.isEncrypted());
        assertEquals(10, result.uploadedChunks());
        assertEquals(0, result.reusedChunks());
        assertEquals(result.commitSha(), rawClient.getRef(owner, repo, branch));
        assertTrue(rawClient.getRepo(owner, repo).isPrivate());

        LibraryListing listing = service.list(ctx);
        boolean found = false;
        for (VaultItem item : listing.items()) {
            if (item.fileId().equals(result.item().fileId())) {
                found = true;
                assertEquals("e2e-10mb-plain.bin", item.name());
                assertEquals(BIG_PLAIN_BYTES, item.size());
                assertEquals(sha, item.sha256());
                assertFalse(item.encrypted());
            }
        }
        assertTrue("Uploaded plain file must appear in the library listing", found);

        File out = new File(outDir, "restored-10mb-plain.bin");
        DownloadResult dl = service.download(ctx, result.item().fileId(),
                new ChunkSink.FileSink(out), null, TransferListener.NONE, CancellationToken.NONE);
        assertEquals(BIG_PLAIN_BYTES, dl.bytes());
        assertEquals(sha, dl.sha256());
        assertFileEquals("10 MiB plain download mismatch", data, out);

        VerificationReport report = service.verify(ctx, result.item().fileId(), null,
                TransferListener.NONE, CancellationToken.NONE);
        assertEquals(BIG_PLAIN_BYTES, report.bytesVerified());
        assertEquals(sha, report.sha256());
        assertFalse(report.encrypted());
        //noinspection ResultOfMethodCallIgnored
        out.delete();
    }

    private void bigEncryptedRoundTrip() throws Exception {
        byte[] data = randomBytes(BIG_ENC_BYTES, 2002L);
        String sha = Sha256.hash(data);
        String pass = "e2e-passphrase-" + prefix;
        String wrong = "definitely-wrong-" + prefix;
        UploadResult result = service.upload(ctx, ChunkSources.of(data),
                new UploadOptions("e2e-8mb-encrypted.bin", "application/octet-stream",
                        ChunkSize.DEFAULT, true, pass.toCharArray(), 3),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(result.item().fileId());
        VaultManifest m = result.manifest();
        assertTrue(m.isEncrypted());
        assertEquals(BIG_ENC_BYTES, m.size());
        assertEquals(sha, m.sha256());
        assertEquals(9, m.chunkCount());
        assertEquals(210000, m.encryption().iterations());
        assertEquals(16, m.encryption().salt().length);
        assertEquals(8, m.encryption().noncePrefix().length);
        assertEquals("AES-256-GCM", m.encryption().alg());
        assertEquals("PBKDF2WithHmacSHA256", m.encryption().kdf());
        assertEquals(128, m.encryption().tagBits());

        // Stored chunk blob is ciphertext + 16-byte tag, not plaintext.
        byte[] stored0 = rawClient.getBlob(owner, repo, m.chunk(0).blob());
        assertEquals(ChunkSize.DEFAULT + 16, stored0.length);
        assertFalse(Arrays.equals(Arrays.copyOf(data, ChunkSize.DEFAULT),
                Arrays.copyOf(stored0, ChunkSize.DEFAULT)));

        File out = new File(outDir, "restored-8mb-encrypted.bin");
        DownloadResult dl = service.download(ctx, result.item().fileId(),
                new ChunkSink.FileSink(out), pass.toCharArray(), TransferListener.NONE,
                CancellationToken.NONE);
        assertEquals(sha, dl.sha256());
        assertEquals(BIG_ENC_BYTES, dl.bytes());
        assertFileEquals("8 MiB encrypted download mismatch", data, out);
        //noinspection ResultOfMethodCallIgnored
        out.delete();

        VerificationReport report = service.verify(ctx, result.item().fileId(), pass.toCharArray(),
                TransferListener.NONE, CancellationToken.NONE);
        assertTrue(report.encrypted());
        assertEquals(sha, report.sha256());

        // Wrong passphrase fails with a clear GCM error and leaves no output file.
        File wrongOut = new File(outDir, "wrong-pass-must-not-exist.bin");
        try {
            service.download(ctx, result.item().fileId(), new ChunkSink.FileSink(wrongOut),
                    wrong.toCharArray(), TransferListener.NONE, CancellationToken.NONE);
            fail("Wrong passphrase must fail");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.ENCRYPTION, e.code());
            assertTrue("Expected GCM/wrong-passphrase text, got: " + e.getMessage(),
                    e.getMessage().contains("Wrong passphrase")
                            && e.getMessage().contains("GCM authentication failed"));
        }
        assertFalse("Partial output must be deleted after wrong passphrase", wrongOut.exists());
        try {
            service.verify(ctx, result.item().fileId(), wrong.toCharArray(),
                    TransferListener.NONE, CancellationToken.NONE);
            fail("Wrong passphrase verify must fail");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.ENCRYPTION, e.code());
        }
    }

    private void encryptedTamper() throws Exception {
        byte[] data = randomBytes(ChunkSize.MIN * 2 + 500, 3003L);
        String pass = "e2e-tamper-" + prefix;
        UploadResult result = service.upload(ctx, ChunkSources.of(data),
                new UploadOptions("e2e-encrypted-tamper.bin", "application/octet-stream",
                        ChunkSize.MIN, true, pass.toCharArray(), 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        FileId id = result.item().fileId();
        uploadedIds.add(id);
        byte[] original = rawClient.getBlob(owner, repo, result.manifest().chunk(1).blob());
        byte[] tampered = original.clone();
        tampered[Math.min(7, tampered.length - 1)] ^= 0x01;
        commitTamperedChunkAndManifest(result, 1, tampered,
                "HubVault E2E tamper (encrypted)");

        File out = new File(outDir, "tampered-encrypted.bin");
        try {
            service.download(ctx, id, new ChunkSink.FileSink(out), pass.toCharArray(),
                    TransferListener.NONE, CancellationToken.NONE);
            fail("Tampered ciphertext must fail GCM authentication");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.ENCRYPTION, e.code());
            assertTrue("Expected tamper/GCM text, got: " + e.getMessage(),
                    e.getMessage().contains("tampered")
                            && e.getMessage().contains("GCM authentication failed"));
        }
        assertFalse("Partial output must be deleted after tamper failure", out.exists());
        try {
            service.verify(ctx, id, pass.toCharArray(), TransferListener.NONE,
                    CancellationToken.NONE);
            fail("Tampered ciphertext verify must fail");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.ENCRYPTION, e.code());
        }

        // Delete the tampered item; its manifest path is unchanged so delete still finds it.
        assertTrue(service.delete(ctx, id).manifestRemoved());
        uploadedIds.remove(id);
        assertFalse(paths().contains(ref.layout().manifestPath(id)));
    }

    private void plainTamper() throws Exception {
        byte[] data = randomBytes(300 * 1024, 4004L);
        UploadResult result = service.upload(ctx, ChunkSources.of(data),
                new UploadOptions("e2e-plain-tamper.bin", "application/octet-stream",
                        ChunkSize.MIN, false, null, 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        FileId id = result.item().fileId();
        uploadedIds.add(id);
        byte[] original = rawClient.getBlob(owner, repo, result.manifest().chunk(1).blob());
        byte[] tampered = original.clone();
        tampered[tampered.length - 1] ^= 0x40;
        commitTamperedChunkAndManifest(result, 1, tampered, "HubVault E2E tamper (plain)");

        File out = new File(outDir, "tampered-plain.bin");
        try {
            service.download(ctx, id, new ChunkSink.FileSink(out), null,
                    TransferListener.NONE, CancellationToken.NONE);
            fail("Tampered plaintext chunk must fail SHA-256 verification");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.INTEGRITY, e.code());
            assertTrue("Expected SHA-256 mismatch text, got: " + e.getMessage(),
                    e.getMessage().contains("SHA-256 mismatch"));
        }
        assertFalse("Partial output must be deleted after integrity failure", out.exists());
        try {
            service.verify(ctx, id, null, TransferListener.NONE, CancellationToken.NONE);
            fail("Tampered plaintext verify must fail");
        } catch (VaultException e) {
            assertEquals(VaultException.Code.INTEGRITY, e.code());
        }

        assertTrue(service.delete(ctx, id).manifestRemoved());
        uploadedIds.remove(id);
    }

    private void emptyAndUnicode() throws Exception {
        // Empty plain file: one zero-byte chunk, SHA-256 of empty string.
        UploadResult emptyPlain = service.upload(ctx, ChunkSources.of(new byte[0]),
                new UploadOptions("e2e-empty.bin", "application/octet-stream",
                        ChunkSize.DEFAULT, false, null, 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(emptyPlain.item().fileId());
        assertEquals(0, emptyPlain.manifest().size());
        assertEquals(1, emptyPlain.manifest().chunkCount());
        assertEquals(0, emptyPlain.manifest().chunk(0).size());
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                emptyPlain.manifest().sha256());
        File emptyOut = new File(outDir, "restored-empty.bin");
        DownloadResult dlEmpty = service.download(ctx, emptyPlain.item().fileId(),
                new ChunkSink.FileSink(emptyOut), null, TransferListener.NONE,
                CancellationToken.NONE);
        assertEquals(0, dlEmpty.bytes());
        assertEquals(0, emptyOut.length());
        assertEquals(0, service.verify(ctx, emptyPlain.item().fileId(), null,
                TransferListener.NONE, CancellationToken.NONE).bytesVerified());

        // Empty encrypted file: single 16-byte GCM tag blob.
        String pass = "e2e-unicode-" + prefix;
        UploadResult emptyEnc = service.upload(ctx, ChunkSources.of(new byte[0]),
                new UploadOptions("e2e-空-файл.bin", "application/octet-stream",
                        ChunkSize.MIN, true, pass.toCharArray(), 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(emptyEnc.item().fileId());
        assertEquals(1, emptyEnc.manifest().chunkCount());
        assertEquals(16, rawClient.getBlob(owner, repo,
                emptyEnc.manifest().chunk(0).blob()).length);
        assertEquals(0, service.verify(ctx, emptyEnc.item().fileId(), pass.toCharArray(),
                TransferListener.NONE, CancellationToken.NONE).bytesVerified());

        // Unicode name, encrypted, multi-chunk.
        byte[] unicodeData = randomBytes(ChunkSize.MIN + 5150, 5005L);
        String unicodeName = "e2e-テスト-данные-🚀-café.bin";
        UploadResult unicode = service.upload(ctx, ChunkSources.of(unicodeData),
                new UploadOptions(unicodeName, "application/octet-stream", ChunkSize.MIN, true,
                        pass.toCharArray(), 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(unicode.item().fileId());
        assertEquals(unicodeName, unicode.manifest().name());
        assertEquals(2, unicode.manifest().chunkCount());
        File out = new File(outDir, "restored-unicode.bin");
        DownloadResult dl = service.download(ctx, unicode.item().fileId(),
                new ChunkSink.FileSink(out), pass.toCharArray(), TransferListener.NONE,
                CancellationToken.NONE);
        assertEquals(unicodeName, dl.name());
        assertFileEquals("Unicode-named encrypted file mismatch", unicodeData, out);

        // Library listing exposes the Unicode name intact.
        LibraryListing listing = service.list(ctx);
        Set<String> names = new LinkedHashSet<>();
        for (VaultItem item : listing.items()) {
            names.add(item.name());
        }
        assertTrue(names.contains(unicodeName));
        assertTrue(names.contains("e2e-empty.bin"));
        assertTrue(names.contains("e2e-空-файл.bin"));
        assertTrue("Listing must not skip valid manifests: " + listing.skipped(),
                listing.skipped().isEmpty());
    }

    private void folderScenario() throws Exception {
        VaultFolder music = service.createFolder(ctx, null, "Music");
        VaultFolder artist = service.createFolder(ctx, music.id(), "Artist");
        VaultFolder album = service.createFolder(ctx, artist.id(), "Album");
        assertEquals(music.id(), artist.parentId());
        assertEquals(artist.id(), album.parentId());
        assertEquals(music.id(), service.fetchFolder(ctx, artist.id()).parentId());
        List<VaultFolder> listedFolders = service.listFolders(ctx);
        assertEquals(3, listedFolders.size());
        assertEquals("Album", listedFolders.get(0).name());
        assertEquals("Artist", listedFolders.get(1).name());
        assertEquals("Music", listedFolders.get(2).name());

        int itemsBeforeFolderFiles = service.contents(ctx).items().size();
        String musicPass = "e2e-music-" + prefix;
        byte[] track1 = randomBytes(ChunkSize.MIN + 3333, 8001L);
        byte[] track2 = randomBytes(120 * 1024 + 17, 8002L);
        byte[] readme = randomBytes(20 * 1024 + 5, 8003L);
        UploadResult r1 = service.upload(ctx, ChunkSources.of(track1),
                new UploadOptions("01 - Opening Track.mp3", "audio/mpeg", ChunkSize.MIN, true,
                        musicPass.toCharArray(), 2, album.id()),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        UploadResult r2 = service.upload(ctx, ChunkSources.of(track2),
                new UploadOptions("02 - 夜の曲.mp3", "audio/mpeg", ChunkSize.MIN, false, null, 2,
                        album.id()),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        UploadResult r3 = service.upload(ctx, ChunkSources.of(readme),
                new UploadOptions("readme.txt", "text/plain", ChunkSize.MIN, false, null, 2,
                        music.id()),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(r1.item().fileId());
        uploadedIds.add(r2.item().fileId());
        uploadedIds.add(r3.item().fileId());
        assertEquals(album.id(), r1.manifest().folderId());
        assertEquals(album.id(), r2.manifest().folderId());
        assertEquals(music.id(), r3.manifest().folderId());

        VaultContents beforeMove = service.contents(ctx);
        assertEquals(itemsBeforeFolderFiles + 3, beforeMove.items().size());
        assertEquals(3, beforeMove.folders().size());
        assertTrue(beforeMove.skipped().isEmpty());

        List<String> blobsBefore = new ArrayList<>();
        for (int i = 0; i < r3.manifest().chunkCount(); i++) {
            blobsBefore.add(r3.manifest().chunk(i).blob());
        }
        VaultItem movedReadme = service.moveItem(ctx, r3.item().fileId(), album.id());
        assertEquals(album.id(), movedReadme.folderId());
        for (int i = 0; i < movedReadme.manifest().chunkCount(); i++) {
            assertEquals(blobsBefore.get(i), movedReadme.manifest().chunk(i).blob());
        }
        VaultContents afterMove = service.contents(ctx);
        int inAlbum = 0;
        int inMusic = 0;
        for (VaultItem item : afterMove.items()) {
            if (album.id().equals(item.folderId())) {
                inAlbum++;
            } else if (music.id().equals(item.folderId())) {
                inMusic++;
            }
        }
        assertEquals(3, inAlbum);
        assertEquals(0, inMusic);

        java.nio.file.Path assembleRoot = tmp.newFolder("folder-reassembly").toPath();
        Map<String, byte[]> expectedFiles = new java.util.LinkedHashMap<>();
        expectedFiles.put("Music/Artist/Album/01 - Opening Track.mp3", track1);
        expectedFiles.put("Music/Artist/Album/02 - 夜の曲.mp3", track2);
        expectedFiles.put("Music/Artist/Album/readme.txt", readme);
        Map<FileId, VaultFolder> folderById = new HashMap<>();
        for (VaultFolder f : afterMove.folders()) {
            folderById.put(f.id(), f);
        }
        int reassembled = 0;
        for (VaultItem item : afterMove.items()) {
            if (!album.id().equals(item.folderId())) {
                continue;
            }
            reassembled++;
            String rel = folderPath(item.folderId(), folderById) + "/" + item.name();
            assertTrue("Unexpected reassembled path: " + rel, expectedFiles.containsKey(rel));
            ByteSink sink = new ByteSink();
            char[] pass = item.encrypted() ? musicPass.toCharArray() : null;
            service.download(ctx, item.fileId(), sink, pass, TransferListener.NONE,
                    CancellationToken.NONE);
            assertTrue(sink.finished);
            assertFalse(sink.aborted);
            assertArrayEquals("Reassembled bytes mismatch for " + rel,
                    expectedFiles.get(rel), sink.bytes.toByteArray());
            java.nio.file.Path target = assembleRoot.resolve(rel);
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.write(target, sink.bytes.toByteArray());
            assertEquals(Sha256.hash(expectedFiles.get(rel)),
                    Sha256.hash(sink.bytes.toByteArray()));
        }
        assertEquals(3, reassembled);
        for (Map.Entry<String, byte[]> e : expectedFiles.entrySet()) {
            assertTrue("Missing reassembled file " + e.getKey(),
                    java.nio.file.Files.exists(assembleRoot.resolve(e.getKey())));
        }

        VaultException refused = expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.deleteFolder(ctx, album.id(), false));
        assertTrue(refused.getMessage().contains("not empty"));
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.deleteFolder(ctx, artist.id(), false));
        assertEquals(3, service.listFolders(ctx).size());

        FolderDeleteResult deletedAlbum = service.deleteFolder(ctx, album.id(), true);
        assertEquals(1, deletedAlbum.removedFolders());
        assertEquals(3, deletedAlbum.removedItems());
        uploadedIds.remove(r1.item().fileId());
        uploadedIds.remove(r2.item().fileId());
        uploadedIds.remove(r3.item().fileId());
        assertEquals(2, service.listFolders(ctx).size());
        assertEquals(itemsBeforeFolderFiles, service.list(ctx).items().size());
        for (VaultItem item : service.list(ctx).items()) {
            assertFalse(album.id().equals(item.folderId()));
            assertFalse(music.id().equals(item.folderId()));
        }

        FolderDeleteResult deletedArtist = service.deleteFolder(ctx, artist.id(), false);
        assertEquals(1, deletedArtist.removedFolders());
        assertEquals(0, deletedArtist.removedItems());
        assertEquals(1, service.listFolders(ctx).size());
        assertEquals("Music", service.listFolders(ctx).get(0).name());

        VaultFolder empty = service.createFolder(ctx, null, "Empty");
        service.createFolder(ctx, music.id(), "EmptyChild");
        FolderDeleteResult deletedEmpty = service.deleteFolder(ctx, empty.id(), false);
        assertEquals(1, deletedEmpty.removedFolders());
        assertEquals(2, service.listFolders(ctx).size());
        FolderDeleteResult deletedMusic = service.deleteFolder(ctx, music.id(), true);
        assertEquals(2, deletedMusic.removedFolders());
        assertEquals(0, deletedMusic.removedItems());
        assertTrue(service.listFolders(ctx).isEmpty());
        List<String> leftoverFolderPaths = new ArrayList<>();
        for (String p : paths()) {
            if (p.startsWith(prefix + "/folders/")) {
                leftoverFolderPaths.add(p);
            }
        }
        assertTrue("Folder scenario left folder markers: " + leftoverFolderPaths,
                leftoverFolderPaths.isEmpty());
    }

    private static String folderPath(FileId folderId, Map<FileId, VaultFolder> byId) {
        List<String> parts = new ArrayList<>();
        Set<FileId> seen = new LinkedHashSet<>();
        FileId current = folderId;
        while (current != null) {
            VaultFolder f = byId.get(current);
            if (f == null || !seen.add(current)) {
                break;
            }
            parts.add(0, f.name());
            current = f.parentId();
        }
        return String.join("/", parts);
    }

    private static final class ByteSink implements com.codyedwin.hubvault.core.chunk.ChunkSink {
        final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        boolean finished;
        boolean aborted;

        @Override
        public void write(byte[] buffer, int offset, int length) {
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

    private void midUploadFailureAndResume() throws Exception {
        byte[] data = randomBytes(3 * MIB + 37, 6006L);
        String sha = Sha256.hash(data);
        String pass = "e2e-resume-" + prefix;
        MemoryUploadSessionStore store = new MemoryUploadSessionStore();
        FailingBlobClient flaky = new FailingBlobClient(rawClient, 3);
        VaultService flakyService = new VaultService(flaky);
        String headBefore = rawClient.getRef(owner, repo, branch);
        try {
            flakyService.upload(ctx, ChunkSources.of(data),
                    new UploadOptions("e2e-resume.bin", "application/octet-stream",
                            ChunkSize.DEFAULT, true, pass.toCharArray(), 2),
                    store, TransferListener.NONE, CancellationToken.NONE);
            fail("Expected simulated mid-upload failure");
        } catch (GitHubException.Server expected) {
            assertTrue(expected.getMessage().contains("simulated"));
        }
        assertEquals("Failed upload must not publish a commit", headBefore,
                rawClient.getRef(owner, repo, branch));
        assertEquals(1, store.size());
        String idText = store.fileIds().iterator().next();
        UploadSession saved = store.load(idText);
        FileId id = saved.fileId();
        int uploadedBefore = saved.uploadedChunks();
        assertTrue("At least one chunk should have been stored before the failure",
                uploadedBefore >= 1 && uploadedBefore < 4);
        assertFalse(saved.isPublished());
        assertTrue(saved.encrypted());

        // Capture ciphertext bytes/blob SHAs of uploaded chunks before resuming.
        JSONObject snap = new JSONObject(saved.toJson());
        JSONArray chunks = snap.getJSONArray("chunks");
        List<Integer> uploadedIndexes = new ArrayList<>();
        List<String> blobShas = new ArrayList<>();
        List<byte[]> ciphertexts = new ArrayList<>();
        for (int i = 0; i < chunks.length(); i++) {
            JSONObject c = chunks.getJSONObject(i);
            if (!c.isNull("blob")) {
                uploadedIndexes.add(i);
                String blobSha = c.getString("blob");
                blobShas.add(blobSha);
                ciphertexts.add(rawClient.getBlob(owner, repo, blobSha));
            }
        }
        assertEquals(uploadedBefore, uploadedIndexes.size());

        UploadResult result = service.resumeUpload(ctx, ChunkSources.of(data), saved,
                pass.toCharArray(), 2, store, TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(id);
        assertEquals(id, result.item().fileId());
        assertEquals("Resume must reuse every previously uploaded chunk",
                uploadedBefore, result.reusedChunks());
        assertEquals(4 - uploadedBefore, result.uploadedChunks());
        for (int k = 0; k < uploadedIndexes.size(); k++) {
            int idx = uploadedIndexes.get(k);
            assertEquals("Blob SHA changed for resumed chunk " + idx,
                    blobShas.get(k), result.manifest().chunk(idx).blob());
            assertArrayEquals("Ciphertext changed for resumed chunk " + idx,
                    ciphertexts.get(k), rawClient.getBlob(owner, repo, blobShas.get(k)));
        }
        // Exactly one published commit for this file, parented on the previous head.
        assertEquals(result.commitSha(), rawClient.getRef(owner, repo, branch));
        GitCommit commit = rawClient.getCommit(owner, repo, result.commitSha());
        if (headBefore != null) {
            assertEquals(Collections.singletonList(headBefore), commit.parentShas());
        } else {
            assertTrue(commit.parentShas().isEmpty());
        }
        File out = new File(outDir, "restored-resume.bin");
        DownloadResult dl = service.download(ctx, id, new ChunkSink.FileSink(out),
                pass.toCharArray(), TransferListener.NONE, CancellationToken.NONE);
        assertEquals(sha, dl.sha256());
        assertFileEquals("Resumed encrypted upload does not round-trip", data, out);
        //noinspection ResultOfMethodCallIgnored
        out.delete();
    }

    private void concurrentUploadConflict() throws Exception {
        assertNotNull("Conflict scenario needs an existing branch head",
                rawClient.getRef(owner, repo, branch));
        byte[] data = randomBytes(ChunkSize.MIN + 99, 7007L);
        concurrentPath = prefix + "/e2e-concurrent-" + System.nanoTime() + ".txt";
        concurrentContent = ("concurrent writer " + prefix + " " + Instant.now())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ConflictOnceClient conflicting = new ConflictOnceClient(rawClient, ctx, prefix,
                concurrentPath, concurrentContent);
        VaultService conflictService = new VaultService(conflicting);
        UploadResult result = conflictService.upload(ctx, ChunkSources.of(data),
                new UploadOptions("e2e-conflict.bin", "application/octet-stream",
                        ChunkSize.MIN, false, null, 2),
                new MemoryUploadSessionStore(), TransferListener.NONE, CancellationToken.NONE);
        uploadedIds.add(result.item().fileId());
        assertEquals("Expected one injected concurrent commit / conflict", 1,
                conflicting.conflictsInjected.get());
        assertEquals(result.commitSha(), rawClient.getRef(owner, repo, branch));
        GitCommit commit = rawClient.getCommit(owner, repo, result.commitSha());
        assertEquals("Retry must re-parent on the fresh head",
                Collections.singletonList(conflicting.concurrentCommitSha), commit.parentShas());
        List<String> paths = paths();
        assertTrue("Concurrent writer's file must survive", paths.contains(concurrentPath));
        assertTrue("Uploaded manifest must be present", paths.contains(result.item().manifestPath()));
        assertEquals(Sha256.hash(concurrentContent), Sha256.hash(rawClient.getBlob(owner, repo,
                rawClient.getTree(owner, repo, commit.treeSha(), true).entries().stream()
                        .filter(e -> concurrentPath.equals(e.path()))
                        .findFirst().orElseThrow(AssertionError::new).sha())));
        File out = new File(outDir, "restored-conflict.bin");
        service.download(ctx, result.item().fileId(), new ChunkSink.FileSink(out), null,
                TransferListener.NONE, CancellationToken.NONE);
        assertFileEquals("Conflict-retried upload does not round-trip", data, out);
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        // Delete the concurrent helper file immediately so cleanup only needs items.
        deletePathIfPresent(concurrentPath, "HubVault E2E cleanup concurrent file");
        assertFalse(paths().contains(concurrentPath));
        concurrentPath = null;
    }

    private void listVerifyDeleteAll() throws Exception {
        LibraryListing listing = service.list(ctx);
        assertTrue("Library listing must not skip manifests: " + listing.skipped(),
                listing.skipped().isEmpty());
        Set<FileId> listed = new LinkedHashSet<>();
        for (VaultItem item : listing.items()) {
            listed.add(item.fileId());
            assertEquals(prefix, item.vault().prefix());
        }
        assertEquals("Listing should show every uploaded item", uploadedIds, listed);
        assertEquals(uploadedIds.size(), listing.items().size());

        // Verify every remaining item (encrypted ones with the shared passphrase;
        // empty plain uses no passphrase). Per-file passphrases differ for the big
        // encrypted and tamper files, so verify those with their known passphrases.
        String bigPass = "e2e-passphrase-" + prefix;
        String unicodePass = "e2e-unicode-" + prefix;
        for (VaultItem item : listing.items()) {
            char[] pass = null;
            if (item.name().equals("e2e-8mb-encrypted.bin")) {
                pass = bigPass.toCharArray();
            } else if (item.name().equals("e2e-resume.bin")) {
                pass = ("e2e-resume-" + prefix).toCharArray();
            } else if (item.name().startsWith("e2e-空-файл")
                    || item.name().startsWith("e2e-テスト-данные")) {
                pass = unicodePass.toCharArray();
            }
            VerificationReport report = service.verify(ctx, item.fileId(), pass,
                    TransferListener.NONE, CancellationToken.NONE);
            assertEquals(item.size(), report.bytesVerified());
            assertEquals(item.sha256(), report.sha256());
            assertEquals(item.encrypted(), report.encrypted());
        }

        // Delete every item through VaultService; each delete is one atomic commit.
        for (VaultItem item : new ArrayList<>(listing.items())) {
            int removed = service.delete(ctx, item.fileId()).removedEntries();
            assertTrue("Delete must remove chunks + manifest", removed >= 2);
            uploadedIds.remove(item.fileId());
        }
        LibraryListing after = service.list(ctx);
        assertTrue("Library must be empty after deletes", after.items().isEmpty());
        assertTrue(after.skipped().isEmpty());
        // Deleting again is a no-op.
        assertTrue(service.delete(ctx, FileId.random()).nothingToDelete());
    }

    private void verifyClean() throws Exception {
        String marker = prefix + "/" + VaultService.BOOTSTRAP_MARKER;
        List<String> remaining = new ArrayList<>();
        for (String p : paths()) {
            if (p.startsWith(prefix + "/") && !p.equals(marker)) {
                remaining.add(p);
            }
        }
        assertTrue("Test items left in repository: " + remaining, remaining.isEmpty());
        System.out.println("E2E repo clean under prefix " + prefix
                + " (vault marker present: " + paths().contains(marker) + ")");
    }

    // ----------------------------------------------------------------- helpers

    private static VaultException expectVault(VaultException.Code code, ThrowingRunnable r) {
        try {
            r.run();
            fail("Expected VaultException " + code);
            return null;
        } catch (VaultException e) {
            assertEquals(code, e.code());
            return e;
        } catch (Exception e) {
            throw new AssertionError("Expected VaultException " + code + " but got " + e, e);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static void assertFileEquals(String message, byte[] expected, File actual) {
        try {
            byte[] got = Files.readAllBytes(actual.toPath());
            assertEquals(message + " (length)", expected.length, got.length);
            assertEquals(message + " (sha256)", Sha256.hash(expected), Sha256.hash(got));
            assertEquals(message + " (content)", -1, Arrays.mismatch(expected, got));
        } catch (IOException e) {
            throw new AssertionError(message + ": cannot read " + actual, e);
        }
    }

    private List<String> paths() {
        String head = rawClient.getRef(owner, repo, branch);
        if (head == null) {
            return Collections.emptyList();
        }
        GitCommit commit = rawClient.getCommit(owner, repo, head);
        if (VaultService.EMPTY_TREE_SHA.equals(commit.treeSha())) {
            return Collections.emptyList();
        }
        GitTree tree = rawClient.getTree(owner, repo, commit.treeSha(), true);
        assertFalse("GitHub truncated the E2E repository tree", tree.isTruncated());
        List<String> out = new ArrayList<>();
        for (GitTreeEntry e : tree.entries()) {
            if (e.isBlob()) {
                out.add(e.path());
            }
        }
        return out;
    }

    /**
     * Simulates corruption/tampering in the repository: stores changed bytes as a new
     * blob and rewrites the manifest so its chunk entry (still carrying the original
     * SHA-256 / GCM metadata) points at the tampered blob, committing both atomically.
     */
    private void commitTamperedChunkAndManifest(UploadResult uploaded, int chunkIndex,
                                                byte[] tamperedBytes, String message) {
        VaultManifest m = uploaded.manifest();
        FileId id = uploaded.item().fileId();
        String head = rawClient.getRef(owner, repo, branch);
        assertNotNull("Need a branch head to tamper", head);
        GitCommit headCommit = rawClient.getCommit(owner, repo, head);
        String tamperedBlob = rawClient.createBlob(owner, repo, tamperedBytes);
        List<ChunkEntry> entries = new ArrayList<>(m.chunks());
        ChunkEntry old = m.chunk(chunkIndex);
        entries.set(chunkIndex, new ChunkEntry(old.index(), old.size(), old.sha256(),
                tamperedBlob));
        VaultManifest tamperedManifest = new VaultManifest(m.format(), m.id(), m.name(), m.mime(),
                m.size(), m.sha256(), m.chunkSize(), m.chunkCount(), m.createdAt(), entries,
                m.encryption());
        String manifestBlob = rawClient.createBlob(owner, repo,
                ManifestCodec.encodeUtf8(tamperedManifest));
        List<TreeUpdate> updates = Arrays.asList(
                TreeUpdate.put(ref.layout().chunkPath(id, chunkIndex), tamperedBlob),
                TreeUpdate.put(ref.layout().manifestPath(id), manifestBlob));
        String tree = rawClient.createTree(owner, repo, headCommit.treeSha(), updates);
        String commit = rawClient.createCommit(owner, repo, message, tree,
                Collections.singletonList(head));
        rawClient.updateRef(owner, repo, branch, commit);
    }

    private void deletePathIfPresent(String path, String message) {
        for (int attempt = 0; attempt < 3; attempt++) {
            String head = rawClient.getRef(owner, repo, branch);
            if (head == null) {
                return;
            }
            GitCommit commit = rawClient.getCommit(owner, repo, head);
            GitTree tree = rawClient.getTree(owner, repo, commit.treeSha(), true);
            boolean present = false;
            for (GitTreeEntry e : tree.entries()) {
                if (e.isBlob() && path.equals(e.path())) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                return;
            }
            try {
                String newTree = rawClient.createTree(owner, repo, commit.treeSha(),
                        Collections.singletonList(TreeUpdate.delete(path)));
                String newCommit = rawClient.createCommit(owner, repo, message, newTree,
                        Collections.singletonList(head));
                rawClient.updateRef(owner, repo, branch, newCommit);
                return;
            } catch (GitHubException.Conflict conflict) {
                if (attempt == 2) {
                    throw conflict;
                }
            }
        }
    }

    private void deletePathsIfPresent(List<String> paths, String message) {
        for (int attempt = 0; attempt < 3; attempt++) {
            String head = rawClient.getRef(owner, repo, branch);
            if (head == null || paths.isEmpty()) {
                return;
            }
            GitCommit commit = rawClient.getCommit(owner, repo, head);
            GitTree tree = rawClient.getTree(owner, repo, commit.treeSha(), true);
            List<String> existing = new ArrayList<>();
            Set<String> wanted = new LinkedHashSet<>(paths);
            for (GitTreeEntry e : tree.entries()) {
                if (e.isBlob() && wanted.contains(e.path())) {
                    existing.add(e.path());
                }
            }
            if (existing.isEmpty()) {
                return;
            }
            List<TreeUpdate> deletes = new ArrayList<>();
            for (String p : existing) {
                deletes.add(TreeUpdate.delete(p));
            }
            try {
                String newTree = rawClient.createTree(owner, repo, commit.treeSha(), deletes);
                String newCommit = rawClient.createCommit(owner, repo, message, newTree,
                        Collections.singletonList(head));
                rawClient.updateRef(owner, repo, branch, newCommit);
                return;
            } catch (GitHubException.Conflict conflict) {
                if (attempt == 2) {
                    throw conflict;
                }
            }
        }
    }

    private void cleanupAllUnderPrefix() {
        try {
            // Delete any tracked-but-unremoved items via the service first.
            VaultService svc = new VaultService(rawClient);
            for (FileId id : new ArrayList<>(uploadedIds)) {
                try {
                    svc.delete(ctx, id);
                    uploadedIds.remove(id);
                } catch (RuntimeException e) {
                    System.out.println("E2E cleanup: delete " + id + " failed: " + e.getMessage());
                }
            }
            // Then remove every remaining blob path under our prefix (items + helper
            // files), keeping the small .hubvault marker so the repository tree is
            // never empty (GitHub rejects create-tree updates that empty a tree).
            String marker = prefix + "/" + VaultService.BOOTSTRAP_MARKER;
            String head = rawClient.getRef(owner, repo, branch);
            if (head != null) {
                List<String> leftover = new ArrayList<>();
                for (String p : paths()) {
                    if (p.startsWith(prefix + "/") && !p.equals(marker)) {
                        leftover.add(p);
                    }
                }
                if (!leftover.isEmpty()) {
                    deletePathsIfPresent(leftover, "HubVault E2E cleanup prefix");
                }
            }
            List<String> remaining = new ArrayList<>();
            for (String p : paths()) {
                if (p.startsWith(prefix + "/") && !p.equals(marker)) {
                    remaining.add(p);
                }
            }
            if (!remaining.isEmpty()) {
                throw new AssertionError("Cleanup left test items: " + remaining);
            }
        } finally {
            uploadedIds.clear();
        }
    }

    // ------------------------------------------------------- injecting clients

    /** Fails one createBlob call to simulate a mid-upload interruption. */
    private static final class FailingBlobClient implements GitHubClient {
        private final GitHubClient delegate;
        private final int failOnCall;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicBoolean failed = new AtomicBoolean();

        FailingBlobClient(GitHubClient delegate, int failOnCall) {
            this.delegate = delegate;
            this.failOnCall = failOnCall;
        }

        @Override
        public String createBlob(String owner, String repo, byte[] content) {
            int n = calls.incrementAndGet();
            if (n == failOnCall && failed.compareAndSet(false, true)) {
                throw new GitHubException.Server("simulated mid-upload failure (E2E)", 502, null);
            }
            return delegate.createBlob(owner, repo, content);
        }

        @Override
        public RepoInfo getRepo(String owner, String repo) {
            return delegate.getRepo(owner, repo);
        }

        @Override
        public RepoInfo createPrivateRepo(String name, String description) {
            return delegate.createPrivateRepo(name, description);
        }

        @Override
        public String getRef(String owner, String repo, String branch) {
            return delegate.getRef(owner, repo, branch);
        }

        @Override
        public GitCommit getCommit(String owner, String repo, String sha) {
            return delegate.getCommit(owner, repo, sha);
        }

        @Override
        public GitTree getTree(String owner, String repo, String treeSha, boolean recursive) {
            return delegate.getTree(owner, repo, treeSha, recursive);
        }

        @Override
        public byte[] getBlob(String owner, String repo, String blobSha) {
            return delegate.getBlob(owner, repo, blobSha);
        }

        @Override
        public String createTree(String owner, String repo, String baseTreeSha,
                                 List<TreeUpdate> updates) {
            return delegate.createTree(owner, repo, baseTreeSha, updates);
        }

        @Override
        public String createCommit(String owner, String repo, String message, String treeSha,
                                   List<String> parentShas) {
            return delegate.createCommit(owner, repo, message, treeSha, parentShas);
        }

        @Override
        public String updateRef(String owner, String repo, String branch, String newSha) {
            return delegate.updateRef(owner, repo, branch, newSha);
        }

        @Override
        public String createRef(String owner, String repo, String branch, String sha) {
            return delegate.createRef(owner, repo, branch, sha);
        }

        @Override
        public String createFile(String owner, String repo, String branch, String path,
                                 byte[] content, String message) {
            return delegate.createFile(owner, repo, branch, path, content, message);
        }
    }

    /**
     * Simulates a concurrent writer landing a real commit between HubVault's
     * tree/commit creation and its ref update, forcing a genuine GitHub 422
     * non-fast-forward conflict that VaultService must retry by re-parenting.
     */
    private static final class ConflictOnceClient implements GitHubClient {
        private final GitHubClient delegate;
        private final VaultContext ctx;
        private final String prefix;
        private final String helperPath;
        private final byte[] helperContent;
        final AtomicInteger conflictsInjected = new AtomicInteger();
        private final AtomicBoolean armed = new AtomicBoolean(true);
        volatile String concurrentCommitSha;

        ConflictOnceClient(GitHubClient delegate, VaultContext ctx, String prefix,
                           String helperPath, byte[] helperContent) {
            this.delegate = delegate;
            this.ctx = ctx;
            this.prefix = prefix;
            this.helperPath = helperPath;
            this.helperContent = helperContent;
        }

        @Override
        public String updateRef(String owner, String repo, String branch, String newSha) {
            if (armed.compareAndSet(true, false)) {
                String head = delegate.getRef(owner, repo, branch);
                GitCommit headCommit = delegate.getCommit(owner, repo, head);
                String blob = delegate.createBlob(owner, repo, helperContent);
                String tree = delegate.createTree(owner, repo, headCommit.treeSha(),
                        Collections.singletonList(TreeUpdate.put(helperPath, blob)));
                String commit = delegate.createCommit(owner, repo,
                        "HubVault E2E concurrent writer " + prefix, tree,
                        Collections.singletonList(head));
                delegate.updateRef(owner, repo, branch, commit);
                concurrentCommitSha = commit;
                conflictsInjected.incrementAndGet();
            }
            return delegate.updateRef(owner, repo, branch, newSha);
        }

        @Override
        public RepoInfo getRepo(String owner, String repo) {
            return delegate.getRepo(owner, repo);
        }

        @Override
        public RepoInfo createPrivateRepo(String name, String description) {
            return delegate.createPrivateRepo(name, description);
        }

        @Override
        public String getRef(String owner, String repo, String branch) {
            return delegate.getRef(owner, repo, branch);
        }

        @Override
        public GitCommit getCommit(String owner, String repo, String sha) {
            return delegate.getCommit(owner, repo, sha);
        }

        @Override
        public GitTree getTree(String owner, String repo, String treeSha, boolean recursive) {
            return delegate.getTree(owner, repo, treeSha, recursive);
        }

        @Override
        public String createBlob(String owner, String repo, byte[] content) {
            return delegate.createBlob(owner, repo, content);
        }

        @Override
        public byte[] getBlob(String owner, String repo, String blobSha) {
            return delegate.getBlob(owner, repo, blobSha);
        }

        @Override
        public String createTree(String owner, String repo, String baseTreeSha,
                                 List<TreeUpdate> updates) {
            return delegate.createTree(owner, repo, baseTreeSha, updates);
        }

        @Override
        public String createCommit(String owner, String repo, String message, String treeSha,
                                   List<String> parentShas) {
            return delegate.createCommit(owner, repo, message, treeSha, parentShas);
        }

        @Override
        public String createRef(String owner, String repo, String branch, String sha) {
            return delegate.createRef(owner, repo, branch, sha);
        }

        @Override
        public String createFile(String owner, String repo, String branch, String path,
                                 byte[] content, String message) {
            return delegate.createFile(owner, repo, branch, path, content, message);
        }
    }
}
