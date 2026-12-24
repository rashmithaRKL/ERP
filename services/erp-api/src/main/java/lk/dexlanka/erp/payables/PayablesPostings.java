package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.tax.TaxService;
import org.springframework.stereotype.Component;

/**
 * The payables postings that procurement delegates to (V27): input tax of supplier invoices and the payables side of
 * supplier returns. Public for {@code procurement.SupplierInvoiceService} and {@code procurement.SupplierReturnService};
 * not transactional — every method runs inside the calling command's transaction (after its tenant lock, permission
 * and period checks).
 *
 * <p>Tax rules: invoices are entered net of tax ({@code pricesIncludeTax = false}), calculated by {@link
 * TaxService#calculate} (direction INPUT, the invoice date, the supplier). Tax of a tax-registered supplier is
 * recoverable: it is recorded in the tax register ({@link TaxService#record}) and posted Dr the code's input account
 * (normally INPUT_TAX) / Cr ACCOUNTS_PAYABLE. Tax charged by a supplier that is not tax-registered cannot be claimed: it
 * is added to the cost (Dr the line's cost account — PURCHASE_PRICE_VARIANCE for a matched purchase-order invoice, the
 * expense account otherwise / Cr ACCOUNTS_PAYABLE) and is not recorded in the register, so the VAT return never
 * claims it. Exempt and zero-rated lines are recorded with zero tax.
 */
@Component
public class PayablesPostings {
    static final String PRICE_VARIANCE = "PURCHASE_PRICE_VARIANCE";

    private final Store s;
    private final TaxService taxes;
    private final PayablesRules rules;

    PayablesPostings(Store s, TaxService taxes, PayablesRules rules) {
        this.s = s;
        this.taxes = taxes;
        this.rules = rules;
    }

    /**
     * The tax of a document's lines. {@code recoverable} is false when tax is due and the supplier is not
     * tax-registered; {@code nonRecoverable} is then the whole tax.
     */
    public record TaxPlan(
            TaxService.Result result,
            boolean recoverable,
            BigDecimal tax,
            BigDecimal nonRecoverable,
            Map<Integer, BigDecimal> lineTax,
            Map<Integer, String> lineCode) {
        public BigDecimal tax(int lineNo) {
            return lineTax.getOrDefault(lineNo, BigDecimal.ZERO);
        }

        public String code(int lineNo) {
            return lineCode.get(lineNo);
        }

        public List<String> warnings() {
            return result.warnings();
        }
    }

    /** Calculates the input tax of a supplier document dated {@code date} (prices net of tax). */
    public TaxPlan plan(Actor a, String supplierId, LocalDate date, List<TaxService.LineInput> lines) {
        var result = taxes.calculate(a, new TaxService.Document("INPUT", date, supplierId, false, lines));
        var registered = Boolean.TRUE.equals(
                s.one("SELECT tax_registered FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId)
                        .get("tax_registered"));
        return plan(result, registered || result.tax().signum() == 0);
    }

    /** A plan for an already calculated result with the given recoverability. */
    static TaxPlan plan(TaxService.Result result, boolean recoverable) {
        var lineTax = new HashMap<Integer, BigDecimal>();
        var lineCode = new HashMap<Integer, String>();
        for (var l : result.lines()) {
            lineTax.put(l.lineNo(), l.tax());
            if (l.taxCodeId() != null) lineCode.put(l.lineNo(), l.taxCodeId());
        }
        BigDecimal tax = result.tax();
        return new TaxPlan(result, recoverable, tax, recoverable ? BigDecimal.ZERO : tax, lineTax, lineCode);
    }

    /**
     * Records and posts a plan's tax for a source document. Positive tax (an invoice) posts Dr input account (or the
     * line's cost account when not recoverable) / Cr ACCOUNTS_PAYABLE; negative tax (a debit note) the reverse.
     * {@code costAccount} gives each line's cost account. Returns the journal entry id, or null when there is no tax.
     */
    public String post(
            Actor a,
            TaxPlan plan,
            String sourceType,
            String sourceId,
            String sourceNumber,
            String reference,
            String description,
            java.util.function.IntFunction<String> costAccount) {
        var coded = plan.result().lines().stream()
                .filter(l -> l.taxCodeId() != null)
                .toList();
        if (coded.isEmpty()) return null;
        LocalDate today = Store.today();
        if (plan.recoverable()) {
            var r = plan.result();
            var recorded = new TaxService.Result(
                    r.currency(),
                    r.scale(),
                    r.date(),
                    r.direction(),
                    r.partnerId(),
                    r.pricesIncludeTax(),
                    r.rounding(),
                    coded,
                    r.codes(),
                    r.net(),
                    r.tax(),
                    r.gross(),
                    r.warnings());
            taxes.record(a, new TaxService.Source(sourceType, sourceId, sourceNumber, today, recorded));
        }
        // Tax per account: input accounts when recoverable, the lines' cost accounts otherwise.
        var byAccount = new LinkedHashMap<String, BigDecimal>();
        for (var l : coded) {
            if (l.tax().signum() == 0) continue;
            String account = plan.recoverable() ? l.accountCode() : costAccount.apply(l.lineNo());
            byAccount.merge(account, l.tax(), BigDecimal::add);
        }
        BigDecimal total = byAccount.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() == 0) return null;
        var lines = new ArrayList<Store.JournalLine>();
        for (var e : byAccount.entrySet()) {
            if (plan.recoverable()) rules.account(a, e.getKey(), null, "The tax code's input account");
            BigDecimal amount = money(e.getValue());
            if (amount.signum() > 0) lines.add(new Store.JournalLine(e.getKey(), amount, BigDecimal.ZERO, null));
            else if (amount.signum() < 0)
                lines.add(new Store.JournalLine(e.getKey(), BigDecimal.ZERO, amount.negate(), null));
        }
        if (total.signum() > 0)
            lines.add(new Store.JournalLine("ACCOUNTS_PAYABLE", BigDecimal.ZERO, money(total), null));
        else lines.add(new Store.JournalLine("ACCOUNTS_PAYABLE", money(total.negate()), BigDecimal.ZERO, null));
        return s.journal(a, reference, description, today, Store.SYSTEM, null, lines);
    }

