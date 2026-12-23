package com.codyedwin.hubvault.core.chunk;

import java.util.Locale;

/** Allowed chunk sizes for HubVault files. */
public final class ChunkSize {
    public static final int MIN = 256 * 1024;
    public static final int DEFAULT = 1024 * 1024;
    public static final int MAX = 4 * 1024 * 1024;

    /** Selectable sizes, smallest first: 256 KiB, 512 KiB, 1 MiB, 2 MiB, 4 MiB. */
    public static final int[] OPTIONS = {
            MIN, 512 * 1024, DEFAULT, 2 * 1024 * 1024, MAX
    };

    private ChunkSize() {}

    public static boolean isAllowed(int chunkSize) {
        for (int option : OPTIONS) {
            if (option == chunkSize) {
                return true;
            }
        }
        return false;
    }

    public static void requireAllowed(int chunkSize) {
        if (!isAllowed(chunkSize)) {
            throw new IllegalArgumentException(
                    "Chunk size must be one of 256 KiB, 512 KiB, 1 MiB, 2 MiB or 4 MiB");
        }
    }

    /** Human-readable label such as {@code 1 MiB}. */
    public static String label(int chunkSize) {
        requireAllowed(chunkSize);
        if (chunkSize >= 1024 * 1024) {
            return (chunkSize / (1024 * 1024)) + " MiB";
        }
        return (chunkSize / 1024) + " KiB";
    }

    /** Number of chunks for a file size; an empty file is one zero-byte chunk. */
    public static int chunkCount(long fileSize, int chunkSize) {
        if (fileSize < 0) {
            throw new IllegalArgumentException("File size must not be negative");
        }
        requireAllowed(chunkSize);
        if (fileSize == 0) {
            return 1;
        }
        long count = (fileSize + chunkSize - 1L) / chunkSize;
        if (count > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("File is too large for the chunk count limit");
        }
        return (int) count;
    }

    public static String describe(int chunkSize) {
        return String.format(Locale.ROOT, "%d bytes", chunkSize);
    }
}
