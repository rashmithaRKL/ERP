package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.ADVANCES;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;

import java.math.BigDecimal;
import java.time.LocalDate;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;

/**
 * V127: the customer receipt of an online payment a provider confirmed (Phase B4). The same receipt, allocation and
 * posting as {@link ReceiptService#record}, run inside the payment's own command (a provider notification has no
 * signed-in Finance user): Dr {@code settlementAccount} (ONLINE_PAYMENT_CLEARING) / Cr ACCOUNTS_RECEIVABLE for the part
 * applied to {@code invoiceId} and Cr CUSTOMER_ADVANCES for the rest. The caller holds the tenant lock.
 */
public final class OnlineReceipts {
    private OnlineReceipts() {}

    /** The receipt, its entry and how much of it paid the invoice (the rest is the customer's advance). */
    public record Recorded(String id, String number, String entryId, BigDecimal allocated) {}

    public static Recorded record(
            Store s,
            Actor a,
            String customerId,
            BigDecimal amount,
            LocalDate date,
            String method,
            String settlementAccount,
            String reference,
            String notes,
            String invoiceId) {
        require(amount.signum() > 0, "A receipt needs an amount above zero");
        require(method.matches(ReceivablesCommands.METHODS), "Unknown receipt method");
        s.openPeriod(a, date);
        var customer = ReceivablesRules.customer(s, a, customerId);
        var account = ReceivablesRules.postable(s, a, settlementAccount, "Settlement account");
        require(str(account, "type").equals("ASSET"), "Receive online payments into an asset account");
        BigDecimal allocated = BigDecimal.ZERO;
        if (invoiceId != null) {
            var inv = s.one("""
                    SELECT customer_id,status,open_amount FROM customer_invoices
                    WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE""", a.tenant(), invoiceId);
            require(customerId.equals(inv.get("customer_id")), "The invoice belongs to another customer");
            if (ReceivablesRules.OPEN.contains(str(inv, "status")))
                allocated = dec(inv.get("open_amount")).min(amount).max(BigDecimal.ZERO);
        }
        String id = id();
        String number = ReceivablesRules.number(s, a, "RCT", "customer_receipts");
        var postings = ReceivablesRules.postings();
        add(postings, settlementAccount, amount);
        add(postings, AR, allocated.negate());
        add(postings, ADVANCES, allocated.subtract(amount));
        String entry = ReceivablesRules.journal(
                s, a, number, "Online payment " + number + " from " + customer.get("name"), date, postings);
        s.db().update(
                        """
                        INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,settlement_account,
                            reference,notes,allocated_amount,entry_id,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        number,
                        customerId,
                        date,
                        amount,
                        method,
                        settlementAccount,
                        reference,
                        notes,
                        allocated,
                        entry,
                        a.id());
        if (allocated.signum() > 0) {
            s.db().update(
                            "INSERT INTO customer_receipt_allocations(id,tenant_id,receipt_id,invoice_id,kind,amount,allocated_on,entry_id,created_by) VALUES(?,?,?,?,'RECEIPT',?,?,?,?)",
                            id(),
                            a.tenant(),
                            id,
                            invoiceId,
                            allocated,
                            date,
                            entry,
                            a.id());
            ReceivablesRules.settle(s, a, invoiceId, allocated, BigDecimal.ZERO);
        }
        DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_RECEIPT, id);
        return new Recorded(id, number, entry, allocated);
    }

    /** The advance still unapplied and unrefunded on a receipt (what a refund of it may return). */
    public static BigDecimal refundable(Store s, Actor a, String receiptId) {
        var r = s.one(
                "SELECT status,unallocated_amount FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=?",
                a.tenant(),
                receiptId);
        return "POSTED".equals(r.get("status")) ? dec(r.get("unallocated_amount")) : BigDecimal.ZERO;
    }

    /** True when the receipt paid an invoice (some of it is allocated). */
    public static boolean allocated(Store s, Actor a, String receiptId) {
        var r = s.one(
                "SELECT allocated_amount FROM customer_receipts WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=?",
                a.tenant(),
                receiptId);
        return dec(r.get("allocated_amount")).signum() > 0;
    }
}
