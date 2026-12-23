package com.codyedwin.hubvault.core.vault;

import com.codyedwin.hubvault.core.chunk.ChunkPlan;
import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.crypto.CryptoException;
import com.codyedwin.hubvault.core.crypto.KeyMaterial;
import com.codyedwin.hubvault.core.crypto.Zeroize;
import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.ChunkEntry;
import com.codyedwin.hubvault.core.manifest.EncryptionSpec;
import com.codyedwin.hubvault.core.manifest.ManifestCodec;
import com.codyedwin.hubvault.core.manifest.VaultManifest;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Durable state of one upload, persisted after every completed chunk so an
 * interrupted upload can resume with byte-identical ciphertext (same file id,
 * salt and nonce prefix) and skip chunks whose blobs already exist remotely.
 *
 * <p>The passphrase and derived key are never part of this record; only a
 * one-way HMAC key verifier ({@code KeyCheck}) is stored so a wrong passphrase
 * is rejected before resuming. {@link #toJson()} is stored in the app's SQLite
 * transfer records and is also the payload used for resumable-session tests.</p>
 */
public final class UploadSession {
    public static final String FORMAT = "hubvault-upload/1";
    private static final Pattern HEX64 = Pattern.compile("\\A[0-9a-f]{64}\\z");
    private static final Pattern HEX40 = Pattern.compile("\\A[0-9a-f]{40}\\z");

    private final FileId fileId;
    private final String name;
    private final String mime;
    private final long fileSize;
    private final int chunkSize;
    private final int chunkCount;
    private final String createdAt;
    private final boolean encrypted;
    private final byte[] salt;
    private final byte[] noncePrefix;
    private final String keyVerifier;
    private final FileId folderId;
    private final List<ChunkState> chunks;
    private String plaintextSha256;
    private String manifestJson;
    private String manifestBlobSha;
    private boolean published;
    private String commitSha;

    /** Mutable per-chunk state (index, plaintext size, hashes, uploaded blob). */
    static final class ChunkState {
        final int index;
        final long size;
        String sha256;
        String storedSha256;
        String blob;

        ChunkState(int index, long size) {
            this.index = index;
            this.size = size;
        }

        boolean isUploaded() {
            return blob != null && sha256 != null && storedSha256 != null;
        }
    }

    private UploadSession(FileId fileId, String name, String mime, long fileSize, int chunkSize,
                          String createdAt, boolean encrypted, byte[] salt, byte[] noncePrefix,
                          String keyVerifier, FileId folderId) {
        this.fileId = fileId;
        this.name = name;
        this.mime = mime;
        this.fileSize = fileSize;
        this.chunkSize = chunkSize;
        this.createdAt = createdAt;
        this.encrypted = encrypted;
        this.salt = salt;
        this.noncePrefix = noncePrefix;
        this.keyVerifier = keyVerifier;
        this.folderId = folderId;
        ChunkPlan plan = ChunkPlan.forFile(fileSize, chunkSize);
        this.chunkCount = plan.chunkCount();
        List<ChunkState> list = new ArrayList<>(chunkCount);
        for (int i = 0; i < chunkCount; i++) {
            list.add(new ChunkState(i, plan.sizeOf(i)));
        }
        this.chunks = list;
    }

    /** Creates a fresh session for a new upload (root folder). */
    public static UploadSession create(FileId fileId, String name, String mime, long fileSize,
                                       int chunkSize, byte[] salt, byte[] noncePrefix,
                                       String keyVerifier, String createdAt) {
        return create(fileId, name, mime, fileSize, chunkSize, salt, noncePrefix, keyVerifier,
                createdAt, null);
    }

    /** Creates a fresh session for a new upload into {@code folderId} (null = root). */
    public static UploadSession create(FileId fileId, String name, String mime, long fileSize,
                                       int chunkSize, byte[] salt, byte[] noncePrefix,
                                       String keyVerifier, String createdAt, FileId folderId) {
        if (fileId == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "File id is required");
        }
        VaultManifest.validateName(name);
        VaultManifest.validateMime(mime);
        VaultManifest.validateCreatedAt(createdAt);
        ChunkSize.requireAllowed(chunkSize);
        boolean enc = salt != null || noncePrefix != null || keyVerifier != null;
        if (enc) {
            if (salt == null || salt.length != EncryptionSpec.SALT_BYTES
                    || noncePrefix == null || noncePrefix.length != EncryptionSpec.NONCE_PREFIX_BYTES
                    || keyVerifier == null || !HEX64.matcher(keyVerifier).matches()) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Encrypted session requires 16-byte salt, 8-byte nonce prefix and key verifier");
            }
        }
        return new UploadSession(fileId, name, mime, fileSize, chunkSize, createdAt, enc,
                salt == null ? null : salt.clone(), noncePrefix == null ? null : noncePrefix.clone(),
                keyVerifier, folderId);
    }

    static UploadSession fromUnchecked(FileId fileId, String name, String mime, long fileSize,
                                       int chunkSize, String createdAt, byte[] salt,
                                       byte[] noncePrefix, String keyVerifier, FileId folderId) {
        // Used by the parser which validates all inputs first.
        return new UploadSession(fileId, name, mime, fileSize, chunkSize, createdAt,
                salt != null, salt, noncePrefix, keyVerifier, folderId);
    }

    public FileId fileId() {
        return fileId;
    }

    public String name() {
        return name;
    }

    public String mime() {
        return mime;
    }

    public long fileSize() {
        return fileSize;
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

    public boolean encrypted() {
        return encrypted;
    }

    /** Destination folder id (null = root), persisted for resumable uploads. */
    public FileId folderId() {
        return folderId;
    }

    public byte[] salt() {
        return salt == null ? null : salt.clone();
    }

    public byte[] noncePrefix() {
        return noncePrefix == null ? null : noncePrefix.clone();
    }

    public String keyVerifier() {
        return keyVerifier;
    }

    public String plaintextSha256() {
        return plaintextSha256;
    }

    public String manifestJson() {
        return manifestJson;
    }

    public String manifestBlobSha() {
        return manifestBlobSha;
    }

    public boolean isPublished() {
        return published;
    }

    public String commitSha() {
        return commitSha;
    }

    ChunkState chunkState(int index) {
        return chunks.get(index);
    }

    ChunkPlan plan() {
        return ChunkPlan.forFile(fileSize, chunkSize);
    }

    /** Number of chunks recorded as uploaded. */
    public synchronized int uploadedChunks() {
        int n = 0;
        for (ChunkState c : chunks) {
            if (c.isUploaded()) {
                n++;
            }
        }
        return n;
    }

    /** Stored (ciphertext) bytes of chunks recorded as uploaded. */
    public synchronized long uploadedStoredBytes() {
        long total = 0;
        for (ChunkState c : chunks) {
            if (c.isUploaded()) {
                total += c.size + (encrypted ? EncryptionSpec.TAG_BITS / 8 : 0);
            }
        }
        return total;
    }

    /** Plaintext bytes of chunks recorded as uploaded (for progress reporting). */
    public synchronized long uploadedPlaintextBytes() {
        long total = 0;
        for (ChunkState c : chunks) {
            if (c.isUploaded()) {
                total += c.size;
            }
        }
        return total;
    }

    /** Total stored bytes for all chunks (plaintext + GCM tags when encrypted). */
    public long totalStoredBytes() {
        return fileSize + (encrypted ? (long) chunkCount * (EncryptionSpec.TAG_BITS / 8) : 0);
    }

    synchronized void markChunkUploaded(int index, String plainSha, String storedSha,
                                        String blobSha) {
        if (index < 0 || index >= chunks.size()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Chunk index out of range");
        }
        if (plainSha == null || !HEX64.matcher(plainSha).matches()
                || storedSha == null || !HEX64.matcher(storedSha).matches()
                || blobSha == null || !HEX40.matcher(blobSha).matches()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Invalid chunk hashes for session update");
        }
        ChunkState c = chunks.get(index);
        c.sha256 = plainSha;
        c.storedSha256 = storedSha;
        c.blob = blobSha;
    }

    synchronized void setPlaintextSha256(String sha) {
        this.plaintextSha256 = sha;
    }

    synchronized void setManifestJson(String json) {
        this.manifestJson = json;
    }

    synchronized void setManifestBlobSha(String sha) {
        this.manifestBlobSha = sha;
    }

    synchronized void markPublished(String commit) {
        this.commitSha = commit;
        this.published = true;
    }

    /** Serializes the session; safe to store in SQLite/settings. */
    public synchronized String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("format", FORMAT);
            o.put("fileId", fileId.toString());
            o.put("name", name);
            o.put("mime", mime);
            o.put("size", fileSize);
            o.put("chunkSize", chunkSize);
            o.put("chunkCount", chunkCount);
            o.put("createdAt", createdAt);
            o.put("encrypted", encrypted);
            o.put("salt", salt == null ? JSONObject.NULL
                    : Base64.getEncoder().withoutPadding().encodeToString(salt));
            o.put("noncePrefix", noncePrefix == null ? JSONObject.NULL
                    : Base64.getEncoder().withoutPadding().encodeToString(noncePrefix));
            o.put("keyVerifier", keyVerifier == null ? JSONObject.NULL : keyVerifier);
            if (folderId != null) {
                o.put("folderId", folderId.toString());
            }
            JSONArray arr = new JSONArray();
            for (ChunkState c : chunks) {
                JSONObject co = new JSONObject();
                co.put("index", c.index);
                co.put("size", c.size);
                co.put("sha256", c.sha256 == null ? JSONObject.NULL : c.sha256);
                co.put("storedSha256", c.storedSha256 == null ? JSONObject.NULL : c.storedSha256);
                co.put("blob", c.blob == null ? JSONObject.NULL : c.blob);
                arr.put(co);
            }
            o.put("chunks", arr);
            o.put("plaintextSha256", plaintextSha256 == null ? JSONObject.NULL : plaintextSha256);
            o.put("manifestJson", manifestJson == null ? JSONObject.NULL : manifestJson);
            o.put("manifestBlobSha", manifestBlobSha == null ? JSONObject.NULL : manifestBlobSha);
            o.put("published", published);
            o.put("commitSha", commitSha == null ? JSONObject.NULL : commitSha);
            return o.toString();
        } catch (JSONException e) {
            throw new VaultException(VaultException.Code.IO, "Failed to serialize upload session", e);
        }
    }

    /** Parses and validates a session previously produced by {@link #toJson()}. */
    public static UploadSession parse(String json) {
        if (json == null || json.trim().isEmpty()) {
            throw new VaultException(VaultException.Code.INVALID_INPUT, "Upload session is empty");
        }
        try {
            JSONObject o = new JSONObject(json);
            if (!FORMAT.equals(o.optString("format", ""))) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Unsupported upload session format");
            }
            FileId id = FileId.parse(requireString(o, "fileId"));
            String name = requireString(o, "name");
            String mime = requireString(o, "mime");
            long size = requireLong(o, "size");
            int chunkSize = requireInt(o, "chunkSize");
            int count = requireInt(o, "chunkCount");
            String createdAt = requireString(o, "createdAt");
            boolean encrypted = o.getBoolean("encrypted");
            byte[] salt = decodeNullableBytes(o, "salt");
            byte[] nonce = decodeNullableBytes(o, "noncePrefix");
            String keyVerifier = optNullableString(o, "keyVerifier");
            if (encrypted) {
                if (salt == null || salt.length != EncryptionSpec.SALT_BYTES
                        || nonce == null || nonce.length != EncryptionSpec.NONCE_PREFIX_BYTES
                        || keyVerifier == null || !HEX64.matcher(keyVerifier).matches()) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session has incomplete encryption parameters");
                }
            } else if (salt != null || nonce != null || keyVerifier != null) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Plain upload session must not carry encryption parameters");
            }
            FileId folderId = null;
            Object rawFolder = o.opt("folderId");
            if (rawFolder != null && rawFolder != JSONObject.NULL) {
                if (!(rawFolder instanceof String)) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session folderId must be a string or null");
                }
                try {
                    folderId = FileId.parse((String) rawFolder);
                } catch (com.codyedwin.hubvault.core.layout.LayoutException e) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session folderId is invalid", e);
                }
            }
            UploadSession s = fromUnchecked(id, name, mime, size, chunkSize, createdAt,
                    salt, nonce, keyVerifier, folderId);
            if (s.chunkCount != count) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Upload session chunk count does not match file size");
            }
            JSONArray arr = o.getJSONArray("chunks");
            if (arr.length() != count) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Upload session chunk list is inconsistent");
            }
            for (int i = 0; i < count; i++) {
                JSONObject co = arr.getJSONObject(i);
                ChunkState c = s.chunks.get(i);
                if (requireInt(co, "index") != i || requireLong(co, "size") != c.size) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session chunk " + i + " is inconsistent");
                }
                String sha = optNullableString(co, "sha256");
                String storedSha = optNullableString(co, "storedSha256");
                String blob = optNullableString(co, "blob");
                if (sha != null && !HEX64.matcher(sha).matches()
                        || storedSha != null && !HEX64.matcher(storedSha).matches()
                        || blob != null && !HEX40.matcher(blob).matches()) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session chunk " + i + " has invalid hashes");
                }
                if ((sha == null) != (storedSha == null) || (sha == null) != (blob == null)) {
                    throw new VaultException(VaultException.Code.INVALID_INPUT,
                            "Upload session chunk " + i + " is partially uploaded");
                }
                c.sha256 = sha;
                c.storedSha256 = storedSha;
                c.blob = blob;
            }
            s.plaintextSha256 = optNullableString(o, "plaintextSha256");
            s.manifestJson = optNullableString(o, "manifestJson");
            s.manifestBlobSha = optNullableString(o, "manifestBlobSha");
            s.published = o.optBoolean("published", false);
            s.commitSha = optNullableString(o, "commitSha");
            if (s.manifestBlobSha != null && !HEX40.matcher(s.manifestBlobSha).matches()) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Upload session manifest blob SHA is invalid");
            }
            return s;
        } catch (JSONException e) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session is not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Builds the final manifest from recorded chunk states (once all chunks are uploaded). */
    synchronized VaultManifest buildManifest() {
        if (plaintextSha256 == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Cannot build manifest before the whole-file hash is known");
        }
        List<ChunkEntry> entries = new ArrayList<>(chunks.size());
        for (ChunkState c : chunks) {
            if (!c.isUploaded()) {
                throw new VaultException(VaultException.Code.INVALID_INPUT,
                        "Chunk " + c.index + " has not been uploaded");
            }
            entries.add(new ChunkEntry(c.index, c.size, c.sha256, c.blob));
        }
        EncryptionSpec spec = null;
        if (encrypted) {
            spec = new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF,
                    EncryptionSpec.ITERATIONS, salt, noncePrefix, EncryptionSpec.TAG_BITS);
        }
        return new VaultManifest(VaultManifest.FORMAT, fileId, name, mime, fileSize,
                plaintextSha256, chunkSize, chunkCount, createdAt, entries, spec, folderId);
    }

    /** Wipes sensitive buffers; the session itself holds no passphrase or key. */
    public void wipe() {
        Zeroize.wipe(salt);
        Zeroize.wipe(noncePrefix);
    }

    private static String requireString(JSONObject o, String key) {
        String v = optNullableString(o, key);
        if (v == null) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session is missing " + key);
        }
        return v;
    }

    private static String optNullableString(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        if (!(v instanceof String)) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session field " + key + " must be a string");
        }
        return (String) v;
    }

    private static long requireLong(JSONObject o, String key) {
        Object v = o.opt(key);
        if (!(v instanceof Number)) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session field " + key + " must be an integer");
        }
        return ((Number) v).longValue();
    }

    private static int requireInt(JSONObject o, String key) {
        long v = requireLong(o, key);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session field " + key + " is out of range");
        }
        return (int) v;
    }

    private static byte[] decodeNullableBytes(JSONObject o, String key) {
        String text = optNullableString(o, key);
        if (text == null) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new VaultException(VaultException.Code.INVALID_INPUT,
                    "Upload session field " + key + " is not valid base64", e);
        }
    }

    @Override
    public String toString() {
        return "UploadSession{" + fileId + " " + name + " chunks=" + uploadedChunks() + "/"
                + chunkCount + " encrypted=" + encrypted + " published=" + published + "}";
    }
}
