package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;

/**
 * V84: the receivables documents of point-of-sale sales and returns, written inside the POS command's transaction (the
 * caller owns permission, idempotency, the period check and the one journal entry these documents point to). Static
 * helpers over the caller's {@link Store}, like {@code traceability.RecallHolds}.
 *
 * <ul>
 *   <li>A sale paid on account or with store credit becomes a posted invoice (one CHARGE line per applied tax code,
 *       income SALES_REVENUE) whose {@code entry_id} is the sale's entry; store credit is the customer's unapplied
 *       receipt advances applied to it oldest first (ADVANCE allocations, Dr CUSTOMER_ADVANCES / Cr
 *       ACCOUNTS_RECEIVABLE inside the sale's entry).
 *   <li>A refund to the account or to store credit is a new receipt advance (method OTHER, settlement account
 *       SALES_RETURNS, posted by the return's entry as Cr CUSTOMER_ADVANCES), applied to the sale's open invoice when
 *       the refund goes to the account.
 * </ul>
 *
 * The open balance of the customer ({@code customer_open_balance}) and the ledger (ACCOUNTS_RECEIVABLE −
 * CUSTOMER_ADVANCES) move by the same amounts.
 */
public final class PosReceivables {
    private PosReceivables() {}

    /** One CHARGE line of a POS invoice: the net and tax of the invoiced share of the sale under one tax code. */
    public record Share(String taxCodeId, BigDecimal net, BigDecimal tax) {}

