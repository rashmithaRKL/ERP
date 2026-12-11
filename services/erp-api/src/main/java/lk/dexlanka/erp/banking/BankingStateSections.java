package lk.dexlanka.erp.banking;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
     */
    private Map<String, Object> banking(StateRequest r) {
        var a = r.actor();
        LocalDate today = Store.today();
        var accounts = s.list("""
                SELECT b.id,b.bank_name,b.account_last4,g.code AS account_code,
                       COALESCE((SELECT MAX(x.end_date) FROM bank_reconciliations x
                         WHERE x.tenant_id=b.tenant_id AND x.bank_account_id=b.id AND x.status='FINALISED'),b.opening_date)::text AS since,
                       (SELECT COUNT(*) FROM bank_statement_lines l
                         WHERE l.tenant_id=b.tenant_id AND l.bank_account_id=b.id AND l.match_id IS NULL AND l.txn_date>b.opening_date) AS unmatched
                FROM bank_accounts b JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                WHERE b.tenant_id=? AND b.active
                ORDER BY since,b.bank_name,b.id
                LIMIT 50""", a.tenant());
        var stale = new ArrayList<Map<String, Object>>();
        var unmatched = new ArrayList<Map<String, Object>>();
        long unmatchedLines = 0;
        for (var row : accounts) {
            long days = ChronoUnit.DAYS.between(LocalDate.parse(row.get("since").toString()), today);
            var item = new LinkedHashMap<String, Object>(row);
            item.put("days", days);
            if (days > BankingRules.STALE_DAYS) stale.add(item);
            long n = ((Number) row.get("unmatched")).longValue();
            unmatchedLines += n;
            if (n > 0) unmatched.add(item);
        }
        var pending = s.list("""
                SELECT r.id,r.number,r.end_date::text AS end_date,b.bank_name,b.account_last4,r.submitted_by
                FROM bank_reconciliations r JOIN bank_accounts b ON b.tenant_id=r.tenant_id AND b.id=r.bank_account_id
                WHERE r.tenant_id=? AND r.status='PENDING_APPROVAL'
                ORDER BY r.submitted_at,r.id LIMIT 20""", a.tenant());
        var mine = pending.stream()
                .filter(p -> !a.id().equals(p.get("submitted_by")))
                .map(p -> {
                    var m = new LinkedHashMap<>(p);
                    m.remove("submitted_by");
                    return (Map<String, Object>) m;
                })
                .toList();
        var out = new LinkedHashMap<String, Object>();
        out.put("accounts", accounts.size());
        out.put("stale_days", BankingRules.STALE_DAYS);
        out.put("stale_count", stale.size());
        out.put("stale", stale.subList(0, Math.min(5, stale.size())));
        out.put("unmatched_lines", unmatchedLines);
        out.put("unmatched", unmatched.subList(0, Math.min(5, unmatched.size())));
        out.put("awaiting_approval", pending.size());
        out.put("awaiting_my_approval", mine.size());
        out.put("awaiting", mine.subList(0, Math.min(5, mine.size())));
        return out;
    }
}
