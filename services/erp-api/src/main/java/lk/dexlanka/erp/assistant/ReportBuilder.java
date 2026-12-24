package lk.dexlanka.erp.assistant;

import static lk.dexlanka.erp.assistant.Report.amount;
import static lk.dexlanka.erp.assistant.Report.change;
import static lk.dexlanka.erp.assistant.Report.count;
import static lk.dexlanka.erp.assistant.Report.dec;
import static lk.dexlanka.erp.assistant.Report.percent;
import static lk.dexlanka.erp.assistant.Report.quantity;
import static lk.dexlanka.erp.assistant.Report.share;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import lk.dexlanka.erp.accounting.StatementsQuery;
import lk.dexlanka.erp.analytics.OperationsAnalyticsQuery;
import lk.dexlanka.erp.assistant.AssistantEvidence.Fact;
import lk.dexlanka.erp.assistant.AssistantEvidence.Source;
import lk.dexlanka.erp.assistant.Report.Table;
import lk.dexlanka.erp.inventory.InventoryQuery;
import lk.dexlanka.erp.payables.PayablesQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.quality.NcrQuery;
import lk.dexlanka.erp.receivables.StatementQuery;
import lk.dexlanka.erp.tax.IrdFiling;
import lk.dexlanka.erp.tax.IrdRules;
import lk.dexlanka.erp.tax.StatutoryQuery;
import lk.dexlanka.erp.tax.TaxQuery;
import lk.dexlanka.erp.tax.TaxRegime;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Builds Ask ERP reports from the same reads the ERP screens use. Each read keeps its own role check; this class adds
 * the report's role and module checks, because the assistant endpoint is not gated by module like the screens are.
 */
@Service
class ReportBuilder {
    /** EP-1 audience for production and quality cost figures (FieldAccess COST). */
    private static final Set<String> COST_ROLES = Set.of("ADMIN", "FINANCE", "PLANNER");

    private static final int TOP = 25;
    private static final String OPEN_MO = "('COMPLETED','CLOSED','CANCELLED')";
    private final Store s;
    private final Entitlements entitlements;
    private final TaxQuery taxes;
    private final StatutoryQuery statutory;
    private final StatementsQuery statements;
    private final StatementQuery receivables;
    private final PayablesQuery payables;
    private final InventoryQuery inventory;
    private final NcrQuery quality;
    private final OperationsAnalyticsQuery analytics;
    private final IrdFiling ird;

    enum Access {
        ALLOWED,
        ROLE,
        MODULE
    }

    /** What a report section adds before it becomes a {@link Report}. */
    private record Draft(List<Fact> highlights, List<String> findings, List<Table> tables, List<String> notes) {}

    private static final class Parts {
        final List<Fact> highlights = new ArrayList<>();
        final List<String> findings = new ArrayList<>();
        final List<Table> tables = new ArrayList<>();
        final List<String> notes = new ArrayList<>();

        void fact(String label, String value) {
            highlights.add(new Fact(label, value));
        }

        void finding(String text) {
            if (text != null && !text.isBlank()) findings.add(text);
        }

        Draft draft() {
            return new Draft(List.copyOf(highlights), List.copyOf(findings), List.copyOf(tables), List.copyOf(notes));
        }
    }

    ReportBuilder(
            Store s,
            Entitlements entitlements,
            TaxQuery taxes,
            StatutoryQuery statutory,
            StatementsQuery statements,
            StatementQuery receivables,
            PayablesQuery payables,
            InventoryQuery inventory,
            NcrQuery quality,
            OperationsAnalyticsQuery analytics,
            IrdFiling ird) {
        this.s = s;
        this.ird = ird;
        this.entitlements = entitlements;
        this.taxes = taxes;
        this.statutory = statutory;
        this.statements = statements;
        this.receivables = receivables;
        this.payables = payables;
        this.inventory = inventory;
        this.quality = quality;
        this.analytics = analytics;
    }

    Access access(Actor a, ReportKind kind) {
        if (!kind.allows(a.role())) return Access.ROLE;
        if (kind == ReportKind.SALES) {
            var plan = entitlements.of(a.tenant());
            return plan.includes("FINANCE") || plan.includes("SALES_PROCUREMENT") ? Access.ALLOWED : Access.MODULE;
        }
        if (kind.module != null && !entitlements.of(a.tenant()).includes(kind.module)) return Access.MODULE;
        return Access.ALLOWED;
    }

    /** The reports this user can run, for the "what can you build" answer. */
    List<ReportKind> available(Actor a) {
        return ReportKind.areas().stream()
                .filter(k -> access(a, k) == Access.ALLOWED)
                .toList();
    }

