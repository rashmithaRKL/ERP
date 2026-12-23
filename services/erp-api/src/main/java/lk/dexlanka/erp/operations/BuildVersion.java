package lk.dexlanka.erp.operations;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

/**
 * MB-14a: the running build. The version and build time come from {@code META-INF/build-info.properties}, written by
 * the spring-boot-maven-plugin {@code build-info} goal at every Maven build (Spring Boot then provides {@link
 * BuildProperties}); the git commit is the build's {@code -Dgit.commit=…} (pom property, default {@code unknown}) or, at
 * run time, {@code app.operations.build-commit} ({@code APP_BUILD_COMMIT}). A commit that is not 7 to 40 hex
 * digits is reported as {@code unknown}. Without build information (an IDE run) the version is the jar manifest's or
 * {@code dev}.
 */
@Component
public class BuildVersion {
    static final String UNKNOWN = "unknown";
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");
    private static final int SHORT_COMMIT = 12;

    private final String version;
    private final String commit;
    private final Instant buildTime;

    @Autowired
    BuildVersion(ObjectProvider<BuildProperties> build, OperationsSettings settings) {
        this(build.getIfAvailable(), settings.buildCommit());
    }

    BuildVersion(BuildProperties build, String commitOverride) {
        String fromManifest = BuildVersion.class.getPackage().getImplementationVersion();
        this.version = build != null && build.getVersion() != null
                ? build.getVersion()
                : fromManifest != null ? fromManifest : "dev";
        this.buildTime = build == null ? null : build.getTime();
        String recorded = build == null ? null : build.get("git.commit");
        this.commit = commit(commitOverride != null && !commitOverride.isBlank() ? commitOverride : recorded);
    }

    static String commit(String value) {
        if (value == null) return UNKNOWN;
        String c = value.strip().toLowerCase(Locale.ROOT);
        if (!COMMIT.matcher(c).matches()) return UNKNOWN;
        return c.length() > SHORT_COMMIT ? c.substring(0, SHORT_COMMIT) : c;
    }

    /** The release version ({@code 0.1.0}), the only build detail signed-out clients see. */
    public String version() {
        return version;
    }

    /** The abbreviated git commit (12 hex digits) or {@code unknown}. */
    public String commit() {
        return commit;
    }

    /** When the build ran, or null without build information. */
    public Instant buildTime() {
        return buildTime;
    }

    /** {@code GET /api/version}: {@code {version, commit, buildTime}} (buildTime null without build information). */
    public Map<String, Object> describe() {
        var out = new LinkedHashMap<String, Object>();
        out.put("version", version);
        out.put("commit", commit);
        out.put("buildTime", buildTime == null ? null : buildTime.toString());
        return out;
    }
}
