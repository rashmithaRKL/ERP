package lk.dexlanka.erp.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

class AuditTruncationTest extends IntegrationTestBase {
    @Test
    void preservesAuditEventsAndSignInHistoryWhileAllowingNewRecords() {
        var tenant = createTenant();
        var actor = createUser(tenant.id(), "ADMIN");
        s.audit(actor, "TEST_AUDIT_EVENT", actor.id(), "Original audit entry");
        String securityId = id();
        update(
                "INSERT INTO security_events(id,tenant_id,user_id,kind,account,event) VALUES(?,?,?,'USER',?,'SIGN_IN_SUCCEEDED')",
                securityId,
                tenant.id(),
                actor.id(),
                actor.email());

        // MB-1b: the API's runtime role holds no TRUNCATE privilege at all; the V85 guard triggers stop the schema
        // owner (a migration or an operator with the owner's credentials).
        for (String table : new String[] {"audit_events", "security_events"}) {
            assertThatThrownBy(() -> s.db().execute("TRUNCATE TABLE " + table))
                    .isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> owner().execute("TRUNCATE TABLE " + table))
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("Posted history is immutable");
        }

        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='TEST_AUDIT_EVENT'",
                        tenant.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM security_events WHERE id=?", securityId))
                .isEqualTo(1);
        s.audit(actor, "TEST_AUDIT_EVENT", actor.id(), "Second audit entry");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='TEST_AUDIT_EVENT'",
                        tenant.id()))
                .isEqualTo(2);
    }
}
