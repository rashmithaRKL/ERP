package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.tax.TaxQuery.cell;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Statutory tax read model (V41; ADMIN and FINANCE unless noted): regime versions with their status and application
 * history, the read-only version preview, supplier WHT profiles, WHT certificates (list, detail, CSV), the WHT of one
 * supplier payment (payables readers) and the WHT preview for the payment dialog, and the statutory schedules (VAT
 * output and input listings, WHT schedule, levy summary) on screen and as CSV. Every schedule is <b>prepared for review,
 * not an official filing format</b>.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StatutoryQuery {
    /** The label on every schedule and certificate, on screen and in the CSV. */
    public static final String LABEL = "Prepared for review, not an official filing format";

    /** The payables readers (FINANCE, PLANNER, WAREHOUSE; ADMIN always): they see a payment's WHT in its drawer. */
    static final String[] PAYMENT_READERS = {"FINANCE", "PLANNER", "WAREHOUSE"};

    /** Rows a schedule shows on screen at most (totals always cover the whole period; the CSV has the rest). */
    static final int SCREEN_CAP = 1_000;

    private static final Map<String, String> PATHS = Map.of(
            "vat-output", "VAT_OUTPUT",
            "vat-input", "VAT_INPUT",
            "wht", "WHT",
            "levies", "LEVY");

    private final Store s;
    private final RegimeEngine engine;
    private final WithholdingService withholding;

    StatutoryQuery(Store s, RegimeEngine engine, WithholdingService withholding) {
        this.s = s;
        this.engine = engine;
        this.withholding = withholding;
    }

    // ------------------------------------------------------------------ regime versions

    /** Every regime with its versions (status for this workspace), the pending version and the application history. */
    public Map<String, Object> regimes(Actor a) {
        a.allow(TaxAdminService.MANAGERS);
        var f = engine.following(a.tenant());
        LocalDate today = TaxService.today();
        var regimes = new ArrayList<Map<String, Object>>();
        for (var r : engine.regimes().values()) {
            var versions = new ArrayList<Map<String, Object>>();
            for (var v : r.versions()) {
                var row = RegimeEngine.versionRow(v);
                row.put("status", RegimeEngine.status(r, v, f, today));
                String blocked = RegimeEngine.blocked(r, f, v);
                row.put(
                        "can_apply",
                        blocked == null && !RegimeEngine.status(r, v, f, today).equals("APPLIED"));
                row.put("blocked_reason", blocked);
                row.put(
                        "codes",
                        v.codes().stream().map(TaxRegime.TemplateCode::code).toList());
                versions.add(row);
            }
            var row = new LinkedHashMap<String, Object>();
            row.put("code", r.code());
            row.put("country", r.country());
            row.put("name", r.name());
            row.put("rounding", r.rounding());
            row.put("prices_include_tax", r.pricesIncludeTax());
            row.put("notes", r.notes());
            row.put("followed", r.code().equals(f.regime()));
            row.put("versions", versions);
            regimes.add(row);
        }
        var pending = engine.pendingVersion(a.tenant(), today);
        var out = new LinkedHashMap<String, Object>();
        out.put("following", RegimeEngine.followingRow(f));
        out.put("pending", pending == null ? null : RegimeEngine.versionRow(pending));
        out.put("regimes", regimes);
        out.put("applications", s.list("""
                SELECT x.id,x.regime,x.version,x.effective_from::text AS effective_from,x.title,x.created_codes,x.added_rates,
                       x.kept_codes,x.skipped_rates,x.summary,x.applied_at,
                       (SELECT u.name FROM users u WHERE u.id=x.applied_by) AS applied_by
                FROM tax_regime_applications x WHERE x.tenant_id=? AND in_company(x.company_id)
                ORDER BY x.applied_at DESC,x.id DESC LIMIT 50""", a.tenant()));
        out.put("disclaimer", TaxRegime.DISCLAIMER);
        out.put("today", today.toString());
        return out;
    }

    /** What applying a version would change, read-only (nothing is stored). */
    public Map<String, Object> preview(Actor a, String regime, String version) {
        a.allow(TaxAdminService.MANAGERS);
        var r = engine.regime(regime, "Unknown tax regime");
        return engine.preview(a, r, RegimeEngine.version(r, version));
    }

    // ------------------------------------------------------------------ supplier WHT profiles

    private static final String PROFILE = """
            SELECT p.id,p.name,p.tax_id,p.tax_registered,p.active,
                   COALESCE(w.subject,false) AS subject,w.tax_code_id,c.code AS tax_code,c.name AS tax_code_name,
                   c.withholding_base,c.active AS tax_code_active,w.exemption_reference,
                   w.exemption_from::text AS exemption_from,w.exemption_to::text AS exemption_to,w.updated_at,
                   (SELECT u.name FROM users u WHERE u.id=w.updated_by) AS updated_by,
                   CASE WHEN w.exemption_to IS NULL THEN 'NONE'
                        WHEN w.exemption_to<? THEN 'EXPIRED'
                        WHEN w.exemption_from IS NOT NULL AND w.exemption_from>? THEN 'UPCOMING'
                        WHEN w.exemption_to<=? THEN 'EXPIRING'
                        ELSE 'ACTIVE' END AS exemption_status,
                   (SELECT COUNT(*) FROM wht_certificates x WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.supplier_id=p.id
                      AND x.status='ISSUED') AS certificates,
                   (SELECT COALESCE(SUM(x.tax),0) FROM wht_certificates x WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id)
                      AND x.supplier_id=p.id AND x.status='ISSUED') AS withheld
            FROM partners p
            LEFT JOIN partner_withholding w ON w.tenant_id=p.tenant_id AND w.partner_id=p.id
            LEFT JOIN tax_codes c ON c.tenant_id=w.tenant_id AND c.id=w.tax_code_id""";

    /**
     * Suppliers with their WHT profile, by name (keyset {@code after}); {@code show}: {@code all}, {@code subject},
     * {@code exempt} (an exemption on record) or {@code expiring} (an exemption ending within 30 days).
     */
    public Map<String, Object> partners(Actor a, String q, String show, int limit, String after) {
        a.allow(TaxAdminService.MANAGERS);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        LocalDate today = TaxService.today();
        var args = new ArrayList<Object>(List.of(today, today, today.plusDays(30), a.tenant()));
        var sql = new StringBuilder(PROFILE + " WHERE p.tenant_id=? AND p.type='SUPPLIER'");
        String term = blank(q);
        if (term != null) {
            String like = "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (p.name ILIKE ? OR p.tax_id ILIKE ?)");
            args.add(like);
            args.add(like);
        }
        switch (show == null || show.isBlank() ? "all" : show.strip()) {
            case "all" -> {}
            case "subject" -> sql.append(" AND w.subject");
            case "exempt" -> sql.append(" AND w.exemption_to IS NOT NULL");
            case "expiring" -> {
                sql.append(" AND w.exemption_to BETWEEN ? AND ?");
                args.add(today);
                args.add(today.plusDays(30));
            }
            default ->
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Show all, subject, exempt or expiring suppliers");
        }
        String cursor = blank(after);
        sql.append(" AND (?::text IS NULL OR (p.name,p.id) > (SELECT x.name,x.id FROM partners x"
                + " WHERE x.tenant_id=p.tenant_id AND x.id=?)) ORDER BY p.name,p.id LIMIT ?");
        args.add(cursor);
        args.add(cursor);
        args.add(limit + 1);
        var rows = s.list(sql.toString(), args.toArray());
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var codes = s.list("""
                SELECT c.id,c.code,c.name,c.withholding_base,c.active,
                       (SELECT v.rate FROM tax_components k JOIN tax_rate_versions v
                          ON v.tenant_id=k.tenant_id AND v.component_id=k.id
                        WHERE k.tenant_id=c.tenant_id AND k.tax_code_id=c.id AND v.effective_from<=?
                        ORDER BY v.effective_from DESC LIMIT 1) AS current_rate
                FROM tax_codes c WHERE c.tenant_id=? AND c.category='WHT' ORDER BY c.active DESC,c.code""", today, a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        out.put("codes", codes);
        out.put("today", today.toString());
        return out;
    }

    /** One supplier's WHT profile. */
    public Map<String, Object> partner(Actor a, String id) {
        a.allow(TaxAdminService.MANAGERS);
        LocalDate today = TaxService.today();
        return s.one(
                PROFILE + " WHERE p.tenant_id=? AND p.id=? AND p.type='SUPPLIER'",
                today,
                today,
                today.plusDays(30),
                a.tenant(),
                id);
    }

    // ------------------------------------------------------------------ WHT certificates

    /** Certificate list filter: payment dates (inclusive), supplier, status and free text. */
    public record CertificateFilter(String from, String to, String supplierId, String status, String q) {}

    private static final String CERTIFICATE = """
            SELECT w.id,w.number,w.payment_id,w.payment_number,w.payment_date::text AS payment_date,w.supplier_id,
                   w.supplier_name,w.supplier_tax_id,w.tax_code_id,c.code AS tax_code,c.name AS tax_code_name,w.rate,
                   w.withholding_base,w.account_code,w.gross_amount,w.base,w.tax,w.net_paid,w.invoice_count,w.status,
                   w.cancellation_date::text AS cancellation_date,w.cancel_reason,w.created_at,w.cancelled_at,
                   (SELECT u.name FROM users u WHERE u.id=w.created_by) AS created_by,
                   (SELECT u.name FROM users u WHERE u.id=w.cancelled_by) AS cancelled_by
            FROM wht_certificates w
            JOIN tax_codes c ON in_company(w.company_id) AND c.tenant_id=w.tenant_id AND c.id=w.tax_code_id""";

    /** Certificates, newest payment date first (keyset {@code before}), with the filter's issued totals. */
    public Map<String, Object> certificates(Actor a, CertificateFilter f, int limit, String before) {
        a.allow(TaxAdminService.MANAGERS);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        var sql = new StringBuilder(" WHERE w.tenant_id=?");
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        if (blank(f.from()) != null) {
            sql.append(" AND w.payment_date>=?");
            args.add(TaxAdminService.date(f.from().strip()));
        }
        if (blank(f.to()) != null) {
            sql.append(" AND w.payment_date<=?");
            args.add(TaxAdminService.date(f.to().strip()));
        }
        if (blank(f.supplierId()) != null) {
            sql.append(" AND w.supplier_id=?");
            args.add(f.supplierId().strip());
        }
        if (blank(f.status()) != null) {
            String st = f.status().strip().toUpperCase(Locale.ROOT);
            require(st.equals("ISSUED") || st.equals("CANCELLED"), "Status must be ISSUED or CANCELLED");
            sql.append(" AND w.status=?");
            args.add(st);
        }
        if (blank(f.q()) != null) {
            String like = "%"
                    + f.q().strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (w.number ILIKE ? OR w.payment_number ILIKE ? OR w.supplier_name ILIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        var page = new ArrayList<>(args);
        String cursor = blank(before);
        page.add(cursor);
        page.add(cursor);
        page.add(limit + 1);
        var rows = s.list(CERTIFICATE + sql + """
                 AND (?::text IS NULL OR (w.payment_date,w.id) <
                      (SELECT x.payment_date,x.id FROM wht_certificates x WHERE x.tenant_id=w.tenant_id AND in_company(x.company_id) AND x.id=?))
                ORDER BY w.payment_date DESC,w.id DESC LIMIT ?""", page.toArray());
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var summary = s.one("""
                SELECT COUNT(*) AS certificates,COUNT(*) FILTER (WHERE w.status='ISSUED') AS issued,
                       COALESCE(SUM(w.base) FILTER (WHERE w.status='ISSUED'),0) AS base,
                       COALESCE(SUM(w.tax) FILTER (WHERE w.status='ISSUED'),0) AS tax
                FROM (SELECT * FROM wht_certificates x WHERE in_company(x.company_id)) w""" + sql, args.toArray());
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        out.put("summary", summary);
        return out;
    }

    /** One certificate with its invoice lines, the withholding agent (the workspace) and the review label. */
    public Map<String, Object> certificate(Actor a, String id) {
        a.allow(TaxAdminService.MANAGERS);
        var out = new LinkedHashMap<>(s.one(CERTIFICATE + " WHERE w.tenant_id=? AND w.id=?", a.tenant(), id));
        out.put("lines", s.list("""
                SELECT l.line_no,i.id AS invoice_id,i.number AS invoice_number,i.supplier_reference,
                       i.invoice_date::text AS invoice_date,pl.amount AS allocated,l.base,l.tax
                FROM tax_lines l
                LEFT JOIN supplier_payment_lines pl
                  ON pl.tenant_id=l.tenant_id AND in_company(pl.company_id) AND pl.payment_id=l.source_id AND pl.line_no=l.line_no
                LEFT JOIN supplier_invoices i ON i.tenant_id=pl.tenant_id AND in_company(i.company_id) AND i.id=pl.invoice_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type=? AND l.source_id=?
                ORDER BY l.line_no""", a.tenant(), WithholdingService.SOURCE, out.get("payment_id")));
        var tenant = s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant());
        out.put("agent", tenant.get("name"));
        out.put("currency", tenant.get("currency"));
        out.put("label", LABEL);
        out.put("disclaimer", TaxRegime.DISCLAIMER);
        return out;
    }

    /** A certificate as CSV (field/value block, then its invoice lines). */
    public String certificateCsv(Map<String, Object> c) {
        var out = new StringBuilder("﻿");
        out.append(cell(LABEL)).append("\r\n");
        out.append(cell("WHT certificate"))
                .append(',')
                .append(cell(c.get("number")))
                .append("\r\n");
        out.append("Field,Value\r\n");
        field(out, "Withholding agent", c.get("agent"));
        field(out, "Supplier", c.get("supplier_name"));
        field(out, "Supplier tax ID", c.get("supplier_tax_id"));
        field(out, "Payment", c.get("payment_number"));
        field(out, "Payment date", c.get("payment_date"));
        field(out, "WHT code", c.get("tax_code"));
        field(out, "Rate %", number(c.get("rate"), 4));
        field(out, "Computed on", "NET".equals(c.get("withholding_base")) ? "Amounts without tax" : "Amounts with tax");
        field(out, "Paid to invoices (gross)", number(c.get("gross_amount"), 2));
        field(out, "Base", number(c.get("base"), 2));
        field(out, "Tax withheld", number(c.get("tax"), 2));
        field(out, "Net paid", number(c.get("net_paid"), 2));
        field(out, "Status", c.get("status"));
        if (c.get("cancellation_date") != null) {
            field(out, "Cancelled on", c.get("cancellation_date"));
            field(out, "Cancellation reason", c.get("cancel_reason"));
        }
        field(out, "Currency", c.get("currency"));
        out.append("\r\nLine,Invoice,Supplier reference,Invoice date,Allocated,Base,Tax withheld\r\n");
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) c.get("lines");
        for (var l : lines)
            out.append(String.join(
                            ",",
                            cell(l.get("line_no")),
                            cell(l.get("invoice_number")),
                            cell(l.get("supplier_reference")),
                            cell(l.get("invoice_date")),
                            number(l.get("allocated"), 2),
                            number(l.get("base"), 2),
                            number(l.get("tax"), 2)))
                    .append("\r\n");
        return out.toString();
    }

    private static void field(StringBuilder out, String name, Object value) {
        out.append(cell(name)).append(',').append(cell(value)).append("\r\n");
    }

    // ------------------------------------------------------------------ one payment's WHT (payment drawer and dialog)

    /**
     * The WHT of a supplier payment: its certificate once posted ({@code mode} CERTIFICATE), an estimate while it is a
     * draft or awaiting approval (ESTIMATE: what posting it on its payment date would withhold), otherwise NONE.
     */
    public Map<String, Object> payment(Actor a, String paymentId) {
        a.allow(PAYMENT_READERS);
        var p = s.one(
                "SELECT * FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id) AND id=?",
                a.tenant(),
                paymentId);
        var out = new LinkedHashMap<String, Object>();
        out.put("payment_id", paymentId);
        out.put("payment_status", p.get("status"));
        BigDecimal amount = dec(p.get("amount"));
        boolean manager = a.role().equals("ADMIN") || a.role().equals("FINANCE");
        var certs = s.list(CERTIFICATE + " WHERE w.tenant_id=? AND w.payment_id=?", a.tenant(), paymentId);
        if (!certs.isEmpty()) {
            var c = certs.getFirst();
            out.put("mode", "CERTIFICATE");
            out.put("applies", true);
            out.put("amount", amount);
            out.put("tax", c.get("tax"));
            out.put("net", amount.subtract(dec(c.get("tax"))));
            out.put(
                    "message",
                    c.get("tax_code") + " " + WithholdingService.pct(dec(c.get("rate"))) + " of "
                            + WithholdingService.rupees(dec(c.get("base")))
                            + (c.get("status").equals("CANCELLED")
                                    ? " · certificate cancelled with the reversal"
                                    : ""));
            if (manager) out.put("certificate", c);
            return out;
        }
        String status = str(p, "status");
        if (status.equals("DRAFT") || status.equals("SUBMITTED")) {
            var allocations = new ArrayList<WithholdingService.Allocation>();
            for (var l : s.list(
                    "SELECT line_no,invoice_id,amount FROM supplier_payment_lines WHERE tenant_id=? AND in_company(supplier_payment_lines.company_id) AND payment_id=? ORDER BY line_no",
                    a.tenant(),
                    paymentId))
                allocations.add(new WithholdingService.Allocation(
                        ((Number) l.get("line_no")).intValue(), str(l, "invoice_id"), dec(l.get("amount"))));
            var c = withholding.compute(
                    a.tenant(),
                    str(p, "supplier_id"),
                    TaxService.toDate(p.get("payment_date")),
                    amount,
                    allocations,
                    false);
            out.put("mode", "ESTIMATE");
            if (manager) {
                out.putAll(WithholdingService.describe(c));
            } else {
                out.put("status", c.status());
                out.put("applies", c.applies());
                out.put("amount", c.amount());
                out.put("tax", c.tax());
                out.put("net", c.net());
            }
            out.put("payment_status", p.get("status"));
            return out;
        }
        out.put("mode", "NONE");
        out.put("applies", false);
        out.put("amount", amount);
        out.put("tax", BigDecimal.ZERO);
        out.put("net", amount);
        out.put(
                "message",
                status.equals("CANCELLED") ? "The payment was cancelled" : "No tax was withheld from this payment");
        return out;
    }

    /** What posting a payment with these allocations would withhold (the payment dialog; nothing is stored). */
    public Map<String, Object> preview(Actor a, StatutoryCommands.WithholdingPreview c) {
        a.allow(TaxAdminService.MANAGERS);
        var allocations = new ArrayList<WithholdingService.Allocation>();
        for (int i = 0; i < c.allocations().size(); i++) {
            var l = c.allocations().get(i);
            allocations.add(new WithholdingService.Allocation(i + 1, l.invoiceId(), l.amount()));
        }
        var result = withholding.compute(
                a.tenant(), c.supplierId(), TaxAdminService.date(c.paymentDate()), c.amount(), allocations, false);
        var out = new LinkedHashMap<String, Object>();
        out.put("mode", "PREVIEW");
        out.putAll(WithholdingService.describe(result));
        return out;
    }

    // ------------------------------------------------------------------ statutory schedules

    /** The schedule code of a URL path segment ({@code vat-output}, {@code vat-input}, {@code wht}, {@code levies}). */
    static String code(String path) {
        String code = PATHS.get(path);
        if (code == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown statutory schedule");
        return code;
    }

    static String title(String code) {
        return switch (code) {
            case "VAT_OUTPUT" -> "VAT output listing";
            case "VAT_INPUT" -> "VAT input listing";
            case "WHT" -> "WHT schedule";
            case "LEVY" -> "Levy summary";
            default -> "WHT certificate";
        };
    }

    /** A period of a schedule: posting dates {@code from}–{@code to}, at most a year. */
    record Period(LocalDate from, LocalDate to) {}

    static Period period(String from, String to) {
        LocalDate start = TaxAdminService.date(from);
        LocalDate end = TaxAdminService.date(to);
        require(!end.isBefore(start), "The period ends before it starts");
        require(!end.isAfter(start.plusYears(1).minusDays(1)), "Choose a period of at most one year");
        return new Period(start, end);
    }

    /** A schedule on screen (at most {@link #SCREEN_CAP} rows; the totals cover the whole period). */
    public Map<String, Object> schedule(Actor a, String path, String from, String to) {
        a.allow(TaxAdminService.MANAGERS);
        return build(a, code(path), period(from, to), SCREEN_CAP);
    }

    /** A CSV download: the body and the number of data rows (for the export log). */
    public record Csv(String code, Period period, String body, long rows) {}

    /** A schedule as CSV (at most {@link TaxQuery#EXPORT_CAP} rows). */
    public Csv scheduleCsv(Actor a, String path, String from, String to) {
        a.allow(TaxAdminService.MANAGERS);
        String code = code(path);
        var p = period(from, to);
        var data = build(a, code, p, TaxQuery.EXPORT_CAP);
        @SuppressWarnings("unchecked")
        var rows = (List<Map<String, Object>>) data.get("rows");
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Object>) data.get("totals");
        var out = new StringBuilder("﻿");
        out.append(cell(LABEL)).append("\r\n");
        out.append(cell(title(code)))
                .append(',')
                .append(cell(p.from()))
                .append(',')
                .append(cell(p.to()))
                .append(',')
                .append(cell(data.get("currency")))
                .append("\r\n");
        switch (code) {
            case "VAT_OUTPUT", "VAT_INPUT" -> {
                out.append("Posting date,Document date,Document type,Document,Partner,Partner tax ID,Tax codes,"
                        + "Standard-rated value,Zero-rated value,Exempt value,VAT,Levy,Total\r\n");
                for (var r : rows)
                    out.append(String.join(
                                    ",",
                                    cell(r.get("posting_date")),
                                    cell(r.get("document_date")),
                                    cell(r.get("source_type")),
                                    cell(r.get("source_number")),
                                    cell(r.get("partner")),
                                    cell(r.get("partner_tax_id")),
                                    cell(r.get("codes")),
                                    number(r.get("standard_base"), 2),
                                    number(r.get("zero_rated_base"), 2),
                                    number(r.get("exempt_base"), 2),
                                    number(r.get("vat"), 2),
                                    number(r.get("levy"), 2),
                                    number(r.get("total"), 2)))
                            .append("\r\n");
                out.append(String.join(
                                ",",
                                cell("Total"),
                                cell(totals.get("documents") + " documents"),
                                "",
                                "",
                                "",
                                "",
                                "",
                                number(totals.get("standard_base"), 2),
                                number(totals.get("zero_rated_base"), 2),
                                number(totals.get("exempt_base"), 2),
                                number(totals.get("vat"), 2),
                                number(totals.get("levy"), 2),
                                number(totals.get("total"), 2)))
                        .append("\r\n");
            }
            case "WHT" -> {
                out.append("Month,Posting date,Certificate,Entry,Status,Payment,Payment date,Supplier,"
                        + "Supplier tax ID,WHT code,Rate %,Base,WHT\r\n");
                for (var r : rows)
                    out.append(String.join(
                                    ",",
                                    cell(r.get("month")),
                                    cell(r.get("posting_date")),
                                    cell(r.get("certificate")),
                                    cell(r.get("entry")),
                                    cell(r.get("status")),
                                    cell(r.get("payment_number")),
                                    cell(r.get("payment_date")),
                                    cell(r.get("supplier")),
                                    cell(r.get("supplier_tax_id")),
                                    cell(r.get("tax_code")),
                                    number(r.get("rate"), 4),
                                    number(r.get("base"), 2),
                                    number(r.get("tax"), 2)))
                            .append("\r\n");
                out.append("\r\nSupplier,Supplier tax ID,Certificates,Base,WHT\r\n");
                @SuppressWarnings("unchecked")
                var suppliers = (List<Map<String, Object>>) data.get("suppliers");
                for (var r : suppliers)
                    out.append(String.join(
                                    ",",
                                    cell(r.get("supplier")),
                                    cell(r.get("supplier_tax_id")),
                                    cell(r.get("certificates")),
                                    number(r.get("base"), 2),
                                    number(r.get("tax"), 2)))
                            .append("\r\n");
                out.append(String.join(
                                ",",
                                cell("Total"),
                                "",
                                cell(totals.get("certificates")),
                                number(totals.get("base"), 2),
                                number(totals.get("tax"), 2)))
                        .append("\r\n");
            }
            default -> {
                out.append("Levy code,Month,Tax code,Rate %,Base,Levy,Documents\r\n");
                for (var r : rows)
                    out.append(String.join(
                                    ",",
                                    cell(r.get("levy_code")),
                                    cell(r.get("month")),
                                    cell(r.get("tax_code")),
                                    number(r.get("rate"), 4),
                                    number(r.get("base"), 2),
                                    number(r.get("levy"), 2),
                                    cell(r.get("documents"))))
                            .append("\r\n");
                out.append("\r\nLevy code,Base,Levy,Documents\r\n");
                @SuppressWarnings("unchecked")
                var levies = (List<Map<String, Object>>) data.get("levies");
                for (var r : levies)
                    out.append(String.join(
                                    ",",
                                    cell(r.get("levy_code")),
                                    number(r.get("base"), 2),
                                    number(r.get("levy"), 2),
                                    cell(r.get("documents"))))
                            .append("\r\n");
            }
        }
        if (Boolean.TRUE.equals(data.get("truncated")))
            out.append(cell("Only the first " + TaxQuery.EXPORT_CAP + " rows are listed"))
                    .append("\r\n");
        return new Csv(code, p, out.toString(), rows.size());
    }

    private Map<String, Object> build(Actor a, String code, Period p, int cap) {
        var tenant = s.one("SELECT currency FROM tenants WHERE id=?", a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("schedule", code);
        out.put("title", title(code));
        out.put("from", p.from().toString());
        out.put("to", p.to().toString());
        out.put("label", LABEL);
        out.put("disclaimer", TaxRegime.DISCLAIMER);
        out.put("currency", tenant.get("currency"));
        List<Map<String, Object>> rows;
        switch (code) {
            case "VAT_OUTPUT", "VAT_INPUT" -> {
                String direction = code.equals("VAT_OUTPUT") ? "OUTPUT" : "INPUT";
                rows = s.list(VAT_ROWS, a.tenant(), direction, p.from(), p.to(), cap + 1);
                var totals = new LinkedHashMap<>(s.one(VAT_TOTALS, a.tenant(), direction, p.from(), p.to()));
                out.put("totals", totals);
                BigDecimal taxes = dec(totals.get("vat")).add(dec(totals.get("levy")));
                out.put("ledger", ledger(a, direction, p, taxes));
            }
            case "WHT" -> {
                rows = s.list(
                        WHT_ROWS,
                        WithholdingService.SOURCE,
                        a.tenant(),
                        p.from(),
                        p.to(),
                        WithholdingService.SOURCE,
                        cap + 1);
                out.put("suppliers", s.list("""
                                SELECT w.supplier_id,w.supplier_name AS supplier,w.supplier_tax_id,
                                       COUNT(DISTINCT w.id) FILTER (WHERE l.source_type=?) AS certificates,
                                       SUM(l.base) AS base,SUM(l.tax) AS tax
                                FROM tax_lines l
                                JOIN wht_certificates w ON w.tenant_id=l.tenant_id AND in_company(w.company_id) AND w.payment_id=l.source_id
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='WITHHELD' AND l.posting_date BETWEEN ? AND ?
                                GROUP BY w.supplier_id,w.supplier_name,w.supplier_tax_id
                                ORDER BY w.supplier_name,w.supplier_id""", WithholdingService.SOURCE, a.tenant(), p.from(), p.to()));
                out.put("months", s.list("""
                                SELECT to_char(l.posting_date,'YYYY-MM') AS month,SUM(l.base) AS base,SUM(l.tax) AS tax,
                                       COUNT(DISTINCT l.source_id) FILTER (WHERE l.source_type=?) AS certificates
                                FROM tax_lines l
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='WITHHELD' AND l.posting_date BETWEEN ? AND ?
                                GROUP BY 1 ORDER BY 1""", WithholdingService.SOURCE, a.tenant(), p.from(), p.to()));
                var totals =
                        s.one("""
                                SELECT COUNT(DISTINCT l.source_id) FILTER (WHERE l.source_type=?) AS certificates,
                                       COUNT(DISTINCT l.source_id) FILTER (WHERE l.source_type<>?) AS reversals,
                                       COALESCE(SUM(l.base),0) AS base,COALESCE(SUM(l.tax),0) AS tax
                                FROM tax_lines l
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='WITHHELD' AND l.posting_date BETWEEN ? AND ?""", WithholdingService.SOURCE, WithholdingService.SOURCE, a.tenant(), p.from(), p.to());
                out.put("totals", totals);
                out.put("ledger", ledger(a, "WITHHELD", p, dec(totals.get("tax"))));
            }
            default -> {
                rows = s.list(LEVY_ROWS, a.tenant(), p.from(), p.to(), cap + 1);
                out.put("levies", s.list("""
                                SELECT k.levy_code,SUM(l.base) AS base,SUM(l.tax) AS levy,
                                       COUNT(DISTINCT (l.source_type,l.source_id)) AS documents
                                FROM tax_lines l
                                JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND k.levy_code IS NOT NULL
                                  AND l.posting_date BETWEEN ? AND ?
                                GROUP BY k.levy_code ORDER BY k.levy_code""", a.tenant(), p.from(), p.to()));
                out.put("totals", s.one("""
                                SELECT COALESCE(SUM(l.base),0) AS base,COALESCE(SUM(l.tax),0) AS levy,
                                       COUNT(DISTINCT (l.source_type,l.source_id)) AS documents
                                FROM tax_lines l
                                JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND k.levy_code IS NOT NULL
                                  AND l.posting_date BETWEEN ? AND ?""", a.tenant(), p.from(), p.to()));
            }
        }
        boolean truncated = rows.size() > cap;
        out.put("rows", truncated ? rows.subList(0, cap) : rows);
        out.put("truncated", truncated);
        out.put("empty", rows.isEmpty());
        return out;
    }

    private static final String VAT_ROWS = """
            SELECT l.source_type,l.source_id,l.source_number,MIN(l.posting_date)::text AS posting_date,
                   MIN(l.document_date)::text AS document_date,p.id AS partner_id,p.name AS partner,
                   p.tax_id AS partner_tax_id,string_agg(DISTINCT c.code,', ') AS codes,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='STANDARD'),0) AS standard_base,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='ZERO_RATED'),0) AS zero_rated_base,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='EXEMPT'),0) AS exempt_base,
                   COALESCE(SUM(l.tax) FILTER (WHERE k.levy_code IS NULL),0) AS vat,
                   COALESCE(SUM(l.tax) FILTER (WHERE k.levy_code IS NOT NULL),0) AS levy,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1),0) + COALESCE(SUM(l.tax),0) AS total
            FROM tax_lines l
            JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
            LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
            LEFT JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.partner_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction=? AND l.posting_date BETWEEN ? AND ?
            GROUP BY l.source_type,l.source_id,l.source_number,p.id,p.name,p.tax_id
            ORDER BY MIN(l.posting_date),l.source_number,l.source_id
            LIMIT ?""";

    private static final String VAT_TOTALS = """
            SELECT COUNT(DISTINCT (l.source_type,l.source_id)) AS documents,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='STANDARD'),0) AS standard_base,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='ZERO_RATED'),0) AS zero_rated_base,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='EXEMPT'),0) AS exempt_base,
                   COALESCE(SUM(l.tax) FILTER (WHERE k.levy_code IS NULL),0) AS vat,
                   COALESCE(SUM(l.tax) FILTER (WHERE k.levy_code IS NOT NULL),0) AS levy,
                   COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1),0) + COALESCE(SUM(l.tax),0) AS total,
                   COUNT(DISTINCT l.partner_id) FILTER (WHERE p.tax_id IS NULL OR btrim(p.tax_id)='') AS partners_without_tin
            FROM tax_lines l
            LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
            LEFT JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.partner_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction=? AND l.posting_date BETWEEN ? AND ?""";

    private static final String WHT_ROWS = """
            SELECT to_char(MIN(l.posting_date),'YYYY-MM') AS month,MIN(l.posting_date)::text AS posting_date,
                   w.id AS certificate_id,w.number AS certificate,
                   CASE WHEN l.source_type=? THEN 'ISSUED' ELSE 'REVERSAL' END AS entry,w.status,
                   w.payment_id,w.payment_number,w.payment_date::text AS payment_date,w.supplier_id,
                   w.supplier_name AS supplier,w.supplier_tax_id,c.code AS tax_code,w.rate,
                   SUM(l.base) AS base,SUM(l.tax) AS tax
            FROM tax_lines l
            JOIN wht_certificates w ON w.tenant_id=l.tenant_id AND in_company(w.company_id) AND w.payment_id=l.source_id
            JOIN tax_codes c ON c.tenant_id=w.tenant_id AND c.id=w.tax_code_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='WITHHELD' AND l.posting_date BETWEEN ? AND ?
            GROUP BY l.source_type,w.id,c.code
            ORDER BY MIN(l.posting_date),w.number,(l.source_type=?) DESC
            LIMIT ?""";

    private static final String LEVY_ROWS = """
            SELECT k.levy_code,to_char(l.posting_date,'YYYY-MM') AS month,c.code AS tax_code,l.rate,
                   SUM(l.base) AS base,SUM(l.tax) AS levy,COUNT(DISTINCT (l.source_type,l.source_id)) AS documents
            FROM tax_lines l
            JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
            JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND k.levy_code IS NOT NULL AND l.posting_date BETWEEN ? AND ?
            GROUP BY k.levy_code,2,c.code,l.rate
            ORDER BY k.levy_code,2,c.code,l.rate
            LIMIT ?""";

    /**
     * The ledger beside a schedule: the movement on the accounts its tax lines name (credits − debits for output and
     * withheld tax, debits − credits for input tax), every posting in the period included, and the difference from the
     * schedule's tax (non-zero when, for example, a manual journal or a remittance touched the account).
     */
    private Map<String, Object> ledger(Actor a, String direction, Period p, BigDecimal scheduled) {
        var accounts = s.db().queryForList(
                        "SELECT DISTINCT account_code FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction=? AND posting_date BETWEEN ? AND ? ORDER BY 1",
                        String.class,
                        a.tenant(),
                        direction,
                        p.from(),
                        p.to());
        if (accounts.isEmpty()) return null;
        String sign = direction.equals("INPUT") ? "l.debit-l.credit" : "l.credit-l.debit";
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        args.add(p.from());
        args.add(p.to());
        args.addAll(accounts);
        BigDecimal movement = dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(" + sign + "),0) "
                                + "FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date BETWEEN ? AND ? AND l.account IN ("
                                + String.join(
                                        ",", accounts.stream().map(x -> "?").toList()) + ")",
                        BigDecimal.class,
                        args.toArray()));
        var out = new LinkedHashMap<String, Object>();
        out.put("accounts", accounts);
        out.put("movement", movement);
        out.put("schedule", scheduled);
        out.put("difference", movement.subtract(scheduled));
        return out;
    }

    private static String number(Object value, int scale) {
        if (value == null) return "";
        return new BigDecimal(value.toString())
                .setScale(scale, RoundingMode.HALF_UP)
                .toPlainString();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
