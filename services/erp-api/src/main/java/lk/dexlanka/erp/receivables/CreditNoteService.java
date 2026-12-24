package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.RETURNS;
import static lk.dexlanka.erp.receivables.ReceivablesRules.REVENUE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;
import static lk.dexlanka.erp.receivables.ReceivablesRules.cents;
import static lk.dexlanka.erp.receivables.ReceivablesRules.rs;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.tax.TaxService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Credit notes (V26) against a posted invoice with an open amount, posted when issued (FINANCE/ADMIN).
 *
 * <ul>
 *   <li>{@code ALLOWANCE}: net amounts on invoice lines (a price or quantity allowance), never more than what is left
 *       to credit on each line. Dr SALES_RETURNS (delivery lines) or the charge's income account (charge lines) and
 *       the output tax account / Cr ACCOUNTS_RECEIVABLE.
 *   <li>{@code RETURN}: a customer return already posted by the sales feature against one of the invoice's deliveries
 *       after the invoice was posted. The return reversed the net at the dispatch price, so the credit note posts the
 *       tax (Dr output tax / Cr ACCOUNTS_RECEIVABLE) and the difference between the invoiced net of the returned
 *       quantity and the net the return reversed (to SALES_REVENUE).
 * </ul>
 *
 * The tax is calculated with the invoice line's applied code on the invoice date (the rate of the original supply),
 * as negative amounts, and recorded with {@link TaxService#record} (source type {@code CUSTOMER_CREDIT_NOTE}) on the
 * credit note date. A credit note never exceeds the invoice's open amount.
 */
@Service
public class CreditNoteService {
    static final String SOURCE_TYPE = "CUSTOMER_CREDIT_NOTE";

    private final Store s;
    private final TaxService tax;

    private final BackdatingControl backdating;

    CreditNoteService(Store s, TaxService tax, BackdatingControl backdating) {
        this.s = s;
        this.tax = tax;
        this.backdating = backdating;
    }

    /** One credit line before tax: the invoice line, its net, the account debited and an optional quantity. */
    private record Draft(
            Map<String, Object> invoiceLine, BigDecimal net, String account, BigDecimal quantity, String description) {}

    @Transactional
    public Map<String, Object> issue(Actor a, ReceivablesCommands.CreditNote c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "credit-note", c, () -> {
            String t = a.tenant();
            var inv = s.one(
                    "SELECT * FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                    t,
                    c.invoiceId());
            String invoiceNumber = str(inv, "number");
            require(
                    ReceivablesRules.OPEN.contains(str(inv, "status")),
                    "Only posted invoices with an open amount can be credited (" + invoiceNumber + " is "
                            + str(inv, "status")
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .replace('_', ' ') + ")");
            LocalDate date = ReceivablesRules.date(c.creditDate(), "credit note date");
            LocalDate invoiceDate = LocalDate.parse(String.valueOf(inv.get("invoice_date")));
            require(
                    !date.isBefore(invoiceDate),
                    "A credit note cannot be dated before its invoice (" + invoiceDate + ")");
            ReceivablesRules.notFuture(date, "A credit note");
            s.openPeriod(a, date);

            var drafts = new ArrayList<Draft>();
            String returnId = null;
            BigDecimal returnCredit = BigDecimal.ZERO;
            String returnNumber = null;
            if (c.kind().equals("ALLOWANCE")) {
                require(c.returnId() == null || c.returnId().isBlank(), "An allowance is not linked to a return");
                require(c.lines() != null && !c.lines().isEmpty(), "Add at least one line to credit");
                var seen = new HashSet<String>();
                for (var l : c.lines()) {
                    var line = invoiceLine(a, c.invoiceId(), l.invoiceLineId());
                    require(seen.add(l.invoiceLineId()), "Credit each invoice line once per credit note");
                    BigDecimal left = dec(line.get("net_amount")).subtract(creditedNet(a, l.invoiceLineId()));
                    require(
                            l.netAmount().compareTo(left) <= 0,
                            "Line " + line.get("line_no") + ": at most " + rs(left) + " of the line is left to credit");
                    String account = str(line, "kind").equals("CHARGE") ? str(line, "income_account") : RETURNS;
                    drafts.add(new Draft(
                            line,
                            l.netAmount(),
                            account,
                            null,
                            l.description() == null || l.description().isBlank()
                                    ? "Allowance: " + line.get("description")
                                    : l.description().strip()));
                }
            } else {
                require(
                        c.lines() == null || c.lines().isEmpty(),
                        "A return credit note takes its lines from the return");
                require(c.returnId() != null && !c.returnId().isBlank(), "Choose the customer return to credit");
                var r = s.one(
                        "SELECT * FROM customer_returns WHERE tenant_id=? AND in_company(customer_returns.company_id) AND id=?",
                        t,
                        c.returnId());
                returnNumber = str(r, "number");
                var lines = s.list(
                        "SELECT * FROM customer_invoice_lines WHERE tenant_id=? AND in_company(customer_invoice_lines.company_id) AND invoice_id=? AND delivery_id=? AND NOT cancelled",
                        t,
                        c.invoiceId(),
                        r.get("delivery_id"));
                require(
                        !lines.isEmpty(),
                        "Return " + returnNumber + " is not for a delivery on invoice " + invoiceNumber);
                var line = lines.getFirst();
                require(
                        !netted(line).contains(c.returnId()),
                        "Return " + returnNumber + " was deducted from the invoice before it was posted");
                var credited = s.list(
                        "SELECT number FROM customer_credit_notes WHERE tenant_id=? AND in_company(customer_credit_notes.company_id) AND return_id=?",
                        t,
                        c.returnId());
                require(
                        credited.isEmpty(),
                        "Return " + returnNumber + " is already credited by "
                                + (credited.isEmpty() ? "" : credited.getFirst().get("number")));
                BigDecimal creditedQty = s.db().queryForObject(
                                "SELECT COALESCE(SUM(quantity),0) FROM customer_credit_note_lines WHERE tenant_id=? AND in_company(customer_credit_note_lines.company_id) AND invoice_line_id=?",
                                BigDecimal.class,
                                t,
                                line.get("id"));
                BigDecimal remainingQty = dec(line.get("quantity")).subtract(creditedQty);
                BigDecimal qty = dec(r.get("quantity"));
                require(qty.compareTo(remainingQty) <= 0, "Return " + returnNumber + " exceeds the invoiced quantity");
                BigDecimal left = dec(line.get("net_amount")).subtract(creditedNet(a, str(line, "id")));
                // The last returned quantity of a line credits exactly what is left of the line.
                BigDecimal net = qty.compareTo(remainingQty) == 0
                        ? left
                        : cents(left.multiply(qty).divide(remainingQty, 20, RoundingMode.HALF_UP));
                returnId = c.returnId();
                returnCredit = dec(r.get("credit_amount"));
                drafts.add(new Draft(
                        line,
                        net.max(BigDecimal.ZERO),
                        REVENUE,
                        qty,
                        "Return " + returnNumber + ": "
                                + qty.stripTrailingZeros().toPlainString() + " of " + line.get("description")));
            }

            // Tax with each invoice line's applied code (explicit, so exemptions and defaults do not re-resolve), on
            // the
            // invoice date, as negative amounts; untaxed lines carry no tax.
            var inputs = new ArrayList<TaxService.LineInput>();
            int no = 0;
            for (var d : drafts) {
                no++;
                String code = (String) d.invoiceLine().get("applied_tax_code_id");
                if (code != null)
                    inputs.add(new TaxService.LineInput(
                            no, (String) d.invoiceLine().get("item_id"), BigDecimal.ONE.negate(), d.net(), null, code));
            }
            TaxService.Result result = inputs.isEmpty()
                    ? null
                    : tax.calculate(
                            a,
                            new TaxService.Document(
                                    "OUTPUT", invoiceDate, str(inv, "customer_id"), false, List.copyOf(inputs)));
            var taxByNo = new java.util.HashMap<Integer, TaxService.LineTax>();
            if (result != null) for (var l : result.lines()) taxByNo.put(l.lineNo(), l);

            BigDecimal net = BigDecimal.ZERO;
            BigDecimal taxTotal = BigDecimal.ZERO;
            for (int i = 0; i < drafts.size(); i++) {
                net = net.add(drafts.get(i).net());
                var lt = taxByNo.get(i + 1);
                if (lt != null) taxTotal = taxTotal.add(lt.tax().negate());
            }
            BigDecimal gross = net.add(taxTotal);
            require(gross.signum() > 0, "There is nothing to credit");
            BigDecimal open = dec(inv.get("open_amount"));
            require(
                    gross.compareTo(open) <= 0,
                    "The credit note (" + rs(gross) + ") is more than the open amount of " + invoiceNumber + " ("
                            + rs(open) + ")");

            String id = id();
            String number = ReceivablesRules.number(s, a, "CN", "customer_credit_notes");
            var postings = ReceivablesRules.postings();
            BigDecimal revenue;
            BigDecimal arAmount;
            if (returnId == null) {
                for (var d : drafts) add(postings, d.account(), d.net());
                revenue = net;
                arAmount = gross;
            } else {
                revenue = net.subtract(returnCredit);
                add(postings, REVENUE, revenue);
                arAmount = taxTotal.add(revenue);
            }
            if (result != null)
                for (var code : result.codes())
                    if (code.tax().signum() != 0)
                        add(postings, code.accountCode(), code.tax().negate());
            add(postings, AR, arAmount.negate());
            backdating.authorise(a, BackdatingDocument.CUSTOMER_CREDIT_NOTE, c.invoiceId(), date, number);
            String entry = ReceivablesRules.journal(
                    s,
                    a,
                    number,
                    "Credit note " + number + " on " + invoiceNumber
                            + (returnNumber == null ? "" : " · return " + returnNumber),
                    date,
                    postings);

            s.db().update(
                            """
                            INSERT INTO customer_credit_notes(id,tenant_id,number,invoice_id,customer_id,kind,return_id,credit_date,
                                reason,net_amount,tax_amount,gross_amount,revenue_amount,ar_amount,entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            t,
                            number,
                            c.invoiceId(),
                            inv.get("customer_id"),
                            c.kind(),
                            returnId,
                            date,
                            c.reason().strip(),
                            net,
                            taxTotal,
                            gross,
                            revenue,
                            arAmount,
                            entry,
                            a.id());
            for (int i = 0; i < drafts.size(); i++) {
                var d = drafts.get(i);
                var lt = taxByNo.get(i + 1);
                BigDecimal lineTax = lt == null ? BigDecimal.ZERO : lt.tax().negate();
                s.db().update(
                                """
                                INSERT INTO customer_credit_note_lines(id,tenant_id,credit_note_id,line_no,invoice_line_id,description,
                                    quantity,net_amount,tax_amount,gross_amount,tax_code_id,account)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                                id(),
                                t,
                                id,
                                i + 1,
                                d.invoiceLine().get("id"),
                                d.description().length() > 200 ? d.description().substring(0, 200) : d.description(),
                                d.quantity(),
                                d.net(),
                                lineTax,
                                d.net().add(lineTax),
                                d.invoiceLine().get("applied_tax_code_id"),
                                d.account());
            }
            if (result != null) tax.record(a, new TaxService.Source(SOURCE_TYPE, id, number, date, result));
            DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_CREDIT_NOTE, id);
            String status = ReceivablesRules.settle(s, a, c.invoiceId(), BigDecimal.ZERO, gross);
            s.audit(
                    a,
                    "CREDIT_NOTE_POSTED",
                    number,
                    (returnId == null ? "Allowance" : "Return " + returnNumber) + " on " + invoiceNumber + " · net "
                            + rs(net) + ", tax " + rs(taxTotal) + ", total " + rs(gross) + " · "
                            + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("invoiceId", c.invoiceId());
            out.put("invoiceStatus", status);
            out.put("net_amount", net);
            out.put("tax_amount", taxTotal);
            out.put("gross_amount", gross);
            out.put("entryId", entry);
            return out;
        });
    }

    private Map<String, Object> invoiceLine(Actor a, String invoiceId, String lineId) {
        return s.one(
                "SELECT * FROM customer_invoice_lines WHERE tenant_id=? AND in_company(customer_invoice_lines.company_id) AND invoice_id=? AND id=?",
                a.tenant(),
                invoiceId,
                lineId);
    }

    private BigDecimal creditedNet(Actor a, String invoiceLineId) {
        return s.db().queryForObject(
                        "SELECT COALESCE(SUM(net_amount),0) FROM customer_credit_note_lines WHERE tenant_id=? AND in_company(customer_credit_note_lines.company_id) AND invoice_line_id=?",
                        BigDecimal.class,
                        a.tenant(),
                        invoiceLineId);
    }

    /** The return ids deducted from an invoice line when it was posted. */
    static List<String> netted(Map<String, Object> line) {
        Object value = line.get("netted_returns");
        if (value instanceof java.sql.Array array) {
            try {
                return List.of((String[]) array.getArray());
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        return List.of();
    }
}
