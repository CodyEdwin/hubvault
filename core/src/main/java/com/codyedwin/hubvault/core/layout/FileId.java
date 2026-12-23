package com.codyedwin.hubvault.core.layout;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A validated file identifier backed by a canonical UUID string.
 *
 * <p>File ids are generated locally ({@link #random()}) and parsed strictly from
 * the canonical 8-4-4-4-12 hexadecimal form. Java's {@link UUID#fromString}
 * accepts shortened groups, so a strict pattern is applied first. A
 * {@code FileId} can never contain a path separator or traversal segment.</p>
 */
public final class FileId {
    private static final Pattern CANONICAL = Pattern.compile(
            "\\A[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\z");

    private final UUID uuid;
    private final String text;

    private FileId(UUID uuid, String text) {
        this.uuid = uuid;
        this.text = text;
    }

    /** Creates a new random file id (version 4 UUID). */
    public static FileId random() {
        UUID uuid = UUID.randomUUID();
        return new FileId(uuid, uuid.toString().toLowerCase(Locale.ROOT));
    }

    /**
     * Parses a canonical UUID string (case-insensitive, canonical lowercase output).
     *
     * @throws LayoutException if the value is null or not a canonical UUID
     */
    public static FileId parse(String value) {
        if (value == null) {
            throw new LayoutException("File id is missing");
        }
        if (!CANONICAL.matcher(value).matches()) {
            throw new LayoutException("Invalid file id: expected a canonical UUID");
        }
        UUID uuid = UUID.fromString(value);
        return new FileId(uuid, value.toLowerCase(Locale.ROOT));
    }

    public UUID uuid() {
        return uuid;
    }

    /** Canonical lowercase UUID text, safe as a single path segment. */
    @Override
    public String toString() {
        return text;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof FileId)) {
            return false;
        }
        return text.equals(((FileId) other).text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }
}
