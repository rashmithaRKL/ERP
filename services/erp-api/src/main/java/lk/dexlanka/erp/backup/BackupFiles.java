package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Writing and verifying backup files on disk (V35): {@code dexlanka-<yyyyMMdd'T'HHmmss'Z'>-<label>.dlbk} plus its
 * manifest. A backup is written to a {@code .partial} file, flushed, renamed into place and only then described by a
 * manifest, so a crash never leaves a manifest that points at an incomplete file.
 */
public final class BackupFiles {
    public static final String EXTENSION = ".dlbk";
    static final Pattern LABEL = Pattern.compile("[a-z][a-z0-9-]{0,30}");
    static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();

    private BackupFiles() {}

    /** What a backup is made from: the snapshot time, versions and row counts of the database being dumped. */
    public record Source(
            Instant createdAt,
            String label,
            String appVersion,
            String schemaVersion,
            String database,
            String serverVersion,
            Map<String, Long> rowCounts) {}

    public static String fileName(Instant createdAt, String label) {
        if (!LABEL.matcher(label).matches())
            throw new BackupException("A backup label is lower-case letters, digits and dashes (for example daily)");
        return "dexlanka-" + STAMP.format(createdAt) + "-" + label + EXTENSION;
    }

    /**
     * Encrypts the dump produced by {@code dump} into {@code dir} for {@code recipient}, writes the manifest and returns
     * it (not yet verified). {@code dump} is read to its end; the caller checks that the producing process succeeded
     * before calling {@link #commit}.
     */
    public static Pending write(Path dir, Source source, PublicKey recipient, InputStream dump) throws IOException {
        return write(dir, source, recipient, dump, BackupCrypto.DEFAULT_CHUNK);
    }

