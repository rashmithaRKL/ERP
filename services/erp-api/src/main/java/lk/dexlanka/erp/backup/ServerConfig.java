package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The {@code dexlanka} section of the production configuration file ({@code %ProgramData%\DexLankaERP\config\dexlanka.json},
 * V35), as the server tool reads it. The same file is the API's configuration (its {@code spring}/{@code server}/
 * {@code app} sections); the scripts and the tool read only {@code dexlanka}. Secrets are never in this file, only the
 * paths of the access-restricted files that hold them.
 */
final class ServerConfig {
    static final String DEFAULT_FILE = "C:/ProgramData/DexLankaERP/config/dexlanka.json";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonNode root;
    private final Path file;

    private ServerConfig(Path file, JsonNode root) {
        this.file = file;
        this.root = root;
    }

    static ServerConfig load(Path file) {
        if (!Files.isRegularFile(file)) throw new BackupException("Configuration file not found: " + file);
        try {
            JsonNode node = JSON.readTree(Files.readAllBytes(file));
            if (node == null || !node.path("dexlanka").isObject())
                throw new BackupException("The configuration file has no \"dexlanka\" section: " + file);
            return new ServerConfig(file, node.get("dexlanka"));
        } catch (IOException e) {
            throw new BackupException("The configuration file is not valid JSON: " + file, e);
        }
    }

    Path file() {
        return file;
    }

    String text(String path, String fallback) {
        JsonNode n = node(path);
        return n.isMissingNode() || n.isNull() || n.asText().isBlank() ? fallback : n.asText();
    }

    String required(String path) {
        String v = text(path, null);
        if (v == null) throw new BackupException("Set dexlanka." + path + " in " + file);
        return v;
    }

    int integer(String path, int fallback) {
        JsonNode n = node(path);
        return n.canConvertToInt() || n.isTextual() && n.asText().matches("\\d+") ? n.asInt() : fallback;
    }

    Path path(String path) {
        return Path.of(required(path));
    }

    private JsonNode node(String path) {
        JsonNode n = root;
        for (String part : path.split("\\.")) n = n.path(part);
        return n;
    }

    // ------------------------------------------------------------------ PostgreSQL

    String host() {
        return text("postgres.host", "127.0.0.1");
    }

    int port() {
        return integer("postgres.port", 5432);
    }

    String database() {
        return text("postgres.database", "dexlanka");
    }

    String jdbcUrl(String database) {
        return "jdbc:postgresql://" + host() + ":" + port() + "/" + database;
    }

    /** A PostgreSQL program in the configured binaries folder ({@code dexlanka.postgres.bin}). */
    Path pgProgram(String name) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path p = path("postgres.bin").resolve(windows ? name + ".exe" : name);
        if (!Files.isRegularFile(p)) throw new BackupException(name + " not found in dexlanka.postgres.bin: " + p);
        return p;
    }

    /** A login role and the password from its restricted file. */
    record Login(String role, String password) {}

    Login owner() {
        return login("ownerRole", "dexlanka_owner", "ownerPasswordFile");
    }

    Login backupRole() {
        return login("backupRole", "dexlanka_backup", "backupPasswordFile");
    }

    private Login login(String roleKey, String defaultRole, String fileKey) {
        Path f = path("postgres." + fileKey);
        try {
            String pw = Files.readString(f, StandardCharsets.UTF_8).strip();
            if (pw.isEmpty()) throw new BackupException("The password file is empty: " + f);
            return new Login(text("postgres." + roleKey, defaultRole), pw);
        } catch (IOException e) {
            throw new BackupException("The password file could not be read: " + f, e);
        }
    }

    // ------------------------------------------------------------------ backups

    Path backupDir() {
        return path("backup.dir");
    }

    Path publicKeyFile() {
        return path("backup.publicKeyFile");
    }

    Path statusFile() {
        return path("backup.statusFile");
    }

    Path logFile() {
        String f = text("backup.logFile", null);
        return f == null ? null : Path.of(f);
    }

    int keepDaily() {
        return integer("backup.keepDaily", 14);
    }

    int keepWeekly() {
        return integer("backup.keepWeekly", 8);
    }
}
