package net.milkbowl.vault.redis;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.logging.Logger;

public class RedisPayloadEncryptor {

    private static final int GCM_TAG_LENGTH = 128;
    private static final int IV_LENGTH = 12;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Logger LOGGER = Logger.getLogger("VaultX-Encryptor");

    private final SecretKey key;
    private final boolean enabled;

    public RedisPayloadEncryptor(String passphrase) {
        if (passphrase == null || passphrase.trim().isEmpty() || passphrase.startsWith("YOUR_")) {
            this.key = null;
            this.enabled = false;
        } else {
            SecretKey derived = deriveKey(passphrase);
            if (derived == null) {
                throw new IllegalStateException("Failed to derive AES-256 key for Redis payload encryption.");
            }
            this.key = derived;
            this.enabled = true;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String encrypt(String rawPayload) {
        if (!enabled || rawPayload == null) {
            return rawPayload;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.ENCRYPT_MODE, key, spec);

            byte[] cipherText = cipher.doFinal(rawPayload.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);

            return "ENC:" + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            // Never silently downgrade to plaintext when encryption is enabled
            throw new IllegalStateException("Failed to encrypt Redis payload: " + e.getMessage(), e);
        }
    }

    public String decrypt(String encryptedPayload) {
        if (encryptedPayload == null) {
            return null;
        }
        if (!enabled) {
            return encryptedPayload;
        }
        if (!encryptedPayload.startsWith("ENC:")) {
            LOGGER.warning("[VaultX Security] Rejected unencrypted Redis payload while AES encryption is enabled.");
            return null;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encryptedPayload.substring(4));
            if (combined.length <= IV_LENGTH) {
                LOGGER.warning("[VaultX Security] Rejected malformed encrypted Redis payload.");
                return null;
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] cipherText = new byte[combined.length - IV_LENGTH];

            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, cipherText, 0, cipherText.length);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_LENGTH, iv);
            cipher.init(Cipher.DECRYPT_MODE, key, spec);

            byte[] plainText = cipher.doFinal(cipherText);
            return new String(plainText, StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.warning("[VaultX Security] Failed to decrypt/authenticate Redis payload (wrong key or tampered message): " + e.getMessage());
            return null;
        }
    }

    private SecretKey deriveKey(String passphrase) {
        try {
            byte[] salt = "VaultXRedisSalt2026".getBytes(StandardCharsets.UTF_8);
            PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, 65536, 256);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = skf.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } catch (Exception e) {
            LOGGER.severe("[VaultX Security] Key derivation error: " + e.getMessage());
            return null;
        }
    }
}
