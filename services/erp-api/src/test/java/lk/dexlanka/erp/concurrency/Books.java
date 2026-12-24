package lk.dexlanka.erp.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;

/**
 * MB-27g: what one workspace has posted, to compare a race against the same command run once. {@code entries} and
 * {@code lines} count journal entries and lines, {@code debits} sums every debit, {@code stockMoves} counts stock
 * ledger rows and {@code idempotencyKeys} the stored command results. MB-1c: read as the application reads, under the
 * workspace's row-level security context.
 */
public record Books(long entries, long lines, BigDecimal debits, long stockMoves, long idempotencyKeys) {
    public static Books of(Store s, String tenant) {
        var row = TenantContext.call(tenant, () -> s.one("""
                SELECT (SELECT count(*) FROM journal_entries WHERE tenant_id=?) AS entries,
                       (SELECT count(*) FROM journal_lines WHERE tenant_id=?) AS lines,
                       (SELECT COALESCE(SUM(debit),0) FROM journal_lines WHERE tenant_id=?) AS debits,
                       (SELECT count(*) FROM stock_ledger WHERE tenant_id=?) AS stock_moves,
                       (SELECT count(*) FROM idempotency_keys WHERE tenant_id=?) AS idempotency_keys""", tenant, tenant, tenant, tenant, tenant));
        return new Books(
                ((Number) row.get("entries")).longValue(),
                ((Number) row.get("lines")).longValue(),
                Store.dec(row.get("debits")).stripTrailingZeros(),
                ((Number) row.get("stock_moves")).longValue(),
                ((Number) row.get("idempotency_keys")).longValue());
    }

    /** What was posted between {@code before} and this. */
    public Books since(Books before) {
        return new Books(
                entries - before.entries,
                lines - before.lines,
                debits.subtract(before.debits).stripTrailingZeros(),
                stockMoves - before.stockMoves,
                idempotencyKeys - before.idempotencyKeys);
    }

    /** The postings only (journal and stock), ignoring how many command results were stored. */
    public Books postings() {
        return new Books(entries, lines, debits, stockMoves, 0);
    }

    /** Every journal entry of the workspace balances, and so does its trial balance. */
    public static void assertBalanced(Store s, String tenant) {
        TenantContext.run(tenant, () -> balanced(s, tenant));
    }

    private static void balanced(Store s, String tenant) {
        assertThat(s.db().queryForObject(
                                "SELECT count(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id=? GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x",
                                Long.class,
                                tenant))
                .as("unbalanced journal entries")
                .isZero();
        assertThat(s.db().queryForObject(
                                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?",
                                BigDecimal.class,
                                tenant))
                .as("trial balance difference")
                .isZero();
        assertThat(s.db().queryForObject(
                                "SELECT count(*) FROM stock_balances WHERE tenant_id=? AND quantity<0",
                                Long.class,
                                tenant))
                .as("negative stock balances")
                .isZero();
    }

    /** Values of {@code column} that occur more than once in {@code table} for the workspace. */
    public static long repeated(Store s, String table, String column, String tenant) {
        return TenantContext.call(
                tenant,
                () -> s.db().queryForObject(
                                "SELECT count(*) FROM (SELECT " + column + " FROM " + table + " WHERE tenant_id=? AND "
                                        + column + " IS NOT NULL GROUP BY " + column + " HAVING count(*)>1) x",
                                Long.class,
                                tenant));
    }

    /** Journal references of the workspace that more than one entry carries with the same description. */
    public static long repeatedEntries(Store s, String tenant) {
        return TenantContext.call(
                tenant,
                () -> s.db().queryForObject(
                                "SELECT count(*) FROM (SELECT reference,description FROM journal_entries WHERE tenant_id=? AND reference<>'OPENING' GROUP BY reference,description HAVING count(*)>1) x",
                                Long.class,
                                tenant));
    }
}
