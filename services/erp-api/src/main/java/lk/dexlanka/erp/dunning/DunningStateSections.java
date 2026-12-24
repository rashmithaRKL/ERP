package lk.dexlanka.erp.dunning;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key owned by dunning (V47, order 5700; ADMIN and FINANCE only). */
@Component
class DunningStateSections implements StateContributor {
    private final Store s;

    DunningStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("dunning", 5700, this::dunning).visibleToRoles("ADMIN", "FINANCE"));
    }

    /**
     * Customers due for a new dunning level today (count, amount, up to five, highest level first), active credit holds
     * (count, those whose customer has no overdue invoice left, up to five), active blocks, open disputes and the last
     * issued run.
     */
    private Map<String, Object> dunning(StateRequest r) {
        var today = Store.today();
        var result = DunningRules.evaluate(s, r.tenant(), today);
        var out = new LinkedHashMap<String, Object>();
        out.put("as_of", today.toString());
        out.put("due_customers", result.proposals().size());
        out.put("due_amount", result.total());
        out.put(
                "due",
                result.proposals().stream()
                        .sorted((x, y) -> y.level().no() != x.level().no()
                                ? Integer.compare(y.level().no(), x.level().no())
                                : y.total().compareTo(x.total()))
                        .limit(5)
                        .map(p -> {
                            var row = new LinkedHashMap<String, Object>();
                            row.put("customer_id", p.customerId());
                            row.put("customer", p.customerName());
                            row.put("level_no", p.level().no());
                            row.put("level_name", p.level().name());
                            row.put("invoice_count", p.lines().size());
                            row.put("total", p.total());
                            return row;
                        })
                        .toList());
        out.putAll(s.one("""
                SELECT COUNT(*) AS active_holds,
                       COUNT(*) FILTER (WHERE NOT EXISTS (
                         SELECT 1 FROM customer_invoices i
                         WHERE i.tenant_id=h.tenant_id AND in_company(i.company_id) AND i.customer_id=h.customer_id
                           AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?)) AS holds_clearable
                FROM dunning_holds h WHERE h.tenant_id=? AND in_company(h.company_id) AND h.lifted_at IS NULL""", today, r.tenant()));
        out.put("holds", s.list("""
                SELECT h.id,h.customer_id,p.name AS customer,h.level_name,h.placed_at,
                       NOT EXISTS (SELECT 1 FROM customer_invoices i
                                   WHERE i.tenant_id=h.tenant_id AND in_company(i.company_id) AND i.customer_id=h.customer_id
                                     AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?) AS clearable
                FROM dunning_holds h JOIN partners p ON p.tenant_id=h.tenant_id AND p.id=h.customer_id
                WHERE h.tenant_id=? AND in_company(h.company_id) AND h.lifted_at IS NULL
                ORDER BY h.placed_at,h.id
                LIMIT 5""", today, r.tenant()));
        out.putAll(s.one("""
                SELECT (SELECT COUNT(*) FROM dunning_blocks WHERE tenant_id=? AND in_company(dunning_blocks.company_id) AND ended_at IS NULL AND until_date>=?) AS active_blocks,
                       (SELECT COUNT(*) FROM dunning_disputes WHERE tenant_id=? AND in_company(dunning_disputes.company_id) AND resolved_at IS NULL) AS open_disputes""", r.tenant(), today, r.tenant()));
        var last = s.list("""
                SELECT id,number,as_of::text AS as_of,letter_count,total_amount,created_at FROM dunning_runs
                WHERE tenant_id=? AND in_company(dunning_runs.company_id) ORDER BY created_at DESC,id DESC LIMIT 1""", r.tenant());
        out.put("last_run", last.isEmpty() ? null : last.getFirst());
        out.put("last_run_date", last.isEmpty() ? null : last.getFirst().get("as_of"));
        return out;
    }
}
