package lk.dexlanka.erp.edge;

import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * V126 shop-server mode ({@code app.edge.*}): the cloud workspace's address, the one-time pairing code an administrator
 * issued (read once, from the configuration tree {@code keys/api/app.edge.pairing-token} on an installed shop server),
 * the folder that keeps the device credential and the queue backups, and this build's version. The cloud is reached
 * over HTTPS only; plain HTTP is accepted for a loopback address (a test or a cloud on the same computer).
 */
public record EdgeSettings(URI cloud, String pairingCode, Path dataDir, String version) {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]");

    public EdgeSettings {
        if (cloud == null || cloud.getHost() == null)
            throw new IllegalArgumentException("app.edge.cloud-url is required in shop-server mode");
        String scheme = cloud.getScheme() == null ? "" : cloud.getScheme().toLowerCase(Locale.ROOT);
        boolean loopback = LOOPBACK.contains(cloud.getHost().toLowerCase(Locale.ROOT));
        if (!scheme.equals("https") && !(scheme.equals("http") && loopback))
            throw new IllegalArgumentException("app.edge.cloud-url must use https://");
        if (cloud.getUserInfo() != null || cloud.getQuery() != null || cloud.getFragment() != null)
            throw new IllegalArgumentException("app.edge.cloud-url is the cloud's address only (https://host[:port])");
        String text = cloud.toString();
        cloud = URI.create(text.endsWith("/") ? text.substring(0, text.length() - 1) : text);
        if (dataDir == null) throw new IllegalArgumentException("app.edge.data-dir is required in shop-server mode");
        pairingCode = pairingCode == null || pairingCode.isBlank() ? null : pairingCode.strip();
        version = version == null || version.isBlank() ? "dev" : version;
    }

    Path credentialFile() {
        return dataDir.resolve("credential");
    }

    Path backupDir() {
        return dataDir.resolve("queue-backups");
    }

    /** The cloud's origin as a browser would send it ({@code https://host[:port]}). */
    String origin() {
        return cloud.getScheme() + "://" + cloud.getRawAuthority();
    }
}
