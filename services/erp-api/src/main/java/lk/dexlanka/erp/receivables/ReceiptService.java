package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.ADVANCES;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.BANK;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;
import static lk.dexlanka.erp.receivables.ReceivablesRules.blankToNull;
import static lk.dexlanka.erp.receivables.ReceivablesRules.rs;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cash receipts (V26, FINANCE/ADMIN): a receipt is posted when recorded (Dr the settlement account / Cr
 * ACCOUNTS_RECEIVABLE for the part allocated to open invoices and CUSTOMER_ADVANCES for the rest), its advance can be
 * applied to open invoices later (Dr CUSTOMER_ADVANCES / Cr ACCOUNTS_RECEIVABLE), and a reversal (a bounced cheque)
 * reopens every invoice it paid (Dr ACCOUNTS_RECEIVABLE and CUSTOMER_ADVANCES / Cr the settlement account). Allocation
 * history is append-only: a reversal adds negative rows.
 */
@Service
public class ReceiptService {
    private final Store s;

    private final BackdatingControl backdating;

    ReceiptService(Store s, BackdatingControl backdating) {
        this.s = s;
        this.backdating = backdating;
    }

    /** A validated allocation to one locked invoice. */
    private record Applied(Map<String, Object> invoice, BigDecimal amount) {}

