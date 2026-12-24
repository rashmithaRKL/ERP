package lk.dexlanka.erp.tax;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by statutory tax (V41, order 5100; ADMIN and FINANCE only). */
@Component
class ComplianceStateSections implements StateContributor {
    private static final Map<String, String> DATA = Map.of(
            "VAT_OUTPUT",
                    "SELECT 1 FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='OUTPUT' AND posting_date BETWEEN ? AND ? LIMIT 1",
            "VAT_INPUT",
                    "SELECT 1 FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='INPUT' AND posting_date BETWEEN ? AND ? LIMIT 1",
            "WHT",
                    "SELECT 1 FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='WITHHELD' AND posting_date BETWEEN ? AND ? LIMIT 1",
            "LEVY", """
                    SELECT 1 FROM tax_lines l JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND k.levy_code IS NOT NULL
                      AND l.posting_date BETWEEN ? AND ? LIMIT 1""");
    private static final Map<String, String> PATHS =
            Map.of("VAT_OUTPUT", "vat-output", "VAT_INPUT", "vat-input", "WHT", "wht", "LEVY", "levies");

    private final Store s;
    private final RegimeEngine engine;

    ComplianceStateSections(Store s, RegimeEngine engine) {
        this.s = s;
        this.engine = engine;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("tax_compliance", 5100, this::compliance).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Attention items: a newer version of the followed regime in force and not yet applied, WHT exemptions ending
     * within 30 days (up to five), and last month's statutory schedules that have data but no export covering the
     * month.
     */
    private Map<String, Object> compliance(StateRequest r) {
        var a = r.actor();
        LocalDate today = TaxService.today();
        var f = engine.following(a.tenant());
        var pending = engine.pendingVersion(a.tenant(), today);
        var out = new LinkedHashMap<String, Object>();
        out.put("regime", f.regime());
        out.put("applied_version", f.version());
        out.put("pending_version", pending == null ? null : RegimeEngine.versionRow(pending));
        var expiring = s.list("""
                SELECT p.id,p.name,w.exemption_reference,w.exemption_to::text AS exemption_to,
                       (w.exemption_to-?::date) AS days_left
                FROM partner_withholding w JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.partner_id
                WHERE w.tenant_id=? AND w.exemption_to BETWEEN ? AND ?
                ORDER BY w.exemption_to,p.name,p.id""", today, a.tenant(), today, today.plusDays(30));
        out.put("expiring_exemptions", expiring.size() > 5 ? expiring.subList(0, 5) : expiring);
        out.put("expiring_count", expiring.size());
        LocalDate start = today.withDayOfMonth(1).minusMonths(1);
        LocalDate end = today.withDayOfMonth(1).minusDays(1);
        out.put("schedule_period", Map.of("from", start.toString(), "to", end.toString()));
        var unexported = new ArrayList<Map<String, Object>>();
        for (String code : List.of("VAT_OUTPUT", "VAT_INPUT", "WHT", "LEVY")) {
            if (s.list(DATA.get(code), a.tenant(), start, end).isEmpty()) continue;
            boolean exported = !s.list(
                            "SELECT 1 FROM tax_schedule_exports WHERE tenant_id=? AND in_company(tax_schedule_exports.company_id) AND schedule=? AND period_from<=? AND period_to>=? LIMIT 1",
                            a.tenant(),
                            code,
                            start,
                            end)
                    .isEmpty();
            if (exported) continue;
            var row = new LinkedHashMap<String, Object>();
            row.put("schedule", code);
            row.put("path", PATHS.get(code));
            row.put("title", StatutoryQuery.title(code));
            unexported.add(row);
        }
        out.put("unexported_schedules", unexported);
        out.put("unexported_count", unexported.size());
        out.put("attention", (pending == null ? 0 : 1) + expiring.size() + unexported.size());
        return out;
    }
}
