package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * The reconciliation of one bank account as of an end date D (V80), computed from the ledger, the imported statement
 * lines and the matches. Runs inside the caller's transaction (reads and commands).
 *
 * <ul>
 *   <li>Book balance: every posted line of the ledger account dated on or before D.
 *   <li>Statement balance: the balance printed on the statement when known (declared on the reconciliation, the running
 *       balance of the last statement line on or before D, or the declared closing balance of an import ending on D);
 *       otherwise the opening reconciled balance plus the statement lines after the opening date up to D.
 *   <li>A match clears its lines as of D when all of them are dated on or before D ({@code cleared_on}). Ledger lines
 *       after the opening date up to D that are not cleared are outstanding deposits (debits) or unpresented payments
 *       (credits); such statement lines are unrecorded items.
 *   <li>Adjusted bank balance = statement balance + outstanding deposits − unpresented payments; adjusted book balance =
 *       book balance + unrecorded items; difference = adjusted bank − adjusted book (zero to finalise). With complete
 *       statement lines the difference is the opening reconciled balance less the book balance on the opening date,
 *       plus any gap between the printed statement balance and the imported lines; both are reported separately.
 * </ul>
 */
@Component
class ReconciliationFigures {
    private final Store s;

    ReconciliationFigures(Store s) {
        this.s = s;
    }

