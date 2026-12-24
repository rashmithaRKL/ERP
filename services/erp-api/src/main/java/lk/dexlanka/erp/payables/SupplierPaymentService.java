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
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.tax.WithholdingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Supplier payments {@code PAY-…} (V27; FINANCE and ADMIN): DRAFT (editable; payment runs create drafts) → submit →
 * SUBMITTED → independent approval → POSTED; SUBMITTED can be returned to DRAFT, DRAFT/SUBMITTED cancelled, POSTED
 * reversed (a returned or void cheque) with a reason.
 *
 * <p>Approval follows the {@code SUPPLIER_PAYMENT} approval policy (default: every payment, approvers FINANCE and
 * ADMIN; a threshold is supported): when the policy needs no second person for the amount, submitting posts the
 * payment directly (audited as auto-approved by policy); otherwise an approver who neither created, last edited nor
 * submitted it posts it (ADMIN included; the database repeats the rule).
 *
 * <p>Posting (on the payment date, refused in a closed period): Dr ACCOUNTS_PAYABLE for the amount allocated to open
 * invoices + Dr SUPPLIER_ADVANCES for the unallocated rest / Cr the settlement account (an active postable ASSET
 * account, default BANK). An advance is applied to later invoices with Dr ACCOUNTS_PAYABLE / Cr SUPPLIER_ADVANCES. A
 * reversal posts Dr settlement account / Cr ACCOUNTS_PAYABLE (everything the payment settled) / Cr SUPPLIER_ADVANCES
 * (its advance still open) on the reversal day and reopens the invoices with negative allocations.
 *
 * <p>V41 withholding tax: when the supplier's WHT profile applies on the payment date, {@link WithholdingService}
 * computes the WHT on the allocated invoice amounts and issues its certificate; the settlement account is credited only
 * with the net paid and the WHT account (WHT_PAYABLE) with the tax. A reversal debits both back and cancels the
 * certificate. Without WHT the entries are exactly as before.
 */
@Service
public class SupplierPaymentService {
    static final String DOCUMENT = ApprovalPolicyService.SUPPLIER_PAYMENT;

    private final Store s;
    private final PayablesRules rules;
    private final PayablesPostings postings;
    private final PayableInvoiceService invoices;
    private final ApprovalPolicyService policies;
    private final WithholdingService withholding;
    private final BackdatingControl backdating;

    SupplierPaymentService(
            Store s,
            PayablesRules rules,
            PayablesPostings postings,
            PayableInvoiceService invoices,
            ApprovalPolicyService policies,
            WithholdingService withholding,
            BackdatingControl backdating) {
        this.s = s;
        this.rules = rules;
        this.postings = postings;
        this.invoices = invoices;
        this.policies = policies;
        this.withholding = withholding;
        this.backdating = backdating;
    }

