package lk.dexlanka.erp.backup;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

/**
 * The DLBK1 encrypted backup format (V35). A backup is encrypted with a fresh random AES-256 data key, which is wrapped
 * with the owner's RSA public key (RSA-OAEP, SHA-256 and MGF1-SHA-256, label {@code "DexLanka backup data key v1"}), so
 * the server never holds anything that can decrypt a backup.
 *
 * <pre>
 * offset 0   "DLBK"                      magic
 *        4   0x01                        format version
 *        5   uint32 big-endian N         header length (at most 64 KiB)
 *        9   N bytes UTF-8 JSON          header: format, keyId, keyWrap, wrappedKey, cipher, chunkSize, noncePrefix, metadata
 *        9+N chunks                      AES-256-GCM of each plaintext chunk, ciphertext followed by the 16-byte tag
 * </pre>
 *
 * Every chunk except the last holds exactly {@code chunkSize} plaintext bytes; the last holds the rest (it is empty only
 * for an empty input). The 12-byte GCM nonce of chunk {@code i} is {@code noncePrefix (7 random bytes) || uint32 i ||
 * last ? 1 : 0}, and the associated data of every chunk is the SHA-256 of the whole prefix (magic, version, length and
 * header). This is the STREAM construction: modifying the header, editing, reordering, dropping or appending a chunk, or
 * cutting the file at a chunk boundary makes authentication fail. Decryption streams with bounded memory (one chunk).
 *
 * <p>Without the private key a file can only be checked structurally ({@link #inspect}); with it, every byte is
 * authenticated ({@link #decrypt}).
 */
public final class BackupCrypto {
    static final byte[] MAGIC = {'D', 'L', 'B', 'K'};
    static final int VERSION = 1;
    static final String FORMAT = "DLBK1";
    static final String KEY_WRAP = "RSA-OAEP-SHA256-MGF1SHA256";
    static final String CIPHER = "AES-256-GCM-STREAM";
    public static final int DEFAULT_CHUNK = 1 << 20;
    static final int MIN_CHUNK = 1024;
    static final int MAX_CHUNK = 16 << 20;
    static final int MAX_HEADER = 64 * 1024;
    static final int TAG = 16;
    static final int NONCE_PREFIX = 7;
    private static final byte[] OAEP_LABEL = "DexLanka backup data key v1".getBytes(UTF_8);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private BackupCrypto() {}

    /**
     * A parsed header.
     *
     * @param keyId the key id of the public key the data key was wrapped with
     * @param metadata the backup's metadata (created time, label, versions, row counts); authenticated with every chunk
     * @param prefixLength bytes before the first chunk
     * @param aad SHA-256 of the prefix (the associated data of every chunk)
     */
    public record Header(
            String keyId,
            byte[] wrappedKey,
            int chunkSize,
            byte[] noncePrefix,
            JsonNode metadata,
            long prefixLength,
            byte[] aad) {}

    /** Result of {@link #encrypt}: the header written and the number of plaintext bytes read. */
    public record Encrypted(Header header, long plainBytes) {}

    /** Result of {@link #inspect}: the header and the chunk count implied by the file length. */
    public record Structure(Header header, long fileBytes, long chunks) {}

    // ------------------------------------------------------------------ encrypt

    /** Encrypts {@code plain} to {@code out} for {@code recipient}; neither stream is closed. */
    public static Encrypted encrypt(InputStream plain, OutputStream out, PublicKey recipient, JsonNode metadata)
            throws IOException {
        return encrypt(plain, out, recipient, metadata, DEFAULT_CHUNK);
    }

