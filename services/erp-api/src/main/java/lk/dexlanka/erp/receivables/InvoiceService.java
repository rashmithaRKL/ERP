package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.AR;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.REVENUE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.SALES;
import static lk.dexlanka.erp.receivables.ReceivablesRules.add;
import static lk.dexlanka.erp.receivables.ReceivablesRules.blankToNull;
import static lk.dexlanka.erp.receivables.ReceivablesRules.rs;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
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
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Customer invoices (V26): drafts built from delivered, not yet invoiced delivery lines of one customer plus non-stock
 * charge lines, posting and cancellation of drafts, and a read-only preview of the tax.
 *
 * <p>Every save and the posting recompute the lines: a delivery line invoices the delivered quantity less customer
 * returns already posted, at the sales order line's price unless the line overrides it; the tax comes from {@link
 * TaxService#calculate} on the invoice date. Posting records the tax ({@link TaxService#record}, source type {@code
 * CUSTOMER_INVOICE}) and one journal entry dated on the invoice date: Dr ACCOUNTS_RECEIVABLE / Cr the tax codes' output
 * accounts (tax), the charges' income accounts (charge lines) and SALES_REVENUE (the invoiced net of the delivery lines
 * minus the net already recognized on dispatch; a negative difference is debited). The dispatch postings themselves are
 * never touched.
 */
@Service
public class InvoiceService {
    static final String SOURCE_TYPE = "CUSTOMER_INVOICE";

    private final Store s;
    private final TaxService tax;

    private final BackdatingControl backdating;

    InvoiceService(Store s, TaxService tax, BackdatingControl backdating) {
        this.s = s;
        this.tax = tax;
        this.backdating = backdating;
    }

    /** One computed invoice line; {@code info} carries display columns (delivery reference, order, product). */
    record Line(
            int no,
            String kind,
            String deliveryId,
            String orderId,
            String orderLineId,
            String itemId,
            String description,
            BigDecimal quantity,
            String unit,
            BigDecimal factor,
            BigDecimal unitPrice,
            BigDecimal discount,
            BigDecimal amount,
            String taxCodeId,
            String incomeAccount,
            BigDecimal deliveredNet,
            List<String> nettedReturns,
            Map<String, Object> info) {}

    /** A whole computed invoice: lines, the tax calculation and the posting figures. */
    record Computed(
            Map<String, Object> customer,
            LocalDate invoiceDate,
            LocalDate dueDate,
            List<Line> lines,
            TaxService.Result tax,
            BigDecimal deliveredNet,
            BigDecimal adjustment,
            BigDecimal chargesNet) {}

    // ------------------------------------------------------------------ commands

