package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Development-only licence tool (test source set: it is never part of the application jar). It generates a development
 * Ed25519 key pair into a git-ignored folder and signs licence files with it, so licensing can be exercised locally and
 * in the demo ({@code app.licensing.trust-dev-keys=true}). Development key ids always start with {@code dev-}, which a
 * production installation never trusts. A production signing service is out of scope.
 *
 * <pre>
 * npm run licence:dev -- keygen [--name local]
 * npm run licence:dev -- sign --site demo-plant [--users 10] [--days 365 | --expires 2027-11-01T00:00:00Z]
 *                             [--grace 14] [--licensee "Name"] [--tenant id] [--installation id]
 *                             [--valid-from ISO] [--online-url https://…] [--licence-id ID] [--key dev-local] [--out file]
 * npm run licence:dev -- inspect dev-licensing/LIC-….licence.json
 * </pre>
 *
 * Every command takes {@code --dir <folder>} (default {@code dev-licensing}, which {@code scripts/licence-dev.mjs} passes
 * as an absolute path at the repository root).
 */
public final class DevLicenceTool {
    private static final ObjectMapper JSON = LicenceSigner.JSON;

    private DevLicenceTool() {}

    public static void main(String[] commandLine) throws Exception {
        // scripts/licence-dev.mjs passes the arguments as a JSON array (no shell quoting of values with spaces).
        String fromScript = System.getenv("DEXLANKA_LICENCE_TOOL_ARGS");
        String[] args = commandLine.length == 0 && fromScript != null
                ? JSON.readValue(fromScript, String[].class)
                : commandLine;
        if (args.length == 0) {
            usage();
            return;
        }
        Map<String, String> options = options(args);
        Path dir = Path.of(options.getOrDefault("dir", "dev-licensing")).toAbsolutePath();
        switch (args[0]) {
            case "keygen" -> keygen(dir, options.getOrDefault("name", "local"));
            case "sign" -> sign(dir, options);
            case "inspect" -> inspect(dir, file(dir, options.getOrDefault("file", args.length > 1 ? args[1] : "")));
            default -> usage();
        }
    }

    private static void usage() {
        System.out.println("""
                DexLanka development licence tool (development keys only; never use for customers)
                  keygen  [--name local]                      create dev-<name> in the dev key folder
                  sign    --site <factory id> [options]       write a signed licence file
                  inspect <licence file>                      show and verify a licence file
                Options: --dir --key --users --days --expires --valid-from --grace --licensee --licence-id
                         --tenant --installation --online-url --edition --out""");
    }

    private static Map<String, String> options(String[] args) {
        var options = new LinkedHashMap<String, String>();
        for (int i = 1; i < args.length; i++) {
            if (!args[i].startsWith("--")) continue;
            String key = args[i].substring(2);
            String value = i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true";
            options.put(key, value);
        }
        return options;
    }

    static void keygen(Path dir, String name) throws IOException {
        String keyId = name.startsWith(KeyRing.DEV_PREFIX) ? name : KeyRing.DEV_PREFIX + name;
        if (!KeyRing.KEY_ID.matcher(keyId).matches())
            throw new IllegalArgumentException("Use letters, digits, dots, dashes or underscores for --name");
        Files.createDirectories(dir);
        Path privateFile = dir.resolve(keyId + ".private.pem");
        Path publicFile = dir.resolve(keyId + ".public.json");
        if (Files.exists(privateFile) || Files.exists(publicFile))
            throw new IllegalStateException(keyId + " already exists in " + dir + "; choose another --name");
        var pair = LicenceSigner.keyPair();
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        Files.writeString(privateFile, pem);
        ownerOnly(privateFile);
        var entry = JSON.createObjectNode();
        entry.put("keyId", keyId);
        entry.put("algorithm", "Ed25519");
        entry.put("publicKey", LicenceSigner.publicKey(pair.getPublic()));
        entry.put("purpose", "DEVELOPMENT ONLY: trusted only with app.licensing.trust-dev-keys=true");
        Files.writeString(publicFile, JSON.writeValueAsString(entry) + "\n");
        System.out.println("Created development key " + keyId + " in " + dir);
        System.out.println("The private key never leaves this git-ignored folder. Restart the demo API to trust it.");
    }

    private static void ownerOnly(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            var f = file.toFile();
            f.setReadable(false, false);
            f.setReadable(true, true);
            f.setWritable(false, false);
            f.setWritable(true, true);
        }
    }

    static void sign(Path dir, Map<String, String> o) throws IOException {
        String site = o.get("site");
        if (site == null) throw new IllegalArgumentException("--site <factory id> is required (demo: demo-plant)");
        String keyId = o.getOrDefault("key", "dev-local");
        if (!keyId.startsWith(KeyRing.DEV_PREFIX)) throw new IllegalArgumentException("This tool only uses dev- keys");
        Path privateFile = dir.resolve(keyId + ".private.pem");
        if (!Files.exists(privateFile))
            throw new IllegalStateException("No " + privateFile + "; run: npm run licence:dev -- keygen");
        String pem = Files.readString(privateFile)
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = o.containsKey("valid-from") ? time(o.get("valid-from")) : now.minus(Duration.ofMinutes(5));
        Instant expires = o.containsKey("expires")
                ? time(o.get("expires"))
                : from.plus(Duration.ofDays(Long.parseLong(o.getOrDefault("days", "365"))));
        String licenceId = o.getOrDefault(
                "licence-id",
                "DEV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT));
        var payload =
                LicenceSigner.licence(licenceId, site, from, expires, Integer.parseInt(o.getOrDefault("users", "25")));
        payload.put("issuedAt", now.isBefore(from) ? now.toString() : from.toString());
        payload.put("licensee", o.getOrDefault("licensee", "Development licensee"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) payload.get("site")).remove("name");
        payload.put("graceDays", Integer.parseInt(o.getOrDefault("grace", "14")));
        payload.put("edition", o.getOrDefault("edition", "DEVELOPMENT"));
        if (o.containsKey("tenant")) payload.put("tenantId", o.get("tenant"));
        if (o.containsKey("installation")) payload.put("installationId", o.get("installation"));
        if (o.containsKey("online-url")) payload.put("onlineCheckUrl", o.get("online-url"));
        Licence.parse(payload); // the same strict checks as the application
        String document = LicenceSigner.sign(payload, keyId, LicenceSigner.privateKey(pem));
        Path out = o.containsKey("out") ? file(dir, o.get("out")) : dir.resolve(licenceId + ".licence.json");
        Files.writeString(out, document + "\n");
        System.out.println("Wrote " + out.toAbsolutePath());
        System.out.println("Licence " + licenceId + " for site " + site + ", " + payload.get("maxActiveUsers")
                + " users, valid " + from + " to " + expires + " (+" + payload.get("graceDays") + " days' grace)");
        System.out.println("Install it under Administration > Licence (the API must trust development keys).");
    }

    static void inspect(Path dir, Path file) throws IOException {
        String document = Files.readString(file);
        var ring = new KeyRing(true);
        var found = KeyRing.locate(dir);
        if (found != null)
            try (var files = Files.list(found)) {
                for (Path f :
                        files.filter(p -> p.toString().endsWith(".public.json")).toList()) {
                    var entry = JSON.readTree(f.toFile());
                    ring.trustDevelopment(
                            entry.path("keyId").asText(),
                            KeyRing.publicKey(entry.path("publicKey").asText()));
                }
            }
        try {
            var licence = Licence.parse(
                    SignedDocument.verify(document, ring, Licence.TYPE).payload());
            System.out.println("Signature valid (development keys in " + dir + ")");
            System.out.println(licence);
        } catch (LicenceException e) {
            System.out.println(e.code() + ": " + e.getMessage());
            try {
                var payload = Canonical.parse(document).path("payload");
                if (payload.isObject()) System.out.println("Canonical payload: " + Canonical.string(payload));
            } catch (LicenceException ignored) {
                // not even well-formed JSON; the code above says why
            }
        }
    }

    /** A relative path is relative to the repository root (the parent of the key folder), not the Maven module. */
    static Path file(Path dir, String value) {
        Path path = Path.of(value);
        if (path.isAbsolute() || dir.getParent() == null) return path;
        return dir.getParent().resolve(path);
    }

    private static Instant time(String value) {
        return OffsetDateTime.parse(value).toInstant();
    }
}
