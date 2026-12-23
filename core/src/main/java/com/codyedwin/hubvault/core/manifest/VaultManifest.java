package com.codyedwin.hubvault.core.manifest;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.layout.RepoLayout;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable, validated HubVault manifest version 1.
 *
 * <p>Invariants enforced here (and therefore on every decoded manifest):
 * format is {@code hubvault/1}; the id is a canonical UUID; chunk size is one
 * of the allowed options; the chunk list has exactly the expected count, in
 * index order, with exact per-chunk plaintext sizes; all digests are
 * lowercase hex; encryption parameters (when present) are complete.</p>
 */
public final class VaultManifest {
    public static final String FORMAT = "hubvault/1";
    public static final int MAX_NAME_LENGTH = 500;
    public static final int MAX_MIME_LENGTH = 200;

    private final String format;
    private final FileId id;
    private final String name;
    private final String mime;
    private final long size;
    private final String sha256;
    private final int chunkSize;
    private final int chunkCount;
    private final String createdAt;
    private final List<ChunkEntry> chunks;
    private final EncryptionSpec encryption;
    private final FileId folderId;

    public VaultManifest(String format, FileId id, String name, String mime, long size,
                         String sha256, int chunkSize, int chunkCount, String createdAt,
                         List<ChunkEntry> chunks, EncryptionSpec encryption) {
        this(format, id, name, mime, size, sha256, chunkSize, chunkCount, createdAt, chunks,
                encryption, null);
    }

