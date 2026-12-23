package com.codyedwin.hubvault.core.vault;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.chunk.ChunkSources;
import com.codyedwin.hubvault.core.chunk.Sha256;
import com.codyedwin.hubvault.core.github.GitHubException;
import com.codyedwin.hubvault.core.github.InMemoryGitHubClient;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.PathSafety;
import com.codyedwin.hubvault.core.layout.RepoLayout;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.ManifestException;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

public class FolderTest {
    private static final String OWNER = "CodyEdwin";
    private static final String REPO = "hubvault";
    private static final int CHUNK = ChunkSize.MIN;

    private InMemoryGitHubClient gh;
    private VaultRef ref;
    private VaultContext ctx;
    private MemoryUploadSessionStore sessions;
    private VaultService service;
    private List<Long> sleeps;

    @Before
    public void setUp() {
        gh = new InMemoryGitHubClient();
        gh.addRepo(OWNER, REPO, true);
        ref = VaultRef.of("Folder Vault", OWNER, REPO, "main", "hubvault");
        ctx = new VaultContext(ref, "ghp_folder_test");
        sessions = new MemoryUploadSessionStore();
        sleeps = new ArrayList<>();
        service = new VaultService(gh, 4, sleeps::add,
                Clock.fixed(Instant.parse("2026-12-23T14:00:00Z"), ZoneOffset.UTC));
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private UploadResult uploadTo(byte[] data, String name, FileId folderId, boolean encrypt,
                                  char[] pass) {
        UploadOptions options = new UploadOptions(name, "application/octet-stream", CHUNK,
                encrypt, pass, 2, folderId);
        return service.upload(ctx, ChunkSources.of(data), options, sessions,
                TransferListener.NONE, CancellationToken.NONE);
    }

    private UploadResult upload(byte[] data, String name, FileId folderId) {
        return uploadTo(data, name, folderId, false, null);
    }

    private List<VaultFolder> folders() {
        return service.listFolders(ctx);
    }

    private VaultFolder byName(List<VaultFolder> list, String name) {
        for (VaultFolder f : list) {
            if (f.name().equals(name)) {
                return f;
            }
        }
        fail("Folder not found: " + name);
        return null;
    }

    private static VaultException expectVault(VaultException.Code code, Runnable r) {
        try {
            r.run();
            fail("Expected VaultException " + code);
            return null;
        } catch (VaultException e) {
            assertEquals(code, e.code());
            return e;
        }
    }

    @Test
    public void layoutAndMarkerCodecAndManifestFolderId() {
        RepoLayout layout = ref.layout();
        FileId fid = FileId.random();
        assertEquals("hubvault/folders", layout.foldersDir());
        assertEquals("hubvault/folders/" + fid + ".json", layout.folderMarkerPath(fid));
        PathSafety.Classification c = PathSafety.classify(layout, layout.folderMarkerPath(fid));
        assertEquals(PathSafety.Kind.FOLDER, c.kind);
        assertEquals(fid, c.fileId);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/folders/" + fid + ".txt").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/folders/not-a-uuid.json").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/folders/" + fid + "/x.json").kind);
        assertTrue(PathSafety.manifestFileIds(layout,
                Arrays.asList(layout.folderMarkerPath(fid))).isEmpty());

        VaultFolder rootChild = new VaultFolder(VaultFolder.FORMAT, fid, "  Music  ", null,
                "2026-12-23T14:00:00Z");
        assertEquals("Music", rootChild.name());
        String json = FolderMarkerCodec.encode(rootChild);
        JSONObject o = new JSONObject(json);
        assertEquals("hubvault-folder/1", o.getString("format"));
        assertEquals(fid.toString(), o.getString("id"));
        assertEquals("Music", o.getString("name"));
        assertTrue(o.isNull("parentId"));
        assertEquals("2026-12-23T14:00:00Z", o.getString("createdAt"));
        assertEquals(rootChild, FolderMarkerCodec.decode(json));
        assertEquals(rootChild, FolderMarkerCodec.decode(FolderMarkerCodec.encodeUtf8(rootChild)));

        FileId parent = FileId.random();
        VaultFolder nested = new VaultFolder(VaultFolder.FORMAT, fid, "音楽 🎵", parent,
                "2026-12-23T14:00:00Z");
        assertEquals(nested, FolderMarkerCodec.decode(FolderMarkerCodec.encode(nested)));

        // Name validation: trimming, separators, controls, length.
        for (String bad : new String[] {null, "", "   ", "a/b", "a\\b", "a\nb", "a\u0000b",
                repeat('x', VaultFolder.MAX_NAME_LENGTH + 1)}) {
            try {
                VaultFolder.normalizeName(bad);
                fail("Expected invalid folder name for: " + bad);
            } catch (VaultException e) {
                assertEquals(VaultException.Code.INVALID_INPUT, e.code());
            }
        }
        assertEquals("x".repeat(VaultFolder.MAX_NAME_LENGTH),
                VaultFolder.normalizeName(" " + "x".repeat(VaultFolder.MAX_NAME_LENGTH) + " "));

        // Marker codec rejects malformed documents.
        List<String> badMarkers = Arrays.asList(
                "",
                "not json",
                "{\"format\":\"hubvault-folder/2\",\"id\":\"" + fid + "\",\"name\":\"a\","
                        + "\"parentId\":null,\"createdAt\":\"2026-12-23T14:00:00Z\"}",
                "{\"format\":\"hubvault-folder/1\",\"name\":\"a\",\"parentId\":null,"
                        + "\"createdAt\":\"2026-12-23T14:00:00Z\"}",
                "{\"format\":\"hubvault-folder/1\",\"id\":\"bad\",\"name\":\"a\","
                        + "\"parentId\":null,\"createdAt\":\"2026-12-23T14:00:00Z\"}",
                "{\"format\":\"hubvault-folder/1\",\"id\":\"" + fid + "\",\"name\":\"a/b\","
                        + "\"parentId\":null,\"createdAt\":\"2026-12-23T14:00:00Z\"}",
                "{\"format\":\"hubvault-folder/1\",\"id\":\"" + fid + "\",\"name\":\"a\","
                        + "\"parentId\":\"" + fid + "\",\"createdAt\":\"2026-12-23T14:00:00Z\"}",
                "{\"format\":\"hubvault-folder/1\",\"id\":\"" + fid + "\",\"name\":\"a\","
                        + "\"parentId\":null,\"createdAt\":\"yesterday\"}",
                "{\"format\":\"hubvault-folder/1\",\"id\":\"" + fid + "\",\"name\":\"a\","
                        + "\"parentId\":null,\"createdAt\":\"2026-12-23T14:00:00Z\",\"extra\":1}");
        for (String bad : badMarkers) {
            expectVault(VaultException.Code.INTEGRITY, () -> FolderMarkerCodec.decode(bad));
        }
        expectVault(VaultException.Code.INVALID_INPUT, () -> FolderMarkerCodec.encode(null));

        // Manifest v1: folderId is optional and omitted for root.
        byte[] data = randomBytes(100, 1);
        UploadResult rootFile = upload(data, "root.bin", null);
        assertNull(rootFile.manifest().folderId());
        String rootJson = ManifestCodec.encode(rootFile.manifest());
        assertFalse(new JSONObject(rootJson).has("folderId"));
        assertNull(ManifestCodec.decode(rootJson).folderId());
        JSONObject withNull = new JSONObject(rootJson).put("folderId", JSONObject.NULL);
        assertNull(ManifestCodec.decode(withNull.toString()).folderId());
        JSONObject withFolder = new JSONObject(rootJson).put("folderId", fid.toString());
        assertEquals(fid, ManifestCodec.decode(withFolder.toString()).folderId());
        try {
            ManifestCodec.decode(new JSONObject(rootJson).put("folderId", "not-a-uuid").toString());
            fail("Expected invalid folderId");
        } catch (ManifestException expected) {
        }
        try {
            ManifestCodec.decode(new JSONObject(rootJson).put("folderId", 42).toString());
            fail("Expected invalid folderId type");
        } catch (ManifestException expected) {
        }
    }

