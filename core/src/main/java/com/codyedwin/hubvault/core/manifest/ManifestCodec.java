package com.codyedwin.hubvault.core.manifest;

import com.codyedwin.hubvault.core.layout.FileId;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * JSON codec for {@link VaultManifest} v1. Encoding is canonical in structure
 * (fixed key set); decoding is strict about types, required keys, unknown keys
 * and value invariants.
 */
public final class ManifestCodec {
    public static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;

    private static final Set<String> TOP_KEYS = new HashSet<>(Arrays.asList(
            "format", "id", "name", "mime", "size", "sha256", "chunkSize", "chunkCount",
            "createdAt", "chunks", "encryption", "folderId"));
    private static final Set<String> REQUIRED_TOP_KEYS = new HashSet<>(Arrays.asList(
            "format", "id", "name", "mime", "size", "sha256", "chunkSize", "chunkCount",
            "createdAt", "chunks", "encryption"));
    private static final Set<String> CHUNK_KEYS = new HashSet<>(Arrays.asList(
            "index", "size", "sha256", "blob"));
    private static final Set<String> ENC_KEYS = new HashSet<>(Arrays.asList(
            "alg", "kdf", "iterations", "salt", "noncePrefix", "tagBits"));

    private ManifestCodec() {}

    public static String encode(VaultManifest manifest) {
        if (manifest == null) {
            throw new ManifestException("Manifest is required");
        }
        try {
            JSONObject root = new JSONObject();
            root.put("format", manifest.format());
            root.put("id", manifest.id().toString());
            root.put("name", manifest.name());
            root.put("mime", manifest.mime());
            root.put("size", manifest.size());
            root.put("sha256", manifest.sha256());
            root.put("chunkSize", manifest.chunkSize());
            root.put("chunkCount", manifest.chunkCount());
            root.put("createdAt", manifest.createdAt());

            JSONArray chunks = new JSONArray();
            for (ChunkEntry chunk : manifest.chunks()) {
                JSONObject c = new JSONObject();
                c.put("index", chunk.index());
                c.put("size", chunk.size());
                c.put("sha256", chunk.sha256());
                c.put("blob", chunk.blob());
                chunks.put(c);
            }
            root.put("chunks", chunks);

            EncryptionSpec enc = manifest.encryption();
            if (enc == null) {
                root.put("encryption", JSONObject.NULL);
            } else {
                JSONObject e = new JSONObject();
                e.put("alg", enc.alg());
                e.put("kdf", enc.kdf());
                e.put("iterations", enc.iterations());
                e.put("salt", b64(enc.salt()));
                e.put("noncePrefix", b64(enc.noncePrefix()));
                e.put("tagBits", enc.tagBits());
                root.put("encryption", e);
            }
            if (manifest.folderId() != null) {
                root.put("folderId", manifest.folderId().toString());
            }
            return root.toString();
        } catch (JSONException e) {
            throw new ManifestException("Failed to encode manifest", e);
        }
    }

    public static byte[] encodeUtf8(VaultManifest manifest) {
        return encode(manifest).getBytes(StandardCharsets.UTF_8);
    }

    public static VaultManifest decode(byte[] utf8) {
        if (utf8 == null || utf8.length == 0) {
            throw new ManifestException("Manifest is empty");
        }
        if (utf8.length > MAX_MANIFEST_BYTES) {
            throw new ManifestException("Manifest is too large");
        }
        return decode(new String(utf8, StandardCharsets.UTF_8));
    }

