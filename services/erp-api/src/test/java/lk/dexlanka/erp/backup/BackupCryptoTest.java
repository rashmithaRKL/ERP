package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** V35: the DLBK1 stream format and the owner's key files (pure JDK crypto, no Spring context). */
class BackupCryptoTest {
    static final int CHUNK = 1024;
    static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();
    static KeyPair owner;
    static KeyPair stranger;

    @BeforeAll
    static void keys() {
        owner = BackupKeys.generate(3072);
        stranger = BackupKeys.generate(3072);
    }

    static byte[] data(int n) {
        byte[] b = new byte[n];
        new Random(n).nextBytes(b);
        return b;
    }

    static ObjectNode metadata() {
        ObjectNode m = new ObjectMapper().createObjectNode();
        m.put("label", "daily");
        m.put("schemaVersion", "34");
        return m;
    }

    static byte[] encrypt(byte[] plain) throws IOException {
        var out = new ByteArrayOutputStream();
        BackupCrypto.encrypt(new ByteArrayInputStream(plain), out, owner.getPublic(), metadata(), CHUNK);
        return out.toByteArray();
    }

    static byte[] decrypt(byte[] file, KeyPair pair) throws IOException {
        var out = new ByteArrayOutputStream();
        BackupCrypto.decrypt(new ByteArrayInputStream(file), out, pair.getPrivate());
        return out.toByteArray();
    }

    static int prefixLength(byte[] file) {
        return 9 + ByteBuffer.wrap(file, 5, 4).getInt();
    }

    @Test
    void roundTripsEmptySmallExactMultipleAndMultiChunkInputs() throws IOException {
        for (int size : new int[] {0, 1, CHUNK - 1, CHUNK, CHUNK + 1, 3 * CHUNK, 5 * CHUNK + 17}) {
            byte[] plain = data(size);
            byte[] file = encrypt(plain);
            assertThat(decrypt(file, owner)).as("size %d", size).isEqualTo(plain);
            int chunks = size == 0 ? 1 : (size + CHUNK - 1) / CHUNK;
            assertThat(file.length - prefixLength(file)).as("size %d", size).isEqualTo(size + 16L * chunks);
        }
    }

    @Test
    void theHeaderNamesTheKeyAndCarriesTheMetadataButNoSecret() throws IOException {
        byte[] file = encrypt(data(100));
        var header = BackupCrypto.readHeader(new ByteArrayInputStream(file));
        assertThat(header.keyId())
                .isEqualTo(BackupKeys.keyId(owner.getPublic()))
                .hasSize(64);
        assertThat(header.metadata().path("schemaVersion").asText()).isEqualTo("34");
        assertThat(header.chunkSize()).isEqualTo(CHUNK);
        // Two encryptions of the same data use different data keys and nonces.
        assertThat(Arrays.equals(encrypt(data(100)), file)).isFalse();
    }

    @Test
    void aModifiedCiphertextByteFailsAuthentication() throws IOException {
        byte[] file = encrypt(data(3 * CHUNK + 5));
        for (int position : new int[] {prefixLength(file), prefixLength(file) + CHUNK + 20, file.length - 1}) {
            byte[] tampered = file.clone();
            tampered[position] ^= 0x01;
            assertThatThrownBy(() -> decrypt(tampered, owner))
                    .isInstanceOf(BackupException.class)
                    .hasMessageContaining("failed authentication");
        }
    }

    @Test
    void aModifiedHeaderFailsEvenWhenItStillParses() throws IOException {
        byte[] file = encrypt(data(2000));
        String text = new String(file, 9, prefixLength(file) - 9, StandardCharsets.UTF_8);
        String edited = text.replace("\"schemaVersion\":\"34\"", "\"schemaVersion\":\"35\"");
        assertThat(edited).isNotEqualTo(text);
        byte[] tampered = file.clone();
        System.arraycopy(edited.getBytes(StandardCharsets.UTF_8), 0, tampered, 9, edited.length());
        assertThatThrownBy(() -> decrypt(tampered, owner))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("failed authentication at chunk 0");
    }

    @Test
    void truncatingDroppingReorderingOrAppendingChunksIsDetected() throws IOException {
        byte[] file = encrypt(data(3 * CHUNK + 100)); // chunks: 3 full + 1 partial
        int p = prefixLength(file);
        int full = CHUNK + 16;
        // Cut at a chunk boundary: the last remaining chunk was not written as the final one.
        byte[] cut = Arrays.copyOf(file, p + 2 * full);
        assertThatThrownBy(() -> decrypt(cut, owner)).hasMessageContaining("failed authentication");
        // Drop the final chunk entirely is the same; drop a middle chunk:
        byte[] dropped = new byte[file.length - full];
        System.arraycopy(file, 0, dropped, 0, p + full);
        System.arraycopy(file, p + 2 * full, dropped, p + full, file.length - p - 2 * full);
        assertThatThrownBy(() -> decrypt(dropped, owner)).hasMessageContaining("failed authentication");
        // Swap chunks 0 and 1.
        byte[] swapped = file.clone();
        System.arraycopy(file, p, swapped, p + full, full);
        System.arraycopy(file, p + full, swapped, p, full);
        assertThatThrownBy(() -> decrypt(swapped, owner)).hasMessageContaining("failed authentication at chunk 0");
        // Append garbage after the final chunk.
        byte[] appended = Arrays.copyOf(file, file.length + 40);
        assertThatThrownBy(() -> decrypt(appended, owner)).hasMessageContaining("failed authentication");
        // Cut inside the tag of the last chunk.
        byte[] tornTag = Arrays.copyOf(file, file.length - 3);
        assertThatThrownBy(() -> decrypt(tornTag, owner)).isInstanceOf(BackupException.class);
    }

