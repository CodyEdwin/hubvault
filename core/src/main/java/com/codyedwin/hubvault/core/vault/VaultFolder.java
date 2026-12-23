package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.layout.FileId;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;

/**
 * A HubVault folder marker. Stored at {@code <prefix>/folders/<id>.json} with
 * format {@code hubvault-folder/1}. The root folder is implicit (parentId null).
 * Names are validated: trimmed, non-empty, max 120 chars, no path separators or
 * control characters. IDs are UUIDs, so names are metadata only and never used
 * to derive repository paths.
 */
public final class VaultFolder {
    public static final String FORMAT = "hubvault-folder/1";
    public static final int MAX_NAME_LENGTH = 120;

    private final String format;
    private final FileId id;
    private final String name;
    private final FileId parentId;
    private final String createdAt;

    public VaultFolder(String format, FileId id, String name, FileId parentId, String createdAt) {
        if (!FORMAT.equals(format)) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Unsupported folder format: " + format);
        }
        if (id == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Folder id is required");
        }
        String normalized = normalizeName(name);
        if (parentId != null && parentId.equals(id)) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "A folder cannot be its own parent");
        }
        if (createdAt == null || createdAt.isEmpty() || createdAt.length() > 40) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Folder createdAt is required");
        }
        try {
            Instant.parse(createdAt);
        } catch (DateTimeParseException e) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Folder createdAt must be an ISO-8601 instant");
        }
        this.format = format;
        this.id = id;
        this.name = normalized;
        this.parentId = parentId;
        this.createdAt = createdAt;
    }

    /** Validates and trims a folder name; rejects empty names, path separators and controls. */
    public static String normalizeName(String raw) {
        if (raw == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Folder name is required");
        }
        String name = raw.trim();
        if (name.isEmpty()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Folder name must not be empty");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Folder name is too long (max " + MAX_NAME_LENGTH + " characters)");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == 0 || c < 0x20 || c == 0x7f) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Folder name must not contain path separators or control characters");
            }
        }
        return name;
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

    /** Parent folder id, or null for a folder directly under the implicit root. */
    public FileId parentId() {
        return parentId;
    }

    public String createdAt() {
        return createdAt;
    }

    public VaultFolder withName(String newName) {
        return new VaultFolder(format, id, newName, parentId, createdAt);
    }

    public VaultFolder withParent(FileId newParentId) {
        return new VaultFolder(format, id, name, newParentId, createdAt);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VaultFolder)) {
            return false;
        }
        VaultFolder f = (VaultFolder) other;
        return format.equals(f.format) && id.equals(f.id) && name.equals(f.name)
                && Objects.equals(parentId, f.parentId) && createdAt.equals(f.createdAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(format, id, name, parentId, createdAt);
    }

    @Override
    public String toString() {
        return "VaultFolder{" + name + " id=" + id + " parent=" + parentId + "}";
    }
}
