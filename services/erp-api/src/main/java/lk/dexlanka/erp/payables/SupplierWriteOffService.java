package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.payables.PayablesRules.FINANCE;
import static lk.dexlanka.erp.payables.PayablesRules.rupees;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Supplier balance write-offs {@code SWO-…} (V48; FINANCE and ADMIN): an open invoice remainder we will not pay (a
 * supplier's rounding, a disputed amount) or a posted payment's unused advance we will not recover.
 *
 * <p>A write-off is submitted when it is created. It follows the {@code SUPPLIER_WRITE_OFF} approval policy (default:
 * above Rs. 5,000, approvers FINANCE and ADMIN): when the policy needs no second person for the amount it posts on
 * submit (audited as auto-approved by policy); otherwise an approver who neither created, last edited nor submitted it
 * posts it (ADMIN included; the database repeats the rule). SUBMITTED can be returned to DRAFT (edited and submitted
 * again); DRAFT and SUBMITTED can be cancelled; POSTED can be reversed.
 *
 * <p>Posting (on the write-off date, refused in a closed period): an invoice remainder Dr ACCOUNTS_PAYABLE / Cr
 * PAYABLES_WRITE_OFF_INCOME and settles the invoice through a WRITE_OFF row of {@code payable_allocations}; an advance
 * Dr SUPPLIER_ADVANCE_LOSS / Cr SUPPLIER_ADVANCES and consumes the advance through a WRITE_OFF row without an invoice.
 * The write-off never exceeds what is open (the database refuses an over-settlement too). Input tax and withholding tax
 * are not touched: a write-off is not a tax document (adjust input tax with a debit note). A reversal posts the
 * opposite entry on the reversal day and reopens the amount with a negative allocation row.
 */
@Service
public class SupplierWriteOffService {
    static final String DOCUMENT = ApprovalPolicyService.SUPPLIER_WRITE_OFF;
    static final String INCOME = "PAYABLES_WRITE_OFF_INCOME";
    static final String LOSS = "SUPPLIER_ADVANCE_LOSS";

    private final Store s;
    private final PayablesRules rules;
    private final ApprovalPolicyService policies;

    private final BackdatingControl backdating;

    SupplierWriteOffService(
            Store s, PayablesRules rules, ApprovalPolicyService policies, BackdatingControl backdating) {
        this.s = s;
        this.rules = rules;
        this.policies = policies;
        this.backdating = backdating;
    }

    /** Creates and submits a write-off (it posts at once when the policy needs no second person for its amount). */
    @Transactional
    public Map<String, Object> create(Actor a, SettlementCommands.WriteOff c, String key) {
        a.allow(FINANCE);
        LocalDate date = writeOffDate(c.writeOffDate());
        return s.once(a, key, "supplier-write-off", c, () -> {
            String id = insert(a, c.kind(), c.invoiceId(), c.paymentId(), money(c.amount()), date, c.reason(), null);
            // Create-and-submit has no persistent draft id if the transaction is refused.
            submitNow(a, id, null, null);
            return result(a, id);
        });
    }

    /** Edits a write-off that was returned to draft: amount, date and reason. */
    @Transactional
    public Map<String, Object> update(Actor a, String id, SettlementCommands.WriteOffEdit c, String key) {
        a.allow(FINANCE);
        LocalDate date = writeOffDate(c.writeOffDate());
        return s.once(a, key, "supplier-write-off-update:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("DRAFT"),
                    "Write-off " + w.get("number") + " is " + status(w) + "; only drafts can be edited");
            BigDecimal amount = money(c.amount());
            check(a, str(w, "kind"), str(w, "invoice_id"), str(w, "payment_id"), amount, date, id);
            s.db().update(
                            "UPDATE supplier_write_offs SET amount=?,write_off_date=?,reason=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            amount,
                            date,
                            c.reason().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_UPDATED",
                    str(w, "number"),
                    rupees(amount) + " dated " + date + " · " + c.reason().strip());
            return result(a, id);
        });
    }

    /** Submits a draft again (after a return); posts directly when the policy needs no second person. */
    @Transactional
    public Map<String, Object> submit(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-write-off-submit:" + id, Map.of(), () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("DRAFT"),
                    "Write-off " + w.get("number") + " is " + status(w) + "; only drafts can be submitted");
            submitNow(a, id, id, null);
            return result(a, id);
        });
    }

    /** Independent approval (an approver role of the policy who neither created, edited nor submitted it); posts it. */
    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        policies.requireApproverRole(a, DOCUMENT);
        return s.once(a, key, "supplier-write-off-approve:" + id, Map.of(), () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("SUBMITTED"),
                    w.get("status").equals("DRAFT")
                            ? "Submit the write-off for approval first"
                            : "Write-off " + w.get("number") + " is " + status(w)
                                    + "; only write-offs awaiting approval can be approved");
            policies.approverDecision(a.tenant(), DOCUMENT, str(w, "created_by"))
                    .requireApprover(a);
            require(
                    !a.id().equals(w.get("submitted_by")) && !a.id().equals(w.get("updated_by")),
                    "A different authorized person must approve this write-off: you edited or submitted it");
            post(a, w, a.id(), id, null);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_APPROVED",
                    str(w, "number"),
                    "Approved and posted on " + w.get("write_off_date") + " · " + rupees(dec(w.get("amount"))) + " of "
                            + target(w));
            return result(a, id);
        });
    }

    /** SUBMITTED → DRAFT with a reason (an approver sends it back, or its creator withdraws it). */
    @Transactional
    public Map<String, Object> returnToDraft(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-write-off-return:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("SUBMITTED"),
                    "Write-off " + w.get("number") + " is " + status(w)
                            + "; only write-offs awaiting approval can be returned");
            s.db().update("""
                            UPDATE supplier_write_offs SET status='DRAFT',returned_by=?,returned_at=now(),return_reason=?,
                                submitted_by=NULL,submitted_at=NULL,approval_required=NULL,approval_threshold=NULL
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_RETURNED",
                    str(w, "number"),
                    "Returned to draft · " + c.reason().strip());
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-write-off-cancel:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("DRAFT") || w.get("status").equals("SUBMITTED"),
                    "Write-off " + w.get("number") + " is " + status(w)
                            + "; only drafts and write-offs awaiting approval can be cancelled (reverse a posted one)");
            s.db().update("""
                            UPDATE supplier_write_offs SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancel_reason=?
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_CANCELLED",
                    str(w, "number"),
                    c.reason().strip());
            return result(a, id);
        });
    }

    /** Reverses a posted write-off: the invoice remainder or the advance is open again. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-write-off-reverse:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("POSTED"),
                    "Write-off " + w.get("number") + " is " + status(w) + "; only posted write-offs can be reversed");
            LocalDate today = Store.today();
            BigDecimal amount = dec(w.get("amount"));
            boolean invoice = w.get("kind").equals("INVOICE");
            String entry = s.journal(
                    a,
                    str(w, "number"),
                    "Reversal of supplier write-off " + w.get("number") + ": "
                            + c.reason().strip(),
                    today,
                    Store.SYSTEM,
                    null,
                    invoice
                            ? List.of(
                                    new Store.JournalLine(INCOME, money(amount), BigDecimal.ZERO, null),
                                    new Store.JournalLine("ACCOUNTS_PAYABLE", BigDecimal.ZERO, money(amount), null))
                            : List.of(
                                    new Store.JournalLine("SUPPLIER_ADVANCES", money(amount), BigDecimal.ZERO, null),
                                    new Store.JournalLine(LOSS, BigDecimal.ZERO, money(amount), null)));
            var allocation = s.one(
                    "SELECT * FROM payable_allocations WHERE tenant_id=? AND in_company(payable_allocations.company_id) AND write_off_id=? AND amount>0",
                    a.tenant(),
                    id);
            s.db().update(
                            """
                            INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,payment_id,write_off_id,
                                amount,allocation_date,entry_id,reverses_allocation_id,created_by)
                            VALUES(?,?,?,?,'WRITE_OFF',?,?,?,?,?,?,?)""",
                            Store.id(),
                            a.tenant(),
                            allocation.get("supplier_id"),
                            allocation.get("invoice_id"),
                            allocation.get("payment_id"),
                            id,
                            dec(allocation.get("amount")).negate(),
                            today,
                            entry,
                            allocation.get("id"),
                            a.id());
            s.db().update("""
                            UPDATE supplier_write_offs SET status='REVERSED',reversed_by=?,reversed_at=now(),reversal_date=?,
                                reversal_reason=?,reversal_entry_id=?
                            WHERE tenant_id=? AND id=?""", a.id(), today, c.reason().strip(), entry, a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_REVERSED",
                    str(w, "number"),
                    rupees(amount) + " of " + target(w) + " is open again · "
                            + c.reason().strip());
            return result(a, id);
        });
    }

    /**
     * Writes off the whole open remainder of each reviewed invoice: every one partly settled, at most {@code maxAmount}
     * open, not planned on a payment and without a write-off in progress (otherwise the whole command is refused, naming
     * the invoice). Each write-off is submitted under the policy.
     */
    @Transactional
    public Map<String, Object> bulk(Actor a, SettlementCommands.BulkWriteOff c, String key) {
        a.allow(FINANCE);
        LocalDate date = writeOffDate(c.writeOffDate());
        return s.once(a, key, "supplier-write-off-bulk", c, () -> {
            BigDecimal limit = money(c.maxAmount());
            String supplierId = PayablesRules.blankToNull(c.supplierId());
            var seen = new HashSet<String>();
            var created = new ArrayList<Map<String, Object>>();
            BigDecimal total = BigDecimal.ZERO;
            var grant = backdating.writeOffBatch(a, BackdatingDocument.SUPPLIER_WRITE_OFF_BATCH, date, "SWO-BULK");
            for (String invoiceId : c.invoiceIds()) {
                require(seen.add(invoiceId), "Each invoice can appear only once");
                var invoice = rules.invoice(a, invoiceId);
                require(
                        supplierId == null || supplierId.equals(invoice.get("supplier_id")),
                        "Invoice " + invoice.get("number") + " belongs to another supplier");
                BigDecimal open = dec(invoice.get("open_amount"));
                require(open.signum() > 0, "Invoice " + invoice.get("number") + " is already settled");
                require(
                        open.compareTo(dec(invoice.get("total_amount"))) < 0,
                        "Invoice " + invoice.get("number")
                                + " has not been paid at all; write off remainders of part-paid invoices only");
                require(
                        open.compareTo(limit) <= 0,
                        "Invoice " + invoice.get("number") + " has " + rupees(open) + " open, more than the "
                                + rupees(limit) + " limit");
                String id = insert(a, "INVOICE", invoiceId, null, open, date, c.reason(), limit);
                submitNow(a, id, null, grant);
                created.add(result(a, id));
                total = total.add(open);
            }
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFFS_BULK",
                    "SWO-BULK",
                    created.size() + (created.size() == 1 ? " remainder" : " remainders") + " of at most "
                            + rupees(limit) + " written off, " + rupees(total) + " in total · "
                            + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("count", created.size());
            out.put("total", total);
            out.put(
                    "posted",
                    created.stream()
                            .filter(r -> "POSTED".equals(r.get("status")))
                            .count());
            out.put(
                    "awaitingApproval",
                    created.stream()
                            .filter(r -> "SUBMITTED".equals(r.get("status")))
                            .count());
            out.put("writeOffs", created);
            return out;
        });
    }

    // ------------------------------------------------------------------ helpers

    /** Inserts a DRAFT write-off after checking its target and amount; returns its id. */
    private String insert(
            Actor a,
            String kind,
            String invoiceId,
            String paymentId,
            BigDecimal amount,
            LocalDate date,
            String reason,
            BigDecimal bulkLimit) {
        String invoice = "INVOICE".equals(kind) ? PayablesRules.blankToNull(invoiceId) : null;
        String payment = "ADVANCE".equals(kind) ? PayablesRules.blankToNull(paymentId) : null;
        require(
                "INVOICE".equals(kind)
                        ? invoice != null && PayablesRules.blankToNull(paymentId) == null
                        : payment != null && PayablesRules.blankToNull(invoiceId) == null,
                "INVOICE".equals(kind)
                        ? "Choose the invoice whose remainder to write off"
                        : "Choose the payment whose advance to write off");
        String supplierId = check(a, kind, invoice, payment, amount, date, null);
        String id = Store.id();
        s.db().update(
                        """
                        INSERT INTO supplier_write_offs(id,tenant_id,number,kind,supplier_id,invoice_id,payment_id,write_off_date,amount,
                            reason,account,bulk_limit,status,created_by,updated_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'DRAFT',?,?)""",
                        id,
                        a.tenant(),
                        rules.number(a, "supplier_write_offs", "SWO"),
                        kind,
                        supplierId,
                        invoice,
                        payment,
                        date,
                        amount,
                        reason.strip(),
                        "INVOICE".equals(kind) ? INCOME : LOSS,
                        bulkLimit,
                        a.id(),
                        a.id());
        return id;
    }

    /**
     * 409 unless {@code amount} can be written off now: an open invoice's remainder not planned on a payment, or a
     * posted payment's open advance, with no other write-off in progress, dated on or after the document. Returns the
     * supplier.
     */
    private String check(
            Actor a, String kind, String invoiceId, String paymentId, BigDecimal amount, LocalDate date, String self) {
        String supplierId;
        if ("INVOICE".equals(kind)) {
            var invoice = rules.invoice(a, invoiceId);
            require(
                    !date.isBefore(PayablesRules.toDate(invoice.get("invoice_date"))),
                    "A write-off cannot be dated before invoice " + invoice.get("number"));
            BigDecimal open = dec(invoice.get("open_amount"));
            require(open.signum() > 0, "Invoice " + invoice.get("number") + " is already settled");
            BigDecimal available = rules.available(a, invoiceId, null);
            require(
                    amount.compareTo(available) <= 0,
                    "Invoice " + invoice.get("number") + " has only " + rupees(available.max(BigDecimal.ZERO))
                            + " open that no payment plans to settle");
            supplierId = str(invoice, "supplier_id");
            pendingElsewhere(a, "invoice_id", invoiceId, self, "invoice " + invoice.get("number"));
        } else {
            s.one(
                    "SELECT id FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    paymentId);
            var p = s.one("""
                    SELECT p.*,p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                        WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) AS open_amount
                    FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", a.tenant(), paymentId);
            require(
                    p.get("status").equals("POSTED"),
                    "Payment " + p.get("number") + " is " + str(p, "status").toLowerCase(Locale.ROOT)
                            + "; only a posted payment's advance can be written off");
            require(
                    !date.isBefore(PayablesRules.toDate(p.get("payment_date"))),
                    "A write-off cannot be dated before payment " + p.get("number"));
            BigDecimal open = dec(p.get("open_amount"));
            require(
                    amount.compareTo(open) <= 0,
                    "Payment " + p.get("number") + " has only " + rupees(open.max(BigDecimal.ZERO))
                            + " of its advance open");
            supplierId = str(p, "supplier_id");
            pendingElsewhere(a, "payment_id", paymentId, self, "the advance of payment " + p.get("number"));
        }
        rules.supplier(a, supplierId);
        return supplierId;
    }

    private void pendingElsewhere(Actor a, String column, String targetId, String self, String what) {
        var pending = s.list(
                "SELECT number FROM supplier_write_offs WHERE tenant_id=? AND in_company(supplier_write_offs.company_id) AND "
                        + column + "=? AND status IN ('DRAFT','SUBMITTED') AND id IS DISTINCT FROM ? LIMIT 1",
                a.tenant(),
                targetId,
                self);
        require(
                pending.isEmpty(),
                "Write-off " + (pending.isEmpty() ? "" : pending.getFirst().get("number")) + " of " + what
                        + " is already in progress; finish or cancel it first");
    }

    /** DRAFT → SUBMITTED under the policy; posts at once when it needs no second person. */
    private void submitNow(Actor a, String id, String subject, BackdatingControl.WriteOffBatch batch) {
        var w = locked(a, id);
        BigDecimal amount = dec(w.get("amount"));
        check(a, str(w, "kind"), str(w, "invoice_id"), str(w, "payment_id"), amount, toDate(w), id);
        var decision = policies.evaluate(a.tenant(), DOCUMENT, amount, str(w, "created_by"));
        s.db().update("""
                        UPDATE supplier_write_offs SET status='SUBMITTED',submitted_by=?,submitted_at=now(),approval_required=?,
                            approval_threshold=?
                        WHERE tenant_id=? AND id=?""", a.id(), decision.approvalRequired(), decision.threshold(), a.tenant(), id);
        s.audit(
                a,
                "SUPPLIER_WRITE_OFF_SUBMITTED",
                str(w, "number"),
                rupees(amount) + " of " + target(w) + " dated " + w.get("write_off_date") + " · " + w.get("reason")
                        + (decision.approvalRequired() ? " · awaiting independent approval" : ""));
        if (!decision.approvalRequired()) {
            post(a, locked(a, id), null, subject, batch);
            s.audit(
                    a,
                    "SUPPLIER_WRITE_OFF_AUTO_APPROVED",
                    str(w, "number"),
                    ApprovalPolicyService.autoApproval(decision, amount));
        }
    }

    /** Posts the write-off on its date and records its allocation; {@code approver} null = by policy. */
    private void post(
            Actor a, Map<String, Object> w, String approver, String subject, BackdatingControl.WriteOffBatch batch) {
        String id = str(w, "id");
        BigDecimal amount = dec(w.get("amount"));
        LocalDate date = toDate(w);
        check(a, str(w, "kind"), str(w, "invoice_id"), str(w, "payment_id"), amount, date, id);
        boolean invoice = w.get("kind").equals("INVOICE");
        if (batch != null) batch.authoriseMember(str(w, "number"));
        else if (approver == null)
            backdating.authorise(a, BackdatingDocument.SUPPLIER_WRITE_OFF, subject, date, str(w, "number"));
        else
            backdating.approvedWithDocument(
                    a,
                    BackdatingDocument.SUPPLIER_WRITE_OFF,
                    subject,
                    date,
                    str(w, "number"),
                    w.get("submitted_by") == null ? str(w, "created_by") : str(w, "submitted_by"));
        String entry = s.journal(
                a,
                str(w, "number"),
                "Supplier write-off " + w.get("number") + ": " + target(w) + " · " + w.get("reason"),
                date,
                Store.SYSTEM,
                null,
                invoice
                        ? List.of(
                                new Store.JournalLine("ACCOUNTS_PAYABLE", money(amount), BigDecimal.ZERO, null),
                                new Store.JournalLine(INCOME, BigDecimal.ZERO, money(amount), null))
                        : List.of(
                                new Store.JournalLine(LOSS, money(amount), BigDecimal.ZERO, null),
                                new Store.JournalLine("SUPPLIER_ADVANCES", BigDecimal.ZERO, money(amount), null)));
        s.db().update(
                        """
                        INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,payment_id,write_off_id,
                            amount,allocation_date,entry_id,created_by)
                        VALUES(?,?,?,?,'WRITE_OFF',?,?,?,?,?,?)""",
                        Store.id(),
                        a.tenant(),
                        w.get("supplier_id"),
                        w.get("invoice_id"),
                        w.get("payment_id"),
                        id,
                        money(amount),
                        date,
                        entry,
                        a.id());
        s.db().update("""
                        UPDATE supplier_write_offs SET status='POSTED',approved_by=?,approved_at=CASE WHEN ?::text IS NULL THEN NULL ELSE now() END,
                            posted_at=now(),entry_id=?
                        WHERE tenant_id=? AND id=?""", approver, approver, entry, a.tenant(), id);
    }

    private static LocalDate writeOffDate(String value) {
        LocalDate date = PayablesRules.optionalDate(value, "write-off date");
        LocalDate today = Store.today();
        if (date == null) return today;
        require(!date.isAfter(today), "A write-off cannot be dated in the future");
        return date;
    }

    private static LocalDate toDate(Map<String, Object> w) {
        return PayablesRules.toDate(w.get("write_off_date"));
    }

    private Map<String, Object> locked(Actor a, String id) {
        s.one(
                "SELECT id FROM supplier_write_offs WHERE tenant_id=? AND in_company(supplier_write_offs.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
        return s.one("""
                SELECT w.*,s.name AS supplier,si.number AS invoice_number,si.supplier_reference AS invoice_reference,
                       p.number AS payment_number
                FROM supplier_write_offs w
                JOIN partners s ON s.tenant_id=w.tenant_id AND s.id=w.supplier_id
                LEFT JOIN supplier_invoices si ON si.tenant_id=w.tenant_id AND in_company(si.company_id) AND si.id=w.invoice_id
                LEFT JOIN supplier_payments p ON p.tenant_id=w.tenant_id AND in_company(p.company_id) AND p.id=w.payment_id
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?""", a.tenant(), id);
    }

    private static String target(Map<String, Object> w) {
        return w.get("kind").equals("INVOICE")
                ? "invoice " + w.get("invoice_number") + " (" + w.get("supplier") + " " + w.get("invoice_reference")
                        + ")"
                : "the advance of payment " + w.get("payment_number") + " (" + w.get("supplier") + ")";
    }

    private static String status(Map<String, Object> w) {
        return switch (str(w, "status")) {
            case "SUBMITTED" -> "awaiting approval";
            default -> str(w, "status").toLowerCase(Locale.ROOT);
        };
    }

    private Map<String, Object> result(Actor a, String id) {
        var w = s.one("""
                SELECT w.id,w.number,w.status,w.kind,w.amount,w.invoice_id,w.payment_id,
                       CASE WHEN w.kind='INVOICE' THEN""" + " " + PayablesRules.OPEN_SQL + """
                        ELSE p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) END AS target_open
                FROM supplier_write_offs w
                LEFT JOIN supplier_invoices si ON si.tenant_id=w.tenant_id AND in_company(si.company_id) AND si.id=w.invoice_id
                LEFT JOIN supplier_payments p ON p.tenant_id=w.tenant_id AND in_company(p.company_id) AND p.id=w.payment_id
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?""", a.tenant(), id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", w.get("number"));
        out.put("status", w.get("status"));
        out.put("kind", w.get("kind"));
        out.put("amount", w.get("amount"));
        out.put("invoiceId", w.get("invoice_id"));
        out.put("paymentId", w.get("payment_id"));
        out.put("targetOpen", w.get("target_open"));
        return out;
    }
}
