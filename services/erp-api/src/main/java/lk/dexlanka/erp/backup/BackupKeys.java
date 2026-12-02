package lk.dexlanka.erp.backup;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The owner's backup key pair (V35): RSA (4096 bits by default) so the server can encrypt backups with the public key
 * alone, while restores need the private key, which stays offline with the owner.
 *
 * <ul>
 *   <li><b>Key id</b>: lower-case hex SHA-256 of the public key's X.509 SubjectPublicKeyInfo encoding. Every backup
 *       header and manifest names the key id it was encrypted for.
 *   <li><b>Public key file</b>: standard PEM {@code -----BEGIN PUBLIC KEY-----} (readable by OpenSSL).
 *   <li><b>Private key file</b>: JSON ({@value #PRIVATE_FORMAT}) holding the PKCS#8 key encrypted with AES-256-GCM under
 *       a key derived from the owner's passphrase with PBKDF2-HMAC-SHA256 (600,000 iterations, 16-byte salt); the
 *       format and key id are the GCM associated data, so a swapped key id or edited file fails to open.
 * </ul>
 *
 * Only JDK cryptography is used.
 */
public final class BackupKeys {
    static final String PRIVATE_FORMAT = "dexlanka-backup-private-key-1";
    static final int DEFAULT_BITS = 4096;
    static final int DEFAULT_ITERATIONS = 600_000;
    static final int MIN_PASSPHRASE = 16;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private BackupKeys() {}

    /** A new RSA key pair (public exponent 65537). */
    public static KeyPair generate(int bits) {
        if (bits < 3072) throw new BackupException("Use an RSA key of at least 3072 bits");
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(new RSAKeyGenParameterSpec(bits, RSAKeyGenParameterSpec.F4), RANDOM);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new BackupException("The RSA key pair could not be generated", e);
        }
    }

    /** Hex SHA-256 of the public key's SubjectPublicKeyInfo (64 characters). */
    public static String keyId(PublicKey key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The public half of an RSA private key (from its CRT parameters). */
    public static PublicKey publicOf(PrivateKey key) {
        if (!(key instanceof RSAPrivateCrtKey crt))
            throw new BackupException("The private key is not an RSA key with CRT parameters");
        try {
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
        } catch (GeneralSecurityException e) {
            throw new BackupException("The public key could not be derived from the private key", e);
        }
    }

    // ------------------------------------------------------------------ public key (PEM)

    public static String publicPem(PublicKey key) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(US_ASCII)).encodeToString(key.getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    public static PublicKey readPublic(Path file) {
        if (!Files.isRegularFile(file)) throw new BackupException("Backup public key not found: " + file);
        try {
            return parsePublic(Files.readString(file, US_ASCII));
        } catch (IOException e) {
            throw new BackupException("Backup public key could not be read: " + file, e);
        }
    }

    public static PublicKey parsePublic(String pem) {
        String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        try {
            var key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));
            if (((RSAPublicKey) key).getModulus().bitLength() < 3072)
                throw new BackupException("The backup public key is shorter than 3072 bits");
            return key;
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new BackupException("The backup public key is not a valid RSA public key (PEM)", e);
        }
    }

    // ------------------------------------------------------------------ private key (passphrase-encrypted JSON)

    /** The passphrase-protected private key file (JSON text). The passphrase array is not cleared here. */
    public static String sealPrivate(PrivateKey key, char[] passphrase) {
        return sealPrivate(key, passphrase, DEFAULT_ITERATIONS);
    }

    static String sealPrivate(PrivateKey key, char[] passphrase, int iterations) {
        checkPassphrase(passphrase);
        String keyId = keyId(publicOf(key));
        byte[] salt = random(16);
        byte[] nonce = random(12);
        byte[] kek = derive(passphrase, salt, iterations);
        byte[] pkcs8 = key.getEncoded();
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(keyId));
            byte[] sealed = cipher.doFinal(pkcs8);
            ObjectNode out = JSON.createObjectNode();
            out.put("format", PRIVATE_FORMAT);
            out.put("keyId", keyId);
            out.put("kdf", "PBKDF2WithHmacSHA256");
            out.put("iterations", iterations);
            out.put("salt", b64(salt));
            out.put("cipher", "AES-256-GCM");
            out.put("nonce", b64(nonce));
            out.put("encryptedKey", b64(sealed));
            out.put("createdAt", Instant.now().toString());
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(out) + "\n";
        } catch (GeneralSecurityException | IOException e) {
            throw new BackupException("The private key could not be encrypted", e);
        } finally {
            Arrays.fill(kek, (byte) 0);
            Arrays.fill(pkcs8, (byte) 0);
        }
    }

    public static PrivateKey readPrivate(Path file, char[] passphrase) {
        if (!Files.isRegularFile(file)) throw new BackupException("Backup private key not found: " + file);
        try {
            return openPrivate(Files.readString(file, UTF_8), passphrase);
        } catch (IOException e) {
            throw new BackupException("Backup private key could not be read: " + file, e);
        }
    }

    public static PrivateKey openPrivate(String json, char[] passphrase) {
        JsonNode node;
        try {
            node = JSON.readTree(json);
        } catch (IOException e) {
            throw new BackupException("The file is not a DexLanka backup private key", e);
        }
        if (node == null || !PRIVATE_FORMAT.equals(node.path("format").asText()))
            throw new BackupException("The file is not a DexLanka backup private key (" + PRIVATE_FORMAT + ")");
        if (!"PBKDF2WithHmacSHA256".equals(node.path("kdf").asText())
                || !"AES-256-GCM".equals(node.path("cipher").asText()))
            throw new BackupException("Unsupported private key protection");
        int iterations = node.path("iterations").asInt();
        if (iterations < 10_000 || iterations > 10_000_000)
            throw new BackupException("Unsupported private key iteration count");
        String keyId = node.path("keyId").asText();
        byte[] kek = derive(passphrase, unb64(node, "salt"), iterations);
        byte[] pkcs8 = null;
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(128, unb64(node, "nonce")));
            cipher.updateAAD(aad(keyId));
            pkcs8 = cipher.doFinal(unb64(node, "encryptedKey"));
            var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            if (!keyId(publicOf(key)).equals(keyId))
                throw new BackupException("The private key file's key id does not match its key");
            return key;
        } catch (AEADBadTagException e) {
            throw new BackupException("Wrong passphrase, or the private key file was modified or damaged");
        } catch (GeneralSecurityException e) {
            throw new BackupException("The private key could not be opened", e);
        } finally {
            Arrays.fill(kek, (byte) 0);
            if (pkcs8 != null) Arrays.fill(pkcs8, (byte) 0);
        }
    }

    static void checkPassphrase(char[] passphrase) {
        if (passphrase == null || passphrase.length < MIN_PASSPHRASE)
            throw new BackupException("Use a passphrase of at least " + MIN_PASSPHRASE + " characters");
    }

    /** RSA modulus size of a public key, for display. */
    public static int bits(PublicKey key) {
        BigInteger modulus = ((RSAPublicKey) key).getModulus();
        return modulus.bitLength();
    }

    private static byte[] derive(char[] passphrase, byte[] salt, int iterations) {
        if (passphrase == null || passphrase.length == 0) throw new BackupException("A passphrase is required");
        var spec = new PBEKeySpec(passphrase, salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] aad(String keyId) {
        return (PRIVATE_FORMAT + "|" + keyId).getBytes(UTF_8);
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static byte[] unb64(JsonNode node, String field) {
        try {
            return Base64.getDecoder().decode(node.path(field).asText());
        } catch (IllegalArgumentException e) {
            throw new BackupException("The private key file is damaged (" + field + ")");
        }
    }
}
