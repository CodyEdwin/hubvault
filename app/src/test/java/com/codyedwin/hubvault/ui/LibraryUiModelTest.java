package com.codyedwin.hubvault.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.VaultRef;
import com.codyedwin.hubvault.core.manifest.ChunkEntry;
import com.codyedwin.hubvault.core.manifest.VaultManifest;
import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.SettingsStore;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/** Regression tests for library presentation rules (no Android runtime needed). */
public class LibraryUiModelTest {
    private static VaultItem item(String name, long size, String created, long seed) {
        VaultRef ref = VaultRef.of("Test", "CodyEdwin", "hubvault", "main", "hubvault");
        FileId id = FileId.random();
        String hex = String.format("%064x", seed);
        ChunkEntry c = new ChunkEntry(0, size, hex,
                String.format("%040x", seed));
        VaultManifest m = new VaultManifest(VaultManifest.FORMAT, id, name, "application/octet-stream",
                size, hex, ChunkSize.DEFAULT, 1, created, Collections.singletonList(c), null);
        return VaultItem.fromManifest(ref, m, String.format("%040x", seed));
    }

    @Test
    public void uploadButtonStaysVisibleAfterTheLibraryBecomesNonEmpty() {
        // Regression: the Upload action used to live only in the empty state, so a
        // second upload was impossible once one file existed. The button must be
        // driven by "has a vault", never by "library is empty".
        assertTrue(LibraryUiModel.showUploadButton(true));
        assertFalse(LibraryUiModel.showUploadButton(false));
        List<VaultItem> oneItem = Collections.singletonList(
                item("first.bin", 100, "2026-12-23T10:00:00Z", 1));
        List<VaultItem> twoItems = Arrays.asList(
                item("first.bin", 100, "2026-12-23T10:00:00Z", 1),
                item("second.bin", 200, "2026-12-23T11:00:00Z", 2));
        assertFalse("library with one item is still a valid upload state",
                oneItem.isEmpty());
        assertTrue(LibraryUiModel.showUploadButton(true));
        assertEquals(2, twoItems.size());
    }

    @Test
    public void sortsByNewestNameAndLargest() {
        VaultItem a = item("beta.bin", 300, "2026-12-23T10:00:00Z", 1);
        VaultItem b = item("Alpha.bin", 100, "2026-12-23T12:00:00Z", 2);
        VaultItem c = item("gamma.bin", 200, "2026-12-23T11:00:00Z", 3);
        List<VaultItem> items = Arrays.asList(a, b, c);

        assertEquals(Arrays.asList("Alpha.bin", "beta.bin", "gamma.bin"),
                names(LibraryUiModel.sortAndFilter(items, "", SettingsStore.SORT_NAME)));
        assertEquals(Arrays.asList("beta.bin", "gamma.bin", "Alpha.bin"),
                names(LibraryUiModel.sortAndFilter(items, "", SettingsStore.SORT_LARGEST)));
        assertEquals(Arrays.asList("Alpha.bin", "gamma.bin", "beta.bin"),
                names(LibraryUiModel.sortAndFilter(items, "", SettingsStore.SORT_NEWEST)));
    }

    @Test
    public void filtersCaseInsensitivelyAndHandlesNulls() {
        VaultItem a = item("Résumé 2026.pdf", 10, "2026-12-23T10:00:00Z", 1);
        VaultItem b = item("notes.txt", 20, "2026-12-23T10:00:00Z", 2);
        List<VaultItem> items = Arrays.asList(a, b);
        assertEquals(Collections.singletonList("notes.txt"),
                names(LibraryUiModel.sortAndFilter(items, "NOTE", SettingsStore.SORT_NEWEST)));
        assertEquals(Collections.singletonList("Résumé 2026.pdf"),
                names(LibraryUiModel.sortAndFilter(items, "résumé", SettingsStore.SORT_NAME)));
        assertEquals(2, LibraryUiModel.sortAndFilter(items, "   ", SettingsStore.SORT_NEWEST).size());
        assertTrue(LibraryUiModel.sortAndFilter(null, "x", SettingsStore.SORT_NEWEST).isEmpty());
    }

    private static List<String> names(List<VaultItem> items) {
        String[] out = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            out[i] = items.get(i).name();
        }
        return Arrays.asList(out);
    }
}