    record Figures(
            LocalDate endDate,
            BigDecimal bookBalance,
            BigDecimal statementBalance,
            String statementBalanceSource,
            BigDecimal statementLinesBalance,
            BigDecimal outstandingDeposits,
            BigDecimal unpresentedPayments,
            BigDecimal unrecordedItems,
            BigDecimal adjustedBank,
            BigDecimal adjustedBook,
            BigDecimal difference,
            BigDecimal openingDifference,
            BigDecimal statementGap,
            List<Map<String, Object>> outstanding,
            List<Map<String, Object>> unrecorded) {
        Map<String, Object> toMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("endDate", endDate.toString());
            out.put("bookBalance", bookBalance);
            out.put("statementBalance", statementBalance);
            out.put("statementBalanceSource", statementBalanceSource);
            out.put("statementLinesBalance", statementLinesBalance);
            out.put("outstandingDeposits", outstandingDeposits);
            out.put("unpresentedPayments", unpresentedPayments);
            out.put("unrecordedItems", unrecordedItems);
            out.put("adjustedBank", adjustedBank);
            out.put("adjustedBook", adjustedBook);
            out.put("difference", difference);
            out.put("openingDifference", openingDifference);
            out.put("statementGap", statementGap);
            return out;
        }
    }

    /** Most outstanding or unrecorded items listed (the totals always cover all of them). */
    static final int ITEM_CAP = 500;

    Figures compute(String tenant, Map<String, Object> account, LocalDate end, BigDecimal declared) {
        return compute(tenant, account, end, declared, ITEM_CAP);
    }

    /** {@link #compute} listing at most {@code cap} outstanding and unrecorded items each. */
    Figures compute(String tenant, Map<String, Object> account, LocalDate end, BigDecimal declared, int cap) {
        String accountId = account.get("id").toString();
        String code = account.get("account_code").toString();
        LocalDate opening = BankingRules.opening(account);
        BigDecimal openingBalance = money(dec(account.get("opening_balance")));
        BigDecimal book = sum("""
                SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.account=? AND e.posting_date<=?""", tenant, code, end);
        BigDecimal bookAtOpening = sum("""
                SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.account=? AND e.posting_date<=?""", tenant, code, opening);
        BigDecimal lines = openingBalance.add(sum(
                "SELECT COALESCE(SUM(amount),0) FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND txn_date>? AND txn_date<=?",
                tenant,
                accountId,
                opening,
                end));
        BigDecimal printed = declared;
        String source = declared == null ? null : "DECLARED";
        if (printed == null) {
            var last = s.list("""
                    SELECT l.running_balance FROM bank_statement_lines l
                    JOIN bank_statement_imports i ON i.tenant_id=l.tenant_id AND i.id=l.import_id
                    WHERE l.tenant_id=? AND l.bank_account_id=? AND l.txn_date>? AND l.txn_date<=?
                    ORDER BY l.txn_date DESC,i.created_at DESC,l.line_no DESC LIMIT 1""", tenant, accountId, opening, end);
            if (!last.isEmpty() && last.getFirst().get("running_balance") != null) {
                printed = money(dec(last.getFirst().get("running_balance")));
                source = "RUNNING_BALANCE";
            }
        }
        if (printed == null) {
            var closing = s.list("""
                    SELECT closing_balance FROM bank_statement_imports
                    WHERE tenant_id=? AND bank_account_id=? AND status='IMPORTED' AND period_to=? AND closing_balance IS NOT NULL
                    ORDER BY created_at DESC LIMIT 1""", tenant, accountId, end);
            if (!closing.isEmpty()) {
                printed = money(dec(closing.getFirst().get("closing_balance")));
                source = "STATEMENT_CLOSING";
            }
        }
        BigDecimal statement = printed == null ? lines : printed;
        if (source == null) source = "STATEMENT_LINES";

        var outstanding = s.list(BankingRules.LEDGER + """
                WHERE l.tenant_id=? AND l.account=? AND e.posting_date>? AND e.posting_date<=?
                  AND NOT EXISTS (SELECT 1 FROM bank_match_ledger_lines ml
                                  JOIN bank_matches m ON m.tenant_id=ml.tenant_id AND m.id=ml.match_id
                                  WHERE ml.tenant_id=l.tenant_id AND ml.journal_line_id=l.id AND m.cleared_on<=?)
                ORDER BY e.posting_date,e.created_at,l.id""", tenant, code, opening, end, end);
        BigDecimal deposits = BigDecimal.ZERO;
        BigDecimal payments = BigDecimal.ZERO;
        for (var r : outstanding) {
            BigDecimal amt = dec(r.get("amount"));
            if (amt.signum() > 0) deposits = deposits.add(amt);
            else payments = payments.add(amt.negate());
        }
        var unrecorded = s.list("""
                SELECT l.id,l.txn_date::text AS txn_date,l.description,l.reference,l.amount,l.journal_id,
                       j.number AS journal_number,j.status AS journal_status
                FROM bank_statement_lines l
                JOIN bank_statement_imports i ON i.tenant_id=l.tenant_id AND i.id=l.import_id
                LEFT JOIN manual_journals j ON j.tenant_id=l.tenant_id AND in_company(j.company_id) AND j.id=l.journal_id
                WHERE l.tenant_id=? AND l.bank_account_id=? AND l.txn_date>? AND l.txn_date<=?
                  AND NOT EXISTS (SELECT 1 FROM bank_matches m
                                  WHERE m.tenant_id=l.tenant_id AND m.id=l.match_id AND m.cleared_on<=?)
                ORDER BY l.txn_date,i.created_at,l.line_no""", tenant, accountId, opening, end, end);
        BigDecimal unrecordedTotal = BigDecimal.ZERO;
        for (var r : unrecorded) unrecordedTotal = unrecordedTotal.add(dec(r.get("amount")));

        deposits = money(deposits);
        payments = money(payments);
        unrecordedTotal = money(unrecordedTotal);
        BigDecimal adjustedBank = money(statement.add(deposits).subtract(payments));
        BigDecimal adjustedBook = money(book.add(unrecordedTotal));
        return new Figures(
                end,
                money(book),
                money(statement),
                source,
                money(lines),
                deposits,
                payments,
                unrecordedTotal,
                adjustedBank,
                adjustedBook,
                money(adjustedBank.subtract(adjustedBook)),
                money(openingBalance.subtract(bookAtOpening)),
                printed == null ? BigDecimal.ZERO.setScale(2) : money(printed.subtract(lines)),
                cap(outstanding, cap),
                cap(unrecorded, cap));
    }

    private static List<Map<String, Object>> cap(List<Map<String, Object>> rows, int cap) {
        return rows.size() <= cap ? rows : new ArrayList<>(rows.subList(0, cap));
    }

    private BigDecimal sum(String sql, Object... args) {
        return dec(s.db().queryForObject(sql, BigDecimal.class, args));
    }
}
