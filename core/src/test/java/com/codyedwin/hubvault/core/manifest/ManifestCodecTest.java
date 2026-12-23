package com.codyedwin.hubvault.core.manifest;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.codyedwin.hubvault.core.chunk.ChunkSize;
import com.codyedwin.hubvault.core.layout.FileId;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ManifestCodecTest {
    private static final FileId ID =
            FileId.parse("123e4567-e89b-12d3-a456-426614174000");
    private static final String SHA_EMPTY =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final String SHA_A = repeatHex("a", 64);
    private static final String SHA_B = repeatHex("b", 64);
    private static final String BLOB_1 = repeatHex("1", 40);
    private static final String BLOB_2 = repeatHex("2", 40);

    private static String repeatHex(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    private static VaultManifest plainSingle() {
        List<ChunkEntry> chunks = Collections.singletonList(
                new ChunkEntry(0, 5, SHA_A, BLOB_1));
        return new VaultManifest(VaultManifest.FORMAT, ID, "hello.txt", "text/plain", 5,
                SHA_A, ChunkSize.DEFAULT, 1, "2026-12-23T10:00:00Z", chunks, null);
    }

    private static VaultManifest encryptedTwoChunks() {
        EncryptionSpec spec = new EncryptionSpec(
                EncryptionSpec.ALG, EncryptionSpec.KDF, EncryptionSpec.ITERATIONS,
                repeatBytes((byte) 7, 16), repeatBytes((byte) 9, 8), EncryptionSpec.TAG_BITS);
        List<ChunkEntry> chunks = Arrays.asList(
                new ChunkEntry(0, ChunkSize.MIN, SHA_A, BLOB_1),
                new ChunkEntry(1, 1234, SHA_B, BLOB_2));
        long size = (long) ChunkSize.MIN + 1234;
        return new VaultManifest(VaultManifest.FORMAT, ID, "réçipe 🍜.bin", "application/octet-stream",
                size, SHA_A, ChunkSize.MIN, 2, "2026-12-23T10:00:00.123Z", chunks, spec);
    }

    private static VaultManifest emptyEncrypted() {
        EncryptionSpec spec = EncryptionSpec.createRandom();
        List<ChunkEntry> chunks = Collections.singletonList(
                new ChunkEntry(0, 0, SHA_EMPTY, repeatHex("0", 40)));
        return new VaultManifest(VaultManifest.FORMAT, ID, "empty.dat", "application/octet-stream",
                0, SHA_EMPTY, ChunkSize.MAX, 1, "2026-12-23T10:00:00Z", chunks, spec);
    }

    private static byte[] repeatBytes(byte b, int n) {
        byte[] out = new byte[n];
        Arrays.fill(out, b);
        return out;
    }

    private static String encodeModified(VaultManifest m, String key, Object value) {
        try {
            JSONObject root = new JSONObject(ManifestCodec.encode(m));
            if (value == REMOVE) {
                root.remove(key);
            } else {
                root.put(key, value);
            }
            return root.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static final Object REMOVE = new Object();

    private static void expectDecodeFailure(String json, String messagePart) {
        try {
            ManifestCodec.decode(json);
            fail("Expected ManifestException for: " + messagePart);
        } catch (ManifestException e) {
            assertTrue("Message was: " + e.getMessage(),
                    e.getMessage() != null && e.getMessage().contains(messagePart));
        }
    }

    @Test
    public void plainManifestRoundTripsAndMatchesWireFormat() throws Exception {
        VaultManifest manifest = plainSingle();
        String json = ManifestCodec.encode(manifest);
        JSONObject root = new JSONObject(json);

        Set<String> keys = new HashSet<>();
        java.util.Iterator<String> it = root.keys();
        while (it.hasNext()) {
            keys.add(it.next());
        }
        assertEquals(new HashSet<>(Arrays.asList("format", "id", "name", "mime", "size",
                "sha256", "chunkSize", "chunkCount", "createdAt", "chunks", "encryption")), keys);
        assertEquals("hubvault/1", root.getString("format"));
        assertEquals(ID.toString(), root.getString("id"));
        assertEquals("hello.txt", root.getString("name"));
        assertEquals("text/plain", root.getString("mime"));
        assertEquals(5L, root.getLong("size"));
        assertEquals(SHA_A, root.getString("sha256"));
        assertEquals(ChunkSize.DEFAULT, root.getInt("chunkSize"));
        assertEquals(1, root.getInt("chunkCount"));
        assertEquals("2026-12-23T10:00:00Z", root.getString("createdAt"));
        assertTrue(root.isNull("encryption"));
        JSONArray chunks = root.getJSONArray("chunks");
        assertEquals(1, chunks.length());
        JSONObject c = chunks.getJSONObject(0);
        assertEquals(new HashSet<>(Arrays.asList("index", "size", "sha256", "blob")), c.keySet());
        assertEquals(0, c.getInt("index"));
        assertEquals(5L, c.getLong("size"));
        assertEquals(SHA_A, c.getString("sha256"));
        assertEquals(BLOB_1, c.getString("blob"));

        VaultManifest decoded = ManifestCodec.decode(json);
        assertEquals(manifest, decoded);
        assertNull(decoded.encryption());
        assertFalse(decoded.isEncrypted());
        assertEquals(5, decoded.storedChunkSize(0));
        assertEquals(manifest, ManifestCodec.decode(ManifestCodec.encodeUtf8(manifest)));
    }

    @Test
    public void encryptedManifestRoundTripsWithExactEncryptionFields() throws Exception {
        VaultManifest manifest = encryptedTwoChunks();
        String json = ManifestCodec.encode(manifest);
        JSONObject root = new JSONObject(json);
        JSONObject enc = root.getJSONObject("encryption");
        assertEquals(new HashSet<>(Arrays.asList("alg", "kdf", "iterations", "salt",
                "noncePrefix", "tagBits")), enc.keySet());
        assertEquals("AES-256-GCM", enc.getString("alg"));
        assertEquals("PBKDF2WithHmacSHA256", enc.getString("kdf"));
        assertEquals(210000, enc.getInt("iterations"));
        assertEquals(128, enc.getInt("tagBits"));
        assertArrayEquals(repeatBytes((byte) 7, 16),
                Base64.getDecoder().decode(enc.getString("salt")));
        assertArrayEquals(repeatBytes((byte) 9, 8),
                Base64.getDecoder().decode(enc.getString("noncePrefix")));
        assertFalse(enc.getString("salt").contains("="));
        assertFalse(enc.getString("noncePrefix").contains("="));

        VaultManifest decoded = ManifestCodec.decode(json);
        assertEquals(manifest, decoded);
        assertTrue(decoded.isEncrypted());
        assertEquals(ChunkSize.MIN, decoded.chunk(0).size());
        assertEquals(ChunkSize.MIN + 16, decoded.storedChunkSize(0));
        assertEquals(1234 + 16, decoded.storedChunkSize(1));
    }

    @Test
    public void emptyFileIsOneZeroByteChunk() {
        VaultManifest manifest = emptyEncrypted();
        VaultManifest decoded = ManifestCodec.decode(ManifestCodec.encode(manifest));
        assertEquals(manifest, decoded);
        assertEquals(0, decoded.size());
        assertEquals(1, decoded.chunkCount());
        assertEquals(0, decoded.chunk(0).size());
        assertEquals(16, decoded.storedChunkSize(0));
        assertEquals(1, ChunkSize.chunkCount(0, ChunkSize.DEFAULT));
        assertEquals(2, ChunkSize.chunkCount(ChunkSize.DEFAULT + 1L, ChunkSize.DEFAULT));
        assertEquals(1, ChunkSize.chunkCount(ChunkSize.DEFAULT, ChunkSize.DEFAULT));
    }

    @Test
    public void constructorRejectsInconsistentModels() {
        EncryptionSpec spec = EncryptionSpec.createRandom();
        try {
            new VaultManifest("hubvault/2", ID, "a", "x/y", 0, SHA_EMPTY, ChunkSize.DEFAULT, 1,
                    "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 0, SHA_EMPTY, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    2, "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 5, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, 1000, 1,
                    "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 5, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    1, "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 4, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    1, "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(1, 5, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    1, "2026-12-23T10:00:00Z", Collections.singletonList(null), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A.toUpperCase(),
                    ChunkSize.DEFAULT, 1, "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 5, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a\nb", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    1, "2026-12-23T10:00:00Z",
                    Collections.singletonList(new ChunkEntry(0, 5, SHA_A, BLOB_1)), null);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new VaultManifest(VaultManifest.FORMAT, ID, "a", "x/y", 5, SHA_A, ChunkSize.DEFAULT,
                    1, "not-a-date",
                    Collections.singletonList(new ChunkEntry(0, 5, SHA_A, BLOB_1)), spec);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new ChunkEntry(0, 5, SHA_A, "not-a-sha");
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new ChunkEntry(-1, 5, SHA_A, BLOB_1);
            fail();
        } catch (ManifestException expected) {
        }
    }

    @Test
    public void encryptionSpecRejectsWrongParameters() {
        byte[] salt = new byte[16];
        byte[] nonce = new byte[8];
        try {
            new EncryptionSpec("AES-128-GCM", EncryptionSpec.KDF, 210000, salt, nonce, 128);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new EncryptionSpec(EncryptionSpec.ALG, "PBKDF2WithHmacSHA1", 210000, salt, nonce, 128);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF, 1000, salt, nonce, 128);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF, 210000, new byte[15], nonce, 128);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF, 210000, salt, new byte[12], 128);
            fail();
        } catch (ManifestException expected) {
        }
        try {
            new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF, 210000, salt, nonce, 96);
            fail();
        } catch (ManifestException expected) {
        }
        EncryptionSpec ok = new EncryptionSpec(EncryptionSpec.ALG, EncryptionSpec.KDF, 210000,
                salt, nonce, 128);
        salt[0] = 1;
        nonce[0] = 1;
        assertEquals(0, ok.salt()[0]);
        assertEquals(0, ok.noncePrefix()[0]);
        ok.salt()[0] = 5;
        assertEquals(0, ok.salt()[0]);
    }

    @Test
    public void decoderRejectsMissingUnknownAndMistypedFields() {
        VaultManifest m = plainSingle();
        expectDecodeFailure("", "empty");
        expectDecodeFailure("not json", "not valid JSON");
        expectDecodeFailure(encodeModified(m, "format", REMOVE), "missing field: format");
        expectDecodeFailure(encodeModified(m, "extra", 1), "unknown field: extra");
        expectDecodeFailure(encodeModified(m, "encryption", REMOVE), "missing field: encryption");
        expectDecodeFailure(encodeModified(m, "size", "5"), "size must be an integer");
        expectDecodeFailure(encodeModified(m, "size", 5.5), "size must be an integer");
        expectDecodeFailure(encodeModified(m, "chunkCount", "1"), "chunkCount must be an integer");
        expectDecodeFailure(encodeModified(m, "name", 12), "name must be a string");
        expectDecodeFailure(encodeModified(m, "chunks", new JSONObject()), "chunks must be an array");
        expectDecodeFailure(encodeModified(m, "encryption", "none"), "must be null or an object");
        expectDecodeFailure(encodeModified(m, "chunks", new JSONArray()), "chunkCount");
        expectDecodeFailure(encodeModified(m, "chunks", new JSONArray().put("x")), "must be an object");
        expectDecodeFailure(encodeModified(m, "id", "1-1-1-1-1"), "Invalid file id");
        expectDecodeFailure(encodeModified(m, "format", "hubvault/2"), "Unsupported manifest format");
        expectDecodeFailure(encodeModified(m, "sha256", SHA_A.toUpperCase()), "sha256");
        expectDecodeFailure(encodeModified(m, "createdAt", "yesterday"), "createdAt");
    }

    @Test
    public void decoderRejectsInconsistentChunks() {
        VaultManifest m = encryptedTwoChunks();
        JSONObject root = new JSONObject(ManifestCodec.encode(m));

        // Remove one chunk but leave chunkCount.
        JSONObject r1 = new JSONObject(root.toString());
        JSONArray chunks1 = r1.getJSONArray("chunks");
        chunks1.remove(1);
        expectDecodeFailure(r1.toString(), "chunkCount");

        // Wrong size on last chunk.
        JSONObject r2 = new JSONObject(root.toString());
        r2.getJSONArray("chunks").getJSONObject(1).put("size", 999);
        expectDecodeFailure(r2.toString(), "expected 1234");

        // Wrong index ordering.
        JSONObject r3 = new JSONObject(root.toString());
        r3.getJSONArray("chunks").getJSONObject(0).put("index", 5);
        expectDecodeFailure(r3.toString(), "index 5");

        // Invalid blob sha.
        JSONObject r4 = new JSONObject(root.toString());
        r4.getJSONArray("chunks").getJSONObject(0).put("blob", "../etc/passwd");
        expectDecodeFailure(r4.toString(), "blob");

        // Invalid chunk sha.
        JSONObject r5 = new JSONObject(root.toString());
        r5.getJSONArray("chunks").getJSONObject(0).put("sha256", "abc");
        expectDecodeFailure(r5.toString(), "sha256");

        // Unknown chunk key.
        JSONObject r6 = new JSONObject(root.toString());
        r6.getJSONArray("chunks").getJSONObject(0).put("path", "x");
        expectDecodeFailure(r6.toString(), "unknown field: path");

        // Missing blob key.
        JSONObject r7 = new JSONObject(root.toString());
        r7.getJSONArray("chunks").getJSONObject(0).remove("blob");
        expectDecodeFailure(r7.toString(), "missing field: blob");
    }

    @Test
    public void decoderRejectsBadEncryptionMetadata() {
        VaultManifest m = encryptedTwoChunks();
        JSONObject root = new JSONObject(ManifestCodec.encode(m));

        JSONObject r1 = new JSONObject(root.toString());
        r1.getJSONObject("encryption").put("iterations", 1000);
        expectDecodeFailure(r1.toString(), "iteration");

        JSONObject r2 = new JSONObject(root.toString());
        r2.getJSONObject("encryption").put("alg", "AES-128-GCM");
        expectDecodeFailure(r2.toString(), "algorithm");

        JSONObject r3 = new JSONObject(root.toString());
        r3.getJSONObject("encryption").put("tagBits", 96);
        expectDecodeFailure(r3.toString(), "tag");

        JSONObject r4 = new JSONObject(root.toString());
        r4.getJSONObject("encryption").put("salt", "AAAA");
        expectDecodeFailure(r4.toString(), "16 bytes");

        JSONObject r5 = new JSONObject(root.toString());
        r5.getJSONObject("encryption").put("noncePrefix", "!!!notbase64!!!");
        expectDecodeFailure(r5.toString(), "base64");

        JSONObject r6 = new JSONObject(root.toString());
        r6.getJSONObject("encryption").put("extra", true);
        expectDecodeFailure(r6.toString(), "unknown field: extra");

        JSONObject r7 = new JSONObject(root.toString());
        r7.getJSONObject("encryption").remove("kdf");
        expectDecodeFailure(r7.toString(), "missing field: kdf");

        JSONObject r8 = new JSONObject(root.toString());
        r8.getJSONObject("encryption").put("iterations", "210000");
        expectDecodeFailure(r8.toString(), "iterations must be an integer");
    }

    @Test
    public void unicodeNameSurvivesRoundTrip() {
        VaultManifest m = encryptedTwoChunks();
        VaultManifest decoded = ManifestCodec.decode(ManifestCodec.encode(m));
        assertEquals("réçipe 🍜.bin", decoded.name());
        byte[] utf8 = ManifestCodec.encodeUtf8(m);
        assertEquals(m, ManifestCodec.decode(utf8));
        assertNotNull(new String(utf8, StandardCharsets.UTF_8));
    }

    @Test
    public void oversizedManifestIsRejected() {
        char[] big = new char[ManifestCodec.MAX_MANIFEST_BYTES + 1];
        Arrays.fill(big, ' ');
        expectDecodeFailure(new String(big), "too large");
    }

    @Test
    public void chunkSizeOptionsAreExactlyTheFiveSpecified() {
        assertArrayEquals(new int[] {262144, 524288, 1048576, 2097152, 4194304},
                ChunkSize.OPTIONS);
        assertEquals("256 KiB", ChunkSize.label(ChunkSize.MIN));
        assertEquals("1 MiB", ChunkSize.label(ChunkSize.DEFAULT));
        assertEquals("4 MiB", ChunkSize.label(ChunkSize.MAX));
        assertEquals(5, ChunkSize.chunkCount(4L * 1024 * 1024 + 1, 1024 * 1024));
        List<ChunkEntry> list = new ArrayList<>();
        list.add(new ChunkEntry(0, 0, SHA_EMPTY, BLOB_1));
        assertEquals(1, list.size());
    }
}