    static Pending write(Path dir, Source source, PublicKey recipient, InputStream dump, int chunkSize)
            throws IOException {
        Files.createDirectories(dir);
        String name = fileName(source.createdAt(), source.label());
        Path target = dir.resolve(name);
        if (Files.exists(target) || Files.exists(BackupManifest.manifestOf(target)))
            throw new BackupException("A backup named " + name + " already exists");
        Path partial = dir.resolve(name + ".partial");
        ObjectNode metadata = JSON.createObjectNode();
        metadata.put(
                "createdAt", source.createdAt().truncatedTo(ChronoUnit.MILLIS).toString());
        metadata.put("label", source.label());
        metadata.put("appVersion", source.appVersion());
        metadata.put("schemaVersion", source.schemaVersion());
        metadata.put("database", source.database());
        metadata.put("serverVersion", source.serverVersion());
        ObjectNode counts = metadata.putObject("rowCounts");
        source.rowCounts().forEach(counts::put);
        MessageDigest sha = sha256();
        BackupCrypto.Encrypted encrypted;
        try (var channel = FileChannel.open(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                OutputStream file = new BufferedOutputStream(Channels.newOutputStream(channel), 1 << 16);
                var digest = new DigestOutputStream(file, sha)) {
            encrypted = BackupCrypto.encrypt(dump, digest, recipient, metadata, chunkSize);
            digest.flush();
            channel.force(true);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(partial);
            throw e;
        }
        var header = encrypted.header();
        var manifest = new BackupManifest(
                BackupManifest.FORMAT,
                name,
                source.label(),
                header.metadata().path("createdAt").asText(),
                null,
                source.appVersion(),
                source.schemaVersion(),
                source.database(),
                source.serverVersion(),
                header.keyId(),
                BackupCrypto.CIPHER + " (" + header.chunkSize() + "-byte chunks), data key " + BackupCrypto.KEY_WRAP,
                Files.size(partial),
                encrypted.plainBytes(),
                HexFormat.of().formatHex(sha.digest()),
                new LinkedHashMap<>(source.rowCounts()),
                null);
        return new Pending(partial, target, manifest);
    }

    /** A written but not yet committed backup. {@link #commit} renames it into place; {@link #discard} removes it. */
    public record Pending(Path partial, Path target, BackupManifest manifest) {
        public BackupManifest commit(Instant completedAt) throws IOException {
            AtomicFiles.move(partial, target);
            var m = new BackupManifest(
                    manifest.format(),
                    manifest.file(),
                    manifest.label(),
                    manifest.createdAt(),
                    completedAt.truncatedTo(ChronoUnit.MILLIS).toString(),
                    manifest.appVersion(),
                    manifest.schemaVersion(),
                    manifest.database(),
                    manifest.serverVersion(),
                    manifest.keyId(),
                    manifest.cipher(),
                    manifest.encryptedBytes(),
                    manifest.dumpBytes(),
                    manifest.sha256(),
                    manifest.rowCounts(),
                    null);
            m.write(BackupManifest.manifestOf(target));
            return m;
        }

        public void discard() throws IOException {
            Files.deleteIfExists(partial);
        }
    }

    // ------------------------------------------------------------------ verification

    /** Verification levels recorded in the manifest and the status file. */
    public static final String CHECKSUM_AND_HEADER = "CHECKSUM_AND_HEADER";

    public static final String DECRYPTED = "DECRYPTED";
    public static final String DECRYPTED_ARCHIVE_LISTED = "DECRYPTED_ARCHIVE_LISTED";

    /**
     * Verifies a backup against its manifest. Always: the file's size and SHA-256 equal the manifest, the header is
     * valid with a whole number of chunks, and the header's key id and metadata equal the manifest (and, when given,
     * the expected public key). With {@code privateKey}: every chunk is decrypted and authenticated (the header too, as
     * associated data) and the plaintext is passed to {@code sink} (for example {@code pg_restore --list}).
     *
     * @throws BackupException describing the first failed check
     */
    public static BackupManifest.Verification verify(
            Path backup, BackupManifest manifest, PublicKey expected, PrivateKey privateKey, OutputStream sink)
            throws IOException {
        if (!Files.isRegularFile(backup)) throw new BackupException("Backup file not found: " + backup);
        long size = Files.size(backup);
        if (size != manifest.encryptedBytes())
            throw new BackupException("The backup's size (" + size + " bytes) differs from its manifest ("
                    + manifest.encryptedBytes() + " bytes): it is incomplete or was modified");
        var structure = BackupCrypto.inspect(backup);
        var header = structure.header();
        if (!header.keyId().equals(manifest.keyId()))
            throw new BackupException("The manifest's key id differs from the backup header: one of them was modified");
        if (expected != null && !BackupKeys.keyId(expected).equals(header.keyId()))
            throw new BackupException("The backup was encrypted for key " + BackupCrypto.shortId(header.keyId())
                    + ", not for the configured backup key " + BackupCrypto.shortId(BackupKeys.keyId(expected)));
        String differs = manifest.differenceFrom(header.metadata());
        if (differs != null)
            throw new BackupException(
                    "The manifest's " + differs + " differs from the backup header: one of them was modified");
        MessageDigest sha = sha256();
        if (privateKey == null) {
            try (InputStream in = new DigestInputStream(Files.newInputStream(backup), sha)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            checkDigest(sha, manifest);
            return new BackupManifest.Verification(
                    CHECKSUM_AND_HEADER,
                    now(),
                    true,
                    "SHA-256, size and header match; " + structure.chunks() + " chunks");
        }
        long plain;
        try (InputStream in = new DigestInputStream(Files.newInputStream(backup), sha)) {
            OutputStream out = sink == null ? OutputStream.nullOutputStream() : sink;
            plain = BackupCrypto.decrypt(in, out, privateKey);
            in.transferTo(OutputStream.nullOutputStream());
        }
        checkDigest(sha, manifest);
        if (plain != manifest.dumpBytes())
            throw new BackupException("The decrypted size differs from the manifest: one of them was modified");
        return new BackupManifest.Verification(
                sink == null ? DECRYPTED : DECRYPTED_ARCHIVE_LISTED,
                now(),
                true,
                "every chunk authenticated; " + plain + " dump bytes");
    }

    private static void checkDigest(MessageDigest sha, BackupManifest manifest) {
        String actual = HexFormat.of().formatHex(sha.digest());
        if (!actual.equalsIgnoreCase(manifest.sha256()))
            throw new BackupException("The backup's SHA-256 differs from its manifest: it was modified or damaged");
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
