package com.codyedwin.hubvault.core.layout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Locale;
import org.junit.Test;

public class LayoutTest {

    private static void expectLayoutError(Runnable r) {
        try {
            r.run();
            fail("Expected LayoutException");
        } catch (LayoutException expected) {
            // expected
        }
    }

    @Test
    public void fileIdRoundTripsCanonically() {
        FileId id = FileId.random();
        assertEquals(id, FileId.parse(id.toString()));
        assertEquals(36, id.toString().length());
        assertEquals(id.toString().toLowerCase(Locale.ROOT), id.toString());
        assertEquals(id, FileId.parse(id.toString().toUpperCase(Locale.ROOT)));
    }

    @Test
    public void fileIdRejectsNonCanonicalValues() {
        expectLayoutError(() -> FileId.parse(null));
        expectLayoutError(() -> FileId.parse(""));
        expectLayoutError(() -> FileId.parse("1-1-1-1-1"));
        expectLayoutError(() -> FileId.parse("../" + FileId.random()));
        expectLayoutError(() -> FileId.parse(FileId.random() + "/../x"));
        expectLayoutError(() -> FileId.parse("not-a-uuid"));
    }

    @Test
    public void pathsFollowProtocolLayout() {
        FileId id = FileId.parse("123e4567-e89b-12d3-a456-426614174000");
        RepoLayout layout = RepoLayout.defaultLayout();
        assertEquals("hubvault/files/123e4567-e89b-12d3-a456-426614174000/manifest.json",
                layout.manifestPath(id));
        assertEquals("hubvault/files/123e4567-e89b-12d3-a456-426614174000/chunks/000000.bin",
                layout.chunkPath(id, 0));
        assertEquals("hubvault/files/123e4567-e89b-12d3-a456-426614174000/chunks/000042.bin",
                layout.chunkPath(id, 42));
        assertEquals("hubvault/files/123e4567-e89b-12d3-a456-426614174000/chunks/999999.bin",
                layout.chunkPath(id, 999999));
        assertEquals("hubvault/files/123e4567-e89b-12d3-a456-426614174000",
                layout.fileDir(id));
        assertEquals("hubvault/files", layout.filesDir());

        RepoLayout nested = RepoLayout.ofPrefix("team/hub/vault");
        assertEquals("team/hub/vault/files/123e4567-e89b-12d3-a456-426614174000/manifest.json",
                nested.manifestPath(id));
    }

    @Test
    public void chunkIndexIsBounded() {
        expectLayoutError(() -> RepoLayout.validateChunkIndex(-1));
        expectLayoutError(() -> RepoLayout.validateChunkIndex(1_000_000));
        expectLayoutError(() -> RepoLayout.chunkFileName(1_000_000));
        assertEquals(7, RepoLayout.parseChunkIndex("000007.bin"));
        expectLayoutError(() -> RepoLayout.parseChunkIndex("7.bin"));
        expectLayoutError(() -> RepoLayout.parseChunkIndex("-00001.bin"));
        expectLayoutError(() -> RepoLayout.parseChunkIndex("00000a.bin"));
        expectLayoutError(() -> RepoLayout.parseChunkIndex("000001.txt"));
    }

    @Test
    public void coordinatesRejectTraversalAndBadCharacters() {
        expectLayoutError(() -> RepoLayout.validateOwner(""));
        expectLayoutError(() -> RepoLayout.validateOwner("-bad"));
        expectLayoutError(() -> RepoLayout.validateOwner("bad-"));
        expectLayoutError(() -> RepoLayout.validateOwner("bad/owner"));
        expectLayoutError(() -> RepoLayout.validateOwner("bad owner"));
        RepoLayout.validateOwner("CodyEdwin");
        RepoLayout.validateOwner("a");
        RepoLayout.validateOwner("my-org-1");

        expectLayoutError(() -> RepoLayout.validateRepo(""));
        expectLayoutError(() -> RepoLayout.validateRepo(".."));
        expectLayoutError(() -> RepoLayout.validateRepo("a/b"));
        expectLayoutError(() -> RepoLayout.validateRepo("a b"));
        RepoLayout.validateRepo("hubvault-e2e");

        expectLayoutError(() -> RepoLayout.validateBranch(""));
        expectLayoutError(() -> RepoLayout.validateBranch("../main"));
        expectLayoutError(() -> RepoLayout.validateBranch("main..x"));
        expectLayoutError(() -> RepoLayout.validateBranch("/main"));
        expectLayoutError(() -> RepoLayout.validateBranch("main/"));
        expectLayoutError(() -> RepoLayout.validateBranch("main.lock"));
        expectLayoutError(() -> RepoLayout.validateBranch("ma in"));
        expectLayoutError(() -> RepoLayout.validateBranch("a@{b"));
        expectLayoutError(() -> RepoLayout.validateBranch("a~b"));
        RepoLayout.validateBranch("main");
        RepoLayout.validateBranch("feature/hubvault-e2e");

        expectLayoutError(() -> RepoLayout.validatePrefix(""));
        expectLayoutError(() -> RepoLayout.validatePrefix("/hubvault"));
        expectLayoutError(() -> RepoLayout.validatePrefix("hubvault/"));
        expectLayoutError(() -> RepoLayout.validatePrefix("hub/../vault"));
        expectLayoutError(() -> RepoLayout.validatePrefix("hub//vault"));
        expectLayoutError(() -> RepoLayout.validatePrefix("hub vault"));
        RepoLayout.validatePrefix("hubvault");
        RepoLayout.validatePrefix("a/b/c");
    }

