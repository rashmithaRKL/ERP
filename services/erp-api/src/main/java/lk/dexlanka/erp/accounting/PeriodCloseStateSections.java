package lk.dexlanka.erp.accounting;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key of the period-close checklist (V28, order 3800; ADMIN and FINANCE only). */
@Component
class PeriodCloseStateSections implements StateContributor {
    private final Store s;
    private final PeriodCloseQuery query;

    PeriodCloseStateSections(Store s, PeriodCloseQuery query) {
        this.s = s;
        this.query = query;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("period_close", 3800, this::periodClose).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Last month's period (ending on the last day of the previous calendar month): whether it is closed, and when it is
     * not and has postings, how many checks block and warn and how many tasks are open (the checklist is only computed
     * then). {@code {period_end, period_start, closed, entries, blocking, warnings, tasks_open, required_open}}.
     */
    private Map<String, Object> periodClose(StateRequest r) {
        var a = r.actor();
        LocalDate end = Store.today().withDayOfMonth(1).minusDays(1);
        var period = query.period(a, end);
        var out = new LinkedHashMap<String, Object>();
        out.put("period_end", end.toString());
        out.put("period_start", period.start() == null ? null : period.start().toString());
        out.put("closed", period.closed());
        long entries = period.closed()
                ? 0
                : s.db().queryForObject(
                                "SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND posting_date<=? AND (?::date IS NULL OR posting_date>=?::date)",
                                Long.class,
                                a.tenant(),
                                end,
                                period.start(),
                                period.start());
        out.put("entries", entries);
        if (entries == 0) {
            out.put("blocking", 0);
            out.put("warnings", 0);
            out.put("tasks_open", 0);
            out.put("required_open", 0);
            return out;
        }
        var checklist = query.compute(a, end);
        out.put("blocking", checklist.count(PeriodCloseQuery.BLOCKING));
        out.put("warnings", checklist.count(PeriodCloseQuery.WARNING));
        out.put("tasks_open", checklist.tasks().size() - checklist.tasksDone());
        out.put("required_open", checklist.requiredOpen());
        return out;
    }
}