    @Test
    void theWrongPrivateKeyIsRejectedByKeyIdBeforeAnyDecryption() throws IOException {
        byte[] file = encrypt(data(10));
        assertThatThrownBy(() -> decrypt(file, stranger))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("encrypted for key "
                        + BackupKeys.keyId(owner.getPublic()).substring(0, 16))
                .hasMessageContaining("private key given is "
                        + BackupKeys.keyId(stranger.getPublic()).substring(0, 16));
    }

    @Test
    void aSwappedKeyIdInTheHeaderCannotRedirectDecryption() throws IOException {
        byte[] file = encrypt(data(10));
        String text = new String(file, 9, prefixLength(file) - 9, StandardCharsets.UTF_8);
        String edited = text.replace(BackupKeys.keyId(owner.getPublic()), BackupKeys.keyId(stranger.getPublic()));
        byte[] tampered = file.clone();
        System.arraycopy(edited.getBytes(StandardCharsets.UTF_8), 0, tampered, 9, edited.length());
        // The stranger's key now passes the key-id check but cannot unwrap the data key.
        assertThatThrownBy(() -> decrypt(tampered, stranger))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("could not be unwrapped");
    }

    @Test
    void garbageAndForeignFilesAreRejectedWithReadableMessages() {
        assertThatThrownBy(() -> decrypt(new byte[] {1, 2}, owner)).hasMessageContaining("too short");
        assertThatThrownBy(() -> decrypt("PGDMP-not-encrypted".getBytes(StandardCharsets.UTF_8), owner))
                .hasMessageContaining("Not a DexLanka encrypted backup");
        byte[] wrongVersion = {'D', 'L', 'B', 'K', 9, 0, 0, 0, 2, '{', '}'};
        assertThatThrownBy(() -> decrypt(wrongVersion, owner)).hasMessageContaining("version 9");
    }

    @Test
    void privateKeyFilesOpenOnlyWithTheirPassphraseAndAreTamperEvident() {
        String sealed = BackupKeys.sealPrivate(owner.getPrivate(), PASSPHRASE, 20_000);
        assertThat(sealed).doesNotContain("PRIVATE KEY-----").contains(BackupKeys.keyId(owner.getPublic()));
        var opened = BackupKeys.openPrivate(sealed, PASSPHRASE);
        assertThat(opened.getEncoded()).isEqualTo(owner.getPrivate().getEncoded());
        assertThatThrownBy(() -> BackupKeys.openPrivate(sealed, "a different passphrase!!".toCharArray()))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("Wrong passphrase");
        // A key id swapped into the file breaks the GCM associated data.
        String swapped = sealed.replace(BackupKeys.keyId(owner.getPublic()), BackupKeys.keyId(stranger.getPublic()));
        assertThatThrownBy(() -> BackupKeys.openPrivate(swapped, PASSPHRASE)).hasMessageContaining("Wrong passphrase");
        assertThatThrownBy(() -> BackupKeys.openPrivate("{\"format\":\"other\"}", PASSPHRASE))
                .hasMessageContaining("not a DexLanka backup private key");
        assertThatThrownBy(() -> BackupKeys.sealPrivate(owner.getPrivate(), "too short".toCharArray()))
                .hasMessageContaining("at least 16 characters");
    }

    @Test
    void publicKeysRoundTripThroughPemAndShortKeysAreRefused() {
        String pem = BackupKeys.publicPem(owner.getPublic());
        assertThat(pem).startsWith("-----BEGIN PUBLIC KEY-----");
        assertThat(BackupKeys.keyId(BackupKeys.parsePublic(pem))).isEqualTo(BackupKeys.keyId(owner.getPublic()));
        assertThat(BackupKeys.keyId(BackupKeys.publicOf(owner.getPrivate())))
                .isEqualTo(BackupKeys.keyId(owner.getPublic()));
        assertThatThrownBy(() -> BackupKeys.generate(2048)).hasMessageContaining("at least 3072");
        assertThatThrownBy(() -> BackupKeys.parsePublic("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----"))
                .isInstanceOf(BackupException.class);
    }
}
