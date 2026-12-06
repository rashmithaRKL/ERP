package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The DexLanka server tool (V35): the backup, restore, verification, retention, schema and status commands the Windows
 * scripts in {@code deploy/windows} call. It runs from the API jar without starting the API:
 *
 * <pre>
 * java -cp erp-api.jar -Dloader.main=lk.dexlanka.erp.backup.ServerTool \
 *      org.springframework.boot.loader.launch.PropertiesLauncher &lt;command&gt; [--option value]…
 * </pre>
 *
 * Each command prints exactly one JSON object on standard output ({@code "ok": true|false}) and exits 0 on success, 1
 * on failure and 2 on a usage error. Progress goes to standard error and, with {@code --log-file} or
 * {@code dexlanka.backup.logFile}, to that file. Secrets are read from files or standard input, never from arguments.
 */
public final class ServerTool {
    static final ObjectMapper JSON = new ObjectMapper();
    static final Pattern DATABASE = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Set<String> FLAGS = Set.of("passphrase-stdin", "dry-run", "skip-retention", "list-archive");
    private final Map<String, String> options;
    private final Set<String> flags;
    private final PrintStream log;
    private Path logFile;

    private ServerTool(Map<String, String> options, Set<String> flags, PrintStream log) {
        this.options = options;
        this.flags = flags;
        this.log = log;
    }

    public static void main(String[] args) {
        // UTF-8 on both streams (the scripts read them as UTF-8, whatever the console code page is).
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        System.setOut(err); // libraries that print must never corrupt the JSON result
        System.setErr(err);
        quietLibraryLogging();
        int code = run(args, out, err);
        out.flush();
        System.exit(code);
    }

