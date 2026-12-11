package lk.dexlanka.erp.workforce;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key owned by the workforce module (V82, order 6200; ADMIN, HR and PLANNER; WORKFORCE plan module):
 * timesheets and leave requests awaiting approval (all, and those the viewer may decide: not their own, not requested
 * by them), and the crew gaps of this ISO week's roster, each with up to five rows.
 */
@Component
class WorkforceStateSections implements StateContributor {
    private final Store s;
    private final WorkforceQuery query;

    WorkforceStateSections(Store s, WorkforceQuery query) {
        this.s = s;
        this.query = query;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("workforce", 6200, this::workforce).visibleToRoles("ADMIN", "HR", "PLANNER"));
    }

    private Map<String, Object> workforce(StateRequest r) {
        String me = r.actor().id();
        var out = new LinkedHashMap<String, Object>();
        out.putAll(s.one("""
                SELECT COUNT(*) AS timesheets_awaiting,
                       COUNT(*) FILTER (WHERE e.user_id IS DISTINCT FROM ?) AS timesheets_awaiting_my_approval
                FROM timesheets t JOIN employees e ON e.tenant_id=t.tenant_id AND e.id=t.employee_id
                WHERE t.tenant_id=? AND t.status='SUBMITTED'""", me, r.tenant()));
        out.put("timesheets", s.list("""
                SELECT t.id,t.employee_id,e.name,t.week_start::text AS week_start,t.attended_minutes,t.overtime_minutes
                FROM timesheets t JOIN employees e ON e.tenant_id=t.tenant_id AND e.id=t.employee_id
                WHERE t.tenant_id=? AND t.status='SUBMITTED' AND e.user_id IS DISTINCT FROM ?
                ORDER BY t.week_start,t.submitted_at LIMIT 5""", r.tenant(), me));
        out.putAll(s.one("""
                SELECT COUNT(*) AS leave_awaiting,
                       COUNT(*) FILTER (WHERE l.requested_by<>? AND e.user_id IS DISTINCT FROM ?) AS leave_awaiting_my_approval
                FROM leave_requests l JOIN employees e ON e.tenant_id=l.tenant_id AND e.id=l.employee_id
                WHERE l.tenant_id=? AND l.status='PENDING'""", me, me, r.tenant()));
        out.put("leave", s.list("""
                SELECT l.id,l.number,l.employee_id,e.name,t.name AS type_name,l.start_date::text AS start_date,
                       l.end_date::text AS end_date,l.days
                FROM leave_requests l JOIN employees e ON e.tenant_id=l.tenant_id AND e.id=l.employee_id
                JOIN leave_types t ON t.tenant_id=l.tenant_id AND t.id=l.leave_type_id
                WHERE l.tenant_id=? AND l.status='PENDING' AND l.requested_by<>? AND e.user_id IS DISTINCT FROM ?
                ORDER BY l.start_date,l.requested_at LIMIT 5""", r.tenant(), me, me));
        var monday = WorkforceCalc.monday(Store.today());
        var gaps = query.gaps(r.tenant(), monday);
        out.put("week_start", monday.toString());
        out.put("roster_gaps", gaps.size());
        out.put("gaps", gaps.stream().limit(5).toList());
        return out;
    }
}
