package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.payables.PayablesRules.FINANCE;
import static lk.dexlanka.erp.payables.PayablesRules.rupees;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Supplier refunds received {@code SRF-…} (V48; FINANCE and ADMIN): money a supplier pays back against a credit we
 * hold, posted when recorded (money comes in; no approval) and reversible once.
 *
 * <p>Sources: a posted payment's open advance (Dr the settlement account / Cr SUPPLIER_ADVANCES), or the open rest of
 * a debit note while the supplier owes us, that is while the supplier's open debit notes exceed its open invoices (a
 * debit balance on ACCOUNTS_PAYABLE: Dr the settlement account / Cr ACCOUNTS_PAYABLE). A refund is never more than what
 * is open (the advance, the debit note's rest, and for a debit note the supplier's debit balance). It is posted on its
 * refund date (refused in a closed period) and consumes the credit through a REFUND row of {@code
 * payable_allocations}. A reversal posts the opposite entry on the reversal day and restores the credit with a negative
 * row.
 */
@Service
public class SupplierRefundService {
    private final Store s;
    private final PayablesRules rules;
    private final SupplierPaymentService payments;

    private final BackdatingControl backdating;

    SupplierRefundService(Store s, PayablesRules rules, SupplierPaymentService payments, BackdatingControl backdating) {
        this.s = s;
        this.rules = rules;
        this.payments = payments;
        this.backdating = backdating;
    }

