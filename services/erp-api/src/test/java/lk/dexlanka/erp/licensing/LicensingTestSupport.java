package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.KeyPair;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Shared licensing fixtures. A throwaway vendor key pair is generated per test run and added to the application's key
 * ring under a {@code test-…} key id (vendor keys are otherwise only the embedded ones; no private key is ever stored).
 * Every test uses its own tenant, so licence states never leak between tests.
 */
abstract class LicensingTestSupport extends IntegrationTestBase {
    static final KeyPair VENDOR = LicenceSigner.keyPair();
    static final String KEY_ID = "test-" + Long.toHexString(System.nanoTime());

    @Autowired
    KeyRing keys;

    @Autowired
    LicenceService licences;

    @Autowired
    LicensingSettings settings;

    @Autowired
    PlatformTransactionManager transactions;

    @BeforeEach
    void trustTestVendorKey() {
        keys.trust(KEY_ID, VENDOR.getPublic());
    }

    /** A licence payload for the tenant's plant, valid from an hour ago for {@code days} days. */
    ObjectNode payload(TestTenant t, int days, int users) {
        Instant from = Instant.now().minus(Duration.ofHours(1));
        return LicenceSigner.licence(
                "LIC-" + id().substring(0, 8), t.plant(), from, from.plus(Duration.ofDays(days)), users);
    }

    String signed(ObjectNode payload) {
        return LicenceSigner.sign(payload, KEY_ID, VENDOR.getPrivate());
    }

    ResultActions upload(Actor actor, String content) throws Exception {
        return upload(actor, "licence.json", content);
    }

    ResultActions upload(Actor actor, String fileName, String content) throws Exception {
        return command(actor, "/api/licence", Map.of("fileName", fileName, "content", content));
    }

    /** Installs through the real command and returns the stored result. */
    Map<String, Object> install(Actor admin, String document) {
        return licences.install(admin, new LicenceCommands.Install("licence.json", document), id());
    }

    /**
     * Stores a signed document as the tenant's CURRENT licence without the install checks (to set up states that cannot
     * be installed, such as an already expired licence).
     */
    void installRaw(TestTenant t, String document, Instant validFrom, Instant expiresAt) {
        update(
                """
                INSERT INTO licences(id,tenant_id,licence_id,document,document_sha256,key_id,licensee,site_id,edition,
                  max_active_users,valid_from,expires_at,grace_days,source,status,installed_by_name)
                VALUES(?,?,?,?,?,?,'Test','%s','STANDARD',10,?,?,14,'UPLOAD','CURRENT','Test')""".formatted(t.plant()),
                id(),
                t.id(),
                "RAW-" + id().substring(0, 8),
                document,
                Canonical.sha256(document),
                KEY_ID,
                Timestamp.from(validFrom),
                Timestamp.from(expiresAt));
    }

    /** A licence that expired {@code daysAgo} days ago (14 days' grace), stored directly. */
    void expiredLicence(TestTenant t, int daysAgo) {
        Instant expires = Instant.now().minus(Duration.ofDays(daysAgo));
        Instant from = expires.minus(Duration.ofDays(365));
        installRaw(
                t,
                signed(LicenceSigner.licence("OLD-" + id().substring(0, 8), t.plant(), from, expires, 10)),
                from,
                expires);
    }

    /** Ends the tenant's evaluation period ({@code evaluation_started_at} may only move earlier). */
    void endEvaluation(TestTenant t) {
        update("UPDATE licence_status SET evaluation_started_at=now()-interval '20 days' WHERE tenant_id=?", t.id());
    }

    /**
     * A service over the same database whose clock is fixed at {@code instant}. MB-1c: not a Spring bean, so its
     * company-keyed reads open the company's context themselves, as the request filter's signed-in user would.
     */
    LicenceService at(Instant instant) {
        return scoped(settings, Clock.fixed(instant, ZoneOffset.UTC));
    }

    LicenceService with(LicensingSettings custom) {
        return scoped(custom, Clock.systemUTC());
    }

    private LicenceService scoped(LicensingSettings custom, Clock clock) {
        return new LicenceService(s, keys, custom, transactions, clock) {
            @Override
            Status status(String tenant) {
                return TenantContext.call(tenant, () -> super.status(tenant));
            }

            @Override
            public boolean readOnly(String tenant) {
                return TenantContext.call(tenant, () -> super.readOnly(tenant));
            }

            @Override
            public Map<String, Object> install(Actor a, LicenceCommands.Install c, String key) {
                return TenantContext.call(a.tenant(), () -> super.install(a, c, key));
            }
        };
    }

    /** The bean's status of {@code tenant}, in its context (MB-1c). */
    LicenceService.Status licenceStatus(String tenant) {
        return TenantContext.call(tenant, () -> licences.status(tenant));
    }

    boolean licenceReadOnly(String tenant) {
        return TenantContext.call(tenant, () -> licences.readOnly(tenant));
    }

    ResultActions postAs(Actor actor, String path) throws Exception {
        return mvc.perform(commandRequest(path, Map.of()).with(as(actor)));
    }

    String state(TestTenant t) {
        return licenceStatus(t.id()).state().name();
    }
}
