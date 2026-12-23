package lk.dexlanka.erp.pos;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key of the V118 bank-transfer verification (order 11500; ADMIN, SALES and FINANCE only). */
@Component
class PosTransferStateSections implements StateContributor {
    private final Store s;

    PosTransferStateSections(Store s) {
        this.s = s;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("pos_transfers", 11500, this::transfers).visibleToRoles("ADMIN", "SALES", "FINANCE"));
    }

    /**
     * Pending transfers, their amount, those past their expiry date, the oldest business date among them, and those the
     * viewer may decide (ADMIN and FINANCE, never their own tenders; 0 for SALES).
     */
    private Map<String, Object> transfers(StateRequest r) {
        var a = r.actor();
        boolean reviewer = a.role().equals("ADMIN") || a.role().equals(PosTransferService.REVIEWER);
        return s.one("""
                SELECT COUNT(*) AS pending,COALESCE(SUM(amount),0) AS pending_amount,
                       COUNT(*) FILTER (WHERE expires_on<?) AS overdue,
                       COUNT(*) FILTER (WHERE ? AND cashier_id<>?) AS awaiting_my_review,
                       MIN(business_date)::text AS oldest_business_date
                FROM pos_bank_transfers WHERE tenant_id=? AND status='PENDING'""", Store.today(), reviewer, a.id(), r.tenant());
    }
}
