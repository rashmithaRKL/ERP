package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The manifest written next to every encrypted backup ({@code <backup>.dlbk.manifest.json}, V35). It repeats the
 * authenticated header metadata (so a manifest edit is caught when the backup is decrypted) and adds what can only be
 * known after writing: the encrypted size and its SHA-256, and the verification performed.
 *
 * @param createdAt the database snapshot time (ISO instant); the recovery point of this backup
 * @param rowCounts exact row counts of every table in the {@code public} schema, taken in the same snapshot as the dump
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({
    "format",
    "file",
    "label",
    "createdAt",
    "completedAt",
    "appVersion",
    "schemaVersion",
    "database",
    "serverVersion",
    "keyId",
    "cipher",
    "encryptedBytes",
    "dumpBytes",
    "sha256",
    "rowCounts",
    "verification"
})
public record BackupManifest(
        String format,
        String file,
        String label,
        String createdAt,
        String completedAt,
        String appVersion,
        String schemaVersion,
        String database,
        String serverVersion,
        String keyId,
        String cipher,
        long encryptedBytes,
        long dumpBytes,
        String sha256,
        Map<String, Long> rowCounts,
        Verification verification) {

    public static final String FORMAT = "dexlanka-backup-manifest-1";
    public static final String SUFFIX = ".manifest.json";
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    /** How a backup was verified: {@code CHECKSUM_AND_HEADER} (no private key) or {@code DECRYPTED[_ARCHIVE_LISTED]}. */
    public record Verification(String level, String at, boolean ok, String detail) {}

    public BackupManifest withVerification(Verification v) {
        return new BackupManifest(
                format,
                file,
                label,
                createdAt,
                completedAt,
                appVersion,
                schemaVersion,
                database,
                serverVersion,
                keyId,
                cipher,
                encryptedBytes,
                dumpBytes,
                sha256,
                rowCounts,
                v);
    }

    public static Path manifestOf(Path backup) {
        return backup.resolveSibling(backup.getFileName() + SUFFIX);
    }

    public static BackupManifest read(Path manifest) {
        if (!Files.isRegularFile(manifest)) throw new BackupException("Backup manifest not found: " + manifest);
        try {
            var m = JSON.readValue(manifest.toFile(), BackupManifest.class);
            if (!FORMAT.equals(m.format())) throw new BackupException("Not a DexLanka backup manifest: " + manifest);
            return m;
        } catch (IOException e) {
            throw new BackupException("The backup manifest is damaged: " + manifest, e);
        }
    }

    public void write(Path manifest) throws IOException {
        AtomicFiles.write(manifest, JSON.writeValueAsBytes(this));
    }

    /** The header metadata fields that the manifest repeats; a difference means one of the two was edited. */
    static Map<String, Object> headerFields(JsonNode metadata) {
        var out = new LinkedHashMap<String, Object>();
        for (String f : new String[] {"label", "createdAt", "appVersion", "schemaVersion", "database", "serverVersion"})
            out.put(
                    f,
                    metadata.path(f).isMissingNode() || metadata.path(f).isNull()
                            ? null
                            : metadata.path(f).asText());
        var counts = new LinkedHashMap<String, Long>();
        metadata.path("rowCounts")
                .fields()
                .forEachRemaining(e -> counts.put(e.getKey(), e.getValue().asLong()));
        out.put("rowCounts", counts);
        return out;
    }

    Map<String, Object> headerFields() {
        var out = new LinkedHashMap<String, Object>();
        out.put("label", label);
        out.put("createdAt", createdAt);
        out.put("appVersion", appVersion);
        out.put("schemaVersion", schemaVersion);
        out.put("database", database);
        out.put("serverVersion", serverVersion);
        out.put("rowCounts", rowCounts == null ? Map.of() : new LinkedHashMap<>(rowCounts));
        return out;
    }

    /** The first manifest field that differs from the backup header, or null when they agree. */
    String differenceFrom(JsonNode metadata) {
        var header = headerFields(metadata);
        var mine = headerFields();
        for (var e : mine.entrySet()) if (!Objects.equals(e.getValue(), header.get(e.getKey()))) return e.getKey();
        return null;
    }
}