    @Transactional
    public Map<String, Object> record(Actor a, ReceivablesCommands.Receipt c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "receipt", c, () -> {
            LocalDate date = ReceivablesRules.date(c.receiptDate(), "receipt date");
            ReceivablesRules.notFuture(date, "A receipt");
            s.openPeriod(a, date);
            var customer = ReceivablesRules.customer(s, a, c.customerId());
            String account =
                    c.settlementAccount() == null || c.settlementAccount().isBlank()
                            ? BANK
                            : c.settlementAccount().strip();
            var acc = ReceivablesRules.postable(s, a, account, "Settlement account");
            require(
                    str(acc, "type").equals("ASSET") && !account.equals(AR),
                    "Receive into a bank, cash or other asset account (not " + account + ")");
            var applied = allocations(a, c.customerId(), date, c.amount(), c.allocations());
            BigDecimal allocated = total(applied);
            String id = id();
            String number = ReceivablesRules.number(s, a, "RCT", "customer_receipts");
            var postings = ReceivablesRules.postings();
            add(postings, account, c.amount());
            add(postings, AR, allocated.negate());
            add(postings, ADVANCES, allocated.subtract(c.amount()));
            backdating.authorise(a, BackdatingDocument.CUSTOMER_RECEIPT, c.customerId(), date, number);
            String entry = ReceivablesRules.journal(
                    s, a, number, "Receipt " + number + " from " + customer.get("name"), date, postings);
            s.db().update(
                            """
                            INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,settlement_account,
                                reference,notes,allocated_amount,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            c.customerId(),
                            date,
                            c.amount(),
                            c.method(),
                            account,
                            blankToNull(c.reference()),
                            c.notes() == null ? "" : c.notes().strip(),
                            allocated,
                            entry,
                            a.id());
            apply(a, id, "RECEIPT", date, entry, applied);
            DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_RECEIPT, id);
            BigDecimal advance = c.amount().subtract(allocated);
            s.audit(
                    a,
                    "RECEIPT_POSTED",
                    number,
                    rs(c.amount()) + " from " + customer.get("name") + " by "
                            + c.method().toLowerCase(java.util.Locale.ROOT).replace('_', ' ')
                            + " into " + account + describe(applied)
                            + (advance.signum() > 0 ? " · advance " + rs(advance) : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "POSTED");
            out.put("allocated_amount", allocated);
            out.put("unallocated_amount", advance);
            out.put("allocations", rows(applied));
            out.put("entryId", entry);
            return out;
        });
    }

    /** Applies (part of) a receipt's unallocated advance to open invoices on {@code date}. */
    @Transactional
    public Map<String, Object> allocate(Actor a, String id, ReceivablesCommands.Apply c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "receipt-apply:" + id, c, () -> {
            PosReceivables.requireAvailableAdvance(s, a, id);
            var r = locked(a, id);
            require(str(r, "status").equals("POSTED"), "Receipt " + r.get("number") + " is reversed");
            BigDecimal available = dec(r.get("unallocated_amount"));
            require(available.signum() > 0, "Receipt " + r.get("number") + " has no unallocated amount left");
            LocalDate date = ReceivablesRules.date(c.date(), "allocation date");
            LocalDate receiptDate = LocalDate.parse(String.valueOf(r.get("receipt_date")));
            require(
                    !date.isBefore(receiptDate),
                    "An advance cannot be applied before its receipt (" + receiptDate + ")");
            ReceivablesRules.notFuture(date, "An allocation");
            s.openPeriod(a, date);
            var applied = allocations(a, str(r, "customer_id"), date, available, c.allocations());
            require(!applied.isEmpty(), "There is no open invoice to apply the advance to");
            BigDecimal amount = total(applied);
            var postings = ReceivablesRules.postings();
            add(postings, ADVANCES, amount);
            add(postings, AR, amount.negate());
            String number = str(r, "number");
            backdating.authorise(a, BackdatingDocument.RECEIPT_ALLOCATION, id, date, number);
            String entry = ReceivablesRules.journal(
                    s, a, number, "Advance of receipt " + number + " applied to invoices", date, postings);
            apply(a, id, "ADVANCE", date, entry, applied);
            s.db().update(
                            "UPDATE customer_receipts SET allocated_amount=allocated_amount+? WHERE tenant_id=? AND id=?",
                            amount,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "RECEIPT_ALLOCATED",
                    number,
                    "Advance of " + rs(amount) + " applied on " + date + describe(applied));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("allocated", amount);
            out.put("unallocated_amount", available.subtract(amount));
            out.put("allocations", rows(applied));
            out.put("entryId", entry);
            return out;
        });
    }

    /** Reverses a receipt on {@code date}: its allocations are undone (the invoices reopen) and the cash is credited. */
    @Transactional
    public Map<String, Object> reverse(Actor a, String id, ReceivablesCommands.Reverse c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "receipt-reverse:" + id, c, () -> {
            require(
                    !PosReceivables.isPickupAdvance(s, a, id),
                    "Use a customer refund for an available pickup advance so the till cash history is preserved");
            var r = locked(a, id);
            String number = str(r, "number");
            require(str(r, "status").equals("POSTED"), "Receipt " + number + " is already reversed");
            require(
                    dec(r.get("refunded_amount")).signum() == 0,
                    "Receipt " + number + " has refunds of its advance; reverse the refunds first");
            LocalDate date = ReceivablesRules.date(c.date(), "reversal date");
            var latest = s.one(
                    "SELECT GREATEST(r.receipt_date,(SELECT MAX(allocated_on) FROM customer_receipt_allocations x WHERE x.tenant_id=r.tenant_id AND in_company(x.company_id) AND x.receipt_id=r.id)) AS d FROM customer_receipts r WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=?",
                    a.tenant(),
                    id);
            LocalDate earliest = LocalDate.parse(String.valueOf(latest.get("d")));
            require(!date.isBefore(earliest), "Date the reversal on or after " + earliest);
            ReceivablesRules.notFuture(date, "A reversal");
            s.openPeriod(a, date);
            var open = s.list("""
                    SELECT x.invoice_id,SUM(x.amount) AS amount
                    FROM customer_receipt_allocations x
                    WHERE x.tenant_id=? AND in_company(x.company_id) AND x.receipt_id=?
                    GROUP BY x.invoice_id HAVING SUM(x.amount)>0""", a.tenant(), id);
            var reopened = new ArrayList<Applied>();
            for (var row : open) {
                var inv = s.one(
                        "SELECT * FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                        a.tenant(),
                        row.get("invoice_id"));
                reopened.add(new Applied(inv, dec(row.get("amount"))));
            }
            BigDecimal allocated = total(reopened);
            BigDecimal amount = dec(r.get("amount"));
            String account = str(r, "settlement_account");
            var postings = ReceivablesRules.postings();
            add(postings, AR, allocated);
            add(postings, ADVANCES, amount.subtract(allocated));
            add(postings, account, amount.negate());
            backdating.authorise(a, BackdatingDocument.RECEIPT_REVERSAL, id, date, number);
            String entry = ReceivablesRules.journal(
                    s,
                    a,
                    number,
                    "Receipt " + number + " reversed: " + c.reason().strip(),
                    date,
                    postings);
            for (var x : reopened) {
                s.db().update(
                                "INSERT INTO customer_receipt_allocations(id,tenant_id,receipt_id,invoice_id,kind,amount,allocated_on,entry_id,created_by) VALUES(?,?,?,?,'REVERSAL',?,?,?,?)",
                                id(),
                                a.tenant(),
                                id,
                                x.invoice().get("id"),
                                x.amount().negate(),
                                date,
                                entry,
                                a.id());
                ReceivablesRules.settle(s, a, str(x.invoice(), "id"), x.amount().negate(), BigDecimal.ZERO);
            }
            s.db().update(
                            "UPDATE customer_receipts SET status='REVERSED',allocated_amount=0,reversed_on=?,reversal_reason=?,reversed_by=?,reversed_at=now(),reversal_entry_id=? WHERE tenant_id=? AND id=?",
                            date,
                            c.reason().strip(),
                            a.id(),
                            entry,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "RECEIPT_REVERSED",
                    number,
                    rs(amount) + " reversed on " + date + ": " + c.reason().strip()
                            + (reopened.isEmpty()
                                    ? ""
                                    : " · reopened "
                                            + reopened.stream()
                                                    .map(x -> str(x.invoice(), "number"))
                                                    .collect(Collectors.joining(", "))));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "REVERSED");
            out.put(
                    "reopened",
                    reopened.stream().map(x -> x.invoice().get("number")).toList());
            out.put("entryId", entry);
            return out;
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    /**
     * Validates explicit allocations (each an open posted invoice of the customer dated on or before {@code date}, at
     * most its open amount, together at most {@code available}) or, when {@code requested} is null, allocates oldest
     * due first.
     */
    private List<Applied> allocations(
            Actor a,
            String customerId,
            LocalDate date,
            BigDecimal available,
            List<ReceivablesCommands.Allocation> requested) {
        var out = new ArrayList<Applied>();
        if (requested == null) {
            BigDecimal left = available;
            for (var inv : ReceivablesRules.openInvoices(s, a, customerId, date)) {
                if (left.signum() <= 0) break;
                BigDecimal take = dec(inv.get("open_amount")).min(left);
                out.add(new Applied(inv, take));
                left = left.subtract(take);
            }
            return out;
        }
        var seen = new HashSet<String>();
        BigDecimal sum = BigDecimal.ZERO;
        for (var al : requested) {
            var inv = s.one(
                    "SELECT * FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    al.invoiceId());
            String number = str(inv, "number");
            require(seen.add(al.invoiceId()), "Invoice " + number + " is allocated twice");
            require(str(inv, "customer_id").equals(customerId), "Invoice " + number + " belongs to another customer");
            require(
                    ReceivablesRules.OPEN.contains(str(inv, "status")),
                    "Invoice " + number + " has no open amount to pay");
            require(
                    !LocalDate.parse(String.valueOf(inv.get("invoice_date"))).isAfter(date),
                    "Invoice " + number + " is dated after " + date);
            BigDecimal open = dec(inv.get("open_amount"));
            require(
                    al.amount().compareTo(open) <= 0,
                    "The allocation to " + number + " (" + rs(al.amount()) + ") is more than its open amount ("
                            + rs(open) + ")");
            sum = sum.add(al.amount());
            out.add(new Applied(inv, al.amount()));
        }
        require(
                sum.compareTo(available) <= 0,
                "The allocations (" + rs(sum) + ") are more than the amount available (" + rs(available) + ")");
        return out;
    }

    private void apply(Actor a, String receiptId, String kind, LocalDate date, String entry, List<Applied> applied) {
        for (var x : applied) {
            s.db().update(
                            "INSERT INTO customer_receipt_allocations(id,tenant_id,receipt_id,invoice_id,kind,amount,allocated_on,entry_id,created_by) VALUES(?,?,?,?,?,?,?,?,?)",
                            id(),
                            a.tenant(),
                            receiptId,
                            x.invoice().get("id"),
                            kind,
                            x.amount(),
                            date,
                            entry,
                            a.id());
            ReceivablesRules.settle(s, a, str(x.invoice(), "id"), x.amount(), BigDecimal.ZERO);
        }
    }

    private static BigDecimal total(List<Applied> applied) {
        return applied.stream().map(Applied::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String describe(List<Applied> applied) {
        if (applied.isEmpty()) return "";
        return " · "
                + applied.stream()
                        .map(x -> x.invoice().get("number") + " " + rs(x.amount()))
                        .collect(Collectors.joining(", "));
    }

    private static List<Map<String, Object>> rows(List<Applied> applied) {
        var out = new ArrayList<Map<String, Object>>();
        for (var x : applied) {
            var row = new LinkedHashMap<String, Object>();
            row.put("invoice_id", x.invoice().get("id"));
            row.put("number", x.invoice().get("number"));
            row.put("amount", x.amount());
            out.add(row);
        }
        return out;
    }
}
