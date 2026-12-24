package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.dec;

import java.math.BigDecimal;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery.Line;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * V118 bank-transfer verification in the MB-27f daily reconciliation. Till tenders of a verifying method post to
 * {@value #CLEARING}; verification moves them to the bank, rejection and expiry to the loss account, and a refund of a
 * pending transfer credits the clearing account back. So at the end of any day the clearing account holds exactly the
 * transfers still pending then, less what was refunded to them ({@link #pending}); the day's decisions are documents of
 * the bank and clearing accounts in Bank and cash ({@link #DOCUMENTS}).
 */
final class PosTransferReconciliation {
    static final String CLEARING = "POS_TRANSFER_CLEARING";

    private PosTransferReconciliation() {}

    /**
     * Appended to the bank-and-cash documents (columns account, type, number, entry, signed amount, document): the
     * clearing account credited by each decision of the day, and the bank account debited by each verification.
     */
    static final String DOCUMENTS = """

            UNION ALL
            SELECT v.account,'POS_TRANSFER_' || v.status,v.number,v.entry_id,-v.amount,v.id
            FROM pos_bank_transfers v
            WHERE v.tenant_id=:t AND v.decided_on=:d AND v.status IN ('VERIFIED','REJECTED','EXPIRED')
            UNION ALL
            SELECT v.bank_account_code,'POS_TRANSFER_VERIFIED',v.number,v.entry_id,v.bank_amount,v.id
            FROM pos_bank_transfers v WHERE v.tenant_id=:t AND v.decided_on=:d AND v.status='VERIFIED'""";

    /**
     * The clearing account at the end of the day against the transfers pending then (taken on or before the day, not
     * decided by then, less the refunds of returns dated on or before it). Null when the workspace has never taken a
     * verified transfer and the account is empty.
     */
    static Line pending(NamedParameterJdbcTemplate named, MapSqlParameterSource p) {
        BigDecimal balance = dec(named.queryForObject("""
                SELECT COALESCE(SUM(l.debit-l.credit),0)
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND in_company(l.company_id) AND l.account='POS_TRANSFER_CLEARING' AND e.posting_date<=:d""", p, BigDecimal.class));
        boolean used = !named.queryForList(
                        "SELECT 1 FROM pos_bank_transfers WHERE tenant_id=:t AND business_date<=:d LIMIT 1", p)
                .isEmpty();
        if (!used && balance.signum() == 0) return null;
        var line = new Line(
                DailyReconciliationQuery.POS,
                "POS_TRANSFERS_PENDING",
                "Bank transfers awaiting verification at the end of the day",
                "BALANCE");
        line.scope = DailyReconciliationQuery.workspace();
        line.accounts.add(CLEARING);
        long pending = 0;
        for (var v : named.queryForList("""
                SELECT x.id,x.number,x.entry_id,x.business_date,x.open FROM (
                    SELECT v.id,v.number,v.entry_id,v.business_date,
                           v.amount-COALESCE((SELECT SUM(f.amount) FROM pos_refunds f
                                              JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                                              WHERE f.tenant_id=v.tenant_id AND f.sale_tender_id=v.tender_id
                                                AND r.business_date<=:d),0) AS open
                    FROM pos_bank_transfers v
                    WHERE v.tenant_id=:t AND v.business_date<=:d
                      AND NOT (v.status IN ('VERIFIED','REJECTED','EXPIRED') AND v.decided_on<=:d)) x
                WHERE x.open<>0 ORDER BY x.business_date,x.number""", p)) {
            line.source = line.source.add(dec(v.get("open")));
            line.reference("POS_BANK_TRANSFER", v.get("id"), v.get("number"), null, v.get("business_date"));
            pending++;
        }
        line.ledger = balance;
        line.detail = pending == 0
                ? "Every bank transfer taken at the till is verified, rejected, expired or refunded; the clearing"
                        + " account should be empty"
                : pending + " bank transfer" + (pending == 1 ? "" : "s")
                        + " taken at the till still await verification against the bank statement";
        line.link("/pos?tab=transfers", "Open bank transfers");
        return line;
    }
}
