package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/**
 * MB-27a (V98): every posted financial and stock table, and every other table whose rows are protected by
 * {@code reject_history_mutation()}, refuses TRUNCATE with the V85 statement trigger, so the ledgers, posted documents,
 * period locks, POS history and the append-only logs cannot be emptied around their row-level guards. MB-1b: the API's
 * runtime role holds no TRUNCATE privilege at all, so the guards are what stops the schema owner.
 */
public class PostedHistoryTruncationTest extends IntegrationTestBase {
    /** V85 (audit and sign-in events) and V98, in the order of the V98 migration (85 tables from V98). */
    public static final List<String> GUARDED = List.of(
            "audit_events",
            "security_events",
            // general ledger
            "journal_entries",
            "journal_lines",
            "manual_journals",
            "manual_journal_lines",
            // period close and year end
            "financial_periods",
            "period_closings",
            "period_close_signoffs",
            "period_close_overrides",
            "fiscal_years",
            "fiscal_year_closings",
            "fiscal_year_closing_lines",
            // tax
            "tax_lines",
            "wht_certificates",
            // stock
            "stock_ledger",
            "stock_balances",
            "stock_adjustments",
            "stock_adjustment_lines",
            "stock_transfers",
            "stock_transfer_lines",
            "stock_counts",
            "stock_count_lines",
            "maintenance_part_movements",
            "rework_materials",
            // receivables
            "customer_returns",
            "customer_invoices",
            "customer_invoice_lines",
            "customer_credit_notes",
            "customer_credit_note_lines",
            "customer_receipts",
            "customer_receipt_allocations",
            "customer_refunds",
            "customer_write_offs",
            // payables
            "supplier_returns",
            "supplier_invoices",
            "supplier_invoice_lines",
            "supplier_invoice_expense_lines",
            "supplier_debit_notes",
            "supplier_payments",
            "supplier_payment_lines",
            "payable_allocations",
            "payment_runs",
            "supplier_refunds",
            "supplier_write_offs",
            // bank reconciliation
            "bank_statement_lines",
            "bank_matches",
            "bank_match_ledger_lines",
            "bank_reconciliations",
            "bank_reconciliation_items",
            // point of sale
            "pos_sessions",
            "pos_session_counts",
            "pos_cash_movements",
            "pos_sales",
            "pos_sale_lines",
            "pos_sale_line_lots",
            "pos_sale_tenders",
            "pos_returns",
            "pos_return_lines",
            "pos_return_lots",
            // V112 serial numbers and warranty
            "serial_registrations",
            "serial_units",
            "serial_unit_events",
            "serial_sales",
            "warranty_registrations",
            "serial_transfer_units",
            "pos_refunds",
            "pos_void_events",
            "pos_overrides",
            // history tables whose row trigger predates V98 (platform audit log, telemetry, schedule runs, reports...)
            "platform_audit_events",
            "telemetry_observations",
            "machine_status_changes",
            "machine_meter_readings",
            "schedule_run_orders",
            "schedule_run_operations",
            "schedule_run_blocks",
            "inspection_readings",
            "inspection_measurements",
            "mo_operation_reports",
            "maintenance_labour",
            "labour_rates",
            "rework_lot_links",
            "tax_regime_applications",
            "tax_schedule_exports",
            "sales_credit_overrides",
            "dunning_runs",
            "dunning_letters",
            "dunning_letter_lines",
            "import_batches",
            "licence_revocations",
            "workspace_subscriptions",
            "industry_package_applications",
            "industry_package_objects",
            // V100 document snapshots
            "document_snapshots",
            "document_snapshot_lines");

    /** tgtype of a BEFORE (2) statement-level TRUNCATE (32) trigger. */
    static final int BEFORE_TRUNCATE_STATEMENT = 34;

