package lk.dexlanka.erp.serials;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key {@code serials} (V112, order 11800; ADMIN, WAREHOUSE, QUALITY and SALES): attention counts. */
@Component
class SerialStateSections implements StateContributor {
    private final Store s;

    SerialStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("serials", 11800, this::serials)
                .visibleToRoles("ADMIN", "WAREHOUSE", "QUALITY", "SALES"));
    }

    private Map<String, Object> serials(StateRequest r) {
        return s.one("""
                SELECT (SELECT COUNT(*) FROM lots l
                        JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id AND i.serial_tracked
                        JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id AND b.quantity>0
                        WHERE l.tenant_id=? AND in_company(l.company_id)
                          AND NOT EXISTS (SELECT 1 FROM serial_registrations g WHERE g.tenant_id=l.tenant_id AND g.lot_id=l.id)
                          AND NOT EXISTS (SELECT 1 FROM serial_units u WHERE u.tenant_id=l.tenant_id AND u.lot_id=l.id)) AS lots_awaiting_serials,
                       (SELECT COUNT(*) FROM serial_units WHERE tenant_id=? AND status='RETURNED') AS returned_awaiting_inspection,
                       (SELECT COUNT(*) FROM serial_units WHERE tenant_id=? AND status='DEFECTIVE') AS defective""", r.tenant(), r.tenant(), r.tenant());
    }
}
