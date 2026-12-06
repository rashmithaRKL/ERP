package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;

/**
 * The backup status record (V35): one small JSON file that the backup, restore-drill and schedule scripts update and the
 * API reads for Administration → Backups and the attention center. It never holds secrets.
 *
 * <pre>
 * { "format": "dexlanka-backup-status-1", "updatedAt": "…",
 *   "schedule":   { "dailyAt": "01:30", "taskName": "…", "registeredAt": "…" },
 *   "lastBackup": { run },  "lastSuccess": { run },  "history": [ run, … newest first, at most 60 ],
 *   "lastDrill":  { drill }, "lastPassedDrill": { drill },
 *   "retention":  { "keepDaily": 14, "keepWeekly": 8, "at": "…", "kept": 20, "deleted": 1 } }
 * run   = { at, startedAt, result: SUCCESS|FAILED, label, file, manifest, sizeBytes, durationSeconds, schemaVersion,
 *           appVersion, keyId, verification, message }
 * drill = { at, result: PASSED|FAILED, backupFile, backupCreatedAt, rpoSeconds, rtoSeconds, report, message }
 * </pre>
 *
 * Updates hold an exclusive lock on {@code <status>.lock} for the read-modify-write and replace the file atomically.
 */
public final class BackupStatusFile {
    public static final String FORMAT = "dexlanka-backup-status-1";
    static final int MAX_STATUS_BYTES = 1 << 20;
    static final int HISTORY = 60;
    static final int MESSAGE = 500;
    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private BackupStatusFile() {}

    /** The current status, or an empty record when the file does not exist yet. */
    public static ObjectNode read(Path file) throws IOException {
        if (!Files.exists(file)) return empty();
        return requireStatus(JSON.readTree(Files.readAllBytes(file)), file);
    }

    /** A bounded, complete snapshot of an existing regular status file. */
    static ObjectNode readSnapshot(Path file) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) throw new IOException("The backup status path is not a regular file");
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(MAX_STATUS_BYTES + 1);
            if (bytes.length > MAX_STATUS_BYTES) throw new IOException("The backup status file is larger than 1 MiB");
            return requireStatus(
                    JSON.reader()
                            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readTree(bytes),
                    file);
        }
    }

    private static ObjectNode requireStatus(JsonNode node, Path file) throws IOException {
        if (node == null
                || !node.isObject()
                || !FORMAT.equals(node.path("format").asText()))
            throw new IOException("Not a DexLanka backup status file: " + file);
        return (ObjectNode) node;
    }

    static ObjectNode empty() {
        ObjectNode n = JSON.createObjectNode();
        n.put("format", FORMAT);
        return n;
    }

    /** Applies {@code change} under the status lock and writes the result atomically. */
    public static ObjectNode update(Path file, Consumer<ObjectNode> change) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path lock = dir.resolve(file.getFileName() + ".lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var ignored = channel.lock()) {
            ObjectNode status = read(file);
            change.accept(status);
            status.put("format", FORMAT);
            status.put("updatedAt", now());
            AtomicFiles.write(file, JSON.writeValueAsBytes(status));
            return status;
        }
    }

    /** Records a backup run: it becomes {@code lastBackup} (and {@code lastSuccess} when it succeeded) and heads the history. */
    public static void recordBackup(ObjectNode status, ObjectNode run) {
        trimMessage(run);
        status.set("lastBackup", run.deepCopy());
        if ("SUCCESS".equals(run.path("result").asText())) status.set("lastSuccess", run.deepCopy());
        ArrayNode history = status.withArrayProperty("history");
        history.insert(0, run.deepCopy());
        while (history.size() > HISTORY) history.remove(history.size() - 1);
    }

    /** Records a restore drill: {@code lastDrill}, and {@code lastPassedDrill} when it passed. */
    public static void recordDrill(ObjectNode status, ObjectNode drill) {
        trimMessage(drill);
        status.set("lastDrill", drill.deepCopy());
        if ("PASSED".equals(drill.path("result").asText())) status.set("lastPassedDrill", drill.deepCopy());
    }

    public static ObjectNode run(String result, String label) {
        ObjectNode run = JSON.createObjectNode();
        run.put("at", now());
        run.put("result", result);
        run.put("label", label);
        return run;
    }

    /** Removes line breaks and anything beyond {@value #MESSAGE} characters from {@code message}. */
    static void trimMessage(ObjectNode node) {
        if (!node.hasNonNull("message")) return;
        String m = node.get("message").asText().replaceAll("[\\r\\n\\t]+", " ").trim();
        node.put("message", m.length() > MESSAGE ? m.substring(0, MESSAGE - 1) + "…" : m);
    }

    static String now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