    Report build(Actor a, ReportKind kind, ReportPeriod period) {
        var tenant = s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant());
        String currency = Objects.toString(tenant.get("currency"), "");
        boolean asOf = kind == ReportKind.BALANCE_SHEET
                || kind == ReportKind.RECEIVABLES
                || kind == ReportKind.PAYABLES
                || kind == ReportKind.INVENTORY;
        ReportPeriod shown = kind == ReportKind.INVENTORY ? today() : period;
        var sources = new ArrayList<Source>();
        Draft d;
        if (kind == ReportKind.OVERVIEW) {
            d = overview(a, period, currency, sources);
        } else {
            d = section(a, kind, period, currency);
            sources.add(kind.source);
        }
        return new Report(
                Store.id(),
                kind,
                kind.title,
                shown,
                asOf,
                Objects.toString(tenant.get("name"), ""),
                currency,
                Instant.now(),
                a.name(),
                d.highlights(),
                d.findings(),
                null,
                null,
                d.tables(),
                d.notes(),
                List.copyOf(sources));
    }

    private Draft section(Actor a, ReportKind kind, ReportPeriod p, String cur) {
        return switch (kind) {
            case TAX -> tax(a, p, cur);
            case PROFIT_AND_LOSS -> profitAndLoss(a, p, cur);
            case BALANCE_SHEET -> balanceSheet(a, p, cur);
            case RECEIVABLES -> receivables(a, p, cur);
            case PAYABLES -> payables(a, p, cur);
            case INVENTORY -> inventory(a, cur);
            case SALES -> sales(a, p, cur);
            case PURCHASING -> purchasing(a, p, cur);
            case PRODUCTION -> production(a, p, cur);
            case QUALITY -> quality(a, p, cur);
            case OPERATIONS -> operations(a, p);
            case OVERVIEW -> throw new IllegalArgumentException("overview");
        };
    }

    // ------------------------------------------------------------------ overview

    private Draft overview(Actor a, ReportPeriod p, String cur, List<Source> sources) {
        var parts = new Parts();
        var skipped = new ArrayList<String>();
        for (ReportKind kind : ReportKind.areas()) {
            if (access(a, kind) != Access.ALLOWED) continue;
            Draft d;
            try {
                d = section(a, kind, p, cur);
            } catch (AccessDeniedException | ResponseStatusException | IllegalArgumentException e) {
                skipped.add(kind.title);
                continue;
            }
            if (d.highlights().isEmpty()) continue;
            String area = kind.title.replace(" report", "");
            var rows = d.highlights().stream()
                    .map(f -> List.of(f.label(), f.value()))
                    .toList();
            parts.tables.add(new Table(area, List.of("Figure", "Value"), List.of(false, true), rows, null));
            for (int i = 0; i < Math.min(2, d.highlights().size()); i++) {
                var f = d.highlights().get(i);
                parts.fact(area + " · " + f.label(), f.value());
            }
            d.findings().stream().limit(3).forEach(f -> parts.finding(area + ": " + f));
            sources.add(kind.source);
        }
        if (parts.tables.isEmpty()) parts.finding("Your role has no report areas with data in this workspace yet.");
        if (!skipped.isEmpty())
            parts.notes.add("Not included because the period does not suit them: " + String.join(", ", skipped) + ".");
        parts.notes.add("Balances (receivables, payables, inventory, balance sheet) are as of the end of the period; "
                + "inventory is always the current stock.");
        return parts.draft();
    }

    // ------------------------------------------------------------------ tax

    @SuppressWarnings("unchecked")
    private Draft tax(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var now = taxes.taxReturn(a, p.from().toString(), p.to().toString());
        var prior = p.previous();
        var before = (Map<String, Object>)
                taxes.taxReturn(a, prior.from().toString(), prior.to().toString())
                        .get("totals");
        var t = (Map<String, Object>) now.get("totals");
        var codes = (List<Map<String, Object>>) now.get("codes");
        BigDecimal out = dec(t.get("output_tax")), in = dec(t.get("input_tax")), net = dec(t.get("net_payable"));
        BigDecimal levy = dec(t.get("output_levy"));
        BigDecimal standard = dec(t.get("output_standard_base")),
                zero = dec(t.get("output_zero_rated_base")),
                exempt = dec(t.get("output_exempt_base"));
        BigDecimal purchases = dec(t.get("input_standard_base"))
                .add(dec(t.get("input_zero_rated_base")))
                .add(dec(t.get("input_exempt_base")));
        boolean hadBefore = dec(before.get("output_tax")).signum() != 0
                || dec(before.get("input_tax")).signum() != 0;
        parts.fact(
                net.signum() >= 0 ? "Net VAT payable" : "Net VAT refundable",
                money(cur, net.abs()) + suffix(hadBefore ? change(cur, net, dec(before.get("net_payable"))) : null));
        parts.fact("Output VAT", money(cur, out));
        parts.fact("Input VAT", money(cur, in));
        if (levy.signum() != 0 || dec(before.get("output_levy")).signum() != 0)
            parts.fact("Levies charged", money(cur, levy));
        parts.fact("Standard-rated sales", money(cur, standard));
        if (zero.signum() != 0) parts.fact("Zero-rated sales", money(cur, zero));
        if (exempt.signum() != 0) parts.fact("Exempt sales", money(cur, exempt));
        parts.fact("Purchases with tax lines", money(cur, purchases));
        long documents = codes.stream()
                .mapToLong(c -> dec(c.get("documents")).longValue())
                .sum();
        parts.fact("Documents", count(documents));

        if (codes.isEmpty()) {
            parts.finding("No tax was recorded on posted invoices in this period. Check that sales and supplier "
                    + "invoices for the period are posted with tax codes.");
        } else {
            if (net.signum() > 0)
                parts.finding(
                        "Output VAT exceeds input VAT by " + money(cur, net) + ", which is payable for the period.");
            else if (net.signum() < 0)
                parts.finding("Input VAT exceeds output VAT by " + money(cur, net.abs())
                        + ", a refund or carry-forward position for the period.");
            else parts.finding("Output and input VAT are equal, so no VAT is payable for the period.");
            if (hadBefore) compared(parts, "Net VAT", change(cur, net, dec(before.get("net_payable"))), prior);
            BigDecimal rate = share(out, standard);
            if (rate != null) parts.finding("Output VAT is " + percent(rate) + " of standard-rated sales.");
            BigDecimal recovery = share(in, out);
            if (recovery != null && in.signum() > 0)
                parts.finding("Input VAT recovers " + percent(recovery) + " of output VAT.");
            BigDecimal sales = standard.add(zero).add(exempt);
            BigDecimal relieved = share(zero.add(exempt), sales);
            if (relieved != null && relieved.signum() > 0)
                parts.finding("Zero-rated and exempt sales are " + percent(relieved) + " of sales; keep the "
                        + "supporting export and exemption documents.");
            codes.stream()
                    .max(Comparator.comparing(c -> dec(c.get("output_tax"))))
                    .filter(c -> out.signum() > 0)
                    .ifPresent(c -> parts.finding("Tax code " + c.get("code") + " carries "
                            + percent(share(dec(c.get("output_tax")), out)) + " of output VAT."));
            if (levy.signum() != 0)
                parts.finding(
                        "Levies of " + money(cur, levy) + " are reported separately and are not part of net VAT.");
        }

        var rows = new ArrayList<List<String>>();
        for (var c : codes)
            rows.add(List.of(
                    str(c, "code"),
                    str(c, "name"),
                    label(str(c, "kind")),
                    amount(c.get("output_base")),
                    amount(c.get("output_tax")),
                    amount(c.get("input_base")),
                    amount(c.get("input_tax")),
                    amount(c.get("output_levy")),
                    count(c.get("documents"))));
        parts.tables.add(new Table(
                "Tax by code (" + cur + ")",
                List.of("Code", "Name", "Kind", "Output base", "Output VAT", "Input base", "Input VAT", "Levy", "Docs"),
                List.of(false, false, false, true, true, true, true, true, true),
                rows,
                List.of(
                        "Total",
                        "",
                        "",
                        amount(standard.add(zero).add(exempt)),
                        amount(out),
                        amount(purchases),
                        amount(in),
                        amount(levy),
                        count(documents))));
        var components = (List<Map<String, Object>>) now.get("components");
        if (!components.isEmpty())
            parts.tables.add(new Table(
                    "Tax components and rates (" + cur + ")",
                    List.of("Code", "Component", "Rate", "Direction", "Base", "Tax"),
                    List.of(false, false, true, false, true, true),
                    components.stream()
                            .map(c -> List.of(
                                    str(c, "code"),
                                    str(c, "component") + (c.get("levy_code") == null ? "" : " (levy)"),
                                    c.get("rate") == null
                                            ? ""
                                            : dec(c.get("rate"))
                                                            .stripTrailingZeros()
                                                            .toPlainString() + "%",
                                    label(str(c, "direction")),
                                    amount(c.get("base")),
                                    amount(c.get("tax"))))
                            .toList(),
                    null));
        if (p.days() > 31) {
            var months = s.list("""
                    SELECT to_char(l.posting_date,'YYYY-MM') AS month,
                           COALESCE(SUM(l.tax) FILTER (WHERE l.direction='OUTPUT' AND k.levy_code IS NULL),0) AS output_tax,
                           COALESCE(SUM(l.tax) FILTER (WHERE l.direction='INPUT' AND k.levy_code IS NULL),0) AS input_tax,
                           COALESCE(SUM(l.tax) FILTER (WHERE l.direction='OUTPUT' AND k.levy_code IS NOT NULL),0) AS levy
                    FROM tax_lines l
                    LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction IN ('OUTPUT','INPUT') AND l.posting_date BETWEEN ? AND ?
                    GROUP BY 1 ORDER BY 1""", a.tenant(), p.from(), p.to());
            if (!months.isEmpty()) {
                parts.tables.add(new Table(
                        "Monthly VAT (" + cur + ")",
                        List.of("Month", "Output VAT", "Input VAT", "Net VAT", "Levies"),
                        List.of(false, true, true, true, true),
                        months.stream()
                                .map(m -> List.of(
                                        month(str(m, "month")),
                                        amount(m.get("output_tax")),
                                        amount(m.get("input_tax")),
                                        amount(dec(m.get("output_tax")).subtract(dec(m.get("input_tax")))),
                                        amount(m.get("levy"))))
                                .toList(),
                        null));
                months.stream()
                        .max(Comparator.comparing(m -> dec(m.get("output_tax")).subtract(dec(m.get("input_tax")))))
                        .filter(m -> months.size() > 1)
                        .ifPresent(m -> parts.finding("The highest net VAT month was " + month(str(m, "month")) + " ("
                                + money(cur, dec(m.get("output_tax")).subtract(dec(m.get("input_tax")))) + ")."));
            }
        }
        if (entitlements.of(a.tenant()).includes("FINANCE")) {
            if (p.days() <= 365) {
                var wht = statutory.schedule(a, "wht", p.from().toString(), p.to().toString());
                var totals = (Map<String, Object>) wht.get("totals");
                var suppliers = (List<Map<String, Object>>) wht.getOrDefault("suppliers", List.of());
                if (totals != null && dec(totals.get("certificates")).signum() > 0) {
                    parts.fact("Tax withheld from suppliers", money(cur, dec(totals.get("tax"))));
                    parts.finding("Tax of " + money(cur, dec(totals.get("tax"))) + " was withheld on "
                            + count(totals.get("certificates")) + " certificates; it is owed to the tax authority, "
                            + "not to the suppliers.");
                    parts.tables.add(new Table(
                            "Withholding tax by supplier (" + cur + ")",
                            List.of("Supplier", "Tax ID", "Certificates", "Base", "Withheld"),
                            List.of(false, false, true, true, true),
                            suppliers.stream()
                                    .map(r -> List.of(
                                            str(r, "supplier"),
                                            str(r, "supplier_tax_id"),
                                            count(r.get("certificates")),
                                            amount(r.get("base")),
                                            amount(r.get("tax"))))
                                    .toList(),
                            List.of(
                                    "Total",
                                    "",
                                    count(totals.get("certificates")),
                                    amount(totals.get("base")),
                                    amount(totals.get("tax")))));
                }
            } else {
                parts.notes.add("Withholding tax is left out: its schedule covers at most one year.");
            }
        }
        if (entitlements.of(a.tenant()).includes("FINANCE")) {
            var period = irdPeriod(p);
            if (period == null)
                parts.notes.add("IRD returns are filed for a calendar month or quarter. Ask for a tax report for, say,"
                        + " September 2026 or Q3 2026 to get the VAT return cages, IRD schedules and due dates.");
            else ird(a, parts, period, cur);
        }
        parts.notes.add("Figures come from posted tax lines dated in the period. Levies are reported apart from VAT.");
        parts.notes.add(TaxRegime.DISCLAIMER);
        return parts.draft();
    }

    /** The IRD upload files for a tax report over a month or quarter (FINANCE plan, FINANCE or ADMIN, TIN set). */
    List<Map<String, Object>> irdFiles(Actor a, Report report) {
        if (report.kind() != ReportKind.TAX || !entitlements.of(a.tenant()).includes("FINANCE")) return List.of();
        var period = irdPeriod(report.period());
        return period == null ? List.of() : ird.files(a, period);
    }

    /** The IRD month or quarter a report period covers; a month or quarter still in progress counts. */
    static IrdRules.Period irdPeriod(ReportPeriod p) {
        var exact = IrdRules.exact(p.from(), p.to());
        if (exact != null || p.from().getDayOfMonth() != 1) return exact;
        var month = java.time.YearMonth.from(p.from());
        if (!p.to().isAfter(month.atEndOfMonth())) return IrdRules.exact(p.from(), month.atEndOfMonth());
        return IrdRules.exact(p.from(), month.plusMonths(2).atEndOfMonth());
    }

    /** The IRD view of a tax report: VAT return cages, schedules, SSCL return and the filing calendar. */
    @SuppressWarnings("unchecked")
    private void ird(Actor a, Parts parts, IrdRules.Period period, String cur) {
        var vr = ird.vatReturn(a, period, BigDecimal.ZERO);
        BigDecimal payable = dec(vr.get("payable")), refund = dec(vr.get("refund"));
        var due = (List<Map<String, Object>>) vr.get("due");
        String returnDue = due.stream()
                .filter(d -> str(d, "what").startsWith("VAT return"))
                .map(d -> longDate(str(d, "due")))
                .findFirst()
                .orElse("");
        parts.fact(
                refund.signum() > 0 ? "IRD VAT return, refund (cage 15)" : "IRD VAT return, payable (cage 16)",
                money(cur, refund.signum() > 0 ? refund : payable));
        parts.fact("VAT return due", returnDue);
        parts.finding("On IRD form Asmt_VAT_001_E for " + period.label() + ", cage 16 (tax payable) is "
                + money(cur, payable) + (refund.signum() > 0 ? " and cage 15 (refund) is " + money(cur, refund) : "")
                + ". File the return by " + returnDue + "; VAT is paid by the 20th of the following month.");
        for (var w : (List<String>) vr.get("warnings")) parts.finding(w);
        var limits = (Map<String, Object>) vr.get("thresholds");
        if (Boolean.TRUE.equals(limits.get("vat_registration_required"))
                && !Boolean.TRUE.equals(limits.get("vat_registered")))
            parts.finding("Taxable supplies exceed the VAT registration threshold (LKR 15 million a quarter or"
                    + " LKR 60 million in twelve months). Register for VAT and add the TIN.");
        parts.tables.add(new Table(
                "IRD VAT return, form Asmt_VAT_001_E (" + cur + ")",
                List.of("Part", "Cage", "Description", "Amount", "Note"),
                List.of(false, false, false, true, false),
                ((List<Map<String, Object>>) vr.get("cages"))
                        .stream()
                                .map(c -> List.of(
                                        str(c, "part"),
                                        str(c, "cage"),
                                        str(c, "label"),
                                        amount(c.get("value")),
                                        c.get("note") == null ? "" : str(c, "note")))
                                .toList(),
                null));
        parts.tables.add(new Table(
                "IRD VAT schedules for upload",
                List.of("Schedule", "Records", "Return cages", "File name"),
                List.of(false, true, false, false),
                ((List<Map<String, Object>>) vr.get("schedules"))
                        .stream()
                                .map(f -> List.of(
                                        str(f, "name"),
                                        count(f.get("rows")),
                                        str(f, "cages"),
                                        f.get("file_name") == null ? "Add the company TIN" : str(f, "file_name")))
                                .toList(),
                null));
        var sscl = ird.ssclReturn(a, period);
        var months = (List<Map<String, Object>>) sscl.get("months");
        parts.tables.add(new Table(
                "SSCL return, " + str(sscl, "quarter") + " (" + cur + ")",
                List.of("Month", "Turnover", "Liable (" + plain(sscl.get("liable_percent")) + "%)", "SSCL 2.5%", "Due"),
                List.of(false, true, true, true, false),
                months.stream()
                        .map(m -> List.of(
                                month(str(m, "month")),
                                amount(m.get("turnover")),
                                amount(m.get("liable")),
                                amount(m.get("levy")),
                                longDate(str(m, "due"))))
                        .toList(),
                List.of(
                        "Total",
                        amount(sscl.get("turnover")),
                        amount(sscl.get("liable")),
                        amount(sscl.get("levy")),
                        "Return " + longDate(str(sscl, "return_due")))));
        parts.finding("SSCL for " + str(sscl, "quarter") + " is " + money(cur, dec(sscl.get("levy"))) + " at 2.5% of "
                + plain(sscl.get("liable_percent")) + "% of turnover ("
                + str(sscl, "activity").toLowerCase()
                + "); the quarterly return is due " + longDate(str(sscl, "return_due")) + ".");
        if (Boolean.TRUE.equals(sscl.get("registration_required")))
            parts.finding("Turnover exceeds the SSCL registration threshold (LKR "
                    + millions(sscl.get("quarter_threshold")) + " million a quarter or LKR "
                    + millions(sscl.get("year_threshold")) + " million in four quarters).");
        for (var n : (List<String>) sscl.get("notes")) parts.notes.add(n);
        parts.tables.add(new Table(
                "IRD due dates (" + cur + ")",
                List.of("Tax", "Payment code", "What", "Due", "Amount", "Status"),
                List.of(false, false, false, false, true, false),
                due.stream()
                        .map(d -> List.of(
                                str(d, "tax"),
                                d.get("payment_code") == null ? "" : str(d, "payment_code"),
                                str(d, "what"),
                                longDate(str(d, "due")),
                                d.get("amount") == null ? "" : amount(d.get("amount")),
                                "PAST".equals(d.get("status")) ? "Date passed" : "Upcoming"))
                        .toList(),
                null));
        if (vr.get("frequency_note") != null) parts.notes.add(str(vr, "frequency_note"));
        parts.notes.add("A due date on a non-working day must be met on the working day before it (IRD Tax"
                + " Calendar 2026). Payments are not tracked here; check them against your IRD payment records.");
        parts.notes.add(IrdRules.DISCLAIMER);
        parts.notes.add("Sources: " + String.join("; ", IrdRules.SOURCES));
    }

    private static String longDate(String iso) {
        return iso == null || iso.isBlank() ? "" : IrdRules.longDate(java.time.LocalDate.parse(iso));
    }

    private static String plain(Object v) {
        return dec(v).stripTrailingZeros().toPlainString();
    }

    private static String millions(Object v) {
        return dec(v).divide(new BigDecimal("1000000")).stripTrailingZeros().toPlainString();
    }

    // ------------------------------------------------------------------ financial statements

    @SuppressWarnings("unchecked")
    private Draft profitAndLoss(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var prior = p.previous();
        var pl = statements.profitAndLoss(
                a,
                p.from().toString(),
                p.to().toString(),
                "range",
                prior.from().toString(),
                prior.to().toString(),
                false);
        var t = (Map<String, Map<String, Object>>) pl.get("totals");
        BigDecimal revenue = dec(t.get("revenue").get("amount")),
                cost = dec(t.get("cost_of_sales").get("amount")),
                gross = dec(t.get("gross_profit").get("amount")),
                opex = dec(t.get("operating_expenses").get("amount")),
                net = dec(t.get("net_profit").get("amount"));
        BigDecimal revenueBefore = dec(t.get("revenue").get("compare")),
                grossBefore = dec(t.get("gross_profit").get("compare")),
                netBefore = dec(t.get("net_profit").get("compare"));
        BigDecimal margin = share(gross, revenue), netMargin = share(net, revenue);
        BigDecimal marginBefore = share(grossBefore, revenueBefore);
        parts.fact("Revenue", money(cur, revenue) + suffix(change(cur, revenue, revenueBefore)));
        parts.fact("Cost of sales", money(cur, cost));
        parts.fact("Gross profit", money(cur, gross) + " (" + percent(margin) + " margin)");
        parts.fact("Operating expenses", money(cur, opex));
        parts.fact(
                net.signum() >= 0 ? "Net profit" : "Net loss",
                money(cur, net.abs()) + " (" + percent(netMargin) + " of revenue)");
        if (revenue.signum() == 0 && cost.signum() == 0 && opex.signum() == 0) {
            parts.finding("No revenue or expenses were posted in this period.");
        } else {
            compared(parts, "Revenue", change(cur, revenue, revenueBefore), prior);
            if (margin != null && marginBefore != null) {
                BigDecimal points = margin.subtract(marginBefore);
                parts.finding("Gross margin is " + percent(margin) + ", "
                        + (points.signum() == 0
                                ? "unchanged"
                                : (points.signum() > 0 ? "up " : "down ")
                                        + points.abs().toPlainString() + " points")
                        + " on the previous period.");
            }
            if (net.signum() < 0)
                parts.finding("The period ran at a net loss of " + money(cur, net.abs())
                        + ": expenses exceeded gross profit.");
            else compared(parts, "Net profit", change(cur, net, netBefore), prior);
            var sections = (List<Map<String, Object>>) pl.get("sections");
            postable(sections, "operating_expenses").stream()
                    .max(Comparator.comparing(r -> dec(r.get("amount"))))
                    .filter(r -> opex.signum() > 0)
                    .ifPresent(r -> parts.finding("The largest operating expense is " + r.get("name") + " at "
                            + money(cur, dec(r.get("amount"))) + " (" + percent(share(dec(r.get("amount")), opex))
                            + " of operating expenses)."));
            postable(sections, "operating_expenses").stream()
                    .filter(r -> r.get("difference") != null)
                    .max(Comparator.comparing(r -> dec(r.get("difference"))))
                    .filter(r -> dec(r.get("difference")).signum() > 0)
                    .ifPresent(r -> parts.finding(
                            r.get("name") + " grew the most, by " + money(cur, dec(r.get("difference"))) + "."));
        }
        parts.tables.add(new Table(
                "Summary (" + cur + ")",
                List.of("Line", "This period", prior.label(), "Change"),
                List.of(false, true, true, true),
                List.of(
                        totalRow("Revenue", t.get("revenue")),
                        totalRow("Cost of sales", t.get("cost_of_sales")),
                        totalRow("Gross profit", t.get("gross_profit")),
                        totalRow("Operating expenses", t.get("operating_expenses")),
                        totalRow("Net profit", t.get("net_profit"))),
                null));
        statementTables(parts, (List<Map<String, Object>>) pl.get("sections"), cur, "This period", prior.label());
        parts.notes.add(prior.label() + ": " + prior.describe() + ".");
        return parts.draft();
    }

    @SuppressWarnings("unchecked")
    private Draft balanceSheet(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        LocalDate compare = p.from().minusDays(1);
        var bs = statements.balanceSheet(a, p.to().toString(), compare.toString(), false);
        var t = (Map<String, Map<String, Object>>) bs.get("totals");
        BigDecimal assets = dec(t.get("assets").get("amount")),
                liabilities = dec(t.get("liabilities").get("amount")),
                equity = dec(t.get("equity").get("amount")),
                earnings = dec(t.get("current_earnings").get("amount"));
        parts.fact(
                "Total assets",
                money(cur, assets)
                        + suffix(change(cur, assets, dec(t.get("assets").get("compare")))));
        parts.fact(
                "Total liabilities",
                money(cur, liabilities)
                        + suffix(change(
                                cur, liabilities, dec(t.get("liabilities").get("compare")))));
        parts.fact("Equity", money(cur, equity));
        parts.fact("Current earnings", money(cur, earnings));
        BigDecimal gearing = equity.signum() > 0 ? share(liabilities, equity) : null;
        if (gearing != null) parts.fact("Liabilities to equity", percent(gearing));
        boolean balanced = Boolean.TRUE.equals(bs.get("balanced"));
        parts.fact("Balanced", balanced ? "Yes" : "No");
        if (!balanced)
            parts.finding("Assets differ from liabilities plus equity by "
                    + money(cur, dec(t.get("difference").get("amount")))
                    + ". Review one-sided or unposted entries.");
        if (equity.signum() < 0)
            parts.finding("Equity is negative: liabilities exceed assets by " + money(cur, equity.abs()) + ".");
        String assetChange = change(cur, assets, dec(t.get("assets").get("compare")));
        if (assetChange != null)
            parts.finding("Total assets are " + assetChange + " (as of " + ReportPeriod.day(compare) + ").");
        if (gearing != null)
            parts.finding("Liabilities are " + percent(gearing) + " of equity"
                    + (gearing.compareTo(BigDecimal.valueOf(200)) > 0 ? ", a highly geared position." : "."));
        var sections = (List<Map<String, Object>>) bs.get("sections");
        postable(sections, "assets").stream()
                .max(Comparator.comparing(r -> dec(r.get("amount"))))
                .filter(r -> assets.signum() > 0)
                .ifPresent(r -> parts.finding(r.get("name") + " is the largest asset at "
                        + percent(share(dec(r.get("amount")), assets)) + " of total assets."));
        statementTables(
                parts, sections, cur, "As of " + ReportPeriod.day(p.to()), "As of " + ReportPeriod.day(compare));
        return parts.draft();
    }

    @SuppressWarnings("unchecked")
    private static void statementTables(
            Parts parts, List<Map<String, Object>> sections, String cur, String now, String before) {
        for (var section : sections) {
            var rows = new ArrayList<List<String>>();
            for (var r : (List<Map<String, Object>>) section.get("rows")) {
                int depth = r.get("depth") instanceof Number n ? n.intValue() : 0;
                rows.add(List.of(
                        str(r, "code"),
                        "  ".repeat(Math.min(depth, 6)) + str(r, "name"),
                        amount(r.get("amount")),
                        amount(r.get("compare")),
                        amount(r.get("difference"))));
            }
            parts.tables.add(new Table(
                    section.get("title") + " (" + cur + ")",
                    List.of("Code", "Account", now, before, "Change"),
                    List.of(false, false, true, true, true),
                    rows,
                    List.of(
                            "",
                            "Total "
                                    + Objects.toString(section.get("title"), "").toLowerCase(Locale.ROOT),
                            amount(section.get("total")),
                            amount(section.get("total_compare")),
                            amount(section.get("total_difference")))));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> postable(List<Map<String, Object>> sections, String key) {
        return sections.stream()
                .filter(sec -> key.equals(sec.get("key")))
                .flatMap(sec -> ((List<Map<String, Object>>) sec.get("rows")).stream())
                .filter(r -> !Boolean.TRUE.equals(r.get("header")))
                .toList();
    }

    private static List<String> totalRow(String label, Map<String, Object> figure) {
        return List.of(
                label, amount(figure.get("amount")), amount(figure.get("compare")), amount(figure.get("difference")));
    }

    // ------------------------------------------------------------------ receivables and payables

    @SuppressWarnings("unchecked")
    private Draft receivables(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var ageing = receivables.ageing(a, p.to().toString(), null, false, 500, null);
        var t = (Map<String, Object>) ageing.get("totals");
        var items = new ArrayList<>((List<Map<String, Object>>) ageing.get("items"));
        BigDecimal balance = dec(t.get("balance")),
                overdue = dec(t.get("overdue")),
                over90 = dec(t.get("days_over_90"));
        parts.fact("Total owed by customers", money(cur, balance));
        parts.fact("Overdue", withShare(cur, overdue, balance));
        parts.fact("Over 90 days", money(cur, over90));
        parts.fact("Customers with balances", count(t.get("customers")));
        parts.fact("Overdue invoices", count(t.get("overdue_invoices")));
        if (dec(t.get("unapplied")).signum() != 0)
            parts.fact("Unapplied receipts and credits", money(cur, dec(t.get("unapplied"))));
        if (dec(t.get("uninvoiced")).signum() != 0)
            parts.fact("Delivered, not yet invoiced", money(cur, dec(t.get("uninvoiced"))));
        ageingFindings(parts, cur, balance, overdue, over90, items, "customer", "customers");
        var overLimit = items.stream()
                .filter(r -> dec(r.get("credit_limit")).signum() > 0
                        && dec(r.get("balance")).compareTo(dec(r.get("credit_limit"))) > 0)
                .toList();
        if (!overLimit.isEmpty())
            parts.finding(count(overLimit.size()) + " customer" + (overLimit.size() == 1 ? " is" : "s are")
                    + " over their credit limit: " + names(overLimit, "customer") + ".");
        if (dec(t.get("unapplied")).signum() > 0)
            parts.finding(
                    money(cur, dec(t.get("unapplied"))) + " of receipts and credits is not yet applied to invoices.");
        if (dec(t.get("uninvoiced")).signum() > 0)
            parts.finding(money(cur, dec(t.get("uninvoiced"))) + " has been delivered but not invoiced yet.");
        parts.tables.add(buckets(
                cur,
                balance,
                t.get("not_due"),
                t.get("days_1_30"),
                t.get("days_31_60"),
                t.get("days_61_90"),
                t.get("days_over_90")));
        items.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("balance")))
                .reversed());
        parts.tables.add(new Table(
                "Customers by balance (" + cur + ")",
                List.of("Customer", "Not due", "1–30", "31–60", "61–90", "Over 90", "Balance", "Credit limit"),
                List.of(false, true, true, true, true, true, true, true),
                items.stream()
                        .limit(TOP)
                        .map(r -> List.of(
                                str(r, "customer"),
                                amount(r.get("not_due")),
                                amount(r.get("days_1_30")),
                                amount(r.get("days_31_60")),
                                amount(r.get("days_61_90")),
                                amount(r.get("days_over_90")),
                                amount(r.get("balance")),
                                dec(r.get("credit_limit")).signum() > 0 ? amount(r.get("credit_limit")) : ""))
                        .toList(),
                null));
        if (items.size() > TOP) parts.notes.add("The customer table shows the " + TOP + " largest balances.");
        return parts.draft();
    }

    @SuppressWarnings("unchecked")
    private Draft payables(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var ageing = payables.ageing(a, p.to().toString());
        var items = new ArrayList<>((List<Map<String, Object>>) ageing.get("items"));
        BigDecimal current = sum(items, "current"),
                d30 = sum(items, "days_1_30"),
                d60 = sum(items, "days_31_60"),
                d90 = sum(items, "days_61_90"),
                over90 = sum(items, "days_over_90"),
                balance = sum(items, "balance"),
                grni = sum(items, "grni"),
                credits = sum(items, "debit_notes").add(sum(items, "advances"));
        BigDecimal overdue = d30.add(d60).add(d90).add(over90);
        parts.fact("Total owed to suppliers", money(cur, balance));
        parts.fact("Overdue", withShare(cur, overdue, balance));
        parts.fact("Over 90 days", money(cur, over90));
        parts.fact("Suppliers with balances", count(items.size()));
        parts.fact("Open invoices", count(sum(items, "open_count")));
        if (credits.signum() != 0) parts.fact("Debit notes and advances", money(cur, credits));
        if (grni.signum() != 0) parts.fact("Received, not yet invoiced", money(cur, grni));
        ageingFindings(parts, cur, balance, overdue, over90, items, "supplier", "suppliers");
        if (grni.signum() > 0)
            parts.finding(money(cur, grni) + " of goods has been received but not invoiced by suppliers yet.");
        parts.tables.add(buckets(cur, balance, current, d30, d60, d90, over90));
        items.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("balance")))
                .reversed());
        parts.tables.add(new Table(
                "Suppliers by balance (" + cur + ")",
                List.of("Supplier", "Current", "1–30", "31–60", "61–90", "Over 90", "Balance", "Oldest due"),
                List.of(false, true, true, true, true, true, true, false),
                items.stream()
                        .limit(TOP)
                        .map(r -> List.of(
                                str(r, "supplier"),
                                amount(r.get("current")),
                                amount(r.get("days_1_30")),
                                amount(r.get("days_31_60")),
                                amount(r.get("days_61_90")),
                                amount(r.get("days_over_90")),
                                amount(r.get("balance")),
                                str(r, "oldest_due")))
                        .toList(),
                null));
        if (items.size() > TOP) parts.notes.add("The supplier table shows the " + TOP + " largest balances.");
        return parts.draft();
    }

    private static void ageingFindings(
            Parts parts,
            String cur,
            BigDecimal balance,
            BigDecimal overdue,
            BigDecimal over90,
            List<Map<String, Object>> items,
            String key,
            String plural) {
        if (balance.signum() == 0 && items.isEmpty()) {
            parts.finding("Nothing is open with " + plural + " on this date.");
            return;
        }
        BigDecimal late = share(overdue, balance);
        if (overdue.signum() == 0) parts.finding("Nothing is past its due date.");
        else if (late != null) parts.finding(percent(late) + " of the balance is past its due date.");
        if (over90.signum() > 0) {
            var old = items.stream()
                    .filter(r -> dec(r.get("days_over_90")).signum() > 0)
                    .toList();
            parts.finding(money(cur, over90) + " is more than 90 days overdue across " + count(old.size()) + " "
                    + (old.size() == 1 ? key : plural) + ": " + names(old, key) + ".");
        }
        var largest = items.stream()
                .sorted(Comparator.comparing((Map<String, Object> r) -> dec(r.get("balance")))
                        .reversed())
                .limit(3)
                .toList();
        BigDecimal top = largest.stream().map(r -> dec(r.get("balance"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal concentration = share(top, balance);
        if (concentration != null && items.size() > 3)
            parts.finding("The three largest " + plural + " (" + names(largest, key) + ") hold "
                    + percent(concentration) + " of the balance.");
    }

    private static Table buckets(String cur, BigDecimal balance, Object... amounts) {
        String[] labels = {"Not due", "1–30 days", "31–60 days", "61–90 days", "Over 90 days"};
        var rows = new ArrayList<List<String>>();
        for (int i = 0; i < labels.length; i++)
            rows.add(List.of(labels[i], amount(amounts[i]), percent(share(dec(amounts[i]), balance))));
        return new Table(
                "Ageing (" + cur + ")",
                List.of("Bucket", "Amount", "Share"),
                List.of(false, true, true),
                rows,
                List.of("Open invoices", amount(sumOf(amounts)), ""));
    }

    // ------------------------------------------------------------------ inventory

    @SuppressWarnings("unchecked")
    private Draft inventory(Actor a, String cur) {
        var parts = new Parts();
        var v = inventory.valuation(a);
        var warehouses = (List<Map<String, Object>>) v.get("warehouses");
        BigDecimal total = dec(v.get("total"));
        BigDecimal quarantine = sum(warehouses, "quarantine_value"),
                rejected = sum(warehouses, "rejected_value"),
                reserved = sum(warehouses, "reserved_value");
        var low = s.list("""
                SELECT i.sku,i.name,i.uom,i.reorder_level,
                       COALESCE(SUM(b.quantity) FILTER (WHERE l.status='RELEASED'),0) AS on_hand
                FROM items i
                LEFT JOIN lots l ON l.tenant_id=i.tenant_id AND in_company(l.company_id) AND l.item_id=i.id
                LEFT JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                WHERE i.tenant_id=? AND i.active AND i.reorder_level>0
                GROUP BY i.id,i.sku,i.name,i.uom,i.reorder_level
                HAVING COALESCE(SUM(b.quantity) FILTER (WHERE l.status='RELEASED'),0) < i.reorder_level
                ORDER BY i.name
                LIMIT 51""", a.tenant());
        parts.fact("Stock value", money(cur, total));
        parts.fact("Released", money(cur, sum(warehouses, "released_value")));
        parts.fact("In quarantine", money(cur, quarantine));
        parts.fact("Rejected", money(cur, rejected));
        parts.fact("Reserved for orders", money(cur, reserved));
        parts.fact("Lots in stock", count(sum(warehouses, "lots")));
        parts.fact("Items below reorder level", count(Math.min(low.size(), 50)) + (low.size() > 50 ? "+" : ""));
        if (total.signum() == 0) parts.finding("No stock is on hand.");
        BigDecimal held = share(quarantine.add(rejected), total);
        if (held != null && held.signum() > 0)
            parts.finding(percent(held) + " of stock value is in quarantine or rejected and cannot be used yet.");
        warehouses.stream()
                .max(Comparator.comparing(w -> dec(w.get("value"))))
                .filter(w -> total.signum() > 0 && warehouses.size() > 1)
                .ifPresent(w -> parts.finding(
                        w.get("name") + " holds " + percent(share(dec(w.get("value")), total)) + " of stock value."));
        BigDecimal committed = share(reserved, total);
        if (committed != null && committed.signum() > 0)
            parts.finding(percent(committed) + " of stock value is reserved for orders.");
        if (!low.isEmpty())
            parts.finding(count(Math.min(low.size(), 50)) + (low.size() > 50 ? "+" : "") + " item"
                    + (low.size() == 1 ? " is" : "s are") + " below the reorder level, including "
                    + names(low, "name") + ". Review purchasing or production for them.");
        parts.tables.add(new Table(
                "Stock value by warehouse (" + cur + ")",
                List.of("Warehouse", "Lots", "Released", "Quarantine", "Rejected", "Reserved", "Value"),
                List.of(false, true, true, true, true, true, true),
                warehouses.stream()
                        .filter(w -> dec(w.get("value")).signum() != 0
                                || dec(w.get("lots")).signum() != 0)
                        .map(w -> List.of(
                                str(w, "name"),
                                count(w.get("lots")),
                                amount(w.get("released_value")),
                                amount(w.get("quarantine_value")),
                                amount(w.get("rejected_value")),
                                amount(w.get("reserved_value")),
                                amount(w.get("value"))))
                        .toList(),
                List.of(
                        "Total",
                        count(sum(warehouses, "lots")),
                        amount(sum(warehouses, "released_value")),
                        amount(quarantine),
                        amount(rejected),
                        amount(reserved),
                        amount(total))));
        var accounts = (List<Map<String, Object>>) v.get("accounts");
        if (!accounts.isEmpty())
            parts.tables.add(new Table(
                    "Stock value by ledger account (" + cur + ")",
                    List.of("Account", "Value"),
                    List.of(false, true),
                    accounts.stream()
                            .map(r -> List.of(label(str(r, "account")), amount(r.get("value"))))
                            .toList(),
                    null));
        if (!low.isEmpty())
            parts.tables.add(new Table(
                    "Items below reorder level",
                    List.of("SKU", "Item", "Released on hand", "Reorder level", "Shortfall", "Unit"),
                    List.of(false, false, true, true, true, false),
                    low.stream()
                            .limit(50)
                            .map(r -> List.of(
                                    str(r, "sku"),
                                    str(r, "name"),
                                    quantity(r.get("on_hand")),
                                    quantity(r.get("reorder_level")),
                                    quantity(dec(r.get("reorder_level")).subtract(dec(r.get("on_hand")))),
                                    str(r, "uom")))
                            .toList(),
                    null));
        parts.notes.add("Inventory figures are the current stock; a past date does not apply to them.");
        return parts.draft();
    }

    // ------------------------------------------------------------------ sales and purchasing

    private Draft sales(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var plan = entitlements.of(a.tenant());
        var prior = p.previous();
        if (plan.includes("FINANCE")) {
            String invoiced = """
                    SELECT p.name AS customer,COUNT(*) AS invoices,SUM(i.net_amount) AS net,SUM(i.tax_amount) AS tax,
                           SUM(i.gross_amount) AS gross,SUM(i.open_amount) AS open
                    FROM customer_invoices i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
                    WHERE i.tenant_id=? AND in_company(i.company_id) AND i.status NOT IN ('DRAFT','CANCELLED') AND i.invoice_date BETWEEN ? AND ?
                    GROUP BY p.id,p.name
                    ORDER BY SUM(i.net_amount) DESC""";
            var customers = s.list(invoiced, a.tenant(), p.from(), p.to());
            BigDecimal net = sum(customers, "net"), open = sum(customers, "open");
            BigDecimal before = dec(s.one(
                            "SELECT COALESCE(SUM(net_amount),0) AS net FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) "
                                    + "AND status NOT IN ('DRAFT','CANCELLED') AND invoice_date BETWEEN ? AND ?",
                            a.tenant(),
                            prior.from(),
                            prior.to())
                    .get("net"));
            parts.fact("Invoiced sales (net of tax)", money(cur, net) + suffix(change(cur, net, before)));
            parts.fact("Invoices", count(sum(customers, "invoices")));
            parts.fact("Customers invoiced", count(customers.size()));
            parts.fact("Still unpaid from these invoices", money(cur, open));
            if (customers.isEmpty()) parts.finding("No invoices were issued in this period.");
            else {
                compared(parts, "Invoiced sales", change(cur, net, before), prior);
                var top = customers.getFirst();
                parts.finding(top.get("customer") + " is the largest customer with "
                        + percent(share(dec(top.get("net")), net)) + " of invoiced sales.");
                BigDecimal unpaid = share(open, sum(customers, "gross"));
                if (unpaid != null && unpaid.signum() > 0)
                    parts.finding(percent(unpaid) + " of the amount invoiced in the period is still unpaid.");
            }
            parts.tables.add(new Table(
                    "Invoiced sales by customer (" + cur + ")",
                    List.of("Customer", "Invoices", "Net", "Tax", "Gross", "Unpaid"),
                    List.of(false, true, true, true, true, true),
                    customers.stream()
                            .limit(TOP)
                            .map(r -> List.of(
                                    str(r, "customer"),
                                    count(r.get("invoices")),
                                    amount(r.get("net")),
                                    amount(r.get("tax")),
                                    amount(r.get("gross")),
                                    amount(r.get("open"))))
                            .toList(),
                    List.of(
                            "Total",
                            count(sum(customers, "invoices")),
                            amount(net),
                            amount(sum(customers, "tax")),
                            amount(sum(customers, "gross")),
                            amount(open))));
            if (p.days() > 31) {
                var months = s.list("""
                        SELECT to_char(invoice_date,'YYYY-MM') AS month,COUNT(*) AS invoices,SUM(net_amount) AS net
                        FROM customer_invoices
                        WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND status NOT IN ('DRAFT','CANCELLED') AND invoice_date BETWEEN ? AND ?
                        GROUP BY 1 ORDER BY 1""", a.tenant(), p.from(), p.to());
                if (months.size() > 1)
                    parts.tables.add(new Table(
                            "Invoiced sales by month (" + cur + ")",
                            List.of("Month", "Invoices", "Net"),
                            List.of(false, true, true),
                            months.stream()
                                    .map(m -> List.of(
                                            month(str(m, "month")), count(m.get("invoices")), amount(m.get("net"))))
                                    .toList(),
                            null));
            }
            parts.notes.add("Invoiced sales are posted customer invoices dated in the period, before credit notes.");
        }
        if (plan.includes("SALES_PROCUREMENT")) {
            var statuses = s.list("""
                    SELECT o.status,COUNT(*) AS orders,COALESCE(SUM(l.total),0) AS value
                    FROM sales_orders o
                    LEFT JOIN (SELECT sales_order_id,SUM(line_total) AS total FROM sales_order_lines
                               WHERE tenant_id=? AND in_company(sales_order_lines.company_id) GROUP BY sales_order_id) l ON l.sales_order_id=o.id
                    WHERE o.tenant_id=? AND in_company(o.company_id) AND (o.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?
                    GROUP BY o.status ORDER BY COUNT(*) DESC""", a.tenant(), a.tenant(), p.from(), p.to());
            var products = s.list("""
                    SELECT it.name AS product,it.sku,it.uom,SUM(l.quantity) AS quantity,SUM(l.line_total) AS value
                    FROM sales_order_lines l
                    JOIN sales_orders o ON o.tenant_id=l.tenant_id AND in_company(o.company_id) AND o.id=l.sales_order_id
                    JOIN items it ON it.tenant_id=l.tenant_id AND it.id=l.product_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND o.status<>'CANCELLED'
                      AND (o.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?
                    GROUP BY it.id,it.name,it.sku,it.uom
                    ORDER BY SUM(l.line_total) DESC
                    LIMIT 15""", a.tenant(), p.from(), p.to());
            BigDecimal orders = sum(statuses, "orders");
            parts.fact("Sales orders taken", count(orders));
            parts.fact("Order value", money(cur, sum(statuses, "value")));
            if (!products.isEmpty())
                parts.finding(products.getFirst().get("product") + " is the top product by order value ("
                        + money(cur, dec(products.getFirst().get("value"))) + ").");
            parts.tables.add(new Table(
                    "Sales orders by status (" + cur + ")",
                    List.of("Status", "Orders", "Value"),
                    List.of(false, true, true),
                    statuses.stream()
                            .map(r -> List.of(label(str(r, "status")), count(r.get("orders")), amount(r.get("value"))))
                            .toList(),
                    List.of("Total", count(orders), amount(sum(statuses, "value")))));
            if (!products.isEmpty())
                parts.tables.add(new Table(
                        "Top products ordered (" + cur + ")",
                        List.of("SKU", "Product", "Quantity", "Value"),
                        List.of(false, false, true, true),
                        products.stream()
                                .map(r -> List.of(
                                        str(r, "sku"),
                                        str(r, "product"),
                                        quantity(r.get("quantity")) + " " + str(r, "uom"),
                                        amount(r.get("value"))))
                                .toList(),
                        null));
        }
        return parts.draft();
    }

    private Draft purchasing(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        var statuses = s.list("""
                SELECT o.status,COUNT(*) AS orders,COALESCE(SUM(l.total),0) AS value
                FROM purchase_orders o
                LEFT JOIN (SELECT purchase_order_id,SUM(line_total) AS total FROM purchase_order_lines
                           WHERE tenant_id=? AND in_company(purchase_order_lines.company_id) GROUP BY purchase_order_id) l ON l.purchase_order_id=o.id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND (o.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?
                GROUP BY o.status ORDER BY COUNT(*) DESC""", a.tenant(), a.tenant(), p.from(), p.to());
        var suppliers = s.list("""
                SELECT p.name AS supplier,COUNT(*) AS invoices,SUM(i.amount) AS amount,SUM(i.price_variance) AS variance
                FROM supplier_invoices i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.supplier_id
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.invoice_date BETWEEN ? AND ?
                GROUP BY p.id,p.name ORDER BY SUM(i.amount) DESC""", a.tenant(), p.from(), p.to());
        var items = s.list("""
                SELECT it.name AS item,it.sku,SUM(l.base_quantity) AS quantity,it.uom,SUM(l.line_total) AS value
                FROM purchase_order_lines l
                JOIN purchase_orders o ON o.tenant_id=l.tenant_id AND in_company(o.company_id) AND o.id=l.purchase_order_id
                JOIN items it ON it.tenant_id=l.tenant_id AND it.id=l.item_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND o.status NOT IN ('DRAFT','CANCELLED')
                  AND (o.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?
                GROUP BY it.id,it.name,it.sku,it.uom ORDER BY SUM(l.line_total) DESC LIMIT 15""", a.tenant(), p.from(), p.to());
        BigDecimal spend = sum(suppliers, "amount"), variance = sum(suppliers, "variance");
        parts.fact("Purchase orders raised", count(sum(statuses, "orders")));
        parts.fact("Purchase order value", money(cur, sum(statuses, "value")));
        parts.fact("Supplier invoices", count(sum(suppliers, "invoices")));
        parts.fact("Invoiced by suppliers", money(cur, spend));
        parts.fact("Price variance", money(cur, variance));
        if (statuses.isEmpty() && suppliers.isEmpty())
            parts.finding("No purchasing activity was recorded in this period.");
        if (!suppliers.isEmpty())
            parts.finding(suppliers.getFirst().get("supplier") + " is the largest supplier with "
                    + percent(share(dec(suppliers.getFirst().get("amount")), spend)) + " of supplier invoices.");
        if (variance.signum() > 0)
            parts.finding("Suppliers invoiced " + money(cur, variance) + " more than the purchase order prices.");
        else if (variance.signum() < 0)
            parts.finding("Suppliers invoiced " + money(cur, variance.abs()) + " less than the purchase order prices.");
        long open = statuses.stream()
                .filter(r -> Set.of("APPROVED", "PARTIAL").contains(str(r, "status")))
                .mapToLong(r -> dec(r.get("orders")).longValue())
                .sum();
        if (open > 0) parts.finding(count(open) + " purchase orders from the period are still waiting for goods.");
        parts.tables.add(new Table(
                "Purchase orders by status (" + cur + ")",
                List.of("Status", "Orders", "Value"),
                List.of(false, true, true),
                statuses.stream()
                        .map(r -> List.of(label(str(r, "status")), count(r.get("orders")), amount(r.get("value"))))
                        .toList(),
                List.of("Total", count(sum(statuses, "orders")), amount(sum(statuses, "value")))));
        parts.tables.add(new Table(
                "Supplier invoices by supplier (" + cur + ")",
                List.of("Supplier", "Invoices", "Amount", "Price variance"),
                List.of(false, true, true, true),
                suppliers.stream()
                        .limit(TOP)
                        .map(r -> List.of(
                                str(r, "supplier"),
                                count(r.get("invoices")),
                                amount(r.get("amount")),
                                amount(r.get("variance"))))
                        .toList(),
                List.of("Total", count(sum(suppliers, "invoices")), amount(spend), amount(variance))));
        if (!items.isEmpty())
            parts.tables.add(new Table(
                    "Top items ordered (" + cur + ")",
                    List.of("SKU", "Item", "Quantity", "Value"),
                    List.of(false, false, true, true),
                    items.stream()
                            .map(r -> List.of(
                                    str(r, "sku"),
                                    str(r, "item"),
                                    quantity(r.get("quantity")) + " " + str(r, "uom"),
                                    amount(r.get("value"))))
                            .toList(),
                    null));
        return parts.draft();
    }

    // ------------------------------------------------------------------ production and quality

    private Draft production(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        boolean costs = COST_ROLES.contains(a.role());
        var output = s.list("""
                SELECT it.name AS product,it.sku,it.uom,COUNT(DISTINCT pa.order_id) AS orders,COUNT(*) AS postings,
                       SUM(pa.good_qty) AS good,SUM(pa.scrap_qty) AS scrap,SUM(pa.labour_cost+pa.machine_cost) AS conversion
                FROM production_actuals pa
                JOIN manufacturing_orders o ON o.tenant_id=pa.tenant_id AND in_company(o.company_id) AND o.id=pa.order_id
                JOIN items it ON it.tenant_id=o.tenant_id AND it.id=o.product_id
                WHERE pa.tenant_id=? AND in_company(pa.company_id) AND (pa.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?
                GROUP BY it.id,it.name,it.sku,it.uom
                ORDER BY SUM(pa.good_qty) DESC""", a.tenant(), p.from(), p.to());
        var open = s.list(
                "SELECT status,COUNT(*) AS orders FROM manufacturing_orders WHERE tenant_id=? AND in_company(manufacturing_orders.company_id) AND status NOT IN "
                        + OPEN_MO + " GROUP BY status ORDER BY COUNT(*) DESC",
                a.tenant());
        LocalDate today = Store.today();
        var late = s.list("""
                SELECT o.number,it.name AS product,o.due_date,o.status,o.quantity,o.good_qty,it.uom
                FROM manufacturing_orders o JOIN items it ON it.tenant_id=o.tenant_id AND it.id=o.product_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.due_date<? AND o.status NOT IN %s
                ORDER BY o.due_date,o.number LIMIT 26""".formatted(OPEN_MO), a.tenant(), today);
        long postings = output.stream()
                .mapToLong(r -> dec(r.get("postings")).longValue())
                .sum();
        parts.fact("Production postings", count(postings));
        parts.fact("Products made", count(output.size()));
        parts.fact("Orders with output", count(sum(output, "orders")));
        parts.fact("Open orders", count(sum(open, "orders")));
        parts.fact("Late orders", count(Math.min(late.size(), 25)) + (late.size() > 25 ? "+" : ""));
        if (costs) parts.fact("Labour and machine cost", money(cur, sum(output, "conversion")));
        if (output.isEmpty()) parts.finding("No production was posted in this period.");
        else {
            parts.finding(output.getFirst().get("product") + " had the most good output ("
                    + quantity(output.getFirst().get("good")) + " " + str(output.getFirst(), "uom") + ").");
            output.stream()
                    .filter(r -> dec(r.get("scrap")).signum() > 0)
                    .max(Comparator.comparing(ReportBuilder::scrapRate))
                    .ifPresent(r -> parts.finding(
                            r.get("product") + " has the highest scrap rate at " + percent(scrapRate(r)) + "."));
        }
        if (!late.isEmpty())
            parts.finding(count(Math.min(late.size(), 25)) + (late.size() > 25 ? "+" : "")
                    + " open orders are past their due date, the oldest "
                    + late.getFirst().get("number") + " (due "
                    + late.getFirst().get("due_date") + ").");
        var columns = new ArrayList<>(List.of("SKU", "Product", "Orders", "Good", "Scrap", "Scrap rate", "Unit"));
        var numeric = new ArrayList<>(List.of(false, false, true, true, true, true, false));
        if (costs) {
            columns.add("Labour and machine");
            numeric.add(true);
        }
        parts.tables.add(new Table(
                "Output by product",
                columns,
                numeric,
                output.stream()
                        .limit(TOP)
                        .map(r -> {
                            var row = new ArrayList<>(List.of(
                                    str(r, "sku"),
                                    str(r, "product"),
                                    count(r.get("orders")),
                                    quantity(r.get("good")),
                                    quantity(r.get("scrap")),
                                    percent(scrapRate(r)),
                                    str(r, "uom")));
                            if (costs) row.add(amount(r.get("conversion")));
                            return (List<String>) row;
                        })
                        .toList(),
                null));
        parts.tables.add(new Table(
                "Open orders by status",
                List.of("Status", "Orders"),
                List.of(false, true),
                open.stream()
                        .map(r -> List.of(label(str(r, "status")), count(r.get("orders"))))
                        .toList(),
                null));
        if (!late.isEmpty())
            parts.tables.add(new Table(
                    "Late orders",
                    List.of("Order", "Product", "Due", "Status", "Planned", "Good"),
                    List.of(false, false, false, false, true, true),
                    late.stream()
                            .limit(25)
                            .map(r -> List.of(
                                    str(r, "number"),
                                    str(r, "product"),
                                    str(r, "due_date"),
                                    label(str(r, "status")),
                                    quantity(r.get("quantity")) + " " + str(r, "uom"),
                                    quantity(r.get("good_qty")) + " " + str(r, "uom")))
                            .toList(),
                    null));
        parts.notes.add("Open and late orders are as of today; output is for the period.");
        return parts.draft();
    }

    private static BigDecimal scrapRate(Map<String, Object> r) {
        BigDecimal rate = share(dec(r.get("scrap")), dec(r.get("good")).add(dec(r.get("scrap"))));
        return rate == null ? BigDecimal.ZERO : rate;
    }

    @SuppressWarnings("unchecked")
    private Draft quality(Actor a, ReportPeriod p, String cur) {
        var parts = new Parts();
        boolean costs = COST_ROLES.contains(a.role());
        var q = quality.summary(a, p.from().toString(), p.to().toString());
        var inspections = s.one("""
                SELECT COUNT(*) FILTER (WHERE status='PASSED') AS passed,COUNT(*) FILTER (WHERE status='FAILED') AS failed
                FROM inspections
                WHERE tenant_id=? AND in_company(inspections.company_id) AND (inspected_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?""", a.tenant(), p.from(), p.to());
        var open = (Map<String, Object>) q.get("openBySeverity");
        BigDecimal openTotal = open.values().stream().map(Report::dec).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal passed = dec(inspections.get("passed")), failed = dec(inspections.get("failed"));
        parts.fact("NCRs raised", count(q.get("raised")));
        parts.fact("Open NCRs", count(openTotal));
        parts.fact("Inspections passed", count(passed));
        parts.fact("Inspections failed", count(failed));
        parts.fact("Rework orders completed", count(q.get("reworkCompleted")));
        parts.fact("Use-as-is concessions", count(q.get("concessions")));
        if (costs) {
            parts.fact("Scrap value", money(cur, dec(q.get("scrapValue"))));
            parts.fact("Rework cost", money(cur, dec(q.get("reworkCost"))));
        }
        BigDecimal failRate = share(failed, passed.add(failed));
        if (failRate != null) parts.finding("Inspections failed at a rate of " + percent(failRate) + ".");
        open.entrySet().stream()
                .filter(e -> dec(e.getValue()).signum() > 0)
                .filter(e -> Set.of("CRITICAL", "MAJOR").contains(e.getKey()))
                .forEach(e -> parts.finding(count(e.getValue()) + " " + label(e.getKey()) + " NCRs are still open."));
        var defects = (List<Map<String, Object>>) q.get("topDefects");
        if (!defects.isEmpty())
            parts.finding("The most frequent defect is " + defects.getFirst().get("name") + " ("
                    + count(defects.getFirst().get("ncrs")) + " NCRs).");
        if (costs && dec(q.get("scrapValue")).add(dec(q.get("reworkCost"))).signum() > 0)
            parts.finding("Poor quality cost "
                    + money(cur, dec(q.get("scrapValue")).add(dec(q.get("reworkCost")))) + " in scrap and rework.");
        if (dec(q.get("raised")).signum() == 0 && failed.signum() == 0)
            parts.finding("No nonconformances or failed inspections were recorded in this period.");
        parts.tables.add(new Table(
                "Open NCRs by severity",
                List.of("Severity", "Open"),
                List.of(false, true),
                open.entrySet().stream()
                        .map(e -> List.of(label(e.getKey()), count(e.getValue())))
                        .toList(),
                List.of("Total", count(openTotal))));
        if (!defects.isEmpty())
            parts.tables.add(new Table(
                    "Top defects",
                    List.of("Code", "Defect", "NCRs", "Quantity"),
                    List.of(false, false, true, true),
                    defects.stream()
                            .map(r -> List.of(
                                    str(r, "code"), str(r, "name"), count(r.get("ncrs")), quantity(r.get("quantity"))))
                            .toList(),
                    null));
        return parts.draft();
    }

    private Draft operations(Actor a, ReportPeriod p) {
        var parts = new Parts();
        var now = analytics.operations(a, p.from(), p.to());
        var prior = p.previous();
        var before = prior.days() <= 366
                ? analytics.operations(a, prior.from(), prior.to()).totals()
                : null;
        var t = now.totals();
        Function<Long, String> was = n -> n == null ? "" : " (previous " + count(n) + ")";
        parts.fact("Sales orders", count(t.salesOrders()) + was.apply(before == null ? null : before.salesOrders()));
        parts.fact(
                "Production postings",
                count(t.productionPostings()) + was.apply(before == null ? null : before.productionPostings()));
        parts.fact(
                "Delivery lines", count(t.deliveryLines()) + was.apply(before == null ? null : before.deliveryLines()));
        parts.fact("Inspections passed", count(t.inspectionsPassed()));
        parts.fact("Inspections failed", count(t.inspectionsFailed()));
        BigDecimal fail = share(
                BigDecimal.valueOf(t.inspectionsFailed()),
                BigDecimal.valueOf(t.inspectionsPassed() + t.inspectionsFailed()));
        if (fail != null) parts.finding("Inspections failed at a rate of " + percent(fail) + ".");
        now.daily().stream()
                .max(Comparator.comparingLong(d -> d.counts().productionPostings()))
                .filter(d -> d.counts().productionPostings() > 0)
                .ifPresent(d -> parts.finding("The busiest production day was " + ReportPeriod.day(d.date()) + " with "
                        + count(d.counts().productionPostings()) + " postings."));
        if (before != null && before.deliveryLines() > 0)
            parts.finding("Delivery lines changed from " + count(before.deliveryLines()) + " to "
                    + count(t.deliveryLines()) + " against " + prior.describe() + ".");
        boolean monthly = p.days() > 62;
        var rows = new LinkedHashMap<String, long[]>();
        for (var day : now.daily()) {
            String key = monthly ? month(YearMonth.from(day.date()).toString()) : ReportPeriod.day(day.date());
            long[] r = rows.computeIfAbsent(key, k -> new long[5]);
            var c = day.counts();
            r[0] += c.salesOrders();
            r[1] += c.productionPostings();
            r[2] += c.deliveryLines();
            r[3] += c.inspectionsPassed();
            r[4] += c.inspectionsFailed();
        }
        parts.tables.add(new Table(
                monthly ? "Activity by month" : "Activity by day",
                List.of(monthly ? "Month" : "Date", "Sales orders", "Production", "Deliveries", "Passed", "Failed"),
                List.of(false, true, true, true, true, true),
                rows.entrySet().stream()
                        .map(e -> List.of(
                                e.getKey(),
                                count(e.getValue()[0]),
                                count(e.getValue()[1]),
                                count(e.getValue()[2]),
                                count(e.getValue()[3]),
                                count(e.getValue()[4])))
                        .toList(),
                List.of(
                        "Total",
                        count(t.salesOrders()),
                        count(t.productionPostings()),
                        count(t.deliveryLines()),
                        count(t.inspectionsPassed()),
                        count(t.inspectionsFailed()))));
        parts.notes.add("Dates are in Asia/Colombo time.");
        return parts.draft();
    }

    // ------------------------------------------------------------------ helpers

    private static ReportPeriod today() {
        LocalDate today = Store.today();
        return new ReportPeriod(today, today, "Today");
    }

    private static String money(String cur, BigDecimal value) {
        return Report.money(cur, value);
    }

    private static void compared(Parts parts, String what, String change, ReportPeriod prior) {
        if (change != null)
            parts.finding(what + " is " + change + " (compared with " + lowerFirst(prior.describe()) + ").");
    }

    private static String lowerFirst(String text) {
        return text.isEmpty() || Character.isDigit(text.charAt(0))
                ? text
                : Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String withShare(String cur, BigDecimal part, BigDecimal whole) {
        BigDecimal pct = share(part, whole);
        return money(cur, part) + (pct == null || part.signum() == 0 ? "" : " (" + percent(pct) + ")");
    }

    private static String suffix(String change) {
        return change == null ? "" : ", " + change;
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String key) {
        return rows.stream().map(r -> dec(r.get(key))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal sumOf(Object... values) {
        BigDecimal total = BigDecimal.ZERO;
        for (Object v : values) total = total.add(dec(v));
        return total;
    }

    /** Up to three names, then "and N more". */
    private static String names(List<Map<String, Object>> rows, String key) {
        var names = rows.stream().limit(3).map(r -> str(r, key)).toList();
        String text = String.join(", ", names);
        return rows.size() > 3 ? text + " and " + (rows.size() - 3) + " more" : text;
    }

    private static String str(Map<String, ?> row, String key) {
        String value = Objects.toString(row.get(key), "");
        return value.length() > 120 ? value.substring(0, 120) : value;
    }

    private static String label(String code) {
        if (code.isEmpty()) return code;
        String text = code.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String month(String yearMonth) {
        try {
            var ym = YearMonth.parse(yearMonth);
            return ym.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH) + " " + ym.getYear();
        } catch (RuntimeException e) {
            return yearMonth;
        }
    }
}
