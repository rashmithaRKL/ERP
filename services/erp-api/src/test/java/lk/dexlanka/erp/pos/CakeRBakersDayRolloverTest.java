package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The Choice Of Collection demo on the next days: the sample is seeded, the whole workspace is moved one day back (as if seeded
 * yesterday), and the rollover closes yesterday's shifts with no difference, opens today's, sells, bakes, moves the cake
 * orders forward and reconciles; a second run the same day changes nothing. Then once more for the day after, which
 * also collects the cakes whose pickup day has passed.
 */
class CakeRBakersDayRolloverTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed seed;

    @Autowired
    CakeRBakersDayRollover rollover;

    @Autowired
    WorkspaceLookup workspaces;

    @Autowired
    DailyReconciliationQuery reconciliation;

    private static final String COUNTS = """
            SELECT (SELECT count(*) FROM pos_sales WHERE tenant_id=?) AS sales,
                   (SELECT count(*) FROM pos_sessions WHERE tenant_id=?) AS sessions,
                   (SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=?) AS pickups,
                   (SELECT count(*) FROM journal_entries WHERE tenant_id=?) AS journals,
                   (SELECT count(*) FROM stock_adjustments WHERE tenant_id=?) AS adjustments,
                   (SELECT count(*) FROM idempotency_keys WHERE tenant_id=?) AS keys,
                   (SELECT count(*) FROM users WHERE tenant_id=?) AS users""";

    @Test
    void eachNewDayClosesYesterdaysShiftsOpensTodaysAndReconciles() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            seed.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            LocalDate today = Store.today();
            var owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
            var cashier = actor(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL);
            var finance = actor(tenant, DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
            String counter = str(row("SELECT id FROM pos_registers WHERE tenant_id=? AND code='CAKE'", tenant), "id");
            String front = str(row("SELECT id FROM pos_registers WHERE tenant_id=? AND code='FRONT'", tenant), "id");

            // The day the sample was seeded: its shifts are today's, so there is nothing to roll over.
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.SHIFT_OPEN_TODAY);
            assertThat(count(
                            "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-cakerbakers-day-%'",
                            tenant))
                    .isZero();

            // The next day: yesterday's two shifts are still open, and the owner's till is blocked.
            dayBack(tenant, 1);
            var stale = rows(
                    "SELECT id,number FROM pos_sessions WHERE tenant_id=? AND status='OPEN' AND business_date=? ORDER BY number",
                    tenant,
                    today.minusDays(1));
            assertThat(stale).hasSize(2);
            query(owner, "/api/pos/till?registerId=" + counter)
                    .andExpect(jsonPath("$.session_stale").value(true));

            // Yesterday's opening bread and short eats sold that day only, so the morning bake restocks them.
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.ROLLED);
            nextDay(tenant, today, today.minusDays(1), stale, owner, cashier, finance, counter, front, true);

            // A restart the same day changes nothing.
            var before = counts(tenant);
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.ALREADY_ROLLED);
            assertThat(counts(tenant)).isEqualTo(before);

            // Three days later (the demo was down): the rollover's own shifts are closed the same way, the cakes and
            // cupcakes have expired too so the morning bake restocks them, and the cakes whose pickup day has passed
            // are
            // finished and collected.
            dayBack(tenant, 3);
            var second = rows(
                    "SELECT id,number FROM pos_sessions WHERE tenant_id=? AND status='OPEN' AND business_date=? ORDER BY number",
                    tenant,
                    today.minusDays(3));
            assertThat(second).hasSize(2);
            var overdue = rows(
                    "SELECT id FROM pos_pickup_orders WHERE tenant_id=? AND kind='CAKE' AND status='OPEN' AND pickup_at<?",
                    tenant,
                    today.atStartOfDay());
            assertThat(overdue).hasSizeGreaterThanOrEqualTo(2);
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.ROLLED);
            nextDay(tenant, today, today.minusDays(3), second, owner, cashier, finance, counter, front, true);
            for (var order : overdue)
                assertThat(row("SELECT status,cake_stage FROM pos_pickup_orders WHERE id=?", order.get("id")))
                        .containsEntry("status", "COLLECTED")
                        .containsEntry("cake_stage", "READY");
            before = counts(tenant);
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.ALREADY_ROLLED);
            assertThat(counts(tenant)).isEqualTo(before);

            // Shifts already opened today (by a visitor or an earlier run) are left alone: without the day keys, a run
            // finds today's shifts and adds nothing.
            update(
                    "DELETE FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ?",
                    tenant,
                    "demo-cakerbakers-day-" + today + "-%");
            long sessions = count("SELECT count(*) FROM pos_sessions WHERE tenant_id=?", tenant);
            assertThat(rollover.rollover()).isEqualTo(CakeRBakersDayRollover.Outcome.SHIFT_OPEN_TODAY);
            assertThat(count("SELECT count(*) FROM pos_sessions WHERE tenant_id=?", tenant))
                    .isEqualTo(sessions);
        } finally {
            forget();
        }
    }

    /** What a rolled-over day must look like. */
    private void nextDay(
            String tenant,
            LocalDate today,
            LocalDate earlier,
            List<Map<String, Object>> stale,
            Actor owner,
            Actor cashier,
            Actor finance,
            String counter,
            String front,
            boolean baked)
            throws Exception {
        var closer = row("SELECT id,active,role FROM users WHERE lower(email)=?", CakeRBakersDayRollover.CLOSER_EMAIL);
        var reviewer =
                row("SELECT id,active,role FROM users WHERE lower(email)=?", CakeRBakersDayRollover.REVIEWER_EMAIL);
        assertThat(closer).containsEntry("active", false).containsEntry("role", "SALES");
        assertThat(reviewer).containsEntry("active", false).containsEntry("role", "SALES");

        // Yesterday's shifts: recovered with the expected count (no difference), reviewed by a second person, closed.
        for (var shift : stale)
            assertThat(row(
                            "SELECT status,variance,counted_by,reviewed_by,close_posting_date,recovery_reason FROM pos_sessions WHERE id=?",
                            shift.get("id")))
                    .containsEntry("status", "CLOSED")
                    .containsEntry("counted_by", closer.get("id"))
                    .containsEntry("reviewed_by", reviewer.get("id"))
                    .containsEntry("close_posting_date", java.sql.Date.valueOf(today))
                    .satisfies(r -> assertThat(Store.dec(r.get("variance"))).isZero())
                    .satisfies(r -> assertThat(r.get("recovery_reason")).isNotNull());
        assertThat(count(
                        "SELECT count(*) FROM pos_session_counts c JOIN pos_sessions x ON x.id=c.session_id WHERE c.tenant_id=? AND x.business_date<? AND c.counted<>c.expected",
                        tenant,
                        today))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM pos_sessions WHERE tenant_id=? AND business_date<? AND status<>'CLOSED'",
                        tenant,
                        today))
                .isZero();

        // Today's shifts on the same registers, with a float, and today's sales by cash and card.
        assertThat(rows(
                        "SELECT register_id,cashier_id,opening_float FROM pos_sessions WHERE tenant_id=? AND status='OPEN' AND business_date=? ORDER BY register_id",
                        tenant,
                        today))
                .extracting(r -> r.get("register_id") + " " + r.get("cashier_id"))
                .containsExactlyInAnyOrder(counter + " " + owner.id(), front + " " + cashier.id());
        assertThat(count(
                        "SELECT count(*) FROM pos_sales p JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id WHERE p.tenant_id=? AND x.business_date=? AND p.status='COMPLETED'",
                        tenant,
                        today))
                .isGreaterThanOrEqualTo(5);
        assertThat(rows(
                        "SELECT DISTINCT t.type FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id WHERE p.tenant_id=? AND x.business_date=?",
                        tenant,
                        today))
                .extracting(r -> r.get("type"))
                .contains("CASH", "CARD");

        // The morning bake went through the stock adjustment command, and nothing went below zero.
        assertThat(count(
                        "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND request_key=?",
                        tenant,
                        CakeRBakersDayRollover.K + today + "-bake-post"))
                .isEqualTo(baked ? 1 : 0);
        // An earlier day's bake was moved back with the workspace, but its note kept its date.
        if (baked)
            assertThat(count(
                            "SELECT count(*) FROM stock_adjustments WHERE tenant_id=? AND status='POSTED' AND notes LIKE ? AND (created_at AT TIME ZONE 'Asia/Colombo')::date=?",
                            tenant,
                            "Demo morning bake for " + today + "%",
                            today))
                    .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM stock_balances WHERE tenant_id=? AND quantity<0", tenant))
                .isZero();

        // Cake orders stay meaningful: one due tomorrow in production, one the day after.
        assertThat(count(
                        "SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=? AND kind='CAKE' AND status='OPEN' AND pickup_at::date=? AND cake_stage='IN_PRODUCTION'",
                        tenant,
                        today.plusDays(1)))
                .isGreaterThanOrEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=? AND kind='CAKE' AND status='OPEN' AND pickup_at::date=?",
                        tenant,
                        today.plusDays(2)))
                .isGreaterThanOrEqualTo(1);

        // The owner's till opens on today's own shift, with no earlier-day block.
        query(owner, "/api/pos/till?registerId=" + counter)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.session_is_mine").value(true))
                .andExpect(jsonPath("$.session_stale").value(false))
                .andExpect(jsonPath("$.register_recovery_pending").value(false))
                .andExpect(jsonPath("$.session.business_date").value(today.toString()));
        query(cashier, "/api/pos/till")
                .andExpect(jsonPath("$.own_session_register_id").value(front))
                .andExpect(jsonPath("$.session_stale").value(false));

        // Today and the day of the closed shifts reconcile.
        assertThat(flags(reconciliation.daily(finance, today.toString())))
                .as("flagged reconciliation lines today")
                .isEmpty();
        assertThat(flags(reconciliation.daily(finance, earlier.toString())))
                .as("flagged reconciliation lines on " + earlier)
                .isEmpty();
    }

    /**
     * Test-only time machine: moves every date and time of the workspace {@code days} back (periods, fiscal years and
     * licensing stay), and the dates in the rollover's day keys with them, as if everything had happened that much
     * earlier.
     */
    private void dayBack(String tenant, int days) {
        withTriggersOff(db -> {
            var columns = db.queryForList("""
                    SELECT c.table_name,c.column_name,c.data_type FROM information_schema.columns c
                    JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                    WHERE c.table_schema=current_schema() AND t.table_type='BASE TABLE' AND c.is_generated='NEVER'
                      AND c.data_type IN ('date','timestamp with time zone','timestamp without time zone')
                      AND c.table_name NOT IN ('financial_periods','fiscal_years','workspace_subscriptions')
                      AND c.table_name NOT LIKE 'fiscal\\_year\\_%' AND c.table_name NOT LIKE 'period\\_%'
                      AND c.table_name NOT LIKE 'licence%'
                      AND EXISTS (SELECT 1 FROM information_schema.columns k WHERE k.table_schema=c.table_schema
                                  AND k.table_name=c.table_name AND k.column_name='tenant_id')
                    ORDER BY 1,2""");
            var byTable = new LinkedHashMap<String, StringBuilder>();
            for (var c : columns) {
                String column = "\"" + c.get("column_name") + "\"";
                String shifted = column + "=" + column
                        + ("date".equals(c.get("data_type")) ? "-" + days : "-interval '" + days + " days'");
                byTable.merge(
                        c.get("table_name").toString(),
                        new StringBuilder(shifted),
                        (a, b) -> a.append(',').append(b));
            }
            for (var e : byTable.entrySet())
                db.update("UPDATE \"" + e.getKey() + "\" SET " + e.getValue() + " WHERE tenant_id=?", tenant);
            db.update("""
                    UPDATE idempotency_keys
                    SET request_key='demo-cakerbakers-day-'||to_char(substr(request_key,22,10)::date-?,'YYYY-MM-DD')||substr(request_key,32)
                    WHERE tenant_id=? AND request_key LIKE 'demo-cakerbakers-day-%'""", days, tenant);
        });
    }

    /** Removes the sample workspace and the operator's keys for it, so every test seeds it afresh. */
    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }

    private Map<String, Object> counts(String tenant) {
        return db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant, tenant, tenant);
    }

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> flags(Map<String, Object> report) {
        return ((List<Map<String, Object>>) report.get("sections"))
                .stream()
                        .flatMap(section -> ((List<Map<String, Object>>) section.get("lines")).stream())
                        .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                        .map(l -> l.get("code") + " " + l.get("scope") + ": " + l.get("source") + " vs "
                                + l.get("ledger") + " · " + l.get("detail"))
                        .toList();
    }
}