    @Test
    void everyGuardedTableHasItsOwnEnabledStatementTrigger() {
        var triggers = rows("""
                SELECT c.relname::text AS table_name,t.tgname::text AS trigger_name,t.tgtype::int AS type,
                       t.tgenabled::text AS enabled,p.proname::text AS function_name
                FROM pg_trigger t
                JOIN pg_class c ON c.oid=t.tgrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_proc p ON p.oid=t.tgfoid
                WHERE n.nspname=current_schema() AND NOT t.tgisinternal AND (t.tgtype & 32) <> 0""");
        assertThat(triggers).extracting(r -> r.get("table_name")).containsAll(GUARDED);
        for (var t : triggers) {
            assertThat(t.get("type")).as("%s", t).isEqualTo(BEFORE_TRUNCATE_STATEMENT);
            assertThat(t.get("enabled")).as("%s", t).isEqualTo("O");
            assertThat(t.get("function_name")).as("%s", t).isEqualTo("reject_history_mutation");
        }
        for (String table : GUARDED.subList(2, GUARDED.size()))
            assertThat(triggers)
                    .as(table)
                    .anySatisfy(t -> assertThat(t)
                            .containsEntry("table_name", table)
                            .containsEntry("trigger_name", table + "_truncate_guard"));
    }

    @Test
    void everyTableWithAnImmutableHistoryRowTriggerAlsoHasATruncateGuard() {
        // Catalogue check over pg_trigger, not a list: a table added later with a reject_history_mutation() row trigger
        // fails here until it gets its BEFORE TRUNCATE statement trigger.
        var unguarded = rows("""
                SELECT DISTINCT c.relname::text AS table_name
                FROM pg_trigger t
                JOIN pg_class c ON c.oid=t.tgrelid
                JOIN pg_namespace n ON n.oid=c.relnamespace
                JOIN pg_proc p ON p.oid=t.tgfoid
                WHERE n.nspname=current_schema() AND NOT t.tgisinternal AND p.proname='reject_history_mutation'
                  AND (t.tgtype & 1) <> 0
                  AND NOT EXISTS (
                      SELECT 1 FROM pg_trigger g
                      JOIN pg_proc gp ON gp.oid=g.tgfoid
                      WHERE g.tgrelid=t.tgrelid AND NOT g.tgisinternal AND g.tgtype=%d AND g.tgenabled='O'
                        AND gp.proname='reject_history_mutation')
                ORDER BY 1""".formatted(BEFORE_TRUNCATE_STATEMENT));
        assertThat(unguarded)
                .as("tables with a reject_history_mutation() row trigger but no TRUNCATE guard")
                .isEmpty();
    }

    @Test
    void truncateIsRefusedOnEveryGuardedTableAndPostingsContinue() {
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        String item = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'RM','Resin','RAW_MATERIAL','kg',10,0)",
                item,
                tenant.id());
        String lot = openingStock(admin, item, tenant.rawWarehouse(), "10", "10");
        long ledger = count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", tenant.id());
        long journals = count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", tenant.id());
        assertThat(ledger).isPositive();
        assertThat(journals).isPositive();

        // CASCADE reaches every referencing table; each owner attempt runs in a transaction that is always rolled back.
        for (String table : GUARDED) {
            assertThatThrownBy(() -> s.db().execute("TRUNCATE TABLE " + table + " CASCADE"))
                    .as(table)
                    .isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> truncate("TRUNCATE TABLE " + table + " CASCADE"))
                    .as(table)
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("Posted history is immutable; use a compensating transaction");
        }
        // An unguarded parent cannot be emptied through its guarded children either.
        assertThatThrownBy(() -> truncate("TRUNCATE TABLE lots CASCADE"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("Posted history is immutable");

        assertThat(count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", tenant.id()))
                .isEqualTo(ledger);
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", tenant.id()))
                .isEqualTo(journals);
        assertThat(decimal("SELECT quantity FROM stock_balances WHERE tenant_id=? AND lot_id=?", tenant.id(), lot))
                .isEqualByComparingTo("10");
        s.ledger(admin, lot, bd("-2"), "TEST", "STOCK_ADJUSTMENT");
        assertThat(decimal("SELECT quantity FROM stock_balances WHERE tenant_id=? AND lot_id=?", tenant.id(), lot))
                .isEqualByComparingTo("8");
    }

    /** As the schema owner (the runtime role may not truncate), in a transaction that is always rolled back. */
    private void truncate(String sql) {
        asOwnerRolledBack(db -> db.execute(sql));
    }
}
