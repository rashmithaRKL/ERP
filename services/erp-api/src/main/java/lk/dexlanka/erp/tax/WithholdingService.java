package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Withholding tax on supplier payments (V41), the public API the payables posting calls inside its own transaction.
 *
 * <p>{@link #withhold} runs when a supplier payment posts (approval, or submission when the policy needs no approver):
 * if the supplier's WHT profile makes it subject on the payment date and no exemption certificate covers that date, the
 * WHT code's rate effective on the payment date applies to the payment's allocated invoice amounts (without their tax
 * for a {@code NET} code, with it for {@code GROSS}), rounded half-up once per payment and shared over the invoices
 * cumulatively. It records one {@code tax_lines} row per allocation (direction {@code WITHHELD}, source
 * {@code SUPPLIER_PAYMENT_WHT}) and numbers a certificate {@code WHT-YYYY-NNNNNN}; the caller credits the returned amount
 * to the code's account (normally {@code WHT_PAYABLE}) and only the rest to the bank. Advances (the unallocated part)
 * carry no WHT. {@link #reverse} undoes it when the payment is reversed: negative tax lines and a cancelled
 * certificate. Payments without WHT get {@link Withheld#none()} and post exactly as before.
 */
@Service
public class WithholdingService {
    public static final String SOURCE = "SUPPLIER_PAYMENT_WHT";
    public static final String REVERSAL = "SUPPLIER_PAYMENT_WHT_REVERSAL";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final MathContext DIVISION = new MathContext(34, RoundingMode.HALF_UP);

    /** Tax withheld from one payment (zero, with no account, when nothing is withheld). */
    public record Withheld(BigDecimal amount, String account, String certificateId, String certificateNumber) {
        public static Withheld none() {
            return new Withheld(BigDecimal.ZERO, null, null, null);
        }
    }

    /** One allocation of a payment to an invoice. */
    record Allocation(int lineNo, String invoiceId, BigDecimal amount) {}

    record Line(
            int lineNo,
            String invoiceId,
            String invoiceNumber,
            String supplierReference,
            BigDecimal allocated,
            BigDecimal base,
            BigDecimal tax) {}

    /**
     * What a payment withholds. {@code status}: {@code APPLIES}, {@code NOT_SUBJECT}, {@code EXEMPT},
     * {@code NO_ALLOCATIONS} (an advance only), {@code CODE_INACTIVE}, {@code NO_RATE} or {@code ZERO} (the WHT rounds
     * to nothing).
     */
    record Computation(
            String status,
            String message,
            Map<String, Object> supplier,
            Map<String, Object> profile,
            Map<String, Object> code,
            TaxCalculator.ComponentDef component,
            LocalDate date,
            BigDecimal amount,
            BigDecimal gross,
            BigDecimal base,
            BigDecimal tax,
            List<Line> lines) {
        boolean applies() {
            return status.equals("APPLIES");
        }

        BigDecimal net() {
            return amount.subtract(tax);
        }
    }

    private final Store s;
    private final TaxService tax;

    WithholdingService(Store s, TaxService tax) {
        this.s = s;
        this.tax = tax;
    }

    // ------------------------------------------------------------------ the posting API (payables)

    /**
     * Computes and records the WHT of a supplier payment that is posting now (inside the payables posting transaction:
     * the caller holds the tenant lock and owns permission, idempotency and the journal). 409 when the supplier is
     * subject but its WHT code is inactive or has no rate on the payment date.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Withheld withhold(Actor a, String paymentId) {
        var p = s.one(
                "SELECT p.*,s.name AS supplier_name FROM supplier_payments p JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                a.tenant(),
                paymentId);
        require(
                s.list(
                                "SELECT 1 FROM wht_certificates WHERE tenant_id=? AND in_company(wht_certificates.company_id) AND payment_id=?",
                                a.tenant(),
                                paymentId)
                        .isEmpty(),
                "Tax was already withheld from payment " + p.get("number"));
        var allocations = new ArrayList<Allocation>();
        for (var l : s.list(
                "SELECT line_no,invoice_id,amount FROM supplier_payment_lines WHERE tenant_id=? AND in_company(supplier_payment_lines.company_id) AND payment_id=? ORDER BY line_no",
                a.tenant(),
                paymentId))
            allocations.add(
                    new Allocation(((Number) l.get("line_no")).intValue(), str(l, "invoice_id"), dec(l.get("amount"))));
        LocalDate date = TaxService.toDate(p.get("payment_date"));
        var c = compute(a.tenant(), str(p, "supplier_id"), date, dec(p.get("amount")), allocations, true);
        if (!c.applies()) return Withheld.none();
        require(
                c.net().signum() > 0,
                "The tax to withhold (" + rupees(c.tax()) + ") is not less than the payment of " + rupees(c.amount()));
        String account = str(c.code(), "input_account_code");
        for (var l : c.lines())
            s.db().update(
                            """
                            INSERT INTO tax_lines(id,tenant_id,source_type,source_id,source_number,line_no,tax_code_id,kind,
                                                  component_id,component_seq,rate_version_id,rate,account_code,base,tax,
                                                  direction,posting_date,document_date,partner_id,created_by)
                            VALUES(?,?,?,?,?,?,?,'STANDARD',?,?,?,?,?,?,?,'WITHHELD',?,?,?,?)""",
                            Store.id(),
                            a.tenant(),
                            SOURCE,
                            paymentId,
                            p.get("number"),
                            l.lineNo(),
                            c.code().get("id"),
                            c.component().id(),
                            c.component().seq(),
                            c.component().rateVersionId(),
                            c.component().rate(),
                            account,
                            l.base(),
                            l.tax(),
                            date,
                            date,
                            p.get("supplier_id"),
                            a.id());
        String id = Store.id();
        String number = nextNumber(a, date.getYear());
        s.db().update(
                        """
                        INSERT INTO wht_certificates(id,tenant_id,number,payment_id,payment_number,payment_date,supplier_id,
                            supplier_name,supplier_tax_id,tax_code_id,rate_version_id,rate,withholding_base,account_code,
                            gross_amount,base,tax,net_paid,invoice_count,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        number,
                        paymentId,
                        p.get("number"),
                        date,
                        p.get("supplier_id"),
                        c.supplier().get("name"),
                        c.supplier().get("tax_id"),
                        c.code().get("id"),
                        c.component().rateVersionId(),
                        c.component().rate(),
                        c.code().get("withholding_base"),
                        account,
                        c.gross(),
                        c.base(),
                        c.tax(),
                        c.net(),
                        c.lines().size(),
                        a.id());
        s.audit(
                a,
                "WHT_CERTIFICATE_ISSUED",
                number,
                rupees(c.tax()) + " withheld from " + p.get("number") + " to " + p.get("supplier_name") + " · "
                        + c.code().get("code") + " " + pct(c.component().rate()) + " of " + rupees(c.base())
                        + " · net paid " + rupees(c.net()));
        return new Withheld(c.tax(), account, id, number);
    }

    /**
     * Reverses the WHT of a payment being reversed on {@code date} (inside the payables reversal transaction): negative
     * tax lines dated {@code date} and the certificate cancelled. Returns what the caller debits back to the WHT
     * account; {@link Withheld#none()} when the payment withheld nothing.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Withheld reverse(Actor a, String paymentId, LocalDate date, String reason) {
        var rows = s.list(
                "SELECT * FROM wht_certificates WHERE tenant_id=? AND in_company(wht_certificates.company_id) AND payment_id=? AND status='ISSUED' FOR UPDATE",
                a.tenant(),
                paymentId);
        if (rows.isEmpty()) return Withheld.none();
        var cert = rows.getFirst();
        for (var l : s.list(
                "SELECT * FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND source_type=? AND source_id=? ORDER BY line_no",
                a.tenant(),
                SOURCE,
                paymentId))
            s.db().update(
                            """
                            INSERT INTO tax_lines(id,tenant_id,source_type,source_id,source_number,line_no,tax_code_id,kind,
                                                  component_id,component_seq,rate_version_id,rate,account_code,base,tax,
                                                  direction,posting_date,document_date,partner_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'WITHHELD',?,?,?,?)""",
                            Store.id(),
                            a.tenant(),
                            REVERSAL,
                            paymentId,
                            l.get("source_number"),
                            l.get("line_no"),
                            l.get("tax_code_id"),
                            l.get("kind"),
                            l.get("component_id"),
                            l.get("component_seq"),
                            l.get("rate_version_id"),
                            l.get("rate"),
                            l.get("account_code"),
                            dec(l.get("base")).negate(),
                            dec(l.get("tax")).negate(),
                            date,
                            l.get("document_date"),
                            l.get("partner_id"),
                            a.id());
        s.db().update("""
                        UPDATE wht_certificates SET status='CANCELLED',cancellation_date=?,cancel_reason=?,cancelled_by=?,
                            cancelled_at=now()
                        WHERE tenant_id=? AND id=?""", date, reason, a.id(), a.tenant(), cert.get("id"));
        BigDecimal amount = dec(cert.get("tax"));
        s.audit(
                a,
                "WHT_CERTIFICATE_CANCELLED",
                str(cert, "number"),
                rupees(amount) + " of WHT reversed with payment " + cert.get("payment_number") + " · " + reason);
        return new Withheld(amount, str(cert, "account_code"), str(cert, "id"), str(cert, "number"));
    }

    // ------------------------------------------------------------------ the calculation

    /**
     * What paying {@code allocations} to {@code supplierId} on {@code date} withholds. {@code strict} (posting) raises
     * 409 for an inactive code or a missing rate; otherwise (previews) they come back as a status with a message.
     */
    Computation compute(
            String tenant,
            String supplierId,
            LocalDate date,
            BigDecimal amount,
            List<Allocation> allocations,
            boolean strict) {
        var supplier = s.one(
                "SELECT id,name,type,tax_id,tax_registered FROM partners WHERE tenant_id=? AND id=?",
                tenant,
                supplierId);
        var profiles = s.list("""
                SELECT w.*,c.code,c.name AS code_name,c.active AS code_active,c.withholding_base
                FROM partner_withholding w
                LEFT JOIN tax_codes c ON c.tenant_id=w.tenant_id AND c.id=w.tax_code_id
                WHERE w.tenant_id=? AND w.partner_id=?""", tenant, supplierId);
        var profile = profiles.isEmpty() ? null : profiles.getFirst();
        BigDecimal gross = allocations.stream().map(Allocation::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (profile == null || !Boolean.TRUE.equals(profile.get("subject")))
            return outcome(
                    "NOT_SUBJECT",
                    supplier.get("name") + " is not subject to withholding tax",
                    supplier,
                    profile,
                    date,
                    amount,
                    gross);
        if (profile.get("exemption_to") != null) {
            LocalDate from =
                    profile.get("exemption_from") == null ? null : TaxService.toDate(profile.get("exemption_from"));
            LocalDate to = TaxService.toDate(profile.get("exemption_to"));
            if ((from == null || !date.isBefore(from)) && !date.isAfter(to))
                return outcome(
                        "EXEMPT",
                        "Exempt under certificate " + profile.get("exemption_reference") + " valid until " + to,
                        supplier,
                        profile,
                        date,
                        amount,
                        gross);
        }
        if (allocations.isEmpty())
            return outcome(
                    "NO_ALLOCATIONS",
                    "Nothing is allocated to invoices; an advance carries no withholding tax",
                    supplier,
                    profile,
                    date,
                    amount,
                    gross);
        var code = s.one("SELECT * FROM tax_codes WHERE tenant_id=? AND id=?", tenant, profile.get("tax_code_id"));
        if (!Boolean.TRUE.equals(code.get("active"))) {
            String message = "Withholding code " + code.get("code") + " is inactive; reactivate it or change "
                    + supplier.get("name") + "'s WHT profile";
            require(!strict, message);
            return outcome("CODE_INACTIVE", message, supplier, profile, date, amount, gross);
        }
        TaxCalculator.CodeDef def;
        try {
            def = tax.definition(tenant, str(code, "id"), date);
        } catch (ResponseStatusException e) {
            if (strict) throw e;
            return outcome("NO_RATE", e.getReason(), supplier, profile, date, amount, gross);
        }
        var component = def.components().getFirst();
        boolean net = "NET".equals(code.get("withholding_base"));
        int scale = TaxService.scale(str(s.one("SELECT currency FROM tenants WHERE id=?", tenant), "currency"));
        var bases = new ArrayList<BigDecimal>();
        var invoices = new ArrayList<Map<String, Object>>();
        BigDecimal base = BigDecimal.ZERO;
        for (var l : allocations) {
            var invoice = s.one(
                    "SELECT id,number,supplier_reference,supplier_id,amount,total_amount FROM supplier_invoices WHERE tenant_id=? AND in_company(supplier_invoices.company_id) AND id=?",
                    tenant,
                    l.invoiceId());
            require(
                    invoice.get("supplier_id").equals(supplierId),
                    "Invoice " + invoice.get("number") + " belongs to another supplier");
            BigDecimal total = dec(invoice.get("total_amount"));
            BigDecimal b = net && total.signum() > 0
                    ? l.amount()
                            .multiply(dec(invoice.get("amount")))
                            .divide(total, DIVISION)
                            .setScale(scale, RoundingMode.HALF_UP)
                    : l.amount().setScale(scale, RoundingMode.HALF_UP);
            bases.add(b);
            invoices.add(invoice);
            base = base.add(b);
        }
        // rounded once per payment; each invoice's share is round(running exact) - previous rounded running total
        var lines = new ArrayList<Line>();
        BigDecimal running = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO.setScale(scale);
        for (int i = 0; i < allocations.size(); i++) {
            BigDecimal before = running.setScale(scale, RoundingMode.HALF_UP);
            running = running.add(bases.get(i).multiply(component.rate()).divide(HUNDRED));
            BigDecimal share = running.setScale(scale, RoundingMode.HALF_UP).subtract(before);
            total = total.add(share);
            var l = allocations.get(i);
            lines.add(new Line(
                    l.lineNo(),
                    l.invoiceId(),
                    str(invoices.get(i), "number"),
                    str(invoices.get(i), "supplier_reference"),
                    l.amount(),
                    bases.get(i),
                    share));
        }
        String status = total.signum() > 0 ? "APPLIES" : "ZERO";
        return new Computation(
                status,
                status.equals("APPLIES")
                        ? code.get("code") + " " + pct(component.rate()) + " of " + rupees(base)
                                + (net ? " (invoice amounts without tax)" : " (invoice amounts with tax)")
                        : "The withholding tax rounds to nothing",
                supplier,
                profile,
                code,
                component,
                date,
                amount,
                gross,
                base,
                total,
                lines);
    }

    private static Computation outcome(
            String status,
            String message,
            Map<String, Object> supplier,
            Map<String, Object> profile,
            LocalDate date,
            BigDecimal amount,
            BigDecimal gross) {
        return new Computation(
                status, message, supplier, profile, null, null, date, amount, gross, null, BigDecimal.ZERO, List.of());
    }

    /** The computation as JSON for the payment dialog and drawer. */
    static Map<String, Object> describe(Computation c) {
        var out = new LinkedHashMap<String, Object>();
        out.put("status", c.status());
        out.put("applies", c.applies());
        out.put("message", c.message());
        out.put("supplier_id", c.supplier().get("id"));
        out.put("supplier", c.supplier().get("name"));
        out.put("supplier_tax_id", c.supplier().get("tax_id"));
        out.put("date", c.date().toString());
        out.put("amount", c.amount());
        out.put("gross", c.gross());
        out.put("base", c.base());
        out.put("tax", c.tax());
        out.put("net", c.net());
        out.put(
                "code",
                c.code() == null
                        ? null
                        : Map.of(
                                "id", c.code().get("id"),
                                "code", c.code().get("code"),
                                "name", c.code().get("name"),
                                "base", c.code().get("withholding_base")));
        out.put("rate", c.component() == null ? null : c.component().rate());
        out.put("rate_version_id", c.component() == null ? null : c.component().rateVersionId());
        out.put(
                "effective_from",
                c.component() == null ? null : c.component().from().toString());
        var p = c.profile();
        out.put(
                "exemption",
                p == null || p.get("exemption_reference") == null
                        ? null
                        : Map.of(
                                "reference",
                                p.get("exemption_reference"),
                                "from",
                                p.get("exemption_from") == null
                                        ? ""
                                        : p.get("exemption_from").toString(),
                                "to",
                                p.get("exemption_to").toString()));
        var lines = new ArrayList<Map<String, Object>>();
        for (var l : c.lines()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("line_no", l.lineNo());
            row.put("invoice_id", l.invoiceId());
            row.put("invoice_number", l.invoiceNumber());
            row.put("supplier_reference", l.supplierReference());
            row.put("allocated", l.allocated());
            row.put("base", l.base());
            row.put("tax", l.tax());
            lines.add(row);
        }
        out.put("lines", lines);
        return out;
    }

    private String nextNumber(Actor a, int year) {
        String prefix = "WHT-" + year + "-";
        Integer last = s.db().queryForObject(
                        "SELECT COALESCE(MAX(substring(number from 10)::int),0) FROM wht_certificates WHERE tenant_id=? AND in_company(wht_certificates.company_id) AND number LIKE ?",
                        Integer.class,
                        a.tenant(),
                        prefix + "%");
        return prefix + String.format(Locale.ROOT, "%06d", (last == null ? 0 : last) + 1);
    }

    static void validateAccount(Store store, Actor actor, String account) {
        require(
                !store.list(
                                "SELECT 1 FROM gl_accounts WHERE tenant_id=? AND code=? AND active AND postable AND type='LIABILITY'",
                                actor.tenant(),
                                account)
                        .isEmpty(),
                "Withholding account " + account
                        + " must be an active liability posting account in your chart of accounts");
    }

    static String rupees(BigDecimal value) {
        return "Rs. " + String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    static String pct(BigDecimal rate) {
        return rate.stripTrailingZeros().toPlainString() + " %";
    }
}