    /** Runs one command; the JSON result is printed to {@code out}. Returns the process exit code. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0) return usage(out, "Name a command: " + COMMANDS);
        String command = args[0];
        var options = new LinkedHashMap<String, String>();
        var flags = new java.util.HashSet<String>();
        List<String> rest = new ArrayList<>(Arrays.asList(args).subList(1, args.length));
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            if (!a.startsWith("--")) return usage(out, "Unexpected argument: " + a);
            String name = a.substring(2);
            if (FLAGS.contains(name)) flags.add(name);
            else if (i + 1 < rest.size()) options.put(name, rest.get(++i));
            else return usage(out, "Option --" + name + " needs a value");
        }
        var tool = new ServerTool(options, flags, err);
        try {
            ObjectNode result = tool.dispatch(command);
            if (result == null) return usage(out, "Unknown command " + command + ". Commands: " + COMMANDS);
            if (!result.has("ok")) result.put("ok", true);
            out.println(JSON.writeValueAsString(result));
            return result.path("ok").asBoolean() ? 0 : 1;
        } catch (UsageException e) {
            return usage(out, e.getMessage());
        } catch (BackupException e) {
            tool.say("FAILED: " + e.getMessage());
            out.println(failure(e.getMessage()));
            return 1;
        } catch (Exception e) {
            String message = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            tool.say("FAILED: " + message);
            out.println(failure(message));
            return 1;
        }
    }

    static final String COMMANDS =
            "keygen, key-id, backup, verify, restore, retention, migrate, validate, inspect-db, status, check-backups, version";

    private ObjectNode dispatch(String command) throws Exception {
        return switch (command) {
            case "keygen" -> keygen();
            case "key-id" -> keyIdCommand();
            case "backup" -> backup();
            case "verify" -> verify();
            case "restore" -> restore();
            case "retention" -> retention();
            case "migrate" -> migrate();
            case "validate" -> validate();
            case "inspect-db" -> inspectDb();
            case "status" -> status();
            case "check-backups" -> checkBackups();
            case "version" -> {
                ObjectNode r = JSON.createObjectNode();
                r.put("appVersion", appVersion());
                yield r;
            }
            default -> null;
        };
    }

    // ------------------------------------------------------------------ keys

    private ObjectNode keygen() throws IOException {
        Path pub = Path.of(require("public-out"));
        Path priv = Path.of(require("private-out"));
        if (Files.exists(pub) || Files.exists(priv))
            throw new BackupException("Refusing to overwrite an existing key file: choose new file names");
        char[] passphrase = passphrase(true);
        int bits = Integer.parseInt(options.getOrDefault("bits", String.valueOf(BackupKeys.DEFAULT_BITS)));
        try {
            say("Generating a " + bits + "-bit RSA key pair…");
            var pair = BackupKeys.generate(bits);
            String sealed = BackupKeys.sealPrivate(pair.getPrivate(), passphrase);
            Files.createDirectories(priv.toAbsolutePath().getParent());
            Files.createDirectories(pub.toAbsolutePath().getParent());
            Files.writeString(priv, sealed, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            Files.writeString(
                    pub,
                    BackupKeys.publicPem(pair.getPublic()),
                    StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW);
            ObjectNode r = JSON.createObjectNode();
            r.put("keyId", BackupKeys.keyId(pair.getPublic()));
            r.put("bits", bits);
            r.put("publicKey", pub.toString());
            r.put("privateKey", priv.toString());
            say("Key pair written; key id " + r.get("keyId").asText());
            return r;
        } finally {
            Arrays.fill(passphrase, '\0');
        }
    }

    private ObjectNode keyIdCommand() {
        ObjectNode r = JSON.createObjectNode();
        if (options.containsKey("public-key")) {
            r.put("keyId", BackupKeys.keyId(BackupKeys.readPublic(Path.of(options.get("public-key")))));
        } else {
            r.put("keyId", BackupKeys.keyId(BackupKeys.publicOf(privateKey())));
        }
        return r;
    }

    // ------------------------------------------------------------------ backup

    private ObjectNode backup() throws Exception {
        var config = config();
        String label = options.getOrDefault("label", "daily");
        Path statusFile = config.statusFile();
        Instant started = Instant.now();
        say("Backup (" + label + ") of database " + config.database() + " started");
        ObjectNode run = BackupStatusFile.run("FAILED", label);
        run.put("startedAt", started.truncatedTo(ChronoUnit.MILLIS).toString());
        try {
            ObjectNode result = backupOnce(config, label, run);
            run.put("result", "SUCCESS");
            run.put("at", BackupStatusFile.now());
            run.put("durationSeconds", Duration.between(started, Instant.now()).toSeconds());
            BackupStatusFile.update(statusFile, s -> BackupStatusFile.recordBackup(s, run));
            if (!label.equals("daily") || flags.contains("skip-retention")) return result;
            try {
                result.set("retention", applyRetention(config, false));
            } catch (Exception e) {
                // A retention problem never turns a good backup into a failure; it is reported and logged.
                say("Retention skipped: " + e.getMessage());
                result.put("retentionError", e.getMessage());
            }
            return result;
        } catch (Exception e) {
            run.put("result", "FAILED");
            run.put("at", BackupStatusFile.now());
            run.put("durationSeconds", Duration.between(started, Instant.now()).toSeconds());
            run.put("message", e instanceof BackupException ? e.getMessage() : e.toString());
            try {
                BackupStatusFile.update(statusFile, s -> BackupStatusFile.recordBackup(s, run));
            } catch (IOException statusError) {
                say("The status file could not be updated: " + statusError.getMessage());
            }
            throw e;
        }
    }

    private ObjectNode backupOnce(ServerConfig config, String label, ObjectNode run) throws Exception {
        PublicKey recipient = BackupKeys.readPublic(config.publicKeyFile());
        var login = config.backupRole();
        Path dir = config.backupDir();
        Files.createDirectories(dir);
        BackupFiles.Pending pending;
        BackupFiles.Source source;
        // The row counts, versions and the dump all come from one exported snapshot, so they agree exactly.
        try (Connection c = DatabaseTools.connect(config.jdbcUrl(config.database()), login, "dexlanka-backup")) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setReadOnly(true);
            String snapshot;
            Instant createdAt;
            try (Statement st = c.createStatement();
                    var rs = st.executeQuery("SELECT pg_export_snapshot(), now()")) {
                rs.next();
                snapshot = rs.getString(1);
                createdAt = rs.getTimestamp(2).toInstant();
            }
            String schema = DatabaseTools.schemaVersion(c);
            if (schema == null)
                throw new BackupException("The database has no Flyway schema history: is it the ERP database?");
            source = new BackupFiles.Source(
                    createdAt,
                    label,
                    appVersion(),
                    schema,
                    config.database(),
                    DatabaseTools.serverVersion(c),
                    DatabaseTools.rowCounts(c));
            say("Snapshot " + snapshot + " at " + createdAt + ", schema version " + schema + ", "
                    + source.rowCounts().size() + " tables counted");
            var command = List.of(
                    config.pgProgram("pg_dump").toString(),
                    "--format=custom",
                    "--no-password",
                    "--snapshot=" + snapshot,
                    "--host=" + config.host(),
                    "--port=" + config.port(),
                    "--username=" + login.role(),
                    "--dbname=" + config.database());
            Path stderr = Files.createTempFile(dir, ".pg_dump-", ".log");
            try {
                var process = PgProcess.start(command, login, "dexlanka-backup", stderr);
                try (InputStream dump = process.getInputStream()) {
                    pending = BackupFiles.write(dir, source, recipient, dump);
                } catch (IOException | RuntimeException e) {
                    process.destroyForcibly();
                    throw e;
                }
                int exit = PgProcess.waitFor(process, Duration.ofHours(6));
                if (exit != 0) {
                    pending.discard();
                    throw new BackupException("pg_dump failed (exit " + exit + "): " + PgProcess.tail(stderr));
                }
            } finally {
                Files.deleteIfExists(stderr);
            }
            c.rollback();
        }
        BackupManifest manifest = pending.commit(Instant.now());
        Path file = pending.target();
        Path manifestFile = BackupManifest.manifestOf(file);
        run.put("file", file.toString());
        run.put("manifest", manifestFile.toString());
        run.put("sizeBytes", manifest.encryptedBytes());
        run.put("schemaVersion", manifest.schemaVersion());
        run.put("appVersion", manifest.appVersion());
        run.put("keyId", manifest.keyId());
        // Verify what is on disk now (a second read): checksum, size, header, key id and metadata.
        BackupManifest.Verification v;
        try {
            v = BackupFiles.verify(file, manifest, recipient, null, null);
        } catch (BackupException e) {
            Files.deleteIfExists(file);
            Files.deleteIfExists(manifestFile);
            throw new BackupException("The new backup failed verification and was removed: " + e.getMessage());
        }
        manifest = manifest.withVerification(v);
        manifest.write(manifestFile);
        run.put("verification", v.level());
        say("Backup written and verified (" + v.level() + "): " + file + " (" + manifest.encryptedBytes() + " bytes)");
        ObjectNode r = JSON.createObjectNode();
        r.put("file", file.toString());
        r.put("manifest", manifestFile.toString());
        r.set("backup", JSON.valueToTree(manifest));
        return r;
    }

    // ------------------------------------------------------------------ verify and restore

    private ObjectNode verify() throws Exception {
        Path file = Path.of(require("file"));
        BackupManifest manifest = BackupManifest.read(BackupManifest.manifestOf(file));
        PublicKey expected =
                options.containsKey("public-key") ? BackupKeys.readPublic(Path.of(options.get("public-key"))) : null;
        PrivateKey key = options.containsKey("private-key") ? privateKey() : null;
        BackupManifest.Verification v;
        if (key != null && flags.contains("list-archive")) {
            var config = config();
            Path toc = Files.createTempFile(".pg_restore-list-", ".txt");
            try {
                var listing = PgProcess.startListing(config.pgProgram("pg_restore"), toc);
                var sink = new PgProcess.ForgivingOutput(listing.getOutputStream());
                try {
                    v = BackupFiles.verify(file, manifest, expected, key, sink);
                } catch (Exception e) {
                    listing.destroyForcibly();
                    throw e;
                }
                sink.close();
                int exit = PgProcess.waitFor(listing, Duration.ofMinutes(10));
                if (exit != 0)
                    throw new BackupException("pg_restore --list rejected the decrypted archive (exit " + exit + ")");
                int entries;
                try (InputStream in = Files.newInputStream(toc)) {
                    entries = PgProcess.countLines(in);
                }
                v = new BackupManifest.Verification(
                        v.level(),
                        v.at(),
                        true,
                        v.detail() + "; pg_restore --list read " + entries
                                + " lines of the archive's table of contents");
            } finally {
                Files.deleteIfExists(toc);
            }
        } else {
            v = BackupFiles.verify(file, manifest, expected, key, null);
        }
        say("Verified " + file + ": " + v.level() + " — " + v.detail());
        ObjectNode r = JSON.createObjectNode();
        r.put("file", file.toString());
        r.set("verification", JSON.valueToTree(v));
        r.set("manifest", JSON.valueToTree(manifest));
        return r;
    }

    private ObjectNode restore() throws Exception {
        var config = config();
        Path file = Path.of(require("file"));
        String database = require("database");
        if (!DATABASE.matcher(database).matches())
            throw new UsageException("A target database name is lower-case letters, digits and underscores");
        BackupManifest manifest = BackupManifest.read(BackupManifest.manifestOf(file));
        PrivateKey key = privateKey();
        var owner = config.owner();
        try (Connection c = DatabaseTools.connect(config.jdbcUrl(database), owner, "dexlanka-restore")) {
            if (!DatabaseTools.tables(c).isEmpty())
                throw new BackupException(
                        "Database " + database + " is not empty; restores only go into a new, empty"
                                + " database (Restore-ErpDatabase.ps1 -ReplaceLive swaps databases after a successful restore)");
        }
        // Checksum and header first (fast, no decryption), then decrypt straight into pg_restore: every chunk is
        // authenticated before its bytes reach pg_restore, and any failure kills pg_restore before it can commit.
        BackupFiles.verify(file, manifest, null, null, null);
        Instant started = Instant.now();
        var command = List.of(
                config.pgProgram("pg_restore").toString(),
                "--no-owner",
                "--no-privileges",
                "--exit-on-error",
                "--single-transaction",
                "--no-password",
                "--host=" + config.host(),
                "--port=" + config.port(),
                "--username=" + owner.role(),
                "--dbname=" + database);
        Path stderr = Files.createTempFile(".pg_restore-", ".log");
        long plain;
        try {
            var process = PgProcess.startWithInput(command, owner, "dexlanka-restore", stderr);
            try (InputStream in = Files.newInputStream(file);
                    OutputStream toRestore = process.getOutputStream()) {
                plain = BackupCrypto.decrypt(in, toRestore, key);
            } catch (IOException | RuntimeException e) {
                process.destroyForcibly();
                PgProcess.waitFor(process, Duration.ofMinutes(1));
                throw e instanceof BackupException be
                        ? be
                        : new BackupException(
                                "The restore was aborted: " + e.getMessage() + " " + PgProcess.tail(stderr));
            }
            int exit = PgProcess.waitFor(process, Duration.ofHours(6));
            if (exit != 0)
                throw new BackupException("pg_restore failed (exit " + exit + "): " + PgProcess.tail(stderr));
        } finally {
            Files.deleteIfExists(stderr);
        }
        if (plain != manifest.dumpBytes())
            throw new BackupException("The decrypted size differs from the manifest: one of them was modified");
        say("Restored " + file.getFileName() + " into " + database + " in "
                + Duration.between(started, Instant.now()).toMillis() + " ms");
        ObjectNode r = JSON.createObjectNode();
        r.put("file", file.toString());
        r.put("database", database);
        r.put("dumpBytes", plain);
        r.put("restoreMillis", Duration.between(started, Instant.now()).toMillis());
        r.set("manifest", JSON.valueToTree(manifest));
        return r;
    }

    // ------------------------------------------------------------------ retention

    private ObjectNode retention() throws IOException {
        return applyRetention(config(), flags.contains("dry-run"));
    }

    private ObjectNode applyRetention(ServerConfig config, boolean dryRun) throws IOException {
        Path dir = config.backupDir();
        int daily = config.keepDaily();
        int weekly = config.keepWeekly();
        var entries = new ArrayList<Retention.Entry>();
        var unreadable = JSON.createArrayNode();
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith("-daily" + BackupFiles.EXTENSION))
                    .toList()) {
                try {
                    var m = BackupManifest.read(BackupManifest.manifestOf(f));
                    boolean verified =
                            m.verification() != null && m.verification().ok();
                    entries.add(
                            new Retention.Entry(f.getFileName().toString(), Instant.parse(m.createdAt()), verified));
                } catch (BackupException | DateTimeParseException e) {
                    unreadable.add(f.getFileName().toString()); // never deleted automatically
                }
            }
        }
        var plan = Retention.plan(entries, daily, weekly, ZoneId.systemDefault());
        if (!dryRun) {
            for (String name : plan.delete()) {
                Path f = dir.resolve(name);
                Files.deleteIfExists(BackupManifest.manifestOf(f));
                Files.deleteIfExists(f);
                say("Retention removed " + name);
            }
            BackupStatusFile.update(config.statusFile(), s -> {
                ObjectNode r = s.putObject("retention");
                r.put("keepDaily", daily);
                r.put("keepWeekly", weekly);
                r.put("at", BackupStatusFile.now());
                r.put("kept", plan.keep().size());
                r.put("deleted", plan.delete().size());
            });
        }
        ObjectNode r = JSON.createObjectNode();
        r.put("dryRun", dryRun);
        r.put("keepDaily", daily);
        r.put("keepWeekly", weekly);
        r.set("kept", JSON.valueToTree(plan.keep()));
        r.set("deleted", JSON.valueToTree(plan.delete()));
        r.set("unreadable", unreadable);
        return r;
    }

    // ------------------------------------------------------------------ schema

    private ObjectNode migrate() {
        var config = config();
        String database = database(config);
        var flyway = DatabaseTools.flyway(config.jdbcUrl(database), config.owner());
        var result = flyway.migrate();
        ObjectNode r = JSON.createObjectNode();
        r.put("database", database);
        r.put("migrationsExecuted", result.migrationsExecuted);
        r.put(
                "schemaVersion",
                result.targetSchemaVersion != null ? result.targetSchemaVersion : result.initialSchemaVersion);
        r.put("initialSchemaVersion", result.initialSchemaVersion);
        say("Migrated " + database + ": " + result.migrationsExecuted + " migration(s), schema version "
                + r.get("schemaVersion").asText());
        return r;
    }

    private ObjectNode validate() {
        var config = config();
        String database = database(config);
        var flyway = DatabaseTools.flyway(config.jdbcUrl(database), config.owner());
        var info = flyway.info();
        var validation = flyway.validateWithResult();
        ObjectNode r = JSON.createObjectNode();
        r.put("database", database);
        r.put(
                "schemaVersion",
                info.current() == null ? null : info.current().getVersion().getVersion());
        r.put("pending", info.pending().length);
        r.put("applied", info.applied().length);
        r.put("valid", validation.validationSuccessful);
        var errors = r.putArray("errors");
        if (validation.invalidMigrations != null)
            validation.invalidMigrations.forEach(m -> errors.add(m.version + " " + m.description + ": "
                    + (m.errorDetails == null ? "invalid" : m.errorDetails.errorMessage)));
        if (!validation.validationSuccessful && info.pending().length == 0 && errors.isEmpty())
            errors.add(validation.getAllErrorMessages());
        if (!validation.validationSuccessful && info.pending().length == 0)
            throw new BackupException("Flyway validation failed for " + database + ": " + errors);
        say("Flyway validation of " + database + ": "
                + (validation.validationSuccessful ? "valid" : "pending migrations") + ", schema version "
                + r.get("schemaVersion").asText());
        return r;
    }

    private ObjectNode inspectDb() throws SQLException {
        var config = config();
        String database = database(config);
        ObjectNode r = JSON.createObjectNode();
        r.put("database", database);
        try (Connection c = DatabaseTools.connect(config.jdbcUrl(database), config.owner(), "dexlanka-inspect")) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setReadOnly(true);
            r.put("schemaVersion", DatabaseTools.schemaVersion(c));
            Map<String, Long> counts = DatabaseTools.rowCounts(c);
            r.set("rowCounts", JSON.valueToTree(counts));
            r.set("smoke", JSON.valueToTree(DatabaseTools.smokeChecks(c)));
            c.rollback();
            if (options.containsKey("manifest")) {
                var manifest = BackupManifest.read(Path.of(options.get("manifest")));
                var mismatches = r.putArray("rowCountMismatches");
                var expected = manifest.rowCounts() == null ? Map.<String, Long>of() : manifest.rowCounts();
                var tables = new java.util.TreeSet<String>(expected.keySet());
                tables.addAll(counts.keySet());
                for (String t : tables)
                    if (!java.util.Objects.equals(expected.get(t), counts.get(t)))
                        mismatches.add(t + ": backup " + expected.get(t) + ", restored " + counts.get(t));
                r.put(
                        "schemaMatches",
                        java.util.Objects.equals(
                                manifest.schemaVersion(), r.get("schemaVersion").asText()));
                r.put("tablesCompared", tables.size());
            }
        }
        return r;
    }

    // ------------------------------------------------------------------ status

    private ObjectNode status() throws IOException {
        String action = options.getOrDefault("action", "show");
        Path file = options.containsKey("status-file") ? Path.of(options.get("status-file")) : config().statusFile();
        ObjectNode result = switch (action) {
            case "show" -> BackupStatusFile.read(file);
            case "schedule" ->
                BackupStatusFile.update(file, s -> {
                    ObjectNode schedule = s.putObject("schedule");
                    schedule.put("dailyAt", require("daily-at"));
                    schedule.put("taskName", options.getOrDefault("task-name", "DexLanka ERP daily backup"));
                    schedule.put("registeredAt", BackupStatusFile.now());
                });
            case "record-drill" -> {
                Path report = Path.of(require("report"));
                var drill = (ObjectNode) JSON.readTree(Files.readAllBytes(report));
                ObjectNode d = JSON.createObjectNode();
                for (String f : new String[] {
                    "at", "result", "backupFile", "backupCreatedAt", "rpoSeconds", "rtoSeconds", "message", "database"
                }) if (drill.hasNonNull(f)) d.set(f, drill.get(f));
                d.put("report", report.toString());
                if (!Set.of("PASSED", "FAILED").contains(d.path("result").asText()))
                    throw new BackupException("The drill report has no PASSED/FAILED result: " + report);
                yield BackupStatusFile.update(file, s -> BackupStatusFile.recordDrill(s, d));
            }
            case "record-failure" -> {
                ObjectNode run = BackupStatusFile.run("FAILED", options.getOrDefault("label", "daily"));
                run.put("message", require("message"));
                yield BackupStatusFile.update(file, s -> BackupStatusFile.recordBackup(s, run));
            }
            default -> throw new UsageException("status --action is show, schedule, record-drill or record-failure");
        };
        ObjectNode r = JSON.createObjectNode();
        r.set("status", result);
        return r;
    }

    private ObjectNode checkBackups() {
        if (!flags.isEmpty()
                || !Set.of("status-file", "max-age-hours", "drill-max-age-days").containsAll(options.keySet()))
            throw new UsageException("check-backups accepts --status-file, --max-age-hours and --drill-max-age-days");
        Path file;
        try {
            file = Path.of(require("status-file"));
        } catch (InvalidPathException e) {
            throw new UsageException("--status-file must be a valid path");
        }
        int maxAge = positiveOption("max-age-hours", BackupHealth.DEFAULT_MAX_AGE_HOURS);
        int drillMaxAge = positiveOption("drill-max-age-days", BackupHealth.DEFAULT_DRILL_MAX_AGE_DAYS);
        return BackupCheck.check(file, Duration.ofHours(maxAge), Duration.ofDays(drillMaxAge));
    }

    private int positiveOption(String name, int fallback) {
        try {
            int value = Integer.parseInt(options.getOrDefault(name, Integer.toString(fallback)));
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {
            // Report a consistent usage error without echoing the option value.
        }
        throw new UsageException("--" + name + " must be a positive integer");
    }

    // ------------------------------------------------------------------ helpers

    private ServerConfig config() {
        String file = options.getOrDefault(
                "config", System.getenv().getOrDefault("DEXLANKA_CONFIG", ServerConfig.DEFAULT_FILE));
        var config = ServerConfig.load(Path.of(file));
        if (logFile == null)
            logFile = options.containsKey("log-file") ? Path.of(options.get("log-file")) : config.logFile();
        return config;
    }

    private String database(ServerConfig config) {
        String database = options.getOrDefault("database", config.database());
        if (!DATABASE.matcher(database).matches())
            throw new UsageException("A database name is lower-case letters, digits and underscores");
        return database;
    }

    private String require(String option) {
        String v = options.get(option);
        if (v == null || v.isBlank()) throw new UsageException("Option --" + option + " is required");
        return v;
    }

    private PrivateKey privateKey() {
        Path file = Path.of(require("private-key"));
        char[] passphrase = passphrase(false);
        try {
            return BackupKeys.readPrivate(file, passphrase);
        } finally {
            Arrays.fill(passphrase, '\0');
        }
    }

    /** The passphrase from {@code --passphrase-file} or the first line of standard input ({@code --passphrase-stdin}). */
    private char[] passphrase(boolean creating) {
        String value;
        try {
            if (options.containsKey("passphrase-file")) {
                value = Files.readString(Path.of(options.get("passphrase-file")), StandardCharsets.UTF_8);
                value = value.replaceAll("[\\r\\n]+$", "");
            } else if (flags.contains("passphrase-stdin")) {
                var reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                value = reader.readLine();
            } else if (System.console() != null) {
                char[] typed = System.console().readPassword("Backup key passphrase: ");
                if (creating) {
                    char[] again = System.console().readPassword("Repeat the passphrase: ");
                    if (!Arrays.equals(typed, again)) throw new BackupException("The passphrases do not match");
                }
                if (creating) BackupKeys.checkPassphrase(typed);
                return typed;
            } else {
                throw new UsageException("Give the passphrase with --passphrase-file or --passphrase-stdin");
            }
        } catch (IOException e) {
            throw new BackupException("The passphrase could not be read", e);
        }
        if (value == null || value.isEmpty()) throw new BackupException("The passphrase is empty");
        char[] chars = value.toCharArray();
        if (creating) BackupKeys.checkPassphrase(chars);
        return chars;
    }

