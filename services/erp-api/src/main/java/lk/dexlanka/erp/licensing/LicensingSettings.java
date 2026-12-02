package lk.dexlanka.erp.licensing;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.licensing.*} settings. Defaults are the secure production values; the {@code demo} profile relaxes {@code
 * enforce} and {@code trust-dev-keys} (application-demo.yml). Environment variables override both through Spring's
 * relaxed binding, e.g. {@code APP_LICENSING_ENFORCE=true}.
 *
 * @param enforce read-only mode and user limits are applied ({@code false}: the licence is evaluated and shown, but no
 *     write is ever blocked and no user limit applies — the demo setting)
 * @param trustDevKeys accept licences and online responses signed with development keys ({@code dev-…} key ids, loaded
 *     from {@code devKeysDir}); never enable in production
 * @param devKeysDir folder written by the dev signing tool; a relative path is looked up from the working directory and
 *     its parents (the API runs from {@code services/erp-api} under Maven)
 * @param evaluationDays first-run evaluation: days after the company's first start on this installation during which a
 *     missing or invalid licence does not make the workspace read-only
 * @param clockTolerance how far the system clock may be behind the latest trusted time before it counts as a rollback
 * @param readOnlyAllow extra Ant path patterns of write routes that stay available in read-only mode
 */
@ConfigurationProperties("app.licensing")
record LicensingSettings(
        @DefaultValue("true") boolean enforce,
        @DefaultValue("false") boolean trustDevKeys,
        @DefaultValue("dev-licensing") String devKeysDir,
        @DefaultValue("14") int evaluationDays,
        @DefaultValue("10m") Duration clockTolerance,
        @DefaultValue Online online,
        @DefaultValue List<String> readOnlyAllow) {

    /**
     * Online validation. Only runs for a licence that carries an {@code onlineCheckUrl}; never on a request thread.
     *
     * @param enabled global switch (a licence without a URL is never checked online either way)
     * @param connectTimeout TCP/TLS connect timeout
     * @param requestTimeout whole-request timeout
     * @param interval time between successful checks (failures back off from 30 minutes up to this interval)
     */
    record Online(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("5s") Duration connectTimeout,
            @DefaultValue("10s") Duration requestTimeout,
            @DefaultValue("1d") Duration interval) {}

    LicensingSettings {
        if (evaluationDays < 0 || evaluationDays > 90)
            throw new IllegalArgumentException("app.licensing.evaluation-days must be between 0 and 90");
        readOnlyAllow = readOnlyAllow == null ? List.of() : List.copyOf(readOnlyAllow);
    }

    /** The secure defaults (tests construct variations of these). */
    static LicensingSettings defaults() {
        return new LicensingSettings(
                true,
                false,
                "dev-licensing",
                14,
                Duration.ofMinutes(10),
                new Online(true, Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofDays(1)),
                List.of());
    }

    LicensingSettings withEnforce(boolean value) {
        return new LicensingSettings(
                value, trustDevKeys, devKeysDir, evaluationDays, clockTolerance, online, readOnlyAllow);
    }
}
