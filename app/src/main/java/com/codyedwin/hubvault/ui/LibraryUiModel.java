package com.codyedwin.hubvault.ui;

import com.codyedwin.hubvault.core.vault.VaultItem;
import com.codyedwin.hubvault.data.SettingsStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure-JVM presentation rules for the library screen, extracted so the
 * "upload entry point disappears after the first upload" regression is
 * covered by a plain JUnit test on the JVM.
 */
public final class LibraryUiModel {
    private LibraryUiModel() {}

    /**
     * The Upload button belongs to the library header for every configured
     * vault, regardless of whether files are cached/listed. It must never be
     * tied to the empty state (which disappears after the first upload).
     */
    public static boolean showUploadButton(boolean hasActiveVault) {
        return hasActiveVault;
    }

    public static List<VaultItem> sortAndFilter(List<VaultItem> items, String query, int sortMode) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.getDefault());
        List<VaultItem> out = new ArrayList<>();
        if (items != null) {
            for (VaultItem item : items) {
                if (needle.isEmpty()
                        || item.name().toLowerCase(Locale.getDefault()).contains(needle)) {
                    out.add(item);
                }
            }
        }
        Comparator<VaultItem> comparator;
        if (sortMode == SettingsStore.SORT_NAME) {
            comparator = Comparator.comparing(VaultItem::name, String.CASE_INSENSITIVE_ORDER);
        } else if (sortMode == SettingsStore.SORT_LARGEST) {
            comparator = (a, b) -> Long.compare(b.size(), a.size());
        } else {
            comparator = (a, b) -> {
                int byDate = b.createdAt().compareTo(a.createdAt());
                return byDate != 0 ? byDate
                        : a.name().compareToIgnoreCase(b.name());
            };
        }
        out.sort(comparator);
        return out;
    }
}