    void say(String message) {
        String line = Instant.now().truncatedTo(ChronoUnit.SECONDS) + " " + message;
        log.println(line);
        if (logFile != null) {
            try {
                Files.createDirectories(logFile.toAbsolutePath().getParent());
                Files.writeString(
                        logFile,
                        line + System.lineSeparator(),
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // logging must never break a backup
            }
        }
    }

    static String appVersion() {
        String v = ServerTool.class.getPackage().getImplementationVersion();
        if (v != null) return v;
        try (var in = ServerTool.class.getResourceAsStream("/META-INF/maven/lk.dexlanka/erp-api/pom.properties")) {
            if (in != null) {
                var p = new java.util.Properties();
                p.load(in);
                if (p.getProperty("version") != null) return p.getProperty("version");
            }
        } catch (IOException ignored) {
            // fall through
        }
        return "development";
    }

    private static String failure(String message) {
        var m = new HashMap<String, Object>();
        m.put("ok", false);
        m.put("error", message);
        try {
            return JSON.writeValueAsString(m);
        } catch (IOException e) {
            return "{\"ok\":false}";
        }
    }

    private static int usage(PrintStream out, String message) {
        out.println(failure("Usage: " + message));
        return 2;
    }

    private static void quietLibraryLogging() {
        try {
            var root = org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            if (root instanceof ch.qos.logback.classic.Logger logback)
                logback.setLevel(ch.qos.logback.classic.Level.WARN);
        } catch (RuntimeException | LinkageError ignored) {
            // no logback on the class path: nothing to quiet
        }
    }

    static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }
}