    /** Read-only: the lines, tax and totals a draft with these lines would have (nothing is stored). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> preview(Actor a, ReceivablesCommands.Invoice c, String invoiceId) {
        a.allow(FINANCE, SALES);
        if (invoiceId != null)
            s.one(
                    "SELECT id FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=?",
                    a.tenant(),
                    invoiceId);
        return describe(compute(a, c, invoiceId));
    }

    @Transactional
    public Map<String, Object> create(Actor a, ReceivablesCommands.Invoice c, String key) {
        a.allow(FINANCE, SALES);
        return s.once(a, key, "invoice-create", c, () -> {
            var x = compute(a, c, null);
            require(
                    Boolean.TRUE.equals(x.customer().get("active")),
                    "Inactive customers cannot be used on new documents");
            String id = id();
            String number = ReceivablesRules.number(s, a, "INV", "customer_invoices");
            s.db().update(
                            "INSERT INTO customer_invoices(id,tenant_id,number,customer_id,invoice_date,due_date,customer_reference,notes,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            number,
                            c.customerId(),
                            x.invoiceDate(),
                            x.dueDate(),
                            blankToNull(c.customerReference()),
                            c.notes() == null ? "" : c.notes().strip(),
                            a.id(),
                            a.id());
            writeLines(a, id, x, null);
            totals(a, id, x);
            s.audit(
                    a,
                    "INVOICE_DRAFTED",
                    number,
                    lines(x.lines().size()) + " for " + x.customer().get("name") + " · "
                            + rs(x.tax().gross()));
            return result(a, id, x);
        });
    }

    /** Replaces a draft's header and lines (the same customer or another one). */
    @Transactional
    public Map<String, Object> update(Actor a, String id, ReceivablesCommands.Invoice c, String key) {
        a.allow(FINANCE, SALES);
        return s.once(a, key, "invoice-update:" + id, c, () -> {
            var inv = locked(a, id);
            require(str(inv, "status").equals("DRAFT"), "Only draft invoices can be edited");
            var x = compute(a, c, id);
            require(
                    Boolean.TRUE.equals(x.customer().get("active")),
                    "Inactive customers cannot be used on new documents");
            s.db().update("DELETE FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", a.tenant(), id);
            s.db().update(
                            "UPDATE customer_invoices SET customer_id=?,invoice_date=?,due_date=?,customer_reference=?,notes=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            c.customerId(),
                            x.invoiceDate(),
                            x.dueDate(),
                            blankToNull(c.customerReference()),
                            c.notes() == null ? "" : c.notes().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            writeLines(a, id, x, null);
            totals(a, id, x);
            s.audit(
                    a,
                    "INVOICE_DRAFT_UPDATED",
                    str(inv, "number"),
                    lines(x.lines().size()) + " · " + rs(x.tax().gross()) + " after edit");
            return result(a, id, x);
        });
    }

    /**
     * Posts a draft (FINANCE/ADMIN): recomputes it on the invoice date, records the tax and posts the entry. The invoice
     * date must not be in the future nor inside a closed period, and the total must be positive.
     */
    @Transactional
    public Map<String, Object> post(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "invoice-post:" + id, Map.of(), () -> {
            var inv = locked(a, id);
            require(str(inv, "status").equals("DRAFT"), "Only draft invoices can be posted");
            var stored = s.list(
                    "SELECT * FROM customer_invoice_lines WHERE tenant_id=? AND in_company(customer_invoice_lines.company_id) AND invoice_id=? ORDER BY line_no",
                    a.tenant(),
                    id);
            require(!stored.isEmpty(), "Add at least one line before posting the invoice");
            var x = compute(a, command(inv, stored), id);
            ReceivablesRules.notFuture(x.invoiceDate(), "An invoice");
            s.openPeriod(a, x.invoiceDate());
            var t = x.tax();
            require(t.gross().signum() > 0, "The invoice total must be more than zero");
            String number = str(inv, "number");
            backdating.authorise(a, BackdatingDocument.CUSTOMER_INVOICE, id, x.invoiceDate(), number);

            // Lines keep their ids: update each in place with the figures as posted.
            var ids = new HashMap<Integer, String>();
            for (var r : stored) ids.put(((Number) r.get("line_no")).intValue(), str(r, "id"));
            writeLines(a, id, x, ids);

            var taxed = t.lines().stream().filter(l -> l.taxCodeId() != null).toList();
            if (!taxed.isEmpty())
                tax.record(
                        a,
                        new TaxService.Source(
                                SOURCE_TYPE,
                                id,
                                number,
                                x.invoiceDate(),
                                new TaxService.Result(
                                        t.currency(),
                                        t.scale(),
                                        t.date(),
                                        t.direction(),
                                        t.partnerId(),
                                        t.pricesIncludeTax(),
                                        t.rounding(),
                                        taxed,
                                        t.codes(),
                                        t.net(),
                                        t.tax(),
                                        t.gross(),
                                        t.warnings())));

            var postings = ReceivablesRules.postings();
            add(postings, AR, t.gross().subtract(x.deliveredNet()));
            add(postings, REVENUE, x.adjustment().negate());
            var byNo = byLine(t);
            for (var l : x.lines())
                if (l.kind().equals("CHARGE"))
                    add(postings, l.incomeAccount(), byNo.get(l.no()).base().negate());
            for (var code : t.codes())
                if (code.tax().signum() != 0)
                    add(postings, code.accountCode(), code.tax().negate());
            String entry = ReceivablesRules.journal(
                    s,
                    a,
                    number,
                    "Customer invoice " + number + " · " + x.customer().get("name"),
                    x.invoiceDate(),
                    postings);

            totals(a, id, x);
            s.db().update(
                            "UPDATE customer_invoices SET status='POSTED',prices_include_tax=?,posted_by=?,posted_at=now(),entry_id=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            t.pricesIncludeTax(),
                            a.id(),
                            entry,
                            a.id(),
                            a.tenant(),
                            id);
            DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_INVOICE, id);
            s.audit(
                    a,
                    "INVOICE_POSTED",
                    number,
                    x.customer().get("name") + " · " + lines(x.lines().size()) + " · net " + rs(t.net()) + ", tax "
                            + rs(t.tax()) + ", total " + rs(t.gross()) + " · due " + x.dueDate());
            var out = result(a, id, x);
            out.put("status", "POSTED");
            out.put("entryId", entry);
            return out;
        });
    }

    /** Cancels a draft (its delivery lines become available for another invoice). */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, ReceivablesCommands.Reason c, String key) {
        a.allow(FINANCE, SALES);
        return s.once(a, key, "invoice-cancel:" + id, c, () -> {
            var inv = locked(a, id);
            require(str(inv, "status").equals("DRAFT"), "Only draft invoices can be cancelled");
            s.db().update(
                            "UPDATE customer_invoice_lines SET cancelled=true WHERE tenant_id=? AND invoice_id=?",
                            a.tenant(),
                            id);
            s.db().update(
                            "UPDATE customer_invoices SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),cancel_reason=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.reason().strip(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "INVOICE_CANCELLED",
                    str(inv, "number"),
                    "Draft cancelled: " + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", inv.get("number"));
            out.put("status", "CANCELLED");
            return out;
        });
    }

    // ------------------------------------------------------------------ calculation

    /**
     * Resolves and prices every line and calculates the tax on the invoice date. {@code invoiceId}: the draft being
     * edited or posted (its own delivery lines do not count as invoiced elsewhere), or null.
     */
    Computed compute(Actor a, ReceivablesCommands.Invoice c, String invoiceId) {
        String t = a.tenant();
        var customer = ReceivablesRules.customer(s, a, c.customerId());
        LocalDate invoiceDate = ReceivablesRules.date(c.invoiceDate(), "invoice date");
        LocalDate due = c.dueDate() == null || c.dueDate().isBlank()
                ? invoiceDate.plusDays(((Number) customer.get("payment_days")).longValue())
                : ReceivablesRules.date(c.dueDate(), "due date");
        require(!due.isBefore(invoiceDate), "The due date cannot be before the invoice date");
        var seen = new HashSet<String>();
        var lines = new ArrayList<Line>();
        var inputs = new ArrayList<TaxService.LineInput>();
        int no = 0;
        for (var l : c.lines()) {
            no++;
            String where = "Line " + no + ": ";
            Line line;
            if (l.deliveryId() != null && !l.deliveryId().isBlank()) {
                var d = s.one("""
                        SELECT d.*,so.number AS order_number,so.customer_id,sol.line_no AS order_line_no,sol.unit_price AS order_price,
                               sol.discount_pct AS order_discount,sol.factor,sol.unit,i.id AS item_id,i.sku,i.name AS product,i.uom,
                               (d.created_at AT TIME ZONE 'Asia/Colombo')::date AS delivered_on
                        FROM deliveries d
                        JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                        JOIN sales_order_lines sol ON sol.tenant_id=d.tenant_id AND in_company(sol.company_id) AND sol.id=d.sales_order_line_id
                        JOIN items i ON i.tenant_id=sol.tenant_id AND i.id=sol.product_id
                        WHERE d.tenant_id=? AND in_company(d.company_id) AND d.id=?""", t, l.deliveryId());
                String ref = str(d, "reference");
                require(
                        str(d, "customer_id").equals(c.customerId()),
                        where + "delivery " + ref + " was shipped to another customer");
                require(seen.add(l.deliveryId()), where + "delivery " + ref + " is already on this invoice");
                var other = s.list("""
                        SELECT i.number FROM customer_invoice_lines l
                        JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND in_company(i.company_id) AND i.id=l.invoice_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.delivery_id=? AND NOT l.cancelled AND l.invoice_id<>?""", t, l.deliveryId(), invoiceId == null ? "" : invoiceId);
                require(
                        other.isEmpty(),
                        where + "delivery " + ref + " is already on invoice "
                                + (other.isEmpty() ? "" : other.getFirst().get("number")));
                var returns = s.list(
                        "SELECT id,credit_amount FROM customer_returns WHERE tenant_id=? AND in_company(customer_returns.company_id) AND delivery_id=? ORDER BY created_at,id",
                        t,
                        l.deliveryId());
                BigDecimal quantity = dec(d.get("quantity")).subtract(dec(d.get("returned")));
                require(
                        quantity.signum() > 0,
                        where + "delivery " + ref + " was returned in full; remove it from the invoice");
                require(
                        l.quantity() == null || l.quantity().compareTo(quantity) == 0,
                        where + "a delivery line invoices its delivered quantity ("
                                + quantity.stripTrailingZeros().toPlainString() + " " + d.get("uom")
                                + "); use a credit note for an allowance");
                BigDecimal delivered = dec(d.get("revenue_amount"));
                for (var r : returns) delivered = delivered.subtract(dec(r.get("credit_amount")));
                BigDecimal price = l.unitPrice() != null ? l.unitPrice() : dec(d.get("order_price"));
                BigDecimal discount = l.discountPct() != null ? l.discountPct() : dec(d.get("order_discount"));
                BigDecimal factor = dec(d.get("factor"));
                var info = new LinkedHashMap<String, Object>();
                info.put("delivery_reference", ref);
                info.put("delivered_on", String.valueOf(d.get("delivered_on")));
                info.put("sales_order_number", d.get("order_number"));
                info.put("order_line_no", d.get("order_line_no"));
                info.put("sku", d.get("sku"));
                info.put("product", d.get("product"));
                info.put("uom", d.get("uom"));
                info.put("order_price", d.get("order_price"));
                info.put("order_discount", d.get("order_discount"));
                line = new Line(
                        no,
                        "DELIVERY",
                        l.deliveryId(),
                        str(d, "sales_order_id"),
                        str(d, "sales_order_line_id"),
                        str(d, "item_id"),
                        l.description() == null || l.description().isBlank()
                                ? d.get("sku") + " " + d.get("product")
                                : l.description().strip(),
                        quantity,
                        str(d, "unit").isEmpty() ? str(d, "uom") : str(d, "unit"),
                        factor,
                        price,
                        discount,
                        ReceivablesRules.lineAmount(quantity, factor, price, discount),
                        blankToNull(l.taxCodeId()),
                        null,
                        delivered,
                        returns.stream().map(r -> str(r, "id")).toList(),
                        info);
            } else {
                require(l.description() != null && !l.description().isBlank(), where + "describe the charge");
                require(l.unitPrice() != null, where + "enter the charge's price");
                BigDecimal quantity = l.quantity() == null ? BigDecimal.ONE : l.quantity();
                BigDecimal discount = l.discountPct() == null ? BigDecimal.ZERO : l.discountPct();
                String account = l.incomeAccount() == null || l.incomeAccount().isBlank()
                        ? REVENUE
                        : l.incomeAccount().strip();
                var acc = ReceivablesRules.postable(s, a, account, where + "income account");
                require(
                        str(acc, "type").equals("INCOME") && !Boolean.TRUE.equals(acc.get("contra")),
                        where + "account " + account + " is not an income account");
                var info = new LinkedHashMap<String, Object>();
                info.put("income_account_name", acc.get("name"));
                line = new Line(
                        no,
                        "CHARGE",
                        null,
                        null,
                        null,
                        null,
                        l.description().strip(),
                        quantity,
                        l.unit() == null || l.unit().isBlank() ? "ea" : l.unit().strip(),
                        BigDecimal.ONE,
                        l.unitPrice(),
                        discount,
                        ReceivablesRules.lineAmount(quantity, BigDecimal.ONE, l.unitPrice(), discount),
                        blankToNull(l.taxCodeId()),
                        account,
                        BigDecimal.ZERO,
                        List.of(),
                        info);
            }
            lines.add(line);
            // The line amount is priced here (exact, to the cent); the tax service applies codes and rounding to it.
            inputs.add(new TaxService.LineInput(
                    line.no(), line.itemId(), BigDecimal.ONE, line.amount(), null, line.taxCodeId()));
        }
        var result = tax.calculate(a, new TaxService.Document("OUTPUT", invoiceDate, c.customerId(), null, inputs));
        var byNo = byLine(result);
        BigDecimal delivered = BigDecimal.ZERO;
        BigDecimal adjustment = BigDecimal.ZERO;
        BigDecimal charges = BigDecimal.ZERO;
        for (var l : lines) {
            var lt = byNo.get(l.no());
            if (l.kind().equals("DELIVERY")) {
                delivered = delivered.add(l.deliveredNet());
                adjustment = adjustment.add(lt.base().subtract(l.deliveredNet()));
            } else charges = charges.add(lt.base());
        }
        return new Computed(customer, invoiceDate, due, lines, result, delivered, adjustment, charges);
    }

    /** Rebuilds the command of a stored draft (for posting). */
    private static ReceivablesCommands.Invoice command(Map<String, Object> inv, List<Map<String, Object>> stored) {
        var lines = new ArrayList<ReceivablesCommands.InvoiceLine>();
        for (var r : stored) {
            boolean delivery = str(r, "kind").equals("DELIVERY");
            lines.add(new ReceivablesCommands.InvoiceLine(
                    delivery ? str(r, "delivery_id") : null,
                    str(r, "description"),
                    delivery ? null : dec(r.get("quantity")),
                    delivery ? null : str(r, "unit"),
                    dec(r.get("unit_price")),
                    dec(r.get("discount_pct")),
                    (String) r.get("tax_code_id"),
                    delivery ? null : str(r, "income_account")));
        }
        return new ReceivablesCommands.Invoice(
                str(inv, "customer_id"),
                String.valueOf(inv.get("invoice_date")),
                String.valueOf(inv.get("due_date")),
                (String) inv.get("customer_reference"),
                str(inv, "notes"),
                lines);
    }

    static Map<Integer, TaxService.LineTax> byLine(TaxService.Result r) {
        var out = new HashMap<Integer, TaxService.LineTax>();
        for (var l : r.lines()) out.put(l.lineNo(), l);
        return out;
    }

    /** The preview / draft response body: header figures, lines with their tax, code totals and warnings. */
    Map<String, Object> describe(Computed x) {
        var t = x.tax();
        var byNo = byLine(t);
        var rows = new ArrayList<Map<String, Object>>();
        for (var l : x.lines()) {
            var lt = byNo.get(l.no());
            var row = new LinkedHashMap<String, Object>();
            row.put("line_no", l.no());
            row.put("kind", l.kind());
            row.put("delivery_id", l.deliveryId());
            row.put("sales_order_id", l.orderId());
            row.put("item_id", l.itemId());
            row.put("description", l.description());
            row.put("quantity", l.quantity());
            row.put("unit", l.unit());
            row.put("factor", l.factor());
            row.put("unit_price", l.unitPrice());
            row.put("discount_pct", l.discount());
            row.put("amount", l.amount());
            row.put("net_amount", lt.base());
            row.put("tax_amount", lt.tax());
            row.put("gross_amount", lt.gross());
            row.put("tax_code_id", l.taxCodeId());
            row.put("applied_tax_code_id", lt.taxCodeId());
            row.put("tax_code", lt.code());
            row.put("tax_source", lt.source());
            row.put("income_account", l.incomeAccount());
            row.put("delivered_net", l.deliveredNet());
            row.putAll(l.info());
            rows.add(row);
        }
        var codes = new ArrayList<Map<String, Object>>();
        for (var c : t.codes()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("tax_code_id", c.taxCodeId());
            row.put("code", c.code());
            row.put("name", c.name());
            row.put("kind", c.kind());
            row.put("account", c.accountCode());
            row.put("base", c.base());
            row.put("tax", c.tax());
            codes.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("customer_id", x.customer().get("id"));
        out.put("customer", x.customer().get("name"));
        out.put("invoice_date", x.invoiceDate().toString());
        out.put("due_date", x.dueDate().toString());
        out.put("prices_include_tax", t.pricesIncludeTax());
        out.put("net_amount", t.net());
        out.put("tax_amount", t.tax());
        out.put("gross_amount", t.gross());
        out.put("delivered_net", x.deliveredNet());
        out.put("revenue_adjustment", x.adjustment());
        out.put("charges_net", x.chargesNet());
        out.put("lines", rows);
        out.put("taxes", codes);
        out.put("warnings", t.warnings());
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> locked(Actor a, String id) {
        return s.one(
                "SELECT * FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                id);
    }

    /** Inserts the computed lines, or (with {@code ids}) updates the stored lines in place. */
    private void writeLines(Actor a, String invoiceId, Computed x, Map<Integer, String> ids) {
        var byNo = byLine(x.tax());
        for (var l : x.lines()) {
            var lt = byNo.get(l.no());
            String returns = "{" + String.join(",", l.nettedReturns()) + "}";
            Object[] values = {
                l.kind(),
                l.deliveryId(),
                l.orderId(),
                l.orderLineId(),
                l.itemId(),
                l.description(),
                l.quantity(),
                l.unit(),
                l.factor(),
                l.unitPrice(),
                l.discount(),
                l.amount(),
                lt.base(),
                lt.tax(),
                lt.gross(),
                l.taxCodeId(),
                lt.taxCodeId(),
                l.incomeAccount(),
                l.deliveredNet(),
                returns
            };
            if (ids == null) {
                var args = new ArrayList<Object>(List.of(id(), a.tenant(), invoiceId, l.no()));
                args.addAll(java.util.Arrays.asList(values));
                s.db().update("""
                                INSERT INTO customer_invoice_lines(id,tenant_id,invoice_id,line_no,kind,delivery_id,sales_order_id,
                                    sales_order_line_id,item_id,description,quantity,unit,factor,unit_price,discount_pct,amount,
                                    net_amount,tax_amount,gross_amount,tax_code_id,applied_tax_code_id,income_account,
                                    delivered_net,netted_returns)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::text[])""", args.toArray());
            } else {
                var args = new ArrayList<Object>(java.util.Arrays.asList(values));
                args.add(a.tenant());
                args.add(ids.get(l.no()));
                s.db().update("""
                                UPDATE customer_invoice_lines SET kind=?,delivery_id=?,sales_order_id=?,sales_order_line_id=?,
                                    item_id=?,description=?,quantity=?,unit=?,factor=?,unit_price=?,discount_pct=?,amount=?,
                                    net_amount=?,tax_amount=?,gross_amount=?,tax_code_id=?,applied_tax_code_id=?,
                                    income_account=?,delivered_net=?,netted_returns=?::text[]
                                WHERE tenant_id=? AND id=?""", args.toArray());
            }
        }
    }

    private void totals(Actor a, String id, Computed x) {
        var t = x.tax();
        s.db().update(
                        """
                        UPDATE customer_invoices SET line_count=?,net_amount=?,tax_amount=?,gross_amount=?,delivered_net=?,
                            revenue_adjustment=?,charges_net=?,prices_include_tax=?,updated_at=now()
                        WHERE tenant_id=? AND id=?""",
                        x.lines().size(),
                        t.net(),
                        t.tax(),
                        t.gross(),
                        x.deliveredNet(),
                        x.adjustment(),
                        x.chargesNet(),
                        t.pricesIncludeTax(),
                        a.tenant(),
                        id);
    }

    private Map<String, Object> result(Actor a, String id, Computed x) {
        var inv = s.one(
                "SELECT id,number,status,customer_id,invoice_date,due_date FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=?",
                a.tenant(),
                id);
        var out = new LinkedHashMap<String, Object>(describe(x));
        out.put("id", id);
        out.put("number", inv.get("number"));
        out.put("status", inv.get("status"));
        return out;
    }

    private static String lines(int count) {
        return count + (count == 1 ? " line" : " lines");
    }
}
