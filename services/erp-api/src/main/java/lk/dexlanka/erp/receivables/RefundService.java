package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.ADVANCES;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;
import static lk.dexlanka.erp.receivables.ReceivablesRules.blankToNull;
import static lk.dexlanka.erp.receivables.ReceivablesRules.rs;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer refunds {@code RFD-…} (V46; FINANCE and ADMIN): money paid back to a customer from the unapplied advance of
 * one of its receipts. V26 never lets credit notes and payments exceed an invoice, so an overpayment always sits in
 * CUSTOMER_ADVANCES as a receipt's advance and a customer has no other credit balance to refund.
 *
 * <p>A refund posts when recorded (Dr CUSTOMER_ADVANCES / Cr the settlement account, on the refund date, refused in a
 * closed period) and is never more than the receipt's advance still open. A reversal (a bounced or recalled transfer)
 * posts the opposite on its own date and restores the advance. A receipt with a refund that is not reversed cannot be
 * reversed itself.
 */
@Service
public class RefundService {
    private final Store s;

    private final BackdatingControl backdating;

    RefundService(Store s, BackdatingControl backdating) {
        this.s = s;
        this.backdating = backdating;
    }

    @Transactional
    public Map<String, Object> record(Actor a, SettlementCommands.Refund c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-refund", c, () -> {
            PosReceivables.requireAvailableAdvance(s, a, c.receiptId());
            var r = s.one(
                    "SELECT r.*,p.name AS customer FROM customer_receipts r JOIN partners p ON p.tenant_id=r.tenant_id AND p.id=r.customer_id WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=? FOR UPDATE OF r",
                    a.tenant(),
                    c.receiptId());
            String receipt = str(r, "number");
            require(
                    str(r, "status").equals("POSTED"),
                    "Receipt " + receipt + " is reversed; there is nothing to refund");
            LocalDate date = ReceivablesRules.date(c.refundDate(), "refund date");
            LocalDate receiptDate = LocalDate.parse(String.valueOf(r.get("receipt_date")));
            require(!date.isBefore(receiptDate), "A refund cannot be dated before its receipt (" + receiptDate + ")");
            ReceivablesRules.notFuture(date, "A refund");
            s.openPeriod(a, date);
            BigDecimal open = dec(r.get("unallocated_amount"));
            require(open.signum() > 0, "Receipt " + receipt + " has no advance left to refund");
            require(
                    c.amount().compareTo(open) <= 0,
                    "The refund (" + rs(c.amount()) + ") is more than the advance left on " + receipt + " (" + rs(open)
                            + ")");
            boolean pickupAdvance = PosReceivables.isPickupAdvance(s, a, c.receiptId());
            String account =
                    c.settlementAccount() == null || c.settlementAccount().isBlank()
                            ? (pickupAdvance ? "CASH" : str(r, "settlement_account"))
                            : c.settlementAccount().strip();
            require(
                    !pickupAdvance || !account.equals("POS_CASH"),
                    "Use a finance cash or bank account to refund an available pickup advance");
            var acc = ReceivablesRules.postable(s, a, account, "Settlement account");
            require(
                    str(acc, "type").equals("ASSET") && !account.equals(AR),
                    "Refund from a bank, cash or other asset account (not " + account + ")");
            String id = id();
            String number = ReceivablesRules.number(s, a, "RFD", "customer_refunds");
            var postings = ReceivablesRules.postings();
            add(postings, ADVANCES, c.amount());
            add(postings, account, c.amount().negate());
            backdating.authorise(a, BackdatingDocument.CUSTOMER_REFUND, c.receiptId(), date, number);
            String entry = ReceivablesRules.journal(
                    s,
                    a,
                    number,
                    "Refund " + number + " to " + r.get("customer") + " from the advance of " + receipt,
                    date,
                    postings);
            s.db().update(
                            """
                            INSERT INTO customer_refunds(id,tenant_id,number,customer_id,receipt_id,refund_date,amount,method,
                                settlement_account,reference,notes,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            r.get("customer_id"),
                            c.receiptId(),
                            date,
                            c.amount(),
                            c.method(),
                            account,
                            blankToNull(c.reference()),
                            c.notes() == null ? "" : c.notes().strip(),
                            entry,
                            a.id());
            s.db().update(
                            "UPDATE customer_receipts SET refunded_amount=refunded_amount+? WHERE tenant_id=? AND id=?",
                            c.amount(),
                            a.tenant(),
                            c.receiptId());
            BigDecimal left = open.subtract(c.amount());
            s.audit(
                    a,
                    "CUSTOMER_REFUND_POSTED",
                    number,
                    rs(c.amount()) + " to " + r.get("customer") + " by " + method(c.method()) + " from " + account
                            + " · advance of " + receipt + (left.signum() > 0 ? " · " + rs(left) + " left" : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "POSTED");
            out.put("receiptId", c.receiptId());
            out.put("advanceLeft", left);
            out.put("entryId", entry);
            return out;
        });
    }

    /** Reverses a refund on {@code date} (a bounced or recalled transfer): the advance is open again. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, ReceivablesCommands.Reverse c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-refund-reverse:" + id, c, () -> {
            var f = s.one(
                    "SELECT f.*,p.name AS customer FROM customer_refunds f JOIN partners p ON p.tenant_id=f.tenant_id AND p.id=f.customer_id WHERE f.tenant_id=? AND in_company(f.company_id) AND f.id=? FOR UPDATE OF f",
                    a.tenant(),
                    id);
            String number = str(f, "number");
            require(str(f, "status").equals("POSTED"), "Refund " + number + " is already reversed");
            var r = s.one(
                    "SELECT * FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    f.get("receipt_id"));
            LocalDate date = ReceivablesRules.date(c.date(), "reversal date");
            LocalDate refundDate = LocalDate.parse(String.valueOf(f.get("refund_date")));
            require(!date.isBefore(refundDate), "Date the reversal on or after the refund (" + refundDate + ")");
            ReceivablesRules.notFuture(date, "A reversal");
            s.openPeriod(a, date);
            BigDecimal amount = dec(f.get("amount"));
            String account = str(f, "settlement_account");
            var postings = ReceivablesRules.postings();
            add(postings, account, amount);
            add(postings, ADVANCES, amount.negate());
            String reason = c.reason().strip();
            backdating.authorise(a, BackdatingDocument.REFUND_REVERSAL, id, date, number);
            String entry =
                    ReceivablesRules.journal(s, a, number, "Refund " + number + " reversed: " + reason, date, postings);
            s.db().update(
                            "UPDATE customer_refunds SET status='REVERSED',reversed_on=?,reversal_reason=?,reversed_by=?,reversed_at=now(),reversal_entry_id=? WHERE tenant_id=? AND id=?",
                            date,
                            reason,
                            a.id(),
                            entry,
                            a.tenant(),
                            id);
            s.db().update(
                            "UPDATE customer_receipts SET refunded_amount=refunded_amount-? WHERE tenant_id=? AND id=?",
                            amount,
                            a.tenant(),
                            r.get("id"));
            s.audit(
                    a,
                    "CUSTOMER_REFUND_REVERSED",
                    number,
                    rs(amount) + " back in " + account + " on " + date + " · advance of " + r.get("number")
                            + " restored · " + reason);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "REVERSED");
            out.put("entryId", entry);
            return out;
        });
    }

    private static String method(String method) {
        return method.toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