    public static VaultManifest decode(String json) {
        if (json == null) {
            throw new ManifestException("Manifest is empty");
        }
        if (json.length() > MAX_MANIFEST_BYTES) {
            throw new ManifestException("Manifest is too large");
        }
        if (json.trim().isEmpty()) {
            throw new ManifestException("Manifest is empty");
        }
        try {
            JSONObject root = new JSONObject(json);
            requireKeys(root, TOP_KEYS, REQUIRED_TOP_KEYS, "manifest");

            String format = requireString(root, "format", "manifest");
            FileId id;
            try {
                id = FileId.parse(requireString(root, "id", "manifest"));
            } catch (com.codyedwin.hubvault.core.layout.LayoutException e) {
                throw new ManifestException(e.getMessage(), e);
            }
            String name = requireString(root, "name", "manifest");
            String mime = requireString(root, "mime", "manifest");
            long size = requireLong(root, "size", "manifest");
            String sha256 = requireString(root, "sha256", "manifest");
            int chunkSize = requireInt(root, "chunkSize", "manifest");
            int chunkCount = requireInt(root, "chunkCount", "manifest");
            String createdAt = requireString(root, "createdAt", "manifest");

            Object rawChunks = root.get("chunks");
            if (!(rawChunks instanceof JSONArray)) {
                throw new ManifestException("manifest.chunks must be an array");
            }
            JSONArray arr = (JSONArray) rawChunks;
            if (arr.length() > 1_000_000) {
                throw new ManifestException("Manifest chunk list is too long");
            }
            List<ChunkEntry> chunks = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                Object raw = arr.get(i);
                if (!(raw instanceof JSONObject)) {
                    throw new ManifestException("manifest.chunks[" + i + "] must be an object");
                }
                JSONObject c = (JSONObject) raw;
                requireKeys(c, CHUNK_KEYS, "chunks[" + i + "]");
                chunks.add(new ChunkEntry(
                        requireInt(c, "index", "chunks[" + i + "]"),
                        requireLong(c, "size", "chunks[" + i + "]"),
                        requireString(c, "sha256", "chunks[" + i + "]"),
                        requireString(c, "blob", "chunks[" + i + "]")));
            }

            EncryptionSpec encryption = null;
            Object rawEnc = root.get("encryption");
            if (!(rawEnc instanceof JSONObject) && rawEnc != JSONObject.NULL) {
                throw new ManifestException("manifest.encryption must be null or an object");
            }
            if (rawEnc instanceof JSONObject) {
                JSONObject e = (JSONObject) rawEnc;
                requireKeys(e, ENC_KEYS, "encryption");
                encryption = new EncryptionSpec(
                        requireString(e, "alg", "encryption"),
                        requireString(e, "kdf", "encryption"),
                        requireInt(e, "iterations", "encryption"),
                        decodeB64(requireString(e, "salt", "encryption"), "salt",
                                EncryptionSpec.SALT_BYTES),
                        decodeB64(requireString(e, "noncePrefix", "encryption"), "noncePrefix",
                                EncryptionSpec.NONCE_PREFIX_BYTES),
                        requireInt(e, "tagBits", "encryption"));
            }

            FileId folderId = null;
            Object rawFolder = root.opt("folderId");
            if (rawFolder != null && rawFolder != JSONObject.NULL) {
                if (!(rawFolder instanceof String)) {
                    throw new ManifestException("manifest.folderId must be a string or null");
                }
                try {
                    folderId = FileId.parse((String) rawFolder);
                } catch (com.codyedwin.hubvault.core.layout.LayoutException e) {
                    throw new ManifestException("manifest.folderId is not a valid UUID: "
                            + e.getMessage(), e);
                }
            }

            return new VaultManifest(format, id, name, mime, size, sha256, chunkSize, chunkCount,
                    createdAt, chunks, encryption, folderId);
        } catch (JSONException e) {
            throw new ManifestException("Manifest is not valid JSON: " + e.getMessage(), e);
        }
    }

    /** Base64 without padding or line breaks, using the standard alphabet. */
    public static String b64(byte[] bytes) {
        return Base64.getEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] decodeB64(String text, String field, int expectedLength) {
        if (text == null || text.isEmpty()) {
            throw new ManifestException("encryption." + field + " is required");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new ManifestException("encryption." + field + " is not valid base64", e);
        }
        if (decoded.length != expectedLength) {
            throw new ManifestException(
                    "encryption." + field + " must decode to " + expectedLength + " bytes");
        }
        return decoded;
    }

    private static void requireKeys(JSONObject object, Set<String> allowed, String where) {
        requireKeys(object, allowed, allowed, where);
    }

    private static void requireKeys(JSONObject object, Set<String> allowed,
                                    Set<String> required, String where) {
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!allowed.contains(key)) {
                throw new ManifestException(where + " has unknown field: " + key);
            }
        }
        for (String key : required) {
            if (!object.has(key)) {
                throw new ManifestException(where + " is missing field: " + key);
            }
        }
    }

    private static String requireString(JSONObject o, String key, String where) {
        Object v = o.opt(key);
        if (!(v instanceof String)) {
            throw new ManifestException(where + "." + key + " must be a string");
        }
        return (String) v;
    }

    private static long requireLong(JSONObject o, String key, String where) {
        Object v = o.opt(key);
        if (!(v instanceof Integer || v instanceof Long || v instanceof Short
                || v instanceof Byte)) {
            throw new ManifestException(where + "." + key + " must be an integer");
        }
        return ((Number) v).longValue();
    }

    private static int requireInt(JSONObject o, String key, String where) {
        long value = requireLong(o, key, where);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new ManifestException(where + "." + key + " is out of range");
        }
        return (int) value;
    }
}