    @Transactional
    public Map<String, Object> create(Actor a, PayablesCommands.Payment c, String key) {
        a.allow(FINANCE);
        LocalDate date = PayablesRules.date(c.paymentDate(), "payment date");
        return s.once(a, key, "supplier-payment", c, () -> {
            String id = insertDraft(
                    a,
                    c.supplierId(),
                    date,
                    c.amount(),
                    c.method(),
                    c.settlementAccount(),
                    c.reference(),
                    c.notes(),
                    c.allocations(),
                    null);
            var p = payment(a, id);
            s.audit(a, "SUPPLIER_PAYMENT_CREATED", str(p, "number"), summary(a, p, c.allocations()));
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, PayablesCommands.Payment c, String key) {
        a.allow(FINANCE);
        LocalDate date = PayablesRules.date(c.paymentDate(), "payment date");
        return s.once(a, key, "supplier-payment-update:" + id, c, () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("DRAFT"),
                    "Payment " + p.get("number") + " is " + status(p) + "; only drafts can be edited");
            rules.activeSupplier(a, c.supplierId());
            String account = settlement(a, c.settlementAccount());
            s.db().update("DELETE FROM supplier_payment_lines WHERE tenant_id=? AND payment_id=?", a.tenant(), id);
            validateLines(a, c.supplierId(), c.amount(), c.allocations(), id);
            s.db().update(
                            """
                            UPDATE supplier_payments SET supplier_id=?,payment_date=?,amount=?,method=?,settlement_account=?,
                                reference=?,notes=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.supplierId(),
                            date,
                            money(c.amount()),
                            c.method(),
                            account,
                            PayablesRules.text(c.reference()),
                            PayablesRules.text(c.notes()),
                            a.id(),
                            a.tenant(),
                            id);
            writeLines(a, id, c.allocations());
            s.audit(a, "SUPPLIER_PAYMENT_UPDATED", str(p, "number"), summary(a, payment(a, id), c.allocations()));
            return result(a, id);
        });
    }

    /** Sends a draft for approval, or posts it directly when the policy needs no second person for its amount. */
    @Transactional
    public Map<String, Object> submit(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-payment-submit:" + id, Map.of(), () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("DRAFT"),
                    "Payment " + p.get("number") + " is " + status(p) + "; only drafts can be submitted");
            checkPostable(a, p);
            BigDecimal amount = dec(p.get("amount"));
            var decision = policies.evaluate(a.tenant(), DOCUMENT, money(amount), str(p, "created_by"));
            s.db().update("""
                            UPDATE supplier_payments SET status='SUBMITTED',submitted_by=?,submitted_at=now(),approval_required=?,
                                approval_threshold=?
                            WHERE tenant_id=? AND id=?""", a.id(), decision.approvalRequired(), decision.threshold(), a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_PAYMENT_SUBMITTED",
                    str(p, "number"),
                    rupees(amount) + " to " + p.get("supplier") + " on " + p.get("payment_date")
                            + (decision.approvalRequired() ? " · awaiting independent approval" : ""));
            if (!decision.approvalRequired()) {
                post(a, locked(a, id), null);
                s.audit(
                        a,
                        "SUPPLIER_PAYMENT_AUTO_APPROVED",
                        str(p, "number"),
                        ApprovalPolicyService.autoApproval(decision, money(amount)));
            }
            return result(a, id);
        });
    }

    /** Independent approval (an approver role of the policy who neither created, edited nor submitted it); posts it. */
    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        policies.requireApproverRole(a, DOCUMENT);
        return s.once(a, key, "supplier-payment-approve:" + id, Map.of(), () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("SUBMITTED"),
                    p.get("status").equals("DRAFT")
                            ? "Submit the payment for approval first"
                            : "Payment " + p.get("number") + " is " + status(p)
                                    + "; only payments awaiting approval can be approved");
            policies.approverDecision(a.tenant(), DOCUMENT, str(p, "created_by"))
                    .requireApprover(a);
            require(
                    !a.id().equals(p.get("submitted_by")) && !a.id().equals(p.get("updated_by")),
                    "A different authorized person must approve this payment: you edited or submitted it");
            post(a, p, a.id());
            s.audit(
                    a,
                    "SUPPLIER_PAYMENT_APPROVED",
                    str(p, "number"),
                    "Approved and posted on " + p.get("payment_date") + " · " + rupees(dec(p.get("amount"))) + " to "
                            + p.get("supplier"));
            return result(a, id);
        });
    }

    /** SUBMITTED → DRAFT with a reason (an approver sends it back, or its creator/submitter withdraws it). */
    @Transactional
    public Map<String, Object> returnToDraft(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-payment-return:" + id, c, () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("SUBMITTED"),
                    "Payment " + p.get("number") + " is " + status(p)
                            + "; only payments awaiting approval can be returned");
            s.db().update("""
                            UPDATE supplier_payments SET status='DRAFT',returned_by=?,returned_at=now(),return_reason=?,
                                submitted_by=NULL,submitted_at=NULL,approval_required=NULL,approval_threshold=NULL
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_PAYMENT_RETURNED",
                    str(p, "number"),
                    "Returned to draft · " + c.reason().strip());
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-payment-cancel:" + id, c, () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("DRAFT") || p.get("status").equals("SUBMITTED"),
                    "Payment " + p.get("number") + " is " + status(p) + "; only drafts and payments awaiting"
                            + " approval can be cancelled (reverse a posted payment)");
            s.db().update("""
                            UPDATE supplier_payments SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancel_reason=?
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "SUPPLIER_PAYMENT_CANCELLED",
                    str(p, "number"),
                    c.reason().strip());
            return result(a, id);
        });
    }

    /** Reverses a posted payment (returned or void cheque): the invoices it settled open again. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, PayablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-payment-reverse:" + id, c, () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("POSTED"),
                    "Payment " + p.get("number") + " is " + status(p) + "; only posted payments can be reversed");
            LocalDate today = Store.today();
            s.openPeriod(a, today);
            // V48: a refund or write-off of the advance must be reversed first, and one in progress finished.
            var used = s.list("""
                    SELECT COALESCE(r.number,w.number) AS number FROM payable_allocations x
                    LEFT JOIN supplier_refunds r ON r.tenant_id=x.tenant_id AND in_company(r.company_id) AND r.id=x.refund_id
                    LEFT JOIN supplier_write_offs w ON w.tenant_id=x.tenant_id AND in_company(w.company_id) AND w.id=x.write_off_id
                    WHERE x.tenant_id=? AND in_company(x.company_id) AND x.payment_id=? AND x.source_type IN ('REFUND','WRITE_OFF')
                    GROUP BY COALESCE(r.number,w.number) HAVING SUM(x.amount)<>0
                    UNION ALL
                    SELECT number FROM supplier_write_offs
                    WHERE tenant_id=? AND in_company(supplier_write_offs.company_id) AND payment_id=? AND status IN ('DRAFT','SUBMITTED')""", a.tenant(), id, a.tenant(), id);
            require(
                    used.isEmpty(),
                    "Payment " + p.get("number") + "'s advance has a refund or write-off ("
                            + String.join(
                                    ", ",
                                    used.stream().map(r -> str(r, "number")).toList())
                            + "); reverse or cancel it first");
            BigDecimal amount = dec(p.get("amount"));
            var allocations = s.list(
                    "SELECT * FROM payable_allocations WHERE tenant_id=? AND in_company(payable_allocations.company_id) AND payment_id=? AND amount>0 AND source_type IN ('PAYMENT','ADVANCE') ORDER BY created_at,id",
                    a.tenant(),
                    id);
            BigDecimal settled =
                    allocations.stream().map(r -> dec(r.get("amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal advance = amount.subtract(settled);
            var withheld = withholding.reverse(a, id, today, c.reason().strip());
            var lines = new ArrayList<Store.JournalLine>();
            lines.add(new Store.JournalLine(
                    str(p, "settlement_account"), money(amount.subtract(withheld.amount())), BigDecimal.ZERO, null));
            if (withheld.amount().signum() > 0)
                lines.add(new Store.JournalLine(
                        withheld.account(),
                        money(withheld.amount()),
                        BigDecimal.ZERO,
                        "WHT certificate " + withheld.certificateNumber() + " cancelled"));
            if (settled.signum() > 0)
                lines.add(new Store.JournalLine("ACCOUNTS_PAYABLE", BigDecimal.ZERO, money(settled), null));
            if (advance.signum() > 0)
                lines.add(new Store.JournalLine("SUPPLIER_ADVANCES", BigDecimal.ZERO, money(advance), null));
            String entry = s.journal(
                    a,
                    str(p, "number"),
                    "Reversal of supplier payment " + p.get("number") + ": "
                            + c.reason().strip(),
                    today,
                    Store.SYSTEM,
                    null,
                    lines);
            for (var r : allocations)
                s.db().update(
                                """
                                INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,payment_id,amount,
                                    allocation_date,entry_id,reverses_allocation_id,created_by)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                                Store.id(),
                                a.tenant(),
                                r.get("supplier_id"),
                                r.get("invoice_id"),
                                r.get("source_type"),
                                id,
                                dec(r.get("amount")).negate(),
                                today,
                                entry,
                                r.get("id"),
                                a.id());
            s.db().update(
                            """
                            UPDATE supplier_payments SET status='REVERSED',reversed_by=?,reversed_at=now(),reversal_date=?,
                                reversal_reason=?,reversal_entry_id=?,reversal_ap_amount=?,reversal_advance_amount=?
                            WHERE tenant_id=? AND id=?""",
                            a.id(),
                            today,
                            c.reason().strip(),
                            entry,
                            money(settled),
                            money(advance),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "SUPPLIER_PAYMENT_REVERSED",
                    str(p, "number"),
                    rupees(amount) + " reversed · " + allocations.size()
                            + (allocations.size() == 1 ? " invoice allocation" : " invoice allocations")
                            + " reopened · " + c.reason().strip());
            return result(a, id);
        });
    }

    /** Applies a posted payment's open advance to open invoices: Dr ACCOUNTS_PAYABLE / Cr SUPPLIER_ADVANCES. */
    @Transactional
    public Map<String, Object> applyAdvance(Actor a, String id, PayablesCommands.Apply c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "supplier-advance-apply:" + id, c, () -> {
            var p = locked(a, id);
            require(
                    p.get("status").equals("POSTED"),
                    "Payment " + p.get("number") + " is " + status(p)
                            + "; only a posted payment's advance can be applied");
            BigDecimal open = dec(p.get("amount")).subtract(allocated(a, id));
            require(open.signum() > 0, "Payment " + p.get("number") + " has no advance left to apply");
            BigDecimal total = invoices.applyTo(a, str(p, "supplier_id"), c.allocations(), open, "advance");
            LocalDate today = Store.today();
            String entry = s.journal(
                    a,
                    str(p, "number"),
                    "Supplier advance " + p.get("number") + " applied to invoices",
                    today,
                    Store.SYSTEM,
                    null,
                    List.of(
                            new Store.JournalLine("ACCOUNTS_PAYABLE", money(total), BigDecimal.ZERO, null),
                            new Store.JournalLine("SUPPLIER_ADVANCES", BigDecimal.ZERO, money(total), null)));
            for (var l : c.allocations())
                postings.allocate(
                        a, str(p, "supplier_id"), l.invoiceId(), "ADVANCE", id, null, l.amount(), today, entry);
            s.audit(
                    a,
                    "SUPPLIER_ADVANCE_APPLIED",
                    str(p, "number"),
                    rupees(total) + " of the advance applied to " + invoices.invoiceNumbers(a, c.allocations()));
            return result(a, id);
        });
    }

    // ------------------------------------------------------------------ shared with payment runs

    /** Inserts a DRAFT payment with its planned allocations; returns its id. */
    String insertDraft(
            Actor a,
            String supplierId,
            LocalDate date,
            BigDecimal amount,
            String method,
            String settlementAccount,
            String reference,
            String notes,
            List<PayablesCommands.Allocation> allocations,
            String runId) {
        rules.activeSupplier(a, supplierId);
        String account = settlement(a, settlementAccount);
        validateLines(a, supplierId, amount, allocations, null);
        String id = Store.id();
        String number = rules.number(a, "supplier_payments", "PAY");
        s.db().update(
                        """
                        INSERT INTO supplier_payments(id,tenant_id,number,supplier_id,payment_date,amount,method,settlement_account,
                            reference,notes,status,run_id,created_by,updated_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,'DRAFT',?,?,?)""",
                        id,
                        a.tenant(),
                        number,
                        supplierId,
                        date,
                        money(amount),
                        method,
                        account,
                        PayablesRules.text(reference),
                        PayablesRules.text(notes),
                        runId,
                        a.id(),
                        a.id());
        writeLines(a, id, allocations);
        return id;
    }

    /** The settlement account: an active postable ASSET account (default BANK). */
    String settlement(Actor a, String code) {
        String account = code == null || code.isBlank() ? "BANK" : code.strip();
        rules.account(a, account, "ASSET", "Settlement account");
        require(
                !List.of("SUPPLIER_ADVANCES", "INPUT_TAX", "ACCOUNTS_RECEIVABLE")
                        .contains(account),
                "Choose a bank or cash account to pay from; " + account + " cannot settle a payment");
        return account;
    }

    // ------------------------------------------------------------------ helpers

    private void validateLines(
            Actor a, String supplierId, BigDecimal amount, List<PayablesCommands.Allocation> lines, String paymentId) {
        var seen = new HashSet<String>();
        BigDecimal total = BigDecimal.ZERO;
        for (var l : lines) {
            require(seen.add(l.invoiceId()), "Each invoice can appear only once on a payment");
            var invoice = rules.invoice(a, l.invoiceId());
            require(
                    invoice.get("supplier_id").equals(supplierId),
                    "Invoice " + invoice.get("number") + " belongs to another supplier");
            BigDecimal available = rules.available(a, l.invoiceId(), paymentId);
            require(
                    l.amount().compareTo(available) <= 0,
                    "Invoice " + invoice.get("number") + " has only " + rupees(available.max(BigDecimal.ZERO))
                            + " open that no other payment plans to settle");
            total = total.add(l.amount());
        }
        require(
                total.compareTo(amount) <= 0,
                "The allocations of " + rupees(total) + " are more than the payment of " + rupees(amount));
    }

    private void writeLines(Actor a, String paymentId, List<PayablesCommands.Allocation> lines) {
        int no = 0;
        for (var l : lines)
            s.db().update(
                            "INSERT INTO supplier_payment_lines(id,tenant_id,payment_id,line_no,invoice_id,amount) VALUES(?,?,?,?,?,?)",
                            Store.id(),
                            a.tenant(),
                            paymentId,
                            ++no,
                            l.invoiceId(),
                            money(l.amount()));
    }

    /** 409 unless the payment can post now: its account, supplier and every planned allocation still valid. */
    private List<Map<String, Object>> checkPostable(Actor a, Map<String, Object> p) {
        settlement(a, str(p, "settlement_account"));
        rules.supplier(a, str(p, "supplier_id"));
        var lines = s.list(
                "SELECT * FROM supplier_payment_lines WHERE tenant_id=? AND in_company(supplier_payment_lines.company_id) AND payment_id=? ORDER BY line_no",
                a.tenant(),
                p.get("id"));
        for (var l : lines) {
            var invoice = rules.invoice(a, str(l, "invoice_id"));
            BigDecimal open = dec(invoice.get("open_amount"));
            require(
                    dec(l.get("amount")).compareTo(open) <= 0,
                    "Invoice " + invoice.get("number") + " has only " + rupees(open)
                            + " open now; edit the payment's allocation");
        }
        return lines;
    }

    /** Posts the payment entry on its payment date and records the allocations; {@code approver} null = by policy. */
    private void post(Actor a, Map<String, Object> p, String approver) {
        var lines = checkPostable(a, p);
        LocalDate date = PayablesRules.toDate(p.get("payment_date"));
        if (approver == null)
            backdating.authorise(a, BackdatingDocument.SUPPLIER_PAYMENT, str(p, "id"), date, str(p, "number"));
        else
            backdating.approvedWithDocument(
                    a,
                    BackdatingDocument.SUPPLIER_PAYMENT,
                    str(p, "id"),
                    date,
                    str(p, "number"),
                    p.get("submitted_by") == null ? str(p, "created_by") : str(p, "submitted_by"));
        BigDecimal amount = dec(p.get("amount"));
        BigDecimal applied = lines.stream().map(l -> dec(l.get("amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal advance = amount.subtract(applied);
        var journal = new ArrayList<Store.JournalLine>();
        if (applied.signum() > 0)
            journal.add(new Store.JournalLine("ACCOUNTS_PAYABLE", money(applied), BigDecimal.ZERO, null));
        if (advance.signum() > 0)
            journal.add(new Store.JournalLine("SUPPLIER_ADVANCES", money(advance), BigDecimal.ZERO, null));
        var withheld = withholding.withhold(a, str(p, "id"));
        journal.add(new Store.JournalLine(
                str(p, "settlement_account"), BigDecimal.ZERO, money(amount.subtract(withheld.amount())), null));
        if (withheld.amount().signum() > 0)
            journal.add(new Store.JournalLine(
                    withheld.account(),
                    BigDecimal.ZERO,
                    money(withheld.amount()),
                    "WHT certificate " + withheld.certificateNumber()));
        String entry = s.journal(
                a,
                str(p, "number"),
                "Supplier payment " + p.get("number") + " to " + p.get("supplier")
                        + (str(p, "reference").isEmpty() ? "" : " (" + p.get("reference") + ")"),
                date,
                Store.SYSTEM,
                null,
                journal);
        for (var l : lines)
            postings.allocate(
                    a,
                    str(p, "supplier_id"),
                    str(l, "invoice_id"),
                    "PAYMENT",
                    str(p, "id"),
                    null,
                    dec(l.get("amount")),
                    date,
                    null);
        s.db().update("""
                        UPDATE supplier_payments SET status='POSTED',approved_by=?,approved_at=CASE WHEN ?::text IS NULL THEN NULL ELSE now() END,
                            posted_at=now(),entry_id=?,applied_amount=?,advance_amount=?
                        WHERE tenant_id=? AND id=?""", approver, approver, entry, money(applied), money(advance), a.tenant(), p.get("id"));
    }

    private BigDecimal allocated(Actor a, String id) {
        return dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(amount),0) FROM payable_allocations WHERE tenant_id=? AND in_company(payable_allocations.company_id) AND payment_id=?",
                        BigDecimal.class,
                        a.tenant(),
                        id));
    }

    private Map<String, Object> locked(Actor a, String id) {
        s.one(
                "SELECT id FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
        return payment(a, id);
    }

    private Map<String, Object> payment(Actor a, String id) {
        return s.one(
                "SELECT p.*,s.name AS supplier FROM supplier_payments p JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                a.tenant(),
                id);
    }

    private String summary(Actor a, Map<String, Object> p, List<PayablesCommands.Allocation> lines) {
        BigDecimal applied =
                lines.stream().map(PayablesCommands.Allocation::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal amount = dec(p.get("amount"));
        return rupees(amount) + " to " + p.get("supplier") + " on " + p.get("payment_date") + " by "
                + PayablesRules.label(str(p, "method")).toLowerCase(java.util.Locale.ROOT) + " from "
                + p.get("settlement_account")
                + (lines.isEmpty() ? "" : " · allocated to " + invoices.invoiceNumbers(a, lines))
                + (amount.compareTo(applied) > 0 ? " · " + rupees(amount.subtract(applied)) + " as an advance" : "");
    }

    private static String status(Map<String, Object> p) {
        return switch (str(p, "status")) {
            case "SUBMITTED" -> "awaiting approval";
            default -> str(p, "status").toLowerCase(java.util.Locale.ROOT);
        };
    }

    private Map<String, Object> result(Actor a, String id) {
        var p = payment(a, id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", p.get("number"));
        out.put("status", p.get("status"));
        out.put("amount", p.get("amount"));
        out.put("appliedAmount", p.get("applied_amount"));
        out.put("advanceAmount", p.get("advance_amount"));
        out.put(
                "advanceOpen",
                p.get("status").equals("POSTED") ? dec(p.get("amount")).subtract(allocated(a, id)) : null);
        return out;
    }
}
