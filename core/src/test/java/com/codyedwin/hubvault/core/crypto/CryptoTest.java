package com.codyedwin.hubvault.core.crypto;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.codyedwin.hubvault.core.layout.FileId;
import com.codyedwin.hubvault.core.manifest.EncryptionSpec;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

public class CryptoTest {
    private static final FileId ID =
            FileId.parse("123e4567-e89b-12d3-a456-426614174000");
    private static final FileId OTHER_ID =
            FileId.parse("00000000-0000-4000-8000-000000000000");
    private static final byte[] PREFIX = {1, 2, 3, 4, 5, 6, 7, 8};
    private static final byte[] SALT = {9, 8, 7, 6, 5, 4, 3, 2, 1, 0, 1, 2, 3, 4, 5, 6};
    private static final char[] PASS = "correct horse battery staple".toCharArray();

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    @Test
    public void pbkdf2MatchesKnownSha256TestVector() {
        // RFC-style PBKDF2-HMAC-SHA256 vector: P="password", S="salt", c=1, dkLen=32.
        try (KeyMaterial key = PassphraseDeriver.derive("password".toCharArray(),
                "salt".getBytes(StandardCharsets.UTF_8), 1)) {
            assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
                    hex(key.internalBytes()));
            assertEquals(32, key.internalBytes().length);
        }
        try (KeyMaterial key = PassphraseDeriver.derive("password".toCharArray(),
                "salt".getBytes(StandardCharsets.UTF_8), 2)) {
            assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
                    hex(key.internalBytes()));
        }
    }

    @Test
    public void pbkdf2Uses210kIterationsAndPerFileSalt() {
        EncryptionSpec spec = EncryptionSpec.createRandom();
        EncryptionSpec spec2 = EncryptionSpec.createRandom();
        assertEquals(210_000, spec.iterations());
        assertEquals(16, spec.salt().length);
        assertEquals(8, spec.noncePrefix().length);
        assertFalse(Arrays.equals(spec.salt(), spec2.salt()));
        assertFalse(Arrays.equals(spec.noncePrefix(), spec2.noncePrefix()));
        try (KeyMaterial k1 = PassphraseDeriver.deriveForSpec(PASS, spec);
             KeyMaterial k2 = PassphraseDeriver.deriveForSpec(PASS, spec);
             KeyMaterial k3 = PassphraseDeriver.deriveForSpec("wrong".toCharArray(), spec);
             KeyMaterial k4 = PassphraseDeriver.deriveForSpec(PASS, spec2)) {
            assertArrayEquals(k1.internalBytes(), k2.internalBytes());
            assertFalse(Arrays.equals(k1.internalBytes(), k3.internalBytes()));
            assertFalse(Arrays.equals(k1.internalBytes(), k4.internalBytes()));
        }
    }

    @Test
    public void deriverRejectsInvalidInputs() {
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.derive(null, SALT, 1));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.derive(new char[0], SALT, 1));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.derive(PASS, null, 1));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.derive(PASS, new byte[0], 1));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.derive(PASS, SALT, 0));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> PassphraseDeriver.deriveForSpec(PASS, null));
    }

    @Test
    public void ivIsNoncePrefixPlusBigEndianIndex() {
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0},
                ChunkCipher.iv(PREFIX, 0));
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 1},
                ChunkCipher.iv(PREFIX, 1));
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 0, 1, 2, 3},
                ChunkCipher.iv(PREFIX, 0x00010203));
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 0, (byte) 0x0f, 0x42, 0x3f},
                ChunkCipher.iv(PREFIX, 999_999));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> ChunkCipher.iv(new byte[7], 0));
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> ChunkCipher.iv(PREFIX, -1));
    }

    @Test
    public void aadBindsProtocolFileIdAndIndex() {
        String expected = "hubvault/1:" + ID + ":7";
        assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), ChunkCipher.aad(ID, 7));
        assertFalse(Arrays.equals(ChunkCipher.aad(ID, 7), ChunkCipher.aad(OTHER_ID, 7)));
        assertFalse(Arrays.equals(ChunkCipher.aad(ID, 7), ChunkCipher.aad(ID, 8)));
    }

    @Test
    public void encryptDecryptRoundTripsVariousSizesAndIsDeterministic() {
        try (KeyMaterial key = PassphraseDeriver.derive(PASS, SALT, 210_000)) {
            int[] sizes = {0, 1, 15, 16, 17, 1024, 256 * 1024};
            for (int size : sizes) {
                byte[] plain = new byte[size];
                for (int i = 0; i < size; i++) {
                    plain[i] = (byte) (i * 31 + 7);
                }
                byte[] ct = ChunkCipher.encrypt(plain, key, PREFIX, ID, 3);
                assertEquals(size + 16, ct.length);
                byte[] again = ChunkCipher.encrypt(plain, key, PREFIX, ID, 3);
                assertArrayEquals("GCM output must be reproducible for resume", ct, again);
                byte[] dec = ChunkCipher.decrypt(ct, key, PREFIX, ID, 3);
                assertArrayEquals(plain, dec);
                if (size > 0) {
                    assertFalse(Arrays.equals(plain, Arrays.copyOf(ct, size)));
                }
            }
        }
    }

    @Test
    public void differentIndexOrPrefixProducesDifferentCiphertext() {
        try (KeyMaterial key = PassphraseDeriver.derive(PASS, SALT, 210_000)) {
            byte[] plain = "same plaintext".getBytes(StandardCharsets.UTF_8);
            byte[] a = ChunkCipher.encrypt(plain, key, PREFIX, ID, 0);
            byte[] b = ChunkCipher.encrypt(plain, key, PREFIX, ID, 1);
            byte[] c = ChunkCipher.encrypt(plain, key, new byte[] {8, 7, 6, 5, 4, 3, 2, 1}, ID, 0);
            assertFalse(Arrays.equals(a, b));
            assertFalse(Arrays.equals(a, c));
        }
    }

    @Test
    public void wrongPassphraseFailsWithClearGcmError() {
        byte[] plain = "secret payload".getBytes(StandardCharsets.UTF_8);
        byte[] ct;
        try (KeyMaterial right = PassphraseDeriver.derive(PASS, SALT, 210_000)) {
            ct = ChunkCipher.encrypt(plain, right, PREFIX, ID, 0);
        }
        try (KeyMaterial wrong = PassphraseDeriver.derive("wrong passphrase".toCharArray(),
                SALT, 210_000)) {
            CryptoException e = expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(ct, wrong, PREFIX, ID, 0));
            assertTrue(e.getMessage().contains("Wrong passphrase"));
            assertTrue(e.getMessage().contains("GCM authentication failed"));
            assertFalse(e.getMessage().contains("wrong passphrase"));
        }
    }

    @Test
    public void tamperingEveryRegionIsDetected() {
        try (KeyMaterial key = PassphraseDeriver.derive(PASS, SALT, 210_000)) {
            byte[] plain = new byte[512];
            Arrays.fill(plain, (byte) 0x5a);
            byte[] ct = ChunkCipher.encrypt(plain, key, PREFIX, ID, 2);
            int[] positions = {0, 1, 255, ct.length - 16, ct.length - 1};
            for (int pos : positions) {
                byte[] tampered = ct.clone();
                tampered[pos] ^= 0x01;
                expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                        () -> ChunkCipher.decrypt(tampered, key, PREFIX, ID, 2));
            }
            // Truncation.
            expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(Arrays.copyOf(ct, ct.length - 1), key, PREFIX, ID, 2));
            expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(new byte[15], key, PREFIX, ID, 2));
            // Swapped chunk / file id fails authentication (AAD binding).
            expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(ct, key, PREFIX, ID, 3));
            expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(ct, key, PREFIX, OTHER_ID, 2));
            // Wrong nonce prefix changes the IV and fails authentication.
            expectCrypto(CryptoException.Code.WRONG_PASSPHRASE_OR_TAMPERED,
                    () -> ChunkCipher.decrypt(ct, key, new byte[] {1, 2, 3, 4, 5, 6, 7, 9}, ID, 2));
        }
    }

    @Test
    public void keyMaterialWipesOnCloseAndRefusesUseAfter() {
        KeyMaterial key = PassphraseDeriver.derive(PASS, SALT, 1);
        assertFalse(key.isDestroyed());
        assertNotNull(key.internalBytes());
        assertFalse(key.toString().contains(hex(key.internalBytes())));
        key.close();
        assertTrue(key.isDestroyed());
        for (byte b : key.rawBufferForTest()) {
            assertEquals(0, b);
        }
        expectCrypto(CryptoException.Code.KEY_DESTROYED,
                () -> ChunkCipher.encrypt(new byte[1], key, PREFIX, ID, 0));
        expectCrypto(CryptoException.Code.KEY_DESTROYED,
                () -> key.internalBytes());
        expectCrypto(CryptoException.Code.INVALID_PARAMETERS,
                () -> new KeyMaterial(new byte[16]));
        key.close();
    }

    @Test
    public void zeroizeAndRandomHelpersBehave() {
        byte[] bytes = {1, 2, 3};
        Zeroize.wipe(bytes);
        assertArrayEquals(new byte[3], bytes);
        char[] chars = {'a', 'b'};
        Zeroize.wipe(chars);
        assertArrayEquals(new char[2], chars);
        Zeroize.wipe((byte[]) null);
        Zeroize.wipe((char[]) null);

        byte[] a = SecureRandomBytes.random(16);
        byte[] b = SecureRandomBytes.random(16);
        assertEquals(16, a.length);
        assertFalse(Arrays.equals(a, b));
        SecureRandomBytes.fill(b);
        assertFalse(Arrays.equals(a, b));
        expectIllegal(() -> SecureRandomBytes.random(-1));
        expectIllegal(() -> SecureRandomBytes.fill(null));
    }

    private static CryptoException expectCrypto(CryptoException.Code code, Runnable r) {
        try {
            r.run();
            fail("Expected CryptoException " + code);
            return null;
        } catch (CryptoException e) {
            assertEquals(code, e.code());
            return e;
        }
    }

    private static void expectIllegal(Runnable r) {
        try {
            r.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }
}