    @Test
    public void vaultRefDefaultsAndValidation() {
        VaultRef ref = VaultRef.of("", "CodyEdwin", "hubvault", null, null);
        assertEquals("hubvault", ref.label());
        assertEquals("main", ref.branch());
        assertEquals("hubvault", ref.prefix());
        assertEquals("CodyEdwin/hubvault", ref.fullName());
        assertEquals("hubvault/files", ref.layout().filesDir());
        assertFalse(ref.toString().contains("token"));

        VaultRef explicit = VaultRef.of("  E2E  ", "CodyEdwin", "hubvault-e2e", "dev", "x/y");
        assertEquals("E2E", explicit.label());
        assertEquals("dev", explicit.branch());
        assertEquals("x/y", explicit.prefix());

        expectLayoutError(() -> VaultRef.of("x", "bad/owner", "repo", "main", "p"));
        expectLayoutError(() -> VaultRef.of("x", "owner", "bad repo", "main", "p"));
        expectLayoutError(() -> VaultRef.of("x", "owner", "repo", "../main", "p"));
        expectLayoutError(() -> VaultRef.of("x", "owner", "repo", "main", "../p"));
        expectLayoutError(() -> VaultRef.of(repeat('x', 81), "owner", "repo", "main", "p"));
    }

    @Test
    public void ownedPathsAreRecognizedAndForeignPathsRejected() {
        FileId id = FileId.random();
        FileId other = FileId.random();
        RepoLayout layout = RepoLayout.defaultLayout();
        layout.requireOwnedPath(id, layout.manifestPath(id));
        layout.requireOwnedPath(id, layout.chunkPath(id, 3));

        expectLayoutError(() -> layout.requireOwnedPath(other, layout.manifestPath(id)));
        expectLayoutError(() -> layout.requireOwnedPath(id, layout.chunkPath(other, 0)));
        expectLayoutError(() -> layout.requireOwnedPath(id, "hubvault/files/" + id + "/../" + other + "/manifest.json"));
        expectLayoutError(() -> layout.requireOwnedPath(id, layout.fileDir(id) + "/other.json"));
        expectLayoutError(() -> layout.requireOwnedPath(id, layout.chunksDir(id) + "/1.bin"));
        expectLayoutError(() -> layout.requireOwnedPath(id, null));
        expectLayoutError(() -> layout.requireOwnedPath(null, layout.manifestPath(id)));
    }

    @Test
    public void pathSafetyClassifiesTreeEntries() {
        RepoLayout layout = RepoLayout.defaultLayout();
        FileId id = FileId.random();

        PathSafety.Classification manifest = PathSafety.classify(layout, layout.manifestPath(id));
        assertEquals(PathSafety.Kind.MANIFEST, manifest.kind);
        assertEquals(id, manifest.fileId);

        PathSafety.Classification chunk = PathSafety.classify(layout, layout.chunkPath(id, 9));
        assertEquals(PathSafety.Kind.CHUNK, chunk.kind);
        assertEquals(id, chunk.fileId);
        assertEquals(9, chunk.chunkIndex);

        assertEquals(PathSafety.Kind.UNRELATED, PathSafety.classify(layout, "README.md").kind);
        assertEquals(PathSafety.Kind.UNRELATED,
                PathSafety.classify(layout, "other/files/" + id + "/manifest.json").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/files/not-a-uuid/manifest.json").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/files/" + id + "/chunks/00000a.bin").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/files/" + id + "/chunks/1.bin").kind);
        assertEquals(PathSafety.Kind.INVALID,
                PathSafety.classify(layout, "hubvault/files/" + id + "/extra/manifest.json").kind);
        assertFalse(PathSafety.isSafeRepoPath("hubvault/../secret"));
        assertFalse(PathSafety.isSafeRepoPath("/hubvault/x"));
        assertFalse(PathSafety.isSafeRepoPath("hubvault//x"));
        assertFalse(PathSafety.isSafeRepoPath("hubvault/x\n"));
        assertTrue(PathSafety.isSafeRepoPath("hubvault/files/" + id + "/manifest.json"));

        FileId second = FileId.random();
        assertEquals(Arrays.asList(second, id), PathSafety.manifestFileIds(layout, Arrays.asList(
                layout.manifestPath(second),
                layout.chunkPath(second, 0),
                "README.md",
                layout.manifestPath(id),
                layout.manifestPath(id))));
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
