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
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.tax.TaxService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Supplier invoices without a purchase order (services, utilities) and supplier debit notes (V27; FINANCE and ADMIN).
 *
 * <p>An expense invoice ({@code SINV-…}, kind EXPENSE, status POSTED) posts one entry: Dr each line's expense account
 * (net) / Cr ACCOUNTS_PAYABLE, then its tax through {@link PayablesPostings} (recoverable: Dr INPUT_TAX; otherwise added
 * to the lines' expense accounts). A price-allowance debit note ({@code DN-…}) against a posted invoice is never more
 * than the invoice's open amount: Dr ACCOUNTS_PAYABLE / Cr the invoice's cost account (PURCHASE_PRICE_VARIANCE for a
 * purchase-order invoice, the first expense account otherwise) and the tax (a negative tax line, Cr INPUT_TAX), and it
 * settles that much of the invoice. A RETURN debit note's open rest can be applied to other open invoices later.
 */
@Service
public class PayableInvoiceService {
    private final Store s;
    private final PayablesRules rules;
    private final PayablesPostings postings;

    PayableInvoiceService(Store s, PayablesRules rules, PayablesPostings postings) {
        this.s = s;
        this.rules = rules;
        this.postings = postings;
    }

    @Transactional
    public Map<String, Object> createExpense(Actor a, PayablesCommands.ExpenseInvoice c, String key) {
        a.allow(FINANCE);
        LocalDate invoiceDate = PayablesRules.date(c.invoiceDate(), "invoice date");
        LocalDate dueOverride = PayablesRules.optionalDate(c.dueDate(), "due date");
        return s.once(a, key, "expense-invoice", c, () -> {
            s.openPeriod(a);
            var supplier = rules.activeSupplier(a, c.supplierId());
            String reference = c.supplierReference().strip();
            rules.uniqueReference(a, c.supplierId(), reference);
            LocalDate due = dueOverride != null
                    ? dueOverride
                    : invoiceDate.plusDays(((Number) supplier.get("payment_days")).longValue());
            require(!due.isBefore(invoiceDate), "The due date cannot be before the invoice date");
            var inputs = new ArrayList<TaxService.LineInput>();
            int no = 0;
            for (var l : c.lines()) {
                rules.account(a, l.account().strip(), "EXPENSE", "Expense account");
                inputs.add(new TaxService.LineInput(
                        ++no, null, BigDecimal.ONE, l.amount(), null, PayablesRules.blankToNull(l.taxCodeId())));
            }
            var tax = postings.plan(a, c.supplierId(), invoiceDate, inputs);
            BigDecimal net = money(c.lines().stream()
                    .map(PayablesCommands.ExpenseLine::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            String id = Store.id();
            String number = rules.number(a, "supplier_invoices", "SINV");
            String firstAccount = c.lines().getFirst().account().strip();
            s.db().update(
                            """
                            INSERT INTO supplier_invoices(id,tenant_id,number,kind,supplier_id,supplier_reference,invoice_date,
                                due_date,amount,matched_amount,price_variance,status,notes,created_by,tax_amount,non_recoverable_tax,
                                expense_account)
                            VALUES(?,?,?,'EXPENSE',?,?,?,?,?,?,0,'POSTED',?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            c.supplierId(),
                            reference,
                            invoiceDate,
                            due,
                            net,
                            net,
                            PayablesRules.text(c.notes()),
                            a.id(),
                            tax.tax(),
                            tax.nonRecoverable(),
                            firstAccount);
            var journal = new ArrayList<Store.JournalLine>();
            var byAccount = new LinkedHashMap<String, BigDecimal>();
            no = 0;
            for (var l : c.lines()) {
                no++;
                s.db().update(
                                """
                                INSERT INTO supplier_invoice_expense_lines(id,tenant_id,invoice_id,line_no,description,account,amount,
                                    tax_code_id,tax_amount)
                                VALUES(?,?,?,?,?,?,?,?,?)""",
                                Store.id(),
                                a.tenant(),
                                id,
                                no,
                                l.description().strip(),
                                l.account().strip(),
                                money(l.amount()),
                                tax.code(no),
                                tax.tax(no));
                byAccount.merge(l.account().strip(), money(l.amount()), BigDecimal::add);
            }
            byAccount.forEach(
                    (account, amount) -> journal.add(new Store.JournalLine(account, amount, BigDecimal.ZERO, null)));
            journal.add(new Store.JournalLine("ACCOUNTS_PAYABLE", BigDecimal.ZERO, net, null));
            s.journal(
                    a,
                    reference,
                    "Supplier invoice " + reference + " from " + supplier.get("name"),
                    Store.today(),
                    Store.SYSTEM,
                    null,
                    journal);
            var accounts = c.lines().stream().map(l -> l.account().strip()).toList();
            postings.post(
                    a,
                    tax,
                    "SUPPLIER_INVOICE",
                    id,
                    number,
                    reference,
                    "Input tax on supplier invoice " + reference + " from " + supplier.get("name"),
                    line -> accounts.get(line - 1));
            DocumentSnapshots.capture(s, a, DocumentSnapshots.SUPPLIER_INVOICE, id);
            s.audit(
                    a,
                    "SUPPLIER_INVOICE_POSTED",
                    number,
                    "Supplier invoice " + reference + " from " + supplier.get("name") + " dated " + invoiceDate
                            + " · " + c.lines().size() + (c.lines().size() == 1 ? " line" : " lines") + " · net "
                            + rupees(net)
                            + (tax.tax().signum() != 0
                                    ? " + tax " + rupees(tax.tax())
                                            + (tax.nonRecoverable().signum() != 0 ? " (not recoverable)" : "")
                                    : "")
                            + " · due " + due);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", "POSTED");
            out.put("amount", net);
            out.put("taxAmount", tax.tax());
            out.put("nonRecoverableTax", tax.nonRecoverable());
            out.put("totalAmount", net.add(tax.tax()));
            out.put("dueDate", due.toString());
            out.put("taxWarnings", tax.warnings());
            return out;
        });
    }

    /** A price allowance against a posted invoice, never above its open amount. */
    @Transactional
    public Map<String, Object> debitNote(Actor a, String invoiceId, PayablesCommands.DebitNote c, String key) {
        a.allow(FINANCE);
        LocalDate noteDate = PayablesRules.optionalDate(c.noteDate(), "debit note date");
        return s.once(a, key, "debit-note:" + invoiceId, c, () -> {
            s.openPeriod(a);
            var invoice = rules.invoice(a, invoiceId);
            LocalDate date = noteDate == null ? Store.today() : noteDate;
            require(
                    !date.isBefore(PayablesRules.toDate(invoice.get("invoice_date"))),
                    "A debit note cannot be dated before its invoice");
            boolean purchaseOrder = invoice.get("kind").equals("PURCHASE_ORDER");
            String account = purchaseOrder ? PayablesPostings.PRICE_VARIANCE : str(invoice, "expense_account");
            String code = PayablesRules.blankToNull(c.taxCodeId());
            if (code == null) code = invoiceTaxCode(a, invoiceId, purchaseOrder);
            String supplierId = str(invoice, "supplier_id");
            TaxService.LineInput line =
                    new TaxService.LineInput(1, null, BigDecimal.ONE.negate(), c.amount(), null, code);
            PayablesPostings.TaxPlan tax = null;
            if (code != null) {
                var plan = postings.plan(a, supplierId, date, List.of(line));
                // The allowance follows the invoice: tax the invoice could not recover is not recovered back.
                tax = PayablesPostings.plan(
                        plan.result(), dec(invoice.get("non_recoverable_tax")).signum() == 0);
            }
            BigDecimal net = money(c.amount());
            BigDecimal taxAmount = tax == null ? BigDecimal.ZERO : tax.tax().negate();
            BigDecimal total = net.add(taxAmount);
            BigDecimal open = dec(invoice.get("open_amount"));
            require(
                    total.compareTo(open) <= 0,
                    "The debit note of " + rupees(total) + " is more than the " + rupees(open)
                            + " still open on invoice " + invoice.get("number"));
            String id = Store.id();
            String number = rules.number(a, "supplier_debit_notes", "DN");
            s.db().update(
                            """
                            INSERT INTO supplier_debit_notes(id,tenant_id,number,kind,supplier_id,invoice_id,note_date,supplier_reference,
                                reason,account,net_amount,tax_amount,non_recoverable_tax,created_by)
                            VALUES(?,?,?,'ALLOWANCE',?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            supplierId,
                            invoiceId,
                            date,
                            PayablesRules.text(c.supplierReference()),
                            c.reason().strip(),
                            account,
                            net,
                            taxAmount,
                            tax == null || tax.recoverable() ? BigDecimal.ZERO : taxAmount,
                            a.id());
            s.journal(
                    a,
                    number,
                    "Debit note " + number + " (price allowance) on supplier invoice "
                            + invoice.get("supplier_reference"),
                    Store.today(),
                    Store.SYSTEM,
                    null,
                    List.of(
                            new Store.JournalLine("ACCOUNTS_PAYABLE", net, BigDecimal.ZERO, null),
                            new Store.JournalLine(account, BigDecimal.ZERO, net, null)));
            if (tax != null)
                postings.post(
                        a,
                        tax,
                        "SUPPLIER_DEBIT_NOTE",
                        id,
                        number,
                        number,
                        "Input tax on debit note " + number,
                        l -> account);
            postings.allocate(a, supplierId, invoiceId, "DEBIT_NOTE", null, id, total, date, null);
            DocumentSnapshots.capture(s, a, DocumentSnapshots.SUPPLIER_DEBIT_NOTE, id);
            s.audit(
                    a,
                    "SUPPLIER_DEBIT_NOTE_POSTED",
                    number,
                    "Price allowance on " + invoice.get("number") + " (supplier invoice "
                            + invoice.get("supplier_reference") + "): net " + rupees(net)
                            + (taxAmount.signum() != 0 ? " + tax " + rupees(taxAmount) : "") + " · "
                            + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("netAmount", net);
            out.put("taxAmount", taxAmount);
            out.put("totalAmount", total);
            out.put("invoiceOpen", open.subtract(total));
            return out;
        });
    }

    /** Applies the open rest of a debit note (a supplier return's) to open invoices of the same supplier. */
    @Transactional
    public Map<String, Object> applyDebitNote(Actor a, String debitNoteId, PayablesCommands.Apply c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "debit-note-apply:" + debitNoteId, c, () -> {
            var note = s.one("""
                    SELECT n.*,n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                        WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0) AS open_amount
                    FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.id=?""", a.tenant(), debitNoteId);
            BigDecimal open = dec(note.get("open_amount"));
            BigDecimal total = applyTo(a, str(note, "supplier_id"), c.allocations(), open, "debit note");
            LocalDate today = Store.today();
            for (var l : c.allocations())
                postings.allocate(
                        a,
                        str(note, "supplier_id"),
                        l.invoiceId(),
                        "DEBIT_NOTE",
                        null,
                        debitNoteId,
                        l.amount(),
                        today,
                        null);
            s.audit(
                    a,
                    "SUPPLIER_DEBIT_NOTE_APPLIED",
                    str(note, "number"),
                    rupees(total) + " applied to " + invoiceNumbers(a, c.allocations()));
            return Map.of("id", debitNoteId, "applied", total, "open", open.subtract(total));
        });
    }

    /**
     * Validates allocations of a supplier credit of {@code available}: invoices of {@code supplierId}, each once, each
     * within its open amount, in total within the credit. Returns the total.
     */
    BigDecimal applyTo(
            Actor a, String supplierId, List<PayablesCommands.Allocation> lines, BigDecimal available, String what) {
        var seen = new HashSet<String>();
        BigDecimal total = BigDecimal.ZERO;
        for (var l : lines) {
            require(seen.add(l.invoiceId()), "Each invoice can appear only once");
            var invoice = rules.invoice(a, l.invoiceId());
            require(
                    invoice.get("supplier_id").equals(supplierId),
                    "Invoice " + invoice.get("number") + " belongs to another supplier");
            BigDecimal open = dec(invoice.get("open_amount"));
            require(
                    l.amount().compareTo(open) <= 0,
                    "Invoice " + invoice.get("number") + " has only " + rupees(open) + " open");
            total = total.add(l.amount());
        }
        require(
                total.compareTo(available) <= 0,
                "The allocations of " + rupees(total) + " are more than the " + rupees(available) + " open on the "
                        + what);
        return total;
    }

    String invoiceNumbers(Actor a, List<PayablesCommands.Allocation> lines) {
        var parts = new ArrayList<String>();
        for (var l : lines)
            parts.add(str(
                            s.one(
                                    "SELECT number FROM supplier_invoices WHERE tenant_id=? AND in_company(supplier_invoices.company_id) AND id=?",
                                    a.tenant(),
                                    l.invoiceId()),
                            "number")
                    + " " + rupees(l.amount()));
        return String.join(", ", parts);
    }

    /** The active tax code of the invoice's most taxed line (null when there is none). */
    private String invoiceTaxCode(Actor a, String invoiceId, boolean purchaseOrder) {
        var rows = s.list(
                "SELECT l.tax_code_id FROM "
                        + (purchaseOrder ? "supplier_invoice_lines" : "supplier_invoice_expense_lines")
                        + " l JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id AND c.active"
                        + " WHERE l.tenant_id=? AND l.invoice_id=? ORDER BY l.tax_amount DESC,l.line_no LIMIT 1",
                a.tenant(),
                invoiceId);
        return rows.isEmpty() ? null : str(rows.getFirst(), "tax_code_id");
    }
}