    /**
     * Full v1 constructor. {@code folderId} is optional ({@code null} = root);
     * it extends manifest v1 backward-compatibly as an optional JSON field.
     */
    public VaultManifest(String format, FileId id, String name, String mime, long size,
                         String sha256, int chunkSize, int chunkCount, String createdAt,
                         List<ChunkEntry> chunks, EncryptionSpec encryption, FileId folderId) {
        if (!FORMAT.equals(format)) {
            throw new ManifestException("Unsupported manifest format: " + format);
        }
        if (id == null) {
            throw new ManifestException("Manifest id is required");
        }
        validateName(name);
        validateMime(mime);
        if (size < 0) {
            throw new ManifestException("Manifest size must not be negative");
        }
        if (!ChunkEntry.isLowerHexSha256(sha256)) {
            throw new ManifestException("Manifest sha256 must be 64 lowercase hex characters");
        }
        if (!ChunkSize.isAllowed(chunkSize)) {
            throw new ManifestException("Manifest chunkSize is not an allowed value");
        }
        validateCreatedAt(createdAt);
        if (chunks == null) {
            throw new ManifestException("Manifest chunks are required");
        }
        int expected = ChunkSize.chunkCount(size, chunkSize);
        if (expected > RepoLayout.MAX_CHUNKS) {
            throw new ManifestException("File exceeds the maximum chunk count");
        }
        if (chunkCount != expected) {
            throw new ManifestException(
                    "chunkCount " + chunkCount + " does not match expected " + expected);
        }
        if (chunks.size() != chunkCount) {
            throw new ManifestException(
                    "Manifest lists " + chunks.size() + " chunks but chunkCount is " + chunkCount);
        }
        List<ChunkEntry> copy = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            ChunkEntry entry = chunks.get(i);
            if (entry == null) {
                throw new ManifestException("Manifest chunk " + i + " is missing");
            }
            if (entry.index() != i) {
                throw new ManifestException(
                        "Manifest chunk at position " + i + " has index " + entry.index());
            }
            long expectedSize = expectedChunkSize(size, chunkSize, i, expected);
            if (entry.size() != expectedSize) {
                throw new ManifestException("Chunk " + i + " has size " + entry.size()
                        + " but expected " + expectedSize);
            }
            copy.add(entry);
        }
        this.format = format;
        this.id = id;
        this.name = name;
        this.mime = mime;
        this.size = size;
        this.sha256 = sha256;
        this.chunkSize = chunkSize;
        this.chunkCount = chunkCount;
        this.createdAt = createdAt;
        this.chunks = Collections.unmodifiableList(copy);
        this.encryption = encryption;
        this.folderId = folderId;
    }

    /** Plaintext size of chunk {@code index} for a file of {@code size} bytes. */
    public static long expectedChunkSize(long size, int chunkSize, int index, int chunkCount) {
        if (index < 0 || index >= chunkCount) {
            throw new ManifestException("Chunk index out of range");
        }
        if (size == 0) {
            return 0;
        }
        if (index < chunkCount - 1) {
            return chunkSize;
        }
        return size - (long) (chunkCount - 1) * chunkSize;
    }

    public static void validateName(String name) {
        if (name == null || name.isEmpty()) {
            throw new ManifestException("File name is required");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new ManifestException("File name is too long");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == 0 || (c < 0x20 && c != '\t') || c == 0x7f) {
                throw new ManifestException("File name contains control characters");
            }
        }
    }

    public static void validateMime(String mime) {
        if (mime == null || mime.isEmpty() || mime.length() > MAX_MIME_LENGTH) {
            throw new ManifestException("MIME type is required and must be short");
        }
        for (int i = 0; i < mime.length(); i++) {
            char c = mime.charAt(i);
            if (c <= 0x20 || c == 0x7f) {
                throw new ManifestException("MIME type contains invalid characters");
            }
        }
    }

    public static void validateCreatedAt(String createdAt) {
        if (createdAt == null || createdAt.isEmpty() || createdAt.length() > 40) {
            throw new ManifestException("createdAt is required");
        }
        try {
            Instant.parse(createdAt);
        } catch (DateTimeParseException e) {
            throw new ManifestException("createdAt must be an ISO-8601 instant", e);
        }
    }

    public String format() {
        return format;
    }

    public FileId id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String mime() {
        return mime;
    }

    public long size() {
        return size;
    }

    public String sha256() {
        return sha256;
    }

    public int chunkSize() {
        return chunkSize;
    }

    public int chunkCount() {
        return chunkCount;
    }

    public String createdAt() {
        return createdAt;
    }

    public List<ChunkEntry> chunks() {
        return chunks;
    }

    public ChunkEntry chunk(int index) {
        return chunks.get(index);
    }

    public EncryptionSpec encryption() {
        return encryption;
    }

    /** Folder id on the vault, or null when the file lives in the root folder. */
    public FileId folderId() {
        return folderId;
    }

    /** Returns a copy assigned to another folder (null = root). */
    public VaultManifest withFolderId(FileId newFolderId) {
        return new VaultManifest(format, id, name, mime, size, sha256, chunkSize, chunkCount,
                createdAt, chunks, encryption, newFolderId);
    }

    public boolean isEncrypted() {
        return encryption != null;
    }

    /** Stored ciphertext length of a chunk (plaintext size + 16-byte GCM tag when encrypted). */
    public long storedChunkSize(int index) {
        long plain = chunks.get(index).size();
        return encryption == null ? plain : plain + EncryptionSpec.TAG_BITS / 8;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VaultManifest)) {
            return false;
        }
        VaultManifest m = (VaultManifest) other;
        return size == m.size && chunkSize == m.chunkSize && chunkCount == m.chunkCount
                && format.equals(m.format) && id.equals(m.id) && name.equals(m.name)
                && mime.equals(m.mime) && sha256.equals(m.sha256)
                && createdAt.equals(m.createdAt) && chunks.equals(m.chunks)
                && Objects.equals(encryption, m.encryption)
                && Objects.equals(folderId, m.folderId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(format, id, name, mime, size, sha256, chunkSize, chunkCount,
                createdAt, chunks, encryption, folderId);
    }

    @Override
    public String toString() {
        return "VaultManifest{" + format + " id=" + id + " name=" + name + " size=" + size
                + " chunks=" + chunkCount + " encrypted=" + isEncrypted() + "}";
    }
}
