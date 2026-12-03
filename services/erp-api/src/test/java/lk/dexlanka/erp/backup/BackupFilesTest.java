package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** V35: backup files on disk, their manifests and verification with and without the private key. */
class BackupFilesTest {
    static KeyPair owner;
    static KeyPair stranger;

    @TempDir
    Path dir;

    @BeforeAll
    static void keys() {
        owner = BackupKeys.generate(3072);
        stranger = BackupKeys.generate(3072);
    }

    static BackupFiles.Source source(Instant at, String label) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("tenants", 1L);
        counts.put("users", 9L);
        return new BackupFiles.Source(at, label, "0.1.0", "34", "dexlanka", "17.5", counts);
    }

    static byte[] dump(int n) {
        byte[] b = new byte[n];
        new Random(7).nextBytes(b);
        return b;
    }

    Path backup(byte[] dump) throws IOException {
        var pending = BackupFiles.write(
                dir,
                source(Instant.parse("2026-12-01T20:00:03Z"), "daily"),
                owner.getPublic(),
                new ByteArrayInputStream(dump),
                1024);
        assertThat(pending.partial()).exists();
        assertThat(pending.target()).doesNotExist();
        pending.commit(Instant.parse("2026-12-01T20:00:09Z"));
        return pending.target();
    }

    @Test
    void writesAPartialFileThenTheBackupAndItsManifest() throws IOException {
        Path file = backup(dump(5000));
        assertThat(file.getFileName().toString()).isEqualTo("dexlanka-20261201T200003Z-daily.dlbk");
        assertThat(dir.resolve(file.getFileName() + ".partial")).doesNotExist();
        var m = BackupManifest.read(BackupManifest.manifestOf(file));
        assertThat(m.encryptedBytes()).isEqualTo(Files.size(file));
        assertThat(m.dumpBytes()).isEqualTo(5000);
        assertThat(m.sha256()).hasSize(64);
        assertThat(m.keyId()).isEqualTo(BackupKeys.keyId(owner.getPublic()));
        assertThat(m.schemaVersion()).isEqualTo("34");
        assertThat(m.rowCounts()).containsEntry("users", 9L);
        assertThat(m.completedAt()).isEqualTo("2026-12-01T20:00:09Z");
        // The manifest never holds key material.
        assertThat(Files.readString(BackupManifest.manifestOf(file))).doesNotContain("wrappedKey");
    }

    @Test
    void verifiesWithoutThePrivateKeyByChecksumSizeAndHeader() throws IOException {
        Path file = backup(dump(3000));
        var m = BackupManifest.read(BackupManifest.manifestOf(file));
        var v = BackupFiles.verify(file, m, owner.getPublic(), null, null);
        assertThat(v.ok()).isTrue();
        assertThat(v.level()).isEqualTo(BackupFiles.CHECKSUM_AND_HEADER);
    }

    @Test
    void verifiesWithThePrivateKeyByDecryptingEveryChunk() throws IOException {
        byte[] plain = dump(4097);
        Path file = backup(plain);
        var m = BackupManifest.read(BackupManifest.manifestOf(file));
        var sink = new ByteArrayOutputStream();
        var v = BackupFiles.verify(file, m, owner.getPublic(), owner.getPrivate(), sink);
        assertThat(v.level()).isEqualTo(BackupFiles.DECRYPTED_ARCHIVE_LISTED);
        assertThat(sink.toByteArray()).isEqualTo(plain);
        assertThat(BackupFiles.verify(file, m, null, owner.getPrivate(), null).level())
                .isEqualTo(BackupFiles.DECRYPTED);
    }

    @Test
    void aModifiedBackupFailsTheChecksumEvenWithoutAKey() throws IOException {
        Path file = backup(dump(3000));
        var m = BackupManifest.read(BackupManifest.manifestOf(file));
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 100] ^= 0x40;
        Files.write(file, bytes);
        assertThatThrownBy(() -> BackupFiles.verify(file, m, owner.getPublic(), null, null))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("SHA-256 differs");
        // With the key, the same damage is caught by GCM before the checksum is even compared.
        assertThatThrownBy(() -> BackupFiles.verify(file, m, null, owner.getPrivate(), null))
                .hasMessageContaining("failed authentication");
    }

    @Test
    void aTruncatedBackupFailsTheSizeCheck() throws IOException {
        Path file = backup(dump(3000));
        var m = BackupManifest.read(BackupManifest.manifestOf(file));
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(bytes, bytes.length - 1040));
        assertThatThrownBy(() -> BackupFiles.verify(file, m, null, null, null))
                .hasMessageContaining("differs from its manifest");
    }

    @Test
    void anEditedManifestIsRejected() throws IOException {
        Path file = backup(dump(2000));
        Path manifest = BackupManifest.manifestOf(file);
        String json = Files.readString(manifest, StandardCharsets.UTF_8);
        // Edited checksum.
        Files.writeString(manifest, json.replaceFirst("\"sha256\" : \"[0-9a-f]", "\"sha256\" : \"x"));
        var badSum = BackupManifest.read(manifest);
        assertThatThrownBy(() -> BackupFiles.verify(file, badSum, null, null, null))
                .hasMessageContaining("SHA-256 differs");
        // Edited metadata that the authenticated header repeats.
        Files.writeString(manifest, json.replace("\"schemaVersion\" : \"34\"", "\"schemaVersion\" : \"33\""));
        var badVersion = BackupManifest.read(manifest);
        assertThatThrownBy(() -> BackupFiles.verify(file, badVersion, null, null, null))
                .hasMessageContaining("schemaVersion differs from the backup header");
        // Edited row counts.
        Files.writeString(manifest, json.replace("\"users\" : 9", "\"users\" : 10"));
        var badCounts = BackupManifest.read(manifest);
        assertThatThrownBy(() -> BackupFiles.verify(file, badCounts, null, null, null))
                .hasMessageContaining("rowCounts differs");
        // A manifest of another format.
        Files.writeString(manifest, json.replace(BackupManifest.FORMAT, "something-else"));
        assertThatThrownBy(() -> BackupManifest.read(manifest)).hasMessageContaining("Not a DexLanka backup manifest");
    }

    @Test
    void keyIdMismatchesAreReported() throws IOException {
        Path file = backup(dump(2000));
        Path manifest = BackupManifest.manifestOf(file);
        var m = BackupManifest.read(manifest);
        // The configured public key is not the one the backup was made for.
        assertThatThrownBy(() -> BackupFiles.verify(file, m, stranger.getPublic(), null, null))
                .hasMessageContaining("not for the configured backup key");
        // The manifest names another key than the header.
        String json = Files.readString(manifest)
                .replace(BackupKeys.keyId(owner.getPublic()), BackupKeys.keyId(stranger.getPublic()));
        Files.writeString(manifest, json);
        assertThatThrownBy(() -> BackupFiles.verify(file, BackupManifest.read(manifest), null, null, null))
                .hasMessageContaining("manifest's key id differs");
        // The wrong private key.
        assertThatThrownBy(() -> BackupFiles.verify(file, m, null, stranger.getPrivate(), null))
                .hasMessageContaining("encrypted for key");
    }

    @Test
    void aMissingBackupOrManifestIsReported() {
        assertThatThrownBy(() -> BackupManifest.read(dir.resolve("nothing.dlbk.manifest.json")))
                .hasMessageContaining("manifest not found");
        var m = new BackupManifest(
                BackupManifest.FORMAT,
                "x.dlbk",
                "daily",
                null,
                null,
                null,
                null,
                null,
                null,
                "k",
                null,
                1,
                1,
                "00",
                Map.of(),
                null);
        assertThatThrownBy(() -> BackupFiles.verify(dir.resolve("x.dlbk"), m, null, null, null))
                .hasMessageContaining("Backup file not found");
    }

    @Test
    void anExistingBackupIsNeverOverwrittenAndLabelsAreChecked() throws IOException {
        backup(dump(100));
        assertThatThrownBy(() -> backup(dump(100))).hasMessageContaining("already exists");
        assertThatThrownBy(() -> BackupFiles.fileName(Instant.now(), "../evil")).hasMessageContaining("label");
        assertThat(BackupFiles.fileName(Instant.parse("2026-01-02T03:04:05Z"), "pre-upgrade"))
                .isEqualTo("dexlanka-20260102T030405Z-pre-upgrade.dlbk");
    }

    @Test
    void aFailedDumpLeavesNoPartialFile() throws IOException {
        var failing = new java.io.InputStream() {
            int n;

            @Override
            public int read() throws IOException {
                if (n++ > 3000) throw new IOException("pg_dump pipe broke");
                return 1;
            }
        };
        assertThatThrownBy(
                        () -> BackupFiles.write(dir, source(Instant.now(), "daily"), owner.getPublic(), failing, 1024))
                .hasMessageContaining("pipe broke");
        try (var files = Files.list(dir)) {
            assertThat(files.toList()).isEmpty();
        }
    }
}
