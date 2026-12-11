package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * State transitions recorded at their exact boundaries (services with a fixed {@code Clock} on the shared database, one
 * tenant each) and clock-rollback protection with the monotonic latest trusted time.
 */
class LicenceLifecycleTest extends LicensingTestSupport {
    static final Duration SECOND = Duration.ofSeconds(1);

    private long changes(TestTenant t, String detailPrefix) {
        return count(
                "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_STATE_CHANGED' AND detail LIKE ?",
                t.id(),
                detailPrefix + "%");
    }

    @Test
    void validGraceExpiredAreRecordedAtTheirBoundaries() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var p = payload(t, 30, 5);
        install(admin, signed(p));
        Instant expires = Instant.parse(p.get("expiresAt").asText());
        Instant graceEnds = expires.plus(Duration.ofDays(14));

        at(expires.minus(SECOND)).tick(t.id());
        assertThat(row("SELECT last_state FROM licence_status WHERE tenant_id=?", t.id()))
                .containsEntry("last_state", "VALID");
        assertThat(at(expires.minus(SECOND)).status(t.id()).evaluation().expiringSoon())
                .isTrue();

        at(expires).tick(t.id());
        assertThat(changes(t, "Valid → Grace period")).isEqualTo(1);
        at(graceEnds.minus(SECOND)).tick(t.id());
        assertThat(row("SELECT last_state FROM licence_status WHERE tenant_id=?", t.id()))
                .containsEntry("last_state", "GRACE");
        at(graceEnds).tick(t.id());
        assertThat(changes(t, "Grace period → Expired (read-only); the workspace is read-only"))
                .isEqualTo(1);
        // Ticking again records nothing new.
        at(graceEnds.plus(Duration.ofHours(1))).tick(t.id());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_STATE_CHANGED'",
                        t.id()))
                .isEqualTo(3); // Evaluation → Valid at install, then the two above

        // The trusted time now lies beyond the grace period: the real-clock service agrees the workspace is read-only.
        assertThat(licences.readOnly(t.id())).isTrue();
        // A renewal ends read-only mode (validity is checked at the trusted time).
        var renewal = LicenceSigner.licence(
                "LIC-RENEWED", t.plant(), graceEnds.minus(Duration.ofDays(1)), graceEnds.plus(Duration.ofDays(365)), 5);
        upload(admin, signed(renewal)).andExpect(status().isOk());
        assertThat(state(t)).isEqualTo("VALID");
        assertThat(changes(t, "Expired (read-only) → Valid")).isEqualTo(1);
    }

    @Test
    void theEvaluationPeriodEndsAtItsBoundary() {
        var t = createTenant();
        licences.tick(t.id()); // records the initial state silently
        Instant started =
                LicenceService.instant(row("SELECT evaluation_started_at FROM licence_status WHERE tenant_id=?", t.id())
                        .get("evaluation_started_at"));
        Instant end = started.plus(Duration.ofDays(14));
        assertThat(at(end.minus(SECOND)).status(t.id()).state().name()).isEqualTo("EVALUATION");
        assertThat(at(end.minus(SECOND)).readOnly(t.id())).isFalse();
        assertThat(at(end).status(t.id()).state().name()).isEqualTo("MISSING");
        assertThat(at(end).readOnly(t.id())).isTrue();
        at(end).tick(t.id());
        assertThat(changes(t, "Evaluation → No licence (read-only)")).isEqualTo(1);
    }

    @Test
    void settingTheClockBackNeverExtendsTheLicenceAndWarnsAdministrators() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var viewer = createUser(t.id(), "VIEWER");
        var p = payload(t, 10, 5);
        install(admin, signed(p));
        Instant expires = Instant.parse(p.get("expiresAt").asText());

        // The clock was seen 40 days ahead (for example before someone set it back to today).
        at(expires.plus(Duration.ofDays(30))).tick(t.id());
        var status = licences.status(t.id()); // real clock: today
        assertThat(status.evaluation().effectiveNow()).isAfter(Instant.now().plus(Duration.ofDays(39)));
        assertThat(status.state().name()).isEqualTo("EXPIRED");
        assertThat(status.evaluation().clockBehind()).isTrue();

        // The trusted time never moves back, not even by a direct update.
        update("UPDATE licence_status SET latest_trusted_at=now() WHERE tenant_id=?", t.id());
        assertThat(licences.status(t.id()).evaluation().clockBehind()).isTrue();

        // Administrators are warned once; reading is never blocked.
        licences.tick(t.id());
        licences.tick(t.id());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_CLOCK_ROLLBACK'",
                        t.id()))
                .isEqualTo(1);
        assertThat(row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='LICENCE_CLOCK_ROLLBACK'", t.id())
                        .get("detail")
                        .toString())
                .contains("behind the latest trusted time");
        assertThat((Map<String, Object>) json(query(admin, "/api/state?days=7")).get("licence"))
                .containsEntry("clockWarning", true);
        assertThat((Map<String, Object>)
                        json(query(viewer, "/api/state?days=7")).get("licence"))
                .doesNotContainKey("clockWarning");
        assertThat((Map<String, Object>) json(query(admin, "/api/licence")).get("clock"))
                .containsEntry("behind", true);
        query(viewer, "/api/inventory/lots").andExpect(status().isOk());
    }
}