    static Encrypted encrypt(InputStream plain, OutputStream out, PublicKey recipient, JsonNode metadata, int chunkSize)
            throws IOException {
        if (chunkSize < MIN_CHUNK || chunkSize > MAX_CHUNK) throw new IllegalArgumentException("chunk size");
        byte[] dataKey = new byte[32];
        byte[] noncePrefix = new byte[NONCE_PREFIX];
        RANDOM.nextBytes(dataKey);
        RANDOM.nextBytes(noncePrefix);
        try {
            byte[] wrapped = oaep(Cipher.ENCRYPT_MODE, recipient).doFinal(dataKey);
            ObjectNode header = JSON.createObjectNode();
            header.put("format", FORMAT);
            header.put("keyId", BackupKeys.keyId(recipient));
            header.put("keyWrap", KEY_WRAP);
            header.put("wrappedKey", Base64.getEncoder().encodeToString(wrapped));
            header.put("cipher", CIPHER);
            header.put("chunkSize", chunkSize);
            header.put("noncePrefix", Base64.getEncoder().encodeToString(noncePrefix));
            header.set("metadata", metadata == null ? JSON.createObjectNode() : metadata.deepCopy());
            byte[] headerBytes = JSON.writeValueAsBytes(header);
            if (headerBytes.length > MAX_HEADER) throw new BackupException("Backup metadata is too large");
            byte[] prefix = ByteBuffer.allocate(9 + headerBytes.length)
                    .put(MAGIC)
                    .put((byte) VERSION)
                    .putInt(headerBytes.length)
                    .put(headerBytes)
                    .array();
            out.write(prefix);
            byte[] aad = sha256(prefix);
            var key = new SecretKeySpec(dataKey, "AES");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            var in = new PushbackInputStream(plain, 1);
            byte[] buffer = new byte[chunkSize];
            long index = 0;
            long total = 0;
            while (true) {
                int n = in.readNBytes(buffer, 0, chunkSize);
                boolean last = n < chunkSize;
                if (!last) {
                    int next = in.read();
                    if (next < 0) last = true;
                    else in.unread(next);
                }
                if (index > 0xFFFF_FFFFL) throw new BackupException("Backup is too large for the DLBK1 format");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG * 8, nonce(noncePrefix, index, last)));
                cipher.updateAAD(aad);
                out.write(cipher.doFinal(buffer, 0, n));
                total += n;
                if (last) break;
                index++;
            }
            Arrays.fill(buffer, (byte) 0);
            return new Encrypted(
                    new Header(
                            header.get("keyId").asText(),
                            wrapped,
                            chunkSize,
                            noncePrefix,
                            header.get("metadata"),
                            prefix.length,
                            aad),
                    total);
        } catch (GeneralSecurityException e) {
            throw new BackupException("Backup encryption failed", e);
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    // ------------------------------------------------------------------ read

    /** Reads and validates the prefix of a DLBK1 stream, leaving {@code in} at the first chunk. */
    public static Header readHeader(InputStream in) throws IOException {
        var data = new DataInputStream(in);
        byte[] magic = new byte[4];
        int version;
        int length;
        try {
            data.readFully(magic);
            version = data.readUnsignedByte();
            length = data.readInt();
        } catch (EOFException e) {
            throw new BackupException("Not a DexLanka encrypted backup (the file is too short)");
        }
        if (!Arrays.equals(magic, MAGIC)) throw new BackupException("Not a DexLanka encrypted backup (DLBK) file");
        if (version != VERSION) throw new BackupException("Unsupported backup format version " + version);
        if (length <= 0 || length > MAX_HEADER) throw new BackupException("The backup header is damaged");
        byte[] headerBytes = new byte[length];
        try {
            data.readFully(headerBytes);
        } catch (EOFException e) {
            throw new BackupException("The backup header is truncated");
        }
        JsonNode header;
        try {
            header = JSON.readTree(headerBytes);
        } catch (IOException e) {
            throw new BackupException("The backup header is damaged");
        }
        if (header == null
                || !FORMAT.equals(header.path("format").asText())
                || !KEY_WRAP.equals(header.path("keyWrap").asText())
                || !CIPHER.equals(header.path("cipher").asText()))
            throw new BackupException("The backup header is damaged or uses an unsupported cipher");
        int chunkSize = header.path("chunkSize").asInt();
        if (chunkSize < MIN_CHUNK || chunkSize > MAX_CHUNK) throw new BackupException("The backup header is damaged");
        String keyId = header.path("keyId").asText();
        if (!keyId.matches("[0-9a-f]{64}")) throw new BackupException("The backup header has no valid key id");
        byte[] noncePrefix;
        byte[] wrapped;
        try {
            noncePrefix = Base64.getDecoder().decode(header.path("noncePrefix").asText());
            wrapped = Base64.getDecoder().decode(header.path("wrappedKey").asText());
        } catch (IllegalArgumentException e) {
            throw new BackupException("The backup header is damaged");
        }
        if (noncePrefix.length != NONCE_PREFIX || wrapped.length == 0)
            throw new BackupException("The backup header is damaged");
        byte[] prefix = ByteBuffer.allocate(9 + length)
                .put(magic)
                .put((byte) version)
                .putInt(length)
                .put(headerBytes)
                .array();
        JsonNode metadata = header.path("metadata").isObject() ? header.get("metadata") : JSON.createObjectNode();
        return new Header(keyId, wrapped, chunkSize, noncePrefix, metadata, prefix.length, sha256(prefix));
    }

    /**
     * Structural check without a key: a valid header and a length that is a whole number of chunks (the last chunk at
     * least a tag long). It cannot detect modified ciphertext; the manifest checksum and {@link #decrypt} do.
     */
    public static Structure inspect(Path file) throws IOException {
        long size = Files.size(file);
        Header header;
        try (InputStream in = Files.newInputStream(file)) {
            header = readHeader(in);
        }
        long data = size - header.prefixLength();
        long full = (long) header.chunkSize() + TAG;
        long remainder = data % full;
        if (data <= 0 || (remainder != 0 && remainder < TAG))
            throw new BackupException("The backup file is truncated or damaged (its length does not match its chunks)");
        return new Structure(header, size, data / full + (remainder == 0 ? 0 : 1));
    }

    // ------------------------------------------------------------------ decrypt

    /**
     * Decrypts and authenticates a whole DLBK1 stream into {@code out} (neither stream is closed) and returns the number
     * of plaintext bytes. Plaintext of a chunk is written only after that chunk authenticated; a later failure still
     * throws, so callers that stream into a restore must abort it (never commit) on any exception.
     */
    public static long decrypt(InputStream in, OutputStream out, PrivateKey key) throws IOException {
        Header header = readHeader(in);
        String expected = BackupKeys.keyId(BackupKeys.publicOf(key));
        if (!expected.equals(header.keyId()))
            throw new BackupException("This backup was encrypted for key " + shortId(header.keyId())
                    + ", but the private key given is " + shortId(expected));
        byte[] dataKey;
        try {
            dataKey = oaep(Cipher.DECRYPT_MODE, key).doFinal(header.wrappedKey());
        } catch (GeneralSecurityException e) {
            throw new BackupException("The backup's data key could not be unwrapped (damaged header or wrong key)");
        }
        if (dataKey.length != 32) throw new BackupException("The backup's data key is damaged");
        var push = new PushbackInputStream(in, 1);
        int full = header.chunkSize() + TAG;
        byte[] buffer = new byte[full];
        byte[] plain = new byte[header.chunkSize()];
        long index = 0;
        long total = 0;
        try {
            var aes = new SecretKeySpec(dataKey, "AES");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            while (true) {
                int n = push.readNBytes(buffer, 0, full);
                if (n < TAG)
                    throw new BackupException(
                            "The backup file is truncated or damaged (chunk " + index + " is incomplete)");
                boolean last = n < full;
                if (!last) {
                    int next = push.read();
                    if (next < 0) last = true;
                    else push.unread(next);
                }
                if (index > 0xFFFF_FFFFL) throw new BackupException("The backup file is damaged (too many chunks)");
                cipher.init(
                        Cipher.DECRYPT_MODE,
                        aes,
                        new GCMParameterSpec(TAG * 8, nonce(header.noncePrefix(), index, last)));
                cipher.updateAAD(header.aad());
                int m;
                try {
                    m = cipher.doFinal(buffer, 0, n, plain, 0);
                } catch (AEADBadTagException e) {
                    throw new BackupException("The backup failed authentication at chunk " + index
                            + ": it was modified, truncated or damaged. Do not restore it.");
                }
                out.write(plain, 0, m);
                total += m;
                if (last) break;
                index++;
            }
            return total;
        } catch (GeneralSecurityException e) {
            throw new BackupException("Backup decryption failed", e);
        } finally {
            Arrays.fill(dataKey, (byte) 0);
            Arrays.fill(plain, (byte) 0);
        }
    }

    // ------------------------------------------------------------------ helpers

    static String shortId(String keyId) {
        return keyId == null || keyId.length() < 16 ? String.valueOf(keyId) : keyId.substring(0, 16);
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] nonce(byte[] prefix, long index, boolean last) {
        return ByteBuffer.allocate(12)
                .put(prefix)
                .putInt((int) index)
                .put((byte) (last ? 1 : 0))
                .array();
    }

    private static Cipher oaep(int mode, java.security.Key key) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
        cipher.init(
                mode,
                key,
                new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, new PSource.PSpecified(OAEP_LABEL)));
        return cipher;
    }

    /** Test helper: the bytes of a small stream. */
    static byte[] readAll(InputStream in) throws IOException {
        var out = new ByteArrayOutputStream();
        in.transferTo(out);
        return out.toByteArray();
    }
}