    @Test
    public void nestedCreateListRenameMoveAndCyclePrevention() {
        VaultFolder music = service.createFolder(ctx, null, "  Music  ");
        assertEquals("Music", music.name());
        assertNull(music.parentId());
        assertNotNull(music.id());
        assertEquals("2026-12-23T14:00:00Z", music.createdAt());

        VaultFolder artist = service.createFolder(ctx, music.id(), "Artist");
        VaultFolder album = service.createFolder(ctx, artist.id(), "Album");
        assertEquals(music.id(), artist.parentId());
        assertEquals(artist.id(), album.parentId());

        List<VaultFolder> all = folders();
        assertEquals(3, all.size());
        assertEquals(Arrays.asList("Album", "Artist", "Music"), names(all));
        assertEquals(3, service.contents(ctx).folders().size());
        assertTrue(ref.layout().folderMarkerPath(music.id()) + " must exist",
                gh.paths(OWNER, REPO, "main").contains(ref.layout().folderMarkerPath(music.id())));
        assertEquals(music, service.fetchFolder(ctx, music.id()));
        assertArrayEquals(FolderMarkerCodec.encodeUtf8(album),
                gh.readPath(OWNER, REPO, "main", ref.layout().folderMarkerPath(album.id())));

        // Rename keeps id/parent/createdAt and one atomic commit.
        int commitsBefore = gh.totalCommits();
        VaultFolder renamed = service.renameFolder(ctx, artist.id(), "The Artist");
        assertEquals("The Artist", renamed.name());
        assertEquals(artist.id(), renamed.id());
        assertEquals(artist.parentId(), renamed.parentId());
        assertEquals(artist.createdAt(), renamed.createdAt());
        assertEquals(commitsBefore + 1, gh.totalCommits());
        assertEquals("The Artist", service.fetchFolder(ctx, artist.id()).name());

        // Move Artist to root, then back under Music, then Album under Music.
        VaultFolder moved = service.moveFolder(ctx, artist.id(), null);
        assertNull(moved.parentId());
        assertEquals(artist.id(), moved.id());
        assertNull(service.fetchFolder(ctx, artist.id()).parentId());
        assertEquals(music.id(), service.moveFolder(ctx, artist.id(), music.id()).parentId());
        assertEquals(music.id(), service.moveFolder(ctx, album.id(), music.id()).parentId());
        assertEquals(music.id(), service.fetchFolder(ctx, album.id()).parentId());

        // Cycle prevention: Music -> Album (a descendant), Music -> itself, Album -> Artist?
        VaultException descendant = expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.moveFolder(ctx, music.id(), album.id()));
        assertTrue(descendant.getMessage().contains("descendant"));
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.moveFolder(ctx, music.id(), music.id()));
        // No-op move keeps everything unchanged.
        assertEquals(music.id(), service.moveFolder(ctx, artist.id(), music.id()).parentId());

        // Missing parents/ids and invalid names.
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.createFolder(ctx, FileId.random(), "Orphan"));
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.moveFolder(ctx, music.id(), FileId.random()));
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.moveFolder(ctx, FileId.random(), music.id()));
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.renameFolder(ctx, FileId.random(), "X"));
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.createFolder(ctx, null, "bad/name"));
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.renameFolder(ctx, music.id(), " "));
    }

    private static List<String> names(List<VaultFolder> list) {
        List<String> out = new ArrayList<>();
        for (VaultFolder f : list) {
            out.add(f.name());
        }
        return out;
    }

    @Test
    public void corruptFolderMarkersAreSkippedAndNotTrusted() {
        VaultFolder good = service.createFolder(ctx, null, "Good");
        FileId fakeId = FileId.random();
        // Malformed marker at a valid folder path.
        gh.seedFile(OWNER, REPO, "main", ref.layout().folderMarkerPath(fakeId),
                "{broken".getBytes(java.nio.charset.StandardCharsets.UTF_8), "corrupt folder");
        // Marker at path A claiming id B.
        FileId pathId = FileId.random();
        VaultFolder lying = new VaultFolder(VaultFolder.FORMAT, fakeId, "Lie", null,
                "2026-12-23T14:00:00Z");
        gh.seedFile(OWNER, REPO, "main", ref.layout().folderMarkerPath(pathId),
                FolderMarkerCodec.encodeUtf8(lying), "misplaced folder");

        VaultContents contents = service.contents(ctx);
        assertEquals(1, contents.folders().size());
        assertEquals(good.id(), contents.folders().get(0).id());
        assertTrue(contents.skipped().stream()
                .anyMatch(s -> s.contains("invalid folder marker")));
        assertTrue(contents.skipped().stream()
                .anyMatch(s -> s.contains("folder id does not match path")));
        expectVault(VaultException.Code.INTEGRITY,
                () -> service.fetchFolder(ctx, pathId));
        // Legitimate writes still work with corrupt markers present.
        VaultFolder second = service.createFolder(ctx, good.id(), "Child");
        assertEquals(good.id(), second.parentId());
    }

    @Test
    public void moveItemRewritesManifestAndUploadIntoFolderSetsFolderId() throws Exception {
        VaultFolder music = service.createFolder(ctx, null, "Music");
        VaultFolder album = service.createFolder(ctx, music.id(), "Album");
        byte[] data = randomBytes(CHUNK + 4000, 77);
        UploadResult uploaded = uploadTo(data, "track.mp3", album.id(), true,
                "folder-pass".toCharArray());
        VaultManifest manifest = uploaded.manifest();
        assertEquals(album.id(), manifest.folderId());
        assertEquals(album.id(), uploaded.item().folderId());
        assertTrue(manifest.isEncrypted());
        List<String> chunkBlobs = new ArrayList<>();
        for (int i = 0; i < manifest.chunkCount(); i++) {
            chunkBlobs.add(manifest.chunk(i).blob());
        }
        int commitsBeforeMove = gh.totalCommits();

        // Move to Music: same chunks/hashes/encryption, only folderId changes.
        VaultItem moved = service.moveItem(ctx, uploaded.item().fileId(), music.id());
        assertEquals(music.id(), moved.folderId());
        assertEquals(uploaded.item().fileId(), moved.fileId());
        assertEquals(manifest.sha256(), moved.manifest().sha256());
        assertEquals(manifest.createdAt(), moved.manifest().createdAt());
        assertEquals(manifest.chunkCount(), moved.manifest().chunkCount());
        for (int i = 0; i < manifest.chunkCount(); i++) {
            assertEquals(chunkBlobs.get(i), moved.manifest().chunk(i).blob());
        }
        assertEquals(manifest.encryption(), moved.manifest().encryption());
        assertEquals(commitsBeforeMove + 1, gh.totalCommits());
        VaultManifest stored = ManifestCodec.decode(gh.readPath(OWNER, REPO, "main",
                moved.manifestPath()));
        assertEquals(music.id(), stored.folderId());
        VaultContents contents = service.contents(ctx);
        assertEquals(1, contents.items().size());
        assertEquals(music.id(), contents.items().get(0).folderId());

        // Download still verifies after the manifest rewrite.
        RecordingSink sink = new RecordingSink();
        service.download(ctx, uploaded.item().fileId(), sink, "folder-pass".toCharArray(),
                TransferListener.NONE, CancellationToken.NONE);
        assertArrayEquals(data, sink.bytes.toByteArray());

        // Move to root clears folderId; same folder is a no-op.
        VaultItem root = service.moveItem(ctx, uploaded.item().fileId(), null);
        assertNull(root.folderId());
        int commitsAfterRoot = gh.totalCommits();
        assertNull(service.moveItem(ctx, uploaded.item().fileId(), null).folderId());
        assertEquals(commitsAfterRoot, gh.totalCommits());
        // Move back under Album.
        assertEquals(album.id(), service.moveItem(ctx, uploaded.item().fileId(), album.id())
                .folderId());

        // Missing folder/file errors and no partial commit.
        int commits = gh.totalCommits();
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.moveItem(ctx, uploaded.item().fileId(), FileId.random()));
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.moveItem(ctx, FileId.random(), album.id()));
        assertEquals(commits, gh.totalCommits());

        // Upload into a missing folder is rejected before any session is saved.
        int sessionsBefore = sessions.size();
        expectVault(VaultException.Code.NOT_FOUND,
                () -> upload(randomBytes(10, 2), "ghost.bin", FileId.random()));
        assertEquals(sessionsBefore, sessions.size());
        assertFalse(gh.paths(OWNER, REPO, "main").stream()
                .anyMatch(p -> p.contains("/files/") && p.endsWith("/manifest.json")
                        && !p.contains(uploaded.item().fileId().toString())));
    }

    @Test
    public void deleteFolderRefusesNonEmptyThenRecursiveRemovesDescendantsAndItems() {
        VaultFolder music = service.createFolder(ctx, null, "Music");
        VaultFolder artist = service.createFolder(ctx, music.id(), "Artist");
        VaultFolder album = service.createFolder(ctx, artist.id(), "Album");
        VaultFolder empty = service.createFolder(ctx, null, "Empty");
        byte[] rootData = randomBytes(500, 1);
        UploadResult rootFile = upload(rootData, "root.bin", null);
        byte[] artistData = randomBytes(CHUNK + 11, 2);
        UploadResult artistFile = upload(artistData, "artist.bin", artist.id());
        byte[] albumData = randomBytes(CHUNK + 10, 3);
        UploadResult albumFile = upload(albumData, "album.mp3", album.id());

        // Non-empty (descendant folder only) refuses without recursive.
        VaultException refused = expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.deleteFolder(ctx, music.id(), false));
        assertTrue(refused.getMessage().contains("not empty"));
        assertTrue(refused.getMessage().contains("recursive"));
        // Target with direct item refuses too.
        expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.deleteFolder(ctx, album.id(), false));
        assertEquals(4, folders().size());
        assertEquals(3, service.list(ctx).items().size());
        int commitsBefore = gh.totalCommits();

        // Empty folder can be deleted non-recursively.
        FolderDeleteResult deletedEmpty = service.deleteFolder(ctx, empty.id(), false);
        assertEquals(1, deletedEmpty.removedFolders());
        assertEquals(0, deletedEmpty.removedItems());
        assertEquals(1, deletedEmpty.removedEntries());
        assertEquals(commitsBefore + 1, gh.totalCommits());
        assertFalse(gh.paths(OWNER, REPO, "main")
                .contains(ref.layout().folderMarkerPath(empty.id())));

        // Move the artist item to Music; Album still contains album.mp3, so deleting
        // Album non-recursively is still refused.
        service.moveItem(ctx, artistFile.item().fileId(), music.id());
        VaultException albumRefused = expectVault(VaultException.Code.INVALID_INPUT,
                () -> service.deleteFolder(ctx, album.id(), false));
        assertTrue(albumRefused.getMessage().contains("not empty"));

        // Once Album is empty it can be deleted non-recursively.
        service.moveItem(ctx, albumFile.item().fileId(), music.id());
        FolderDeleteResult deletedAlbum = service.deleteFolder(ctx, album.id(), false);
        assertEquals(1, deletedAlbum.removedFolders());
        assertEquals(0, deletedAlbum.removedItems());
        assertEquals(1, deletedAlbum.removedEntries());
        assertFalse(folders().stream().anyMatch(f -> f.id().equals(album.id())));

        // Music now has Artist (empty child) and two files; recursive delete removes
        // both descendants and the files without touching the root file.
        FolderDeleteResult deletedMusic = service.deleteFolder(ctx, music.id(), true);
        assertEquals(2, deletedMusic.removedFolders()); // Music + Artist
        assertEquals(2, deletedMusic.removedItems());   // artistFile + albumFile
        assertTrue(folders().isEmpty());
        List<VaultItem> remaining = service.list(ctx).items();
        assertEquals(1, remaining.size());
        assertEquals(rootFile.item().fileId(), remaining.get(0).fileId());
        // Still downloadable.
        RecordingSink sink = new RecordingSink();
        service.download(ctx, rootFile.item().fileId(), sink, null, TransferListener.NONE,
                CancellationToken.NONE);
        assertArrayEquals(rootData, sink.bytes.toByteArray());
    }

    @Test
    public void recursiveDeleteRemovesFolderTreeAndItemsButKeepsSiblingsAndRootFiles() {
        VaultFolder music = service.createFolder(ctx, null, "Music");
        VaultFolder artist = service.createFolder(ctx, music.id(), "Artist");
        VaultFolder album = service.createFolder(ctx, artist.id(), "Album");
        VaultFolder sibling = service.createFolder(ctx, null, "Documents");
        byte[] rootData = randomBytes(600, 1);
        UploadResult rootFile = upload(rootData, "root.bin", null);
        byte[] albumData = randomBytes(CHUNK + 33, 2);
        UploadResult albumFile = upload(albumData, "track.mp3", album.id());
        byte[] siblingData = randomBytes(700, 3);
        UploadResult siblingFile = upload(siblingData, "note.txt", sibling.id());
        byte[] movedData = randomBytes(800, 4);
        UploadResult musicFile = upload(movedData, "cover.jpg", music.id());

        // Move root file into Album and back? Keep root file; test moveItem separately.
        // Recursive delete of Music must remove Music, Artist, Album markers and both
        // Music-owned files (albumFile + musicFile), but keep rootFile and Documents.
        FolderDeleteResult result = service.deleteFolder(ctx, music.id(), true);
        assertEquals(3, result.removedFolders());
        assertEquals(2, result.removedItems());
        assertNotNull(result.commitSha());
        assertEquals(result.commitSha(), gh.getRef(OWNER, REPO, "main"));

        List<VaultFolder> remainingFolders = folders();
        assertEquals(1, remainingFolders.size());
        assertEquals(sibling.id(), remainingFolders.get(0).id());
        List<VaultItem> remainingItems = service.list(ctx).items();
        assertEquals(2, remainingItems.size());
        List<FileId> remainingIds = new ArrayList<>();
        for (VaultItem i : remainingItems) {
            remainingIds.add(i.fileId());
        }
        assertTrue(remainingIds.contains(rootFile.item().fileId()));
        assertTrue(remainingIds.contains(siblingFile.item().fileId()));
        assertFalse(remainingIds.contains(albumFile.item().fileId()));
        assertFalse(remainingIds.contains(musicFile.item().fileId()));

        // Paths for deleted folders/items are gone; sibling + root paths remain.
        List<String> paths = gh.paths(OWNER, REPO, "main");
        for (VaultFolder f : Arrays.asList(music, artist, album)) {
            assertFalse(paths.contains(ref.layout().folderMarkerPath(f.id())));
        }
        for (UploadResult r : Arrays.asList(albumFile, musicFile)) {
            assertFalse(paths.contains(r.item().manifestPath()));
            for (int i = 0; i < r.manifest().chunkCount(); i++) {
                assertFalse(paths.contains(ref.layout().chunkPath(r.item().fileId(), i)));
            }
        }
        assertTrue(paths.contains(ref.layout().folderMarkerPath(sibling.id())));
        assertTrue(paths.contains(siblingFile.item().manifestPath()));
        assertTrue(paths.contains(rootFile.item().manifestPath()));

        // Remaining files still download and verify.
        RecordingSink sink = new RecordingSink();
        service.download(ctx, rootFile.item().fileId(), sink, null, TransferListener.NONE,
                CancellationToken.NONE);
        assertArrayEquals(rootData, sink.bytes.toByteArray());
        RecordingSink sink2 = new RecordingSink();
        service.download(ctx, siblingFile.item().fileId(), sink2, null, TransferListener.NONE,
                CancellationToken.NONE);
        assertArrayEquals(siblingData, sink2.bytes.toByteArray());

        // Missing folder delete is NOT_FOUND.
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.deleteFolder(ctx, music.id(), true));
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.deleteFolder(ctx, FileId.random(), true));
    }

    @Test
    public void deletingTheOnlyFolderKeepsTheVaultMarkerAndTreeNonEmpty() {
        VaultFolder only = service.createFolder(ctx, null, "Only");
        // Fresh repository: bootstrap marker + folder marker.
        FolderDeleteResult result = service.deleteFolder(ctx, only.id(), false);
        assertEquals(1, result.removedFolders());
        assertTrue(service.listFolders(ctx).isEmpty());
        assertTrue(service.list(ctx).items().isEmpty());
        // GitHub's create-tree 404s on empty trees, so a marker must remain.
        assertFalse(gh.paths(OWNER, REPO, "main").isEmpty());
        assertTrue(gh.paths(OWNER, REPO, "main")
                .contains(ref.layout().prefix() + "/" + VaultService.BOOTSTRAP_MARKER));
        // Repo still usable afterwards.
        VaultFolder again = service.createFolder(ctx, null, "Only2");
        assertEquals("Only2", again.name());
        assertEquals(1, folders().size());
    }

    @Test
    public void resumableUploadPersistsFolderIdAndRejectsMissingFolderOnResume() {
        VaultFolder music = service.createFolder(ctx, null, "Music");
        byte[] data = randomBytes(CHUNK + 500, 9);
        char[] pass = "resume-folder-pass".toCharArray();
        gh.failBlobOnCall = 2;
        gh.failBlobTimes = 1;
        UploadOptions options = new UploadOptions("resume.mp3", "audio/mpeg", CHUNK, true, pass, 2,
                music.id());
        try {
            service.upload(ctx, ChunkSources.of(data), options, sessions, TransferListener.NONE,
                    CancellationToken.NONE);
            fail("Expected simulated failure");
        } catch (GitHubException.Server expected) {
        }
        assertEquals(1, sessions.size());
        String idText = sessions.fileIds().iterator().next();
        UploadSession saved = sessions.load(idText);
        assertEquals(music.id(), saved.folderId());
        assertEquals(music.id(), UploadSession.parse(saved.toJson()).folderId());

        // Backward compatible: a session JSON without folderId parses as root.
        JSONObject json = new JSONObject(saved.toJson());
        json.remove("folderId");
        assertNull(UploadSession.parse(json.toString()).folderId());

        // Folder deleted before resume -> resume refuses with NOT_FOUND.
        UploadSession session = sessions.load(idText);
        // The failed upload never published an item, so the folder is empty and deletable.
        service.deleteFolder(ctx, music.id(), false);
        expectVault(VaultException.Code.NOT_FOUND,
                () -> service.resumeUpload(ctx, ChunkSources.of(data), session, pass, 2, sessions,
                        TransferListener.NONE, CancellationToken.NONE));

        // Recreate folder under a new id: session still references old deleted folder -> no.
        // For a successful resume, use a fresh session targeting an existing folder.
        VaultFolder music2 = service.createFolder(ctx, null, "Music2");
        MemoryUploadSessionStore store2 = new MemoryUploadSessionStore();
        gh.failBlobOnCall = gh.createBlobCalls.get() + 2;
        gh.failBlobTimes = 1;
        UploadOptions opts2 = new UploadOptions("resume2.mp3", "audio/mpeg", CHUNK, false, null,
                2, music2.id());
        try {
            service.upload(ctx, ChunkSources.of(data), opts2, store2, TransferListener.NONE,
                    CancellationToken.NONE);
            fail("Expected simulated failure");
        } catch (GitHubException.Server expected) {
        }
        String id2 = store2.fileIds().iterator().next();
        UploadSession saved2 = store2.load(id2);
        assertEquals(music2.id(), saved2.folderId());
        UploadResult resumed = service.resumeUpload(ctx, ChunkSources.of(data), saved2, null, 2,
                store2, TransferListener.NONE, CancellationToken.NONE);
        assertEquals(music2.id(), resumed.manifest().folderId());
        assertEquals(data.length, resumed.manifest().size());
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static final class RecordingSink implements com.codyedwin.hubvault.core.chunk.ChunkSink {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean finished;
        boolean aborted;

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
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
}
