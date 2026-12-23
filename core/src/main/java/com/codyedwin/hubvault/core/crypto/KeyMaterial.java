package com.codyedwin.hubvault.core.crypto;

/**
 * Derived 256-bit AES key material. Close it when finished to wipe the key
 * bytes; the object never renders key bytes in {@code toString}.
 */
public final class KeyMaterial implements AutoCloseable {
    public static final int KEY_BYTES = 32;

    private byte[] key;
    private boolean destroyed;

    KeyMaterial(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new CryptoException(CryptoException.Code.INVALID_PARAMETERS,
                    "AES-256 key material must be " + KEY_BYTES + " bytes");
        }
        this.key = key.clone();
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    /** Test-only view that still works after close so wiping can be asserted. */
    byte[] rawBufferForTest() {
        return key;
    }

    /** Package-private view for the cipher; never retain or log this array. */
    byte[] internalBytes() {
        if (destroyed || key == null) {
            throw new CryptoException(CryptoException.Code.KEY_DESTROYED,
                    "Encryption key material has been wiped");
        }
        return key;
    }

    @Override
    public void close() {
        destroyed = true;
        Zeroize.wipe(key);
    }

    @Override
    public String toString() {
        return destroyed ? "KeyMaterial{destroyed}" : "KeyMaterial{redacted}";
    }
}
