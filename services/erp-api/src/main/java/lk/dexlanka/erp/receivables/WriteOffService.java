package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;
import static lk.dexlanka.erp.receivables.ReceivablesRules.rs;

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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer invoice write-offs {@code WO-…} (V46; FINANCE and ADMIN): the open balance of a posted invoice, or part of
 * it, written off as a bad debt. DRAFT (editable) → submit → SUBMITTED → independent approval → POSTED; SUBMITTED can
 * be returned to DRAFT, DRAFT/SUBMITTED cancelled, POSTED reversed when the debt is recovered.
 *
 * <p>Approval follows the {@code CUSTOMER_WRITE_OFF} approval policy (default: write-offs above Rs. 1,000 need a
 * second person, approvers FINANCE and ADMIN): when the policy needs no second person for the amount, submitting posts
 * the write-off directly (audited as auto-approved by policy); otherwise an approver who neither created, last edited
 * nor submitted it posts it (ADMIN included; the database repeats the rule).
 *
 * <p>Posting (on the write-off date, refused in a closed period): Dr BAD_DEBT_EXPENSE / Cr ACCOUNTS_RECEIVABLE. The
 * write-off settles the invoice like an allocation ({@code written_off_amount}; the invoice can become PAID). A
 * reversal posts Dr ACCOUNTS_RECEIVABLE / Cr BAD_DEBT_EXPENSE on its own date and reopens the amount. A write-off never
 * touches tax: the invoice's output tax stays declared (VAT bad-debt relief is out of scope; issue a credit note when
 * the tax must be reduced).
 *
 * <p>A write-off is dated on or after the invoice's latest settlement (allocations, credit notes, other write-offs and
 * their reversals), so that the invoice's open amount as of every later date stays non-negative, and is never more than
 * the invoice's open amount less the other write-offs waiting on it.
 */
@Service
public class WriteOffService {
    static final String DOCUMENT = ApprovalPolicyService.CUSTOMER_WRITE_OFF;
    static final String BAD_DEBT = "BAD_DEBT_EXPENSE";
    static final String KIND_BAD_DEBT = "BAD_DEBT";
    static final String KIND_SMALL_BALANCE = "SMALL_BALANCE";

    /**
     * The open posted invoices of the tenant with what can still be written off (open less the write-offs waiting on
     * them) and the date of their latest settlement (named for {@link SettlementQuery#smallBalances} too).
     */
    static final String WRITABLE = """
            SELECT i.id,i.number,i.customer_id,p.name AS customer,i.invoice_date,i.due_date,i.status,i.gross_amount,
                   i.open_amount,
                   COALESCE((SELECT SUM(w.amount) FROM customer_write_offs w
                             WHERE w.tenant_id=i.tenant_id AND w.invoice_id=i.id AND w.status IN ('DRAFT','SUBMITTED')),0) AS pending,
                   GREATEST(i.invoice_date,
                            (SELECT MAX(x.allocated_on) FROM customer_receipt_allocations x
                             WHERE x.tenant_id=i.tenant_id AND x.invoice_id=i.id),
                            (SELECT MAX(c.credit_date) FROM customer_credit_notes c
                             WHERE c.tenant_id=i.tenant_id AND c.invoice_id=i.id),
                            (SELECT MAX(COALESCE(w.reversed_on,w.write_off_date)) FROM customer_write_offs w
                             WHERE w.tenant_id=i.tenant_id AND w.invoice_id=i.id AND w.status IN ('POSTED','REVERSED'))) AS latest
            FROM customer_invoices i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
            WHERE i.tenant_id=? AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0""";

    private final Store s;
    private final ApprovalPolicyService policies;

    private final BackdatingControl backdating;

    WriteOffService(Store s, ApprovalPolicyService policies, BackdatingControl backdating) {
        this.s = s;
        this.policies = policies;
        this.backdating = backdating;
    }

