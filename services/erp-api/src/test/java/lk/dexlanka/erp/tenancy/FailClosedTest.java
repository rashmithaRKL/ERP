package lk.dexlanka.erp.tenancy;

import static lk.dexlanka.erp.tenancy.RowLevelSecurityTest.NO_CONTEXT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.licensing.LicenceService;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ErpUser;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.OperatorUser;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceTheme;
import lk.dexlanka.erp.sales.CreditControl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * MB-1c: a missing workspace context fails closed, loudly. A read whose empty result would mean "allow" (a lockout
 * counter, a credit policy, an approval threshold, a seat count, the licence state) throws instead of answering from no
 * rows, and the context cannot be steered into another workspace through an {@code Actor} or an operator method.
 */
class FailClosedTest extends IntegrationTestBase {
    @Autowired
    ApprovalPolicyService approvals;

    @Autowired
    CreditControl credit;

    @Autowired
    LicenceService licences;

    @Autowired
    Entitlements entitlements;

    @Autowired
    WorkspaceTheme themes;

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void everyTenantOwnedTableAndViewRefusesAStatementWithoutAContext() {
        var relations = db().queryForList("""
                SELECT c.relname::text FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname='public' AND c.relkind IN ('r','p','v')
                  AND EXISTS (SELECT 1 FROM pg_attribute a
                              WHERE a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped)
                ORDER BY 1""", String.class);
        assertThat(relations).hasSizeGreaterThan(200).contains("users", "machine_downtime", "pos_pin_attempts");
        for (String relation : relations)
            assertThatThrownBy(() -> s.db().queryForObject("SELECT count(*) FROM " + relation, Long.class))
                    .as(relation)
                    .hasStackTraceContaining(NO_CONTEXT);
        for (String child : List.of("background_job_runs", "outbox_deliveries"))
            assertThatThrownBy(() -> s.db().queryForObject("SELECT count(*) FROM " + child, Long.class))
                    .as(child)
                    .hasStackTraceContaining(NO_CONTEXT);
    }

    @Test
    void securityChecksWithoutAContextThrowInsteadOfAllowing() {
        var a = createTenant();
        var admin = createUser(a.id(), "ADMIN");
        update(
                "INSERT INTO sales_credit_settings(tenant_id,policy,updated_by) VALUES(?,'BLOCK_CONFIRM',?)",
                a.id(),
                admin.id());

        assertThatThrownBy(() -> credit.policy(a.id())).hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> approvals.policy(a.id(), "PURCHASE_ORDER")).hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> approvals.evaluate(a.id(), "PURCHASE_ORDER", BigDecimal.TEN, "someone"))
                .hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> entitlements.seatsUsed(a.id())).hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> licences.readOnly(a.id())).hasStackTraceContaining(NO_CONTEXT);

        // In the workspace the same checks answer from its rows.
        assertThat(TenantContext.call(a.id(), () -> credit.policy(a.id()))).isEqualTo("BLOCK_CONFIRM");
        assertThat(TenantContext.call(a.id(), () -> entitlements.seatsUsed(a.id())))
                .isEqualTo(1);
    }

    @Test
    void aSignedInUserCannotActForAnotherWorkspace() {
        var a = createTenant();
        var b = createTenant();
        var userA = createUser(a.id(), "ADMIN");
        var userB = createUser(b.id(), "ADMIN");
        signIn(new ErpUser(userA, "unused"));
        assertThatThrownBy(() -> s.number(userB, "TST"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("another workspace");
        assertThat(s.number(userA, "TST")).startsWith("TST-");
    }

    @Test
    void operatorWorkspaceMethodsRefuseEveryoneButTheOperator() {
        var a = createTenant();
        var userA = createUser(a.id(), "ADMIN");
        var op = OperatorFixture.operator(db(), "unused");
        signIn(new ErpUser(userA, "unused"));
        assertThatThrownBy(() -> themes.reset(op, a.id(), id()))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("platform operator");

        signIn(new OperatorUser(op, "unused", 0));
        assertThat(themes.reset(op, a.id(), id())).isNotNull();
    }

    private static void signIn(Object principal) {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
