package lk.dexlanka.erp.banking;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key {@code banking} (V80, order 6000; ADMIN and FINANCE only, FINANCE plan module). */
@Component
class BankingStateSections implements StateContributor {
    /** The most accounts or reconciliations each attention list names; the counts are exact. */
    static final int LISTED = 5;

    /** Each active bank account with the date it is reconciled to and its unmatched statement lines. */
    private static final String ACCOUNTS = """
            WITH acc AS (
              SELECT b.id,b.bank_name,b.account_last4,g.code AS account_code,
                     COALESCE((SELECT MAX(x.end_date) FROM bank_reconciliations x
                       WHERE x.tenant_id=b.tenant_id AND x.bank_account_id=b.id AND x.status='FINALISED'),b.opening_date) AS since,
                     (SELECT COUNT(*) FROM bank_statement_lines l
                       WHERE l.tenant_id=b.tenant_id AND l.bank_account_id=b.id AND l.match_id IS NULL AND l.txn_date>b.opening_date) AS unmatched
              FROM bank_accounts b JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
              WHERE b.tenant_id=? AND b.active)
            """;

    private final Store s;

    BankingStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("banking", 6000, this::banking).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Attention: active bank accounts not reconciled for more than {@value BankingRules#STALE_DAYS} days (since the last
     * finalised end date, or the opening date), with up to five of them, the oldest first; unmatched statement lines
     * (count and per account); reconciliations awaiting approval and those the viewer may approve (not their submitter).
     * EP-1e: every count is computed over all rows; only the named lists stop at {@link #LISTED}.
     */
    private Map<String, Object> banking(StateRequest r) {
        var a = r.actor();
        LocalDate today = Store.today();
        LocalDate staleBefore = today.minusDays(BankingRules.STALE_DAYS);
        var totals = s.one(ACCOUNTS + """
                        SELECT COUNT(*) AS accounts,COUNT(*) FILTER (WHERE since<?) AS stale_count,
                               COALESCE(SUM(unmatched),0) AS unmatched_lines
                        FROM acc""", a.tenant(), staleBefore);
        String listed = "SELECT id,bank_name,account_last4,account_code,since::text AS since,unmatched FROM acc WHERE ";
        var stale = s.list(
                ACCOUNTS + listed + "since<? ORDER BY since,bank_name,id LIMIT " + LISTED, a.tenant(), staleBefore);
        var unmatched =
                s.list(ACCOUNTS + listed + "unmatched>0 ORDER BY since,bank_name,id LIMIT " + LISTED, a.tenant());
        for (var row : stale) withDays(row, today);
        for (var row : unmatched) withDays(row, today);
        var pending = s.one("""
                SELECT COUNT(*) AS awaiting,COUNT(*) FILTER (WHERE submitted_by IS DISTINCT FROM ?) AS mine
                FROM bank_reconciliations WHERE tenant_id=? AND status='PENDING_APPROVAL'""", a.id(), a.tenant());
        var mine = s.list("""
                SELECT r.id,r.number,r.end_date::text AS end_date,b.bank_name,b.account_last4
                FROM bank_reconciliations r JOIN bank_accounts b ON b.tenant_id=r.tenant_id AND b.id=r.bank_account_id
                WHERE r.tenant_id=? AND r.status='PENDING_APPROVAL' AND r.submitted_by IS DISTINCT FROM ?
                ORDER BY r.submitted_at,r.id""" + " LIMIT " + LISTED, a.tenant(), a.id());
        var out = new LinkedHashMap<String, Object>();
        out.put("accounts", count(totals, "accounts"));
        out.put("stale_days", BankingRules.STALE_DAYS);
        out.put("stale_count", count(totals, "stale_count"));
        out.put("stale", stale);
        out.put("unmatched_lines", count(totals, "unmatched_lines"));
        out.put("unmatched", unmatched);
        out.put("awaiting_approval", count(pending, "awaiting"));
        out.put("awaiting_my_approval", count(pending, "mine"));
        out.put("awaiting", mine);
        return out;
    }

    private static void withDays(Map<String, Object> row, LocalDate today) {
        row.put("days", ChronoUnit.DAYS.between(LocalDate.parse(row.get("since").toString()), today));
    }

    private static long count(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }
}