    @Transactional
    public Map<String, Object> create(Actor a, SettlementCommands.WriteOff c, String key) {
        a.allow(FINANCE);
        LocalDate date = ReceivablesRules.date(c.writeOffDate(), "write-off date");
        return s.once(a, key, "customer-write-off", c, () -> {
            var inv = invoice(a, c.invoiceId());
            check(a, inv, null, date, c.amount());
            String id = insert(a, inv, date, c.amount(), c.reason(), KIND_BAD_DEBT, null);
            var w = writeOff(a, id);
            s.audit(a, "CUSTOMER_WRITE_OFF_CREATED", str(w, "number"), summary(w));
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, SettlementCommands.WriteOff c, String key) {
        a.allow(FINANCE);
        LocalDate date = ReceivablesRules.date(c.writeOffDate(), "write-off date");
        return s.once(a, key, "customer-write-off-update:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("DRAFT"),
                    "Write-off " + w.get("number") + " is " + status(w) + "; only drafts can be edited");
            var inv = invoice(a, c.invoiceId());
            require(
                    str(inv, "customer_id").equals(str(w, "customer_id")),
                    "A write-off stays with its customer; write off another customer's invoice separately");
            check(a, inv, id, date, c.amount());
            s.db().update(
                            """
                            UPDATE customer_write_offs SET invoice_id=?,write_off_date=?,amount=?,reason=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.invoiceId(),
                            date,
                            money(c.amount()),
                            c.reason().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(a, "CUSTOMER_WRITE_OFF_UPDATED", str(w, "number"), summary(writeOff(a, id)));
            return result(a, id);
        });
    }

    /** Sends a draft for approval, or posts it directly when the policy needs no second person for its amount. */
    @Transactional
    public Map<String, Object> submit(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-write-off-submit:" + id, Map.of(), () -> {
            submitLocked(a, locked(a, id));
            return result(a, id);
        });
    }

    /** Independent approval (an approver role of the policy who neither created, edited nor submitted it); posts it. */
    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        policies.requireApproverRole(a, DOCUMENT);
        return s.once(a, key, "customer-write-off-approve:" + id, Map.of(), () -> {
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
            post(a, w, a.id());
            s.audit(
                    a,
                    "CUSTOMER_WRITE_OFF_APPROVED",
                    str(w, "number"),
                    "Approved and posted on " + w.get("write_off_date") + " · " + rs(dec(w.get("amount"))) + " of "
                            + w.get("invoice_number"));
            return result(a, id);
        });
    }

    /** SUBMITTED → DRAFT with a reason (an approver sends it back, or its creator/submitter withdraws it). */
    @Transactional
    public Map<String, Object> returnToDraft(Actor a, String id, ReceivablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-write-off-return:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("SUBMITTED"),
                    "Write-off " + w.get("number") + " is " + status(w)
                            + "; only write-offs awaiting approval can be returned");
            s.db().update("""
                            UPDATE customer_write_offs SET status='DRAFT',returned_by=?,returned_at=now(),return_reason=?,
                                submitted_by=NULL,submitted_at=NULL,approval_required=NULL,approval_threshold=NULL
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "CUSTOMER_WRITE_OFF_RETURNED",
                    str(w, "number"),
                    "Returned to draft · " + c.reason().strip());
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, ReceivablesCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-write-off-cancel:" + id, c, () -> {
            var w = locked(a, id);
            require(
                    w.get("status").equals("DRAFT") || w.get("status").equals("SUBMITTED"),
                    "Write-off " + w.get("number") + " is " + status(w)
                            + "; only drafts and write-offs awaiting approval can be cancelled (reverse a posted one)");
            s.db().update("""
                            UPDATE customer_write_offs SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancel_reason=?
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), id);
            s.audit(
                    a,
                    "CUSTOMER_WRITE_OFF_CANCELLED",
                    str(w, "number"),
                    c.reason().strip());
            return result(a, id);
        });
    }

    /** Reverses a posted write-off on {@code date} (the debt was recovered): the invoice's amount is open again. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, ReceivablesCommands.Reverse c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "customer-write-off-reverse:" + id, c, () -> {
            var w = locked(a, id);
            String number = str(w, "number");
            require(
                    w.get("status").equals("POSTED"),
                    "Write-off " + number + " is " + status(w) + "; only posted write-offs can be reversed");
            LocalDate date = ReceivablesRules.date(c.date(), "reversal date");
            LocalDate posted = LocalDate.parse(String.valueOf(w.get("write_off_date")));
            require(!date.isBefore(posted), "Date the reversal on or after the write-off (" + posted + ")");
            ReceivablesRules.notFuture(date, "A reversal");
            s.openPeriod(a, date);
            s.one(
                    "SELECT id FROM customer_invoices WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    w.get("invoice_id"));
            BigDecimal amount = dec(w.get("amount"));
            String reason = c.reason().strip();
            var postings = ReceivablesRules.postings();
            add(postings, AR, amount);
            add(postings, BAD_DEBT, amount.negate());
            backdating.authorise(a, BackdatingDocument.WRITE_OFF_REVERSAL, id, date, number);
            String entry = ReceivablesRules.journal(
                    s,
                    a,
                    number,
                    "Write-off " + number + " of " + w.get("invoice_number") + " reversed: " + reason,
                    date,
                    postings);
            String invoiceStatus = ReceivablesRules.settle(
                    s, a, str(w, "invoice_id"), BigDecimal.ZERO, BigDecimal.ZERO, amount.negate());
            s.db().update("""
                            UPDATE customer_write_offs SET status='REVERSED',reversed_on=?,reversal_reason=?,reversed_by=?,
                                reversed_at=now(),reversal_entry_id=?
                            WHERE tenant_id=? AND id=?""", date, reason, a.id(), entry, a.tenant(), id);
            s.audit(
                    a,
                    "CUSTOMER_WRITE_OFF_REVERSED",
                    number,
                    rs(amount) + " of " + w.get("invoice_number") + " reopened on " + date + " · " + reason);
            var out = result(a, id);
            out.put("invoiceStatus", invoiceStatus);
            return out;
        });
    }

    /**
     * The bulk small-balance write-off: one write-off per open invoice whose open amount (less write-offs waiting on it)
     * is at most {@code maxAmount}, each submitted under the policy (posted directly when no second person is needed).
     */
    @Transactional
    public Map<String, Object> smallBalances(Actor a, SettlementCommands.SmallBalances c, String key) {
        a.allow(FINANCE);
        LocalDate date = ReceivablesRules.date(c.writeOffDate(), "write-off date");
        return s.once(a, key, "customer-write-off-small-balances", c, () -> {
            ReceivablesRules.notFuture(date, "A write-off");
            s.openPeriod(a, date);
            String customer = ReceivablesRules.blankToNull(c.customerId());
            if (customer != null) ReceivablesRules.customer(s, a, customer);
            var candidates = new LinkedHashMap<String, Map<String, Object>>();
            for (var r : candidates(a, c.maxAmount(), customer, date)) candidates.put(str(r, "id"), r);
            var chosen = new ArrayList<Map<String, Object>>();
            if (c.invoiceIds() == null) chosen.addAll(candidates.values());
            else {
                var seen = new HashSet<String>();
                for (String invoiceId : c.invoiceIds()) {
                    require(seen.add(invoiceId), "An invoice is listed twice");
                    var r = candidates.get(invoiceId);
                    if (r == null) {
                        var inv = s.one(
                                "SELECT number FROM customer_invoices WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                invoiceId);
                        require(
                                false,
                                "Invoice " + inv.get("number") + " no longer has a small open balance of at most "
                                        + rs(c.maxAmount()) + " to write off on " + date);
                    }
                    chosen.add(r);
                }
            }
            require(
                    !chosen.isEmpty(),
                    "No open invoice has a balance of at most " + rs(c.maxAmount()) + " to write off on " + date);
            require(
                    chosen.size() <= SettlementCommands.MAX_SMALL_BALANCES,
                    "Write off at most " + SettlementCommands.MAX_SMALL_BALANCES
                            + " invoices at a time; narrow the selection");
            String batch = s.number(a, "WOB");
            // MB-27h: write-offs that post on submit (within the policy threshold) and are dated before the backdating
            // window need one approval for the batch (no subject); those waiting for a second person are covered by
            // that person's approval.
            boolean postsOnSubmit = chosen.stream()
                    .anyMatch(r -> !policies.evaluate(
                                    a.tenant(),
                                    DOCUMENT,
                                    money(dec(r.get("open_amount")).subtract(dec(r.get("pending")))),
                                    a.id())
                            .approvalRequired());
            if (postsOnSubmit) backdating.authorise(a, BackdatingDocument.CUSTOMER_WRITE_OFF, null, date, batch);
            var items = new ArrayList<Map<String, Object>>();
            BigDecimal total = BigDecimal.ZERO;
            int posted = 0;
            for (var r : chosen) {
                BigDecimal amount = dec(r.get("open_amount")).subtract(dec(r.get("pending")));
                var inv = invoice(a, str(r, "id"));
                String id = insert(a, inv, date, amount, c.reason(), KIND_SMALL_BALANCE, batch);
                var w = locked(a, id);
                s.audit(a, "CUSTOMER_WRITE_OFF_CREATED", str(w, "number"), summary(w) + " · small balances " + batch);
                String status = submitLocked(a, w);
                if (status.equals("POSTED")) posted++;
                total = total.add(amount);
                var item = new LinkedHashMap<String, Object>();
                item.put("id", id);
                item.put("number", w.get("number"));
                item.put("invoiceId", r.get("id"));
                item.put("invoiceNumber", r.get("number"));
                item.put("customer", r.get("customer"));
                item.put("amount", amount);
                item.put("status", status);
                items.add(item);
            }
            s.audit(
                    a,
                    "CUSTOMER_WRITE_OFF_BATCH",
                    batch,
                    items.size() + (items.size() == 1 ? " small balance" : " small balances") + " of at most "
                            + rs(c.maxAmount()) + " written off on " + date + " · " + rs(total) + " · " + posted
                            + " posted, " + (items.size() - posted) + " awaiting approval · "
                            + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("batch", batch);
            out.put("count", items.size());
            out.put("posted", posted);
            out.put("awaitingApproval", items.size() - posted);
            out.put("total", total);
            out.put("items", items);
            return out;
        });
    }

    /**
     * Open invoices whose open amount less waiting write-offs is above zero and at most {@code max}, dated (with their
     * latest settlement) on or before {@code date}, oldest due first and locked.
     */
    public List<Map<String, Object>> candidates(Actor a, BigDecimal max, String customer, LocalDate date) {
        return s.list(
                "SELECT * FROM (" + WRITABLE + """
                        ) x
                        WHERE x.open_amount-x.pending>0 AND x.open_amount-x.pending<=? AND x.latest<=?
                          AND (?::text IS NULL OR x.customer_id=?)
                        ORDER BY x.due_date,x.invoice_date,x.number
                        LIMIT ?""",
                a.tenant(),
                max,
                date,
                customer,
                customer,
                SettlementCommands.MAX_SMALL_BALANCES + 1);
    }

    // ------------------------------------------------------------------ helpers

    /** Sets SUBMITTED and evaluates the policy; posts at once when no second person is needed. Returns the status. */
    private String submitLocked(Actor a, Map<String, Object> w) {
        require(
                w.get("status").equals("DRAFT"),
                "Write-off " + w.get("number") + " is " + status(w) + "; only drafts can be submitted");
        String id = str(w, "id");
        LocalDate date = LocalDate.parse(String.valueOf(w.get("write_off_date")));
        BigDecimal amount = dec(w.get("amount"));
        s.openPeriod(a, date);
        check(a, invoice(a, str(w, "invoice_id")), id, date, amount);
        var decision = policies.evaluate(a.tenant(), DOCUMENT, money(amount), str(w, "created_by"));
        s.db().update("""
                        UPDATE customer_write_offs SET status='SUBMITTED',submitted_by=?,submitted_at=now(),approval_required=?,
                            approval_threshold=?
                        WHERE tenant_id=? AND id=?""", a.id(), decision.approvalRequired(), decision.threshold(), a.tenant(), id);
        s.audit(
                a,
                "CUSTOMER_WRITE_OFF_SUBMITTED",
                str(w, "number"),
                rs(amount) + " of " + w.get("invoice_number") + " (" + w.get("customer") + ") on " + date
                        + (decision.approvalRequired() ? " · awaiting independent approval" : ""));
        if (decision.approvalRequired()) return "SUBMITTED";
        post(a, locked(a, id), null);
        s.audit(
                a,
                "CUSTOMER_WRITE_OFF_AUTO_APPROVED",
                str(w, "number"),
                ApprovalPolicyService.autoApproval(decision, money(amount)));
        return "POSTED";
    }

    /** Posts a SUBMITTED write-off (locked by the caller): Dr BAD_DEBT_EXPENSE / Cr ACCOUNTS_RECEIVABLE. */
    private void post(Actor a, Map<String, Object> w, String approver) {
        String id = str(w, "id");
        String number = str(w, "number");
        LocalDate date = LocalDate.parse(String.valueOf(w.get("write_off_date")));
        BigDecimal amount = dec(w.get("amount"));
        s.openPeriod(a, date);
        var inv = invoice(a, str(w, "invoice_id"));
        String invoice = str(inv, "number");
        require(
                ReceivablesRules.OPEN.contains(str(inv, "status")),
                "Invoice " + invoice + " has no open amount left to write off");
        BigDecimal open = dec(inv.get("open_amount"));
        require(
                amount.compareTo(open) <= 0,
                "The write-off (" + rs(amount) + ") is now more than the open amount of " + invoice + " (" + rs(open)
                        + "); return it and change the amount");
        LocalDate latest = latest(a, str(inv, "id"));
        require(
                !date.isBefore(latest),
                "Invoice " + invoice + " was settled on " + latest + "; date the write-off on or after it");
        var account = ReceivablesRules.postable(s, a, BAD_DEBT, "Bad-debt account");
        require(str(account, "type").equals("EXPENSE"), "The bad-debt account " + BAD_DEBT + " must be an expense");
        if (approver == null)
            backdating.authorise(a, BackdatingDocument.CUSTOMER_WRITE_OFF, str(inv, "id"), date, number);
        else
            backdating.approvedWithDocument(
                    a,
                    BackdatingDocument.CUSTOMER_WRITE_OFF,
                    str(inv, "id"),
                    date,
                    number,
                    w.get("submitted_by") == null ? str(w, "created_by") : str(w, "submitted_by"));
        var postings = ReceivablesRules.postings();
        add(postings, BAD_DEBT, amount);
        add(postings, AR, amount.negate());
        String entry = ReceivablesRules.journal(
                s,
                a,
                number,
                "Write-off " + number + " of " + invoice + " (" + w.get("customer") + "): " + w.get("reason"),
                date,
                postings);
        ReceivablesRules.settle(s, a, str(inv, "id"), BigDecimal.ZERO, BigDecimal.ZERO, amount);
        s.db().update("""
                        UPDATE customer_write_offs SET status='POSTED',approved_by=?,approved_at=CASE WHEN ?::text IS NULL THEN NULL ELSE now() END,
                            posted_at=now(),entry_id=?
                        WHERE tenant_id=? AND id=?""", approver, approver, entry, a.tenant(), id);
    }

    /**
     * The write-off rules on an invoice (locked by the caller): an open posted invoice, the date on or after the invoice
     * and its latest settlement and not in the future, the amount at most the open amount less the other write-offs
     * waiting on it ({@code self} excluded).
     */
    private void check(Actor a, Map<String, Object> inv, String self, LocalDate date, BigDecimal amount) {
        String invoice = str(inv, "number");
        require(
                ReceivablesRules.OPEN.contains(str(inv, "status"))
                        && dec(inv.get("open_amount")).signum() > 0,
                "Invoice " + invoice + " is "
                        + ReceivablesRules.text(inv, "status")
                                .toLowerCase(java.util.Locale.ROOT)
                                .replace('_', ' ') + "; only posted invoices with an open amount can be written off");
        ReceivablesRules.notFuture(date, "A write-off");
        LocalDate latest = latest(a, str(inv, "id"));
        require(
                !date.isBefore(latest),
                LocalDate.parse(String.valueOf(inv.get("invoice_date"))).equals(latest)
                        ? "A write-off cannot be dated before its invoice (" + latest + ")"
                        : "Invoice " + invoice + " was last settled on " + latest
                                + "; date the write-off on or after it");
        BigDecimal pending = dec(s.one(
                        "SELECT COALESCE(SUM(amount),0) AS v FROM customer_write_offs WHERE tenant_id=? AND invoice_id=? AND status IN ('DRAFT','SUBMITTED') AND id<>?",
                        a.tenant(),
                        inv.get("id"),
                        self == null ? "" : self)
                .get("v"));
        BigDecimal available = dec(inv.get("open_amount")).subtract(pending);
        require(
                amount.compareTo(available) <= 0,
                "The write-off (" + rs(amount) + ") is more than " + invoice + " has open to write off ("
                        + rs(available)
                        + (pending.signum() > 0 ? ", after " + rs(pending) + " in other write-offs waiting" : "")
                        + ")");
    }

    /** The invoice date or the latest settlement of the invoice (allocations, credit notes, posted write-offs). */
    private LocalDate latest(Actor a, String invoiceId) {
        var row = s.one(
                "SELECT x.latest FROM ("
                        + WRITABLE.replace("AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0", "")
                        + " AND i.id=?) x",
                a.tenant(),
                invoiceId);
        return LocalDate.parse(String.valueOf(row.get("latest")));
    }

    private String insert(
            Actor a,
            Map<String, Object> inv,
            LocalDate date,
            BigDecimal amount,
            String reason,
            String kind,
            String batch) {
        String id = id();
        s.db().update(
                        """
                        INSERT INTO customer_write_offs(id,tenant_id,number,invoice_id,customer_id,kind,batch_id,write_off_date,
                            amount,reason,created_by,updated_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        ReceivablesRules.number(s, a, "WO", "customer_write_offs"),
                        inv.get("id"),
                        inv.get("customer_id"),
                        kind,
                        batch,
                        date,
                        money(amount),
                        reason.strip(),
                        a.id(),
                        a.id());
        return id;
    }

    /** The tenant's invoice, locked (404 for another tenant's). */
    private Map<String, Object> invoice(Actor a, String id) {
        return s.one("SELECT * FROM customer_invoices WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
    }

    private Map<String, Object> locked(Actor a, String id) {
        s.one("SELECT id FROM customer_write_offs WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
        return writeOff(a, id);
    }

    private Map<String, Object> writeOff(Actor a, String id) {
        return s.one("""
                SELECT w.*,w.write_off_date::text AS write_off_date,i.number AS invoice_number,p.name AS customer,
                       i.status AS invoice_status,i.open_amount AS invoice_open
                FROM customer_write_offs w
                JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND i.id=w.invoice_id
                JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.customer_id
                WHERE w.tenant_id=? AND w.id=?""", a.tenant(), id);
    }

    private Map<String, Object> result(Actor a, String id) {
        var w = writeOff(a, id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", w.get("number"));
        out.put("status", w.get("status"));
        out.put("invoiceId", w.get("invoice_id"));
        out.put("amount", w.get("amount"));
        out.put("entryId", w.get("entry_id"));
        out.put("invoiceStatus", w.get("invoice_status"));
        out.put("invoiceOpen", w.get("invoice_open"));
        return out;
    }

    private static String summary(Map<String, Object> w) {
        return rs(dec(w.get("amount"))) + " of " + w.get("invoice_number") + " (" + w.get("customer") + ") on "
                + w.get("write_off_date") + " · " + w.get("reason");
    }

    private static String status(Map<String, Object> w) {
        return switch (str(w, "status")) {
            case "SUBMITTED" -> "awaiting approval";
            default -> str(w, "status").toLowerCase(java.util.Locale.ROOT);
        };
    }
}
