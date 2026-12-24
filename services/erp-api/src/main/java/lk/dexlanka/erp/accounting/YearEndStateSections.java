package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key of the year-end close (V79, order 5900; ADMIN and FINANCE only). */
@Component
class YearEndStateSections implements StateContributor {
    private final Store s;

    YearEndStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("year_end", 5900, this::yearEnd).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * {@code overdue}: fiscal years that ended more than {@value YearEndQuery#OVERDUE_DAYS} days ago, have postings and
     * are not closed (oldest first, with {@code days} since their end); {@code awaiting_approval}: closing journals
     * awaiting approval; {@code awaiting_my_approval} and {@code awaiting}: those the viewer may approve (prepared by
     * someone else).
     */
    private Map<String, Object> yearEnd(StateRequest r) {
        var a = r.actor();
        int month = FiscalCalendar.startMonth(s, a.tenant());
        LocalDate today = Store.today();
        var overdue = new ArrayList<Map<String, Object>>();
        var first = s.db().queryForObject(
                        "SELECT MIN(posting_date)::text FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id)",
                        String.class,
                        a.tenant());
        if (first != null) {
            var closed = new HashSet<LocalDate>();
            for (var row : s.list(
                    "SELECT start_date FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND status='CLOSED'",
                    a.tenant()))
                closed.add(LocalDate.parse(row.get("start_date").toString()));
            var y = FiscalCalendar.containing(LocalDate.parse(first), month);
            for (int guard = 0;
                    guard < 50 && ChronoUnit.DAYS.between(y.end(), today) > YearEndQuery.OVERDUE_DAYS;
                    guard++, y = y.next()) {
                if (closed.contains(y.start())) continue;
                boolean postings = !s.list(
                                "SELECT 1 FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND posting_date BETWEEN ? AND ? LIMIT 1",
                                a.tenant(),
                                y.start(),
                                y.end())
                        .isEmpty();
                if (!postings) continue;
                var item = new LinkedHashMap<String, Object>(y.toMap());
                item.put("days", ChronoUnit.DAYS.between(y.end(), today));
                overdue.add(item);
            }
        }
        var pending = s.list("""
                SELECT EXTRACT(YEAR FROM f.start_date)::int AS key,f.label,c.number,c.prepared_by,c.prepared_at,
                       (SELECT name FROM users u WHERE u.id=c.prepared_by) AS prepared_by_name
                FROM fiscal_year_closings c JOIN fiscal_years f ON f.tenant_id=c.tenant_id AND in_company(f.company_id) AND f.id=c.fiscal_year_id
                WHERE c.tenant_id=? AND in_company(c.company_id) AND c.status='PENDING'
                ORDER BY c.prepared_at""", a.tenant());
        var mine = new ArrayList<Map<String, Object>>();
        for (var p : pending)
            if (!a.id().equals(str(p, "prepared_by"))) {
                var item = new LinkedHashMap<String, Object>(p);
                item.remove("prepared_by");
                mine.add(item);
            }
        var out = new LinkedHashMap<String, Object>();
        out.put("start_month", month);
        out.put("overdue", overdue);
        out.put("awaiting_approval", pending.size());
        out.put("awaiting_my_approval", mine.size());
        out.put("awaiting", mine);
        return out;
    }
}