    /**
     * The payables side of a supplier return ({@code procurement.SupplierReturnService}, inside its transaction): when
     * part of the returned quantity was already invoiced ({@code payableAmount} > 0, credited to RAW_INVENTORY by the
     * return itself), records a RETURN debit note for it, adds its tax part (the tax code of the receipt's last
     * invoice line, as a negative tax line; Dr ACCOUNTS_PAYABLE / Cr the input account, or the price variance when that
     * invoice's tax was not recoverable) and applies the debit note to the receipt's open invoices, newest first.
     * Returns the tax part (zero when none).
     */
    public BigDecimal supplierReturn(
            Actor a,
            String returnId,
            String returnNumber,
            String receiptId,
            String supplierId,
            String itemId,
            BigDecimal payableAmount,
            String supplierReference,
            String reason) {
        if (payableAmount.signum() <= 0) return BigDecimal.ZERO;
        LocalDate today = Store.today();
        var invoiced = s.list("""
                SELECT l.tax_code_id,si.id AS invoice_id,si.number,si.non_recoverable_tax,c.active
                FROM supplier_invoice_lines l
                JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.invoice_id
                LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.receipt_id=?
                ORDER BY si.created_at DESC,si.id DESC,l.line_no DESC""", a.tenant(), receiptId);
        TaxPlan plan = null;
        if (!invoiced.isEmpty()) {
            var last = invoiced.getFirst();
            if (last.get("tax_code_id") != null && Boolean.TRUE.equals(last.get("active"))) {
                var result = taxes.calculate(
                        a,
                        new TaxService.Document(
                                "INPUT",
                                today,
                                supplierId,
                                false,
                                List.of(new TaxService.LineInput(
                                        1,
                                        itemId,
                                        BigDecimal.ONE.negate(),
                                        payableAmount,
                                        null,
                                        str(last, "tax_code_id")))));
                plan = plan(result, dec(last.get("non_recoverable_tax")).signum() == 0);
            }
        }
        BigDecimal tax = plan == null ? BigDecimal.ZERO : plan.tax().negate();
        String id = Store.id();
        s.db().update(
                        """
                        INSERT INTO supplier_debit_notes(id,tenant_id,number,kind,supplier_id,supplier_return_id,note_date,
                            supplier_reference,reason,account,net_amount,tax_amount,non_recoverable_tax,created_by)
                        VALUES(?,?,?,'RETURN',?,?,?,?,?,'RAW_INVENTORY',?,?,?,?)""",
                        id,
                        a.tenant(),
                        returnNumber,
                        supplierId,
                        returnId,
                        today,
                        truncate(supplierReference, 80),
                        truncate(reason, 400),
                        payableAmount,
                        tax,
                        plan == null || plan.recoverable() ? BigDecimal.ZERO : tax,
                        a.id());
        if (plan != null && tax.signum() != 0)
            post(
                    a,
                    plan,
                    "SUPPLIER_DEBIT_NOTE",
                    id,
                    returnNumber,
                    returnNumber,
                    "Input tax on supplier return " + returnNumber,
                    line -> PRICE_VARIANCE);
        DocumentSnapshots.capture(s, a, DocumentSnapshots.SUPPLIER_DEBIT_NOTE, id);
        // Apply to the receipt's invoices that are still open, newest first; any rest stays open on the supplier.
        BigDecimal rest = payableAmount.add(tax);
        for (var inv :
                invoiced.stream().map(r -> str(r, "invoice_id")).distinct().toList()) {
            if (rest.signum() <= 0) break;
            var invoice = rules.invoice(a, inv);
            BigDecimal amount = rest.min(dec(invoice.get("open_amount")));
            if (amount.signum() <= 0) continue;
            allocate(a, supplierId, inv, "DEBIT_NOTE", null, id, amount, today, null);
            rest = rest.subtract(amount);
        }
        return tax;
    }

    /** Inserts one allocation row (the database refuses one beyond an open amount). */
    void allocate(
            Actor a,
            String supplierId,
            String invoiceId,
            String sourceType,
            String paymentId,
            String debitNoteId,
            BigDecimal amount,
            LocalDate date,
            String entryId) {
        s.db().update(
                        """
                        INSERT INTO payable_allocations(id,tenant_id,supplier_id,invoice_id,source_type,payment_id,debit_note_id,
                            amount,allocation_date,entry_id,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                        Store.id(),
                        a.tenant(),
                        supplierId,
                        invoiceId,
                        sourceType,
                        paymentId,
                        debitNoteId,
                        money(amount),
                        date,
                        entryId,
                        a.id());
    }

    /** A proportional share: {@code amount × part / whole}, at 6 decimals. */
    static BigDecimal share(BigDecimal amount, BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? BigDecimal.ZERO : amount.multiply(part).divide(whole, 6, RoundingMode.HALF_UP);
    }

    private static String truncate(String value, int max) {
        String v = value == null ? "" : value.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }

    static void requirePositive(BigDecimal amount, String message) {
        require(amount != null && amount.signum() > 0, message);
    }
}