    /** The customer's unapplied receipt advances dated on or before {@code date}. */
    public static BigDecimal advances(Store s, Actor a, String customerId, LocalDate date) {
        return dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(r.unallocated_amount),0) FROM customer_receipts r
                        WHERE r.tenant_id=? AND in_company(r.company_id) AND r.customer_id=? AND r.status='POSTED' AND r.receipt_date<=?
                          AND NOT EXISTS (SELECT 1 FROM pos_pickup_orders p WHERE p.tenant_id=r.tenant_id
                              AND p.advance_receipt_id=r.id AND p.status='OPEN')""", BigDecimal.class, a.tenant(), customerId, date));
    }

    /**
     * Posts the invoice of a POS sale (gross = the on-account and store-credit tenders) and returns its id. {@code
     * entryId} is the sale's journal entry, which already carries the receivable.
     */
    public static String invoice(
            Store s,
            Actor a,
            String customerId,
            String saleNumber,
            LocalDate date,
            String entryId,
            List<Share> shares) {
        var customer = ReceivablesRules.customer(s, a, customerId);
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        for (var sh : shares) {
            net = net.add(sh.net());
            tax = tax.add(sh.tax());
        }
        BigDecimal gross = net.add(tax);
        require(gross.signum() > 0, "Nothing to invoice");
        int days = customer.get("payment_days") == null ? 30 : ((Number) customer.get("payment_days")).intValue();
        String id = id();
        String number = ReceivablesRules.number(s, a, "INV", "customer_invoices");
        s.db().update(
                        """
                        INSERT INTO customer_invoices(id,tenant_id,number,customer_id,status,invoice_date,due_date,
                            customer_reference,notes,prices_include_tax,line_count,net_amount,tax_amount,gross_amount,
                            charges_net,created_by,updated_by)
                        VALUES(?,?,?,?,'DRAFT',?,?,?,?,false,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        number,
                        customerId,
                        date,
                        date.plusDays(Math.max(0, days)),
                        saleNumber,
                        "Point-of-sale receipt " + saleNumber,
                        shares.size(),
                        net,
                        tax,
                        gross,
                        net,
                        a.id(),
                        a.id());
        int no = 0;
        for (var sh : shares) {
            no++;
            s.db().update(
                            """
                            INSERT INTO customer_invoice_lines(id,tenant_id,invoice_id,line_no,kind,description,quantity,unit,
                                factor,unit_price,discount_pct,amount,net_amount,tax_amount,gross_amount,tax_code_id,
                                applied_tax_code_id,income_account)
                            VALUES(?,?,?,?,'CHARGE',?,1,'sale',1,?,0,?,?,?,?,?,?,'SALES_REVENUE')""",
                            id(),
                            a.tenant(),
                            id,
                            no,
                            "Point-of-sale receipt " + saleNumber,
                            sh.net(),
                            sh.net(),
                            sh.net(),
                            sh.tax(),
                            sh.net().add(sh.tax()),
                            sh.taxCodeId(),
                            sh.taxCodeId());
        }
        s.db().update(
                        "UPDATE customer_invoices SET status='POSTED',posted_by=?,posted_at=now(),entry_id=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                        a.id(),
                        entryId,
                        a.id(),
                        a.tenant(),
                        id);
        return id;
    }

    /**
     * Applies {@code amount} of the customer's advances (oldest receipt first) to the invoice; 409 when the advances
     * are not enough. The ADVANCE allocations point to {@code entryId}, which posts Dr CUSTOMER_ADVANCES.
     */
    public static void applyAdvances(
            Store s, Actor a, String customerId, String invoiceId, BigDecimal amount, LocalDate date, String entryId) {
        BigDecimal left = amount;
        for (var r : s.list("""
                SELECT r.id,r.number,r.unallocated_amount FROM customer_receipts r
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.customer_id=? AND r.status='POSTED' AND r.unallocated_amount>0 AND r.receipt_date<=?
                  AND NOT EXISTS (SELECT 1 FROM pos_pickup_orders p WHERE p.tenant_id=r.tenant_id
                      AND p.advance_receipt_id=r.id AND p.status='OPEN')
                ORDER BY r.receipt_date,r.created_at,r.id FOR UPDATE OF r""", a.tenant(), customerId, date)) {
            if (left.signum() <= 0) break;
            BigDecimal take = left.min(dec(r.get("unallocated_amount")));
            allocate(s, a, str(r, "id"), invoiceId, take, date, entryId);
            left = left.subtract(take);
        }
        require(left.signum() <= 0, "The customer's store credit is not enough for this payment");
    }

    /** Records a cash advance already posted by a pickup booking's till journal. */
    public static String recordPickupAdvance(
            Store s, Actor a, String customerId, BigDecimal amount, LocalDate date, String reference, String entryId) {
        ReceivablesRules.customer(s, a, customerId);
        String id = id();
        s.db().update(
                        """
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                    settlement_account,reference,notes,entry_id,created_by)
                VALUES(?,?,?,?,?,?,'CASH','POS_CASH',?,?,?,?)
                """,
                        id,
                        a.tenant(),
                        ReceivablesRules.number(s, a, "RCT", "customer_receipts"),
                        customerId,
                        date,
                        amount,
                        reference,
                        "Point-of-sale pickup advance " + reference,
                        entryId,
                        a.id());
        DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_RECEIPT, id);
        return id;
    }

    /** Applies the booked receipt to its collection sale, ahead of any general store credit. */
    public static void applyPickupAdvance(
            Store s,
            Actor a,
            String receiptId,
            String customerId,
            String invoiceId,
            BigDecimal amount,
            LocalDate date,
            String entryId) {
        var receipt = s.one("""
                SELECT status,customer_id,unallocated_amount,receipt_date FROM customer_receipts
                WHERE tenant_id=? AND in_company(customer_receipts.company_id) AND id=? FOR UPDATE
                """, a.tenant(), receiptId);
        require(
                "POSTED".equals(receipt.get("status"))
                        && customerId.equals(receipt.get("customer_id"))
                        && dec(receipt.get("unallocated_amount")).compareTo(amount) >= 0
                        && !date.isBefore(LocalDate.parse(str(receipt, "receipt_date"))),
                "The pickup advance is unavailable on this sale date");
        allocate(s, a, receiptId, invoiceId, amount, date, entryId);
    }

    static void requireAvailableAdvance(Store s, Actor a, String receiptId) {
        require(
                s.list("""
                SELECT 1 FROM pos_pickup_orders WHERE tenant_id=? AND advance_receipt_id=? AND status='OPEN'
                """, a.tenant(), receiptId).isEmpty(),
                "This advance is held for an open pickup order. Collect or cancel the pickup first");
    }

    static boolean isPickupAdvance(Store s, Actor a, String receiptId) {
        return !s.list(
                        "SELECT 1 FROM pos_pickup_orders WHERE tenant_id=? AND advance_receipt_id=?",
                        a.tenant(),
                        receiptId)
                .isEmpty();
    }

    /**
     * Records a POS refund as a receipt advance of the customer ({@code amount}, method OTHER, settlement account
     * SALES_RETURNS, posted by {@code entryId}) and, when {@code invoiceId} is given, applies it to that invoice up to
     * its open amount. Returns the receipt id.
     */
    public static String refundAdvance(
            Store s,
            Actor a,
            String customerId,
            BigDecimal amount,
            LocalDate date,
            String reference,
            String entryId,
            String invoiceId) {
        ReceivablesRules.customer(s, a, customerId);
        String id = id();
        s.db().update(
                        """
                        INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                            settlement_account,reference,notes,entry_id,created_by)
                        VALUES(?,?,?,?,?,?,'OTHER','SALES_RETURNS',?,?,?,?)""",
                        id,
                        a.tenant(),
                        ReceivablesRules.number(s, a, "RCT", "customer_receipts"),
                        customerId,
                        date,
                        amount,
                        reference,
                        "Point-of-sale refund " + reference,
                        entryId,
                        a.id());
        DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_RECEIPT, id);
        if (invoiceId != null) {
            var inv = s.one(
                    "SELECT status,open_amount FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    invoiceId);
            BigDecimal open = dec(inv.get("open_amount"));
            if (ReceivablesRules.OPEN.contains(str(inv, "status")) && open.signum() > 0)
                allocate(s, a, id, invoiceId, amount.min(open), date, entryId);
        }
        return id;
    }

    /** The open amount of an invoice still owed (zero once settled or credited). */
    public static BigDecimal open(Store s, Actor a, String invoiceId) {
        var inv = s.one(
                "SELECT status,open_amount FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=?",
                a.tenant(),
                invoiceId);
        return ReceivablesRules.OPEN.contains(str(inv, "status")) ? dec(inv.get("open_amount")) : BigDecimal.ZERO;
    }

    private static void allocate(
            Store s, Actor a, String receiptId, String invoiceId, BigDecimal amount, LocalDate date, String entryId) {
        s.one(
                "SELECT id FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                invoiceId);
        s.db().update("""
                        INSERT INTO customer_receipt_allocations(id,tenant_id,receipt_id,invoice_id,kind,amount,allocated_on,
                                                                 entry_id,created_by)
                        VALUES(?,?,?,?,'ADVANCE',?,?,?,?)""", id(), a.tenant(), receiptId, invoiceId, amount, date, entryId, a.id());
        s.db().update(
                        "UPDATE customer_receipts SET allocated_amount=allocated_amount+? WHERE tenant_id=? AND id=?",
                        amount,
                        a.tenant(),
                        receiptId);
        ReceivablesRules.settle(s, a, invoiceId, amount, BigDecimal.ZERO);
    }
}