    @Transactional
    public Map<String, Object> record(Actor a, SettlementCommands.Refund c, String key) {
        a.allow(FINANCE);
        LocalDate date = PayablesRules.date(c.refundDate(), "refund date");
        return s.once(a, key, "supplier-refund", c, () -> {
            String paymentId = PayablesRules.blankToNull(c.paymentId());
            String noteId = PayablesRules.blankToNull(c.debitNoteId());
            require(
                    (paymentId == null) != (noteId == null),
                    "Choose the advance or the debit note the supplier is refunding");
            require(!date.isAfter(Store.today()), "A refund received cannot be dated in the future");
            String account = payments.settlement(a, c.settlementAccount());
            BigDecimal amount = money(c.amount());
            String supplierId;
            String credit;
            String sourceNumber;
            String what;
            if (paymentId != null) {
                var p = lockedPayment(a, paymentId);
                require(
                        p.get("status").equals("POSTED"),
                        "Payment " + p.get("number") + " is " + str(p, "status").toLowerCase(Locale.ROOT)
                                + "; only a posted payment's advance can be refunded");
                require(
                        !date.isBefore(PayablesRules.toDate(p.get("payment_date"))),
                        "A refund cannot be dated before the payment " + p.get("number"));
                BigDecimal open = dec(p.get("open_amount"));
                require(
                        amount.compareTo(open) <= 0,
                        "Payment " + p.get("number") + " has only " + rupees(open.max(BigDecimal.ZERO))
                                + " of its advance open to refund");
                supplierId = str(p, "supplier_id");
                credit = "SUPPLIER_ADVANCES";
                sourceNumber = str(p, "number");
                what = "advance of " + sourceNumber;
            } else {
                var n = lockedNote(a, noteId);
                require(
                        !date.isBefore(PayablesRules.toDate(n.get("note_date"))),
                        "A refund cannot be dated before the debit note " + n.get("number"));
                BigDecimal open = dec(n.get("open_amount"));
                require(
                        amount.compareTo(open) <= 0,
                        "Debit note " + n.get("number") + " has only " + rupees(open.max(BigDecimal.ZERO))
                                + " open to refund");
                supplierId = str(n, "supplier_id");
                BigDecimal debitBalance = debitBalance(a, supplierId);
                require(
                        amount.compareTo(debitBalance) <= 0,
                        debitBalance.signum() <= 0
                                ? "The supplier owes us nothing: apply debit note " + n.get("number")
                                        + " to the supplier's open invoices instead"
                                : "The supplier owes us only " + rupees(debitBalance)
                                        + " after its open invoices; apply the rest of debit note " + n.get("number")
                                        + " to those invoices");
                credit = "ACCOUNTS_PAYABLE";
                sourceNumber = str(n, "number");
                what = "debit note " + sourceNumber;
            }
            var supplier = rules.supplier(a, supplierId);
            String id = Store.id();
            String number = rules.number(a, "supplier_refunds", "SRF");
            backdating.authorise(
                    a, BackdatingDocument.SUPPLIER_REFUND, paymentId != null ? paymentId : noteId, date, number);
            String entry = s.journal(
                    a,
                    number,
                    "Refund received from " + supplier.get("name") + " of " + what
                            + (PayablesRules.text(c.reference()).isEmpty()
                                    ? ""
                                    : " (" + c.reference().strip() + ")"),
                    date,
                    Store.SYSTEM,
                    null,
                    List.of(
                            new Store.JournalLine(account, amount, BigDecimal.ZERO, null),
                            new Store.JournalLine(credit, BigDecimal.ZERO, amount, null)));
            s.db().update(
                            """
                            INSERT INTO supplier_refunds(id,tenant_id,number,supplier_id,source_type,payment_id,debit_note_id,refund_date,
                                amount,method,settlement_account,reference,notes,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            supplierId,
                            paymentId != null ? "ADVANCE" : "DEBIT_NOTE",
                            paymentId,
                            noteId,
                            date,
                            amount,
                            c.method(),
                            account,
                            PayablesRules.text(c.reference()),
                            PayablesRules.text(c.notes()),
                            entry,
                            a.id());
            s.db().update("""
                            INSERT INTO payable_allocations(id,tenant_id,supplier_id,source_type,payment_id,debit_note_id,refund_id,
                                amount,allocation_date,entry_id,created_by)
                            VALUES(?,?,?,'REFUND',?,?,?,?,?,?,?)""", Store.id(), a.tenant(), supplierId, paymentId, noteId, id, amount, date, entry, a.id());
            s.audit(
                    a,
                    "SUPPLIER_REFUND_RECORDED",
                    number,
                    rupees(amount) + " received from " + supplier.get("name") + " on " + date + " by "
                            + PayablesRules.label(c.method()).toLowerCase(Locale.ROOT) + " into " + account
                            + " · refund of the " + what);
            return result(a, id);
        });
    }

    /** Reverses a posted refund (a bounced transfer, a mistake): the advance or debit note opens again. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-refund-reverse:" + id, c, () -> {
            var r = locked(a, id);
            require(r.get("status").equals("POSTED"), "Refund " + r.get("number") + " is already reversed");
            LocalDate today = Store.today();
            BigDecimal amount = dec(r.get("amount"));
            String credit = r.get("source_type").equals("ADVANCE") ? "SUPPLIER_ADVANCES" : "ACCOUNTS_PAYABLE";
            String entry = s.journal(
                    a,
                    str(r, "number"),
                    "Reversal of supplier refund " + r.get("number") + ": "
                            + c.reason().strip(),
                    today,
                    Store.SYSTEM,
                    null,
                    List.of(
                            new Store.JournalLine(credit, money(amount), BigDecimal.ZERO, null),
                            new Store.JournalLine(str(r, "settlement_account"), BigDecimal.ZERO, money(amount), null)));
            var allocation = s.one(
                    "SELECT * FROM payable_allocations WHERE tenant_id=? AND in_company(payable_allocations.company_id) AND refund_id=? AND amount>0",
                    a.tenant(),
                    id);
            s.db().update(
                            """
                            INSERT INTO payable_allocations(id,tenant_id,supplier_id,source_type,payment_id,debit_note_id,refund_id,
                                amount,allocation_date,entry_id,reverses_allocation_id,created_by)
                            VALUES(?,?,?,'REFUND',?,?,?,?,?,?,?,?)""",
                            Store.id(),
                            a.tenant(),
                            allocation.get("supplier_id"),
                            allocation.get("payment_id"),
                            allocation.get("debit_note_id"),
                            id,
                            dec(allocation.get("amount")).negate(),
                            today,
                            entry,
                            allocation.get("id"),
                            a.id());
            s.db().update("""
                            UPDATE supplier_refunds SET status='REVERSED',reversed_by=?,reversed_at=now(),reversal_date=?,reversal_reason=?,
                                reversal_entry_id=?
                            WHERE tenant_id=? AND id=?""", a.id(), today, c.reason().strip(), entry, a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_REFUND_REVERSED",
                    str(r, "number"),
                    rupees(amount) + " reversed · the "
                            + (credit.equals("SUPPLIER_ADVANCES") ? "advance" : "debit note") + " is open again · "
                            + c.reason().strip());
            return result(a, id);
        });
    }

    /**
     * The supplier's debit balance on ACCOUNTS_PAYABLE: its open debit notes less its open invoices (zero or less when
     * the supplier is owed money).
     */
    BigDecimal debitBalance(Actor a, String supplierId) {
        return dec(s.one("""
                        SELECT COALESCE((SELECT SUM(n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                                   WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0))
                                FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.supplier_id=?),0)
                             - COALESCE((SELECT SUM(""" + PayablesRules.OPEN_SQL + """
                                ) FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.supplier_id=?),0) AS balance""", a.tenant(), supplierId, a.tenant(), supplierId)
                .get("balance"));
    }

    private Map<String, Object> lockedPayment(Actor a, String id) {
        s.one(
                "SELECT id FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
        return s.one("""
                SELECT p.*,p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                    WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) AS open_amount
                FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", a.tenant(), id);
    }

    private Map<String, Object> lockedNote(Actor a, String id) {
        s.one(
                "SELECT id FROM supplier_debit_notes WHERE tenant_id=? AND in_company(supplier_debit_notes.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
        return s.one("""
                SELECT n.*,n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                    WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0) AS open_amount
                FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.id=?""", a.tenant(), id);
    }

    private Map<String, Object> locked(Actor a, String id) {
        s.one(
                "SELECT id FROM supplier_refunds WHERE tenant_id=? AND in_company(supplier_refunds.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
        return s.one(
                "SELECT * FROM supplier_refunds WHERE tenant_id=? AND in_company(supplier_refunds.company_id) AND id=?",
                a.tenant(),
                id);
    }

    private Map<String, Object> result(Actor a, String id) {
        var r = s.one("""
                SELECT r.id,r.number,r.status,r.amount,r.source_type,
                       CASE WHEN r.source_type='ADVANCE'
                            THEN p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0)
                            ELSE n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0)
                       END AS source_open
                FROM supplier_refunds r
                LEFT JOIN supplier_payments p ON p.tenant_id=r.tenant_id AND in_company(p.company_id) AND p.id=r.payment_id
                LEFT JOIN supplier_debit_notes n ON n.tenant_id=r.tenant_id AND in_company(n.company_id) AND n.id=r.debit_note_id
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=?""", a.tenant(), id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", r.get("number"));
        out.put("status", r.get("status"));
        out.put("amount", r.get("amount"));
        out.put("sourceType", r.get("source_type"));
        out.put("sourceOpen", r.get("source_open"));
        return out;
    }
}
