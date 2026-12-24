package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.require;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V71 IRD filing views for Sri Lanka (FINANCE and ADMIN): the company's IRD profile, the VAT return laid out in the
 * cages of IRD form Asmt_VAT_001_E, VAT Schedules 01 (output), 02 (input) and 04 (credit and debit notes) in the IRD
 * column order and file names, the quarterly SSCL return, and the filing calendar with its due dates and thresholds.
 * Everything is read from the posted tax register ({@code tax_lines}, by posting date, as the V25 VAT return and the
 * V41 schedules) and prepared for an accountant's review; see {@link IrdRules}.
 */
@Service
public class IrdFiling {
    static final String[] READERS = TaxAdminService.MANAGERS;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final Store s;

    public IrdFiling(Store s) {
        this.s = s;
    }

    // ------------------------------------------------------------------ profile

    public record Profile(String companyTin, String vatFiling, String ssclActivity) {}

    public Map<String, Object> profile(Actor a) {
        a.allow(READERS);
        var p = load(a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("company_tin", p.companyTin());
        out.put("vat_filing", p.vatFiling());
        out.put("sscl_activity", p.ssclActivity());
        out.put("sscl_activity_label", IrdRules.SSCL_ACTIVITY_LABELS.get(p.ssclActivity()));
        out.put("sscl_liable_percent", IrdRules.SSCL_LIABLE_PERCENT.get(p.ssclActivity()));
        out.put("activities", IrdRules.SSCL_ACTIVITY_LABELS);
        out.put("configured", p.companyTin() != null);
        out.put(
                "current_period",
                IrdRules.containing(Store.today().minusMonths(1), quarterly(p)).code());
        out.put("sources", IrdRules.SOURCES);
        out.put("disclaimer", IrdRules.DISCLAIMER);
        return out;
    }

    Profile load(String tenant) {
        var rows = s.db().queryForList(
                        "SELECT company_tin,vat_filing,sscl_activity FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id)",
                        tenant);
        if (rows.isEmpty()) return new Profile(null, "MONTHLY", "MANUFACTURE");
        var r = rows.getFirst();
        return new Profile(
                (String) r.get("company_tin"), (String) r.get("vat_filing"), (String) r.get("sscl_activity"));
    }

    @Transactional
    public Map<String, Object> updateProfile(Actor a, TaxCommands.IrdProfile c, String key) {
        a.allow(READERS);
        return s.once(a, key, "ird-profile", c, () -> {
            String tin = c.companyTin() == null || c.companyTin().isBlank()
                    ? null
                    : c.companyTin().strip();
            require(tin == null || IrdRules.validTin(tin), "The TIN must be the nine digits the IRD issued");
            require(IrdRules.SSCL_LIABLE_PERCENT.containsKey(c.ssclActivity()), "Choose an SSCL activity");
            s.db().update("""
                            INSERT INTO tax_settings(tenant_id,company_tin,vat_filing,sscl_activity,updated_by,updated_at)
                            VALUES(?,?,?,?,?,now())
                            ON CONFLICT (tenant_id,company_id) DO UPDATE SET company_tin=EXCLUDED.company_tin,
                                vat_filing=EXCLUDED.vat_filing,sscl_activity=EXCLUDED.sscl_activity,
                                updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), tin, c.vatFiling(), c.ssclActivity(), a.id());
            s.audit(
                    a,
                    "IRD_PROFILE_UPDATED",
                    "TAX_SETTINGS",
                    "TIN " + (tin == null ? "not set" : tin) + " · VAT "
                            + c.vatFiling().toLowerCase() + " · SSCL "
                            + IrdRules.SSCL_ACTIVITY_LABELS.get(c.ssclActivity()));
            return Map.of("saved", true);
        });
    }

    private static boolean quarterly(Profile p) {
        return "QUARTERLY".equals(p.vatFiling());
    }

    static IrdRules.Period period(String code) {
        var p = IrdRules.parse(code);
        require(p != null, "Use an IRD period code such as 2633 (September 2026) or 2630 (Q3 2026)");
        require(!p.from().isAfter(Store.today()), "That period has not started yet");
        return p;
    }

    // ------------------------------------------------------------------ VAT return (form Asmt_VAT_001_E)

    /** The VAT return for an IRD period code; {@code broughtForward} is cage 10 from the previous return. */
    public Map<String, Object> vatReturn(Actor a, String code, BigDecimal broughtForward) {
        a.allow(READERS);
        return vatReturn(a, period(code), broughtForward == null ? BigDecimal.ZERO : broughtForward);
    }

    public Map<String, Object> vatReturn(Actor a, IrdRules.Period p, BigDecimal broughtForward) {
        var profile = load(a.tenant());
        var out = header(a, p, profile);
        var sch01 = schedule01(a, p);
        var sch02 = schedule02(a, p);
        var sch04 = schedule04(a, p);
        var output = s.one("""
                        SELECT COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='ZERO_RATED'),0) AS zero,
                               COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind='EXEMPT'),0) AS exempt
                        FROM tax_lines l
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND l.posting_date BETWEEN ? AND ?""", a.tenant(), p.from(), p.to());
        var input = s.one("""
                        SELECT COALESCE(SUM(l.base) FILTER (WHERE l.component_seq<=1 AND l.kind<>'STANDARD'),0) AS untaxed
                        FROM tax_lines l
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='INPUT' AND l.posting_date BETWEEN ? AND ?""", a.tenant(), p.from(), p.to());
        BigDecimal credVal = sum(sch04, "value", "Y"), credVat = sum(sch04, "vat", "Y");
        BigDecimal suppVal = sum(sch04, "value", "N"), suppVat = sum(sch04, "vat", "N");
        BigDecimal cageA = sum(sch01, "value", null).subtract(credVal);
        BigDecimal cage0 = sum(sch01, "vat", null).subtract(credVat);
        var warnings = new ArrayList<String>();
        if (cageA.signum() < 0 || cage0.signum() < 0) {
            warnings.add("Credit notes exceed this period's taxable supplies. The IRD guide enters 0 in cages A and 0"
                    + " and carries the adjustment to the next return by hand.");
            cageA = cageA.max(BigDecimal.ZERO);
            cage0 = cage0.max(BigDecimal.ZERO);
        }
        BigDecimal cageD = money(dec(output.get("zero")));
        BigDecimal cageE = money(dec(output.get("exempt")));
        BigDecimal cageI = sum(sch02, "value", null).subtract(suppVal);
        BigDecimal cage6 = sum(sch02, "vat", null).subtract(suppVat);
        BigDecimal cage8 = sum(sch02, "disallowed", null);
        BigDecimal cage3 = cage0;
        BigDecimal cage7 = cage6;
        BigDecimal cage9 = cage7.subtract(cage8);
        BigDecimal cage10 = money(broughtForward.max(BigDecimal.ZERO));
        BigDecimal supplies = cageA.add(cageD);
        BigDecimal cage11 = supplies.signum() == 0
                ? BigDecimal.ZERO
                : money(cage9.multiply(cageD).divide(supplies, 10, RoundingMode.HALF_UP));
        BigDecimal cage12 =
                cage9.add(cage10).subtract(cage11).max(BigDecimal.ZERO).min(cage3);
        BigDecimal cage13 = cage11.add(cage12);
        BigDecimal cage14 = cage9.add(cage10).subtract(cage13).max(BigDecimal.ZERO);
        BigDecimal cage15 = cage13.subtract(cage3).max(BigDecimal.ZERO);
        BigDecimal cage16 = cage3.subtract(cage13).max(BigDecimal.ZERO);

        var cages = new ArrayList<Map<String, Object>>();
        cage(
                cages,
                "I",
                "A",
                "Taxable supplies, value",
                cageA,
                "Schedule 01 less credit notes issued (Schedule 04, Y)");
        cage(cages, "I", "0", "Taxable supplies, output tax", cage0, null);
        cage(cages, "I", "3", "Total output tax (0+1+1A)", cage3, null);
        cage(cages, "I", "D", "Zero-rated supplies (goods)", cageD, "Needs Schedule 06 with CUSDEC details");
        cage(
                cages,
                "I",
                "D1",
                "Zero-rated supplies (services)",
                BigDecimal.ZERO,
                "Not separated from goods in the ERP");
        cage(cages, "I", "E", "Exempt supplies", cageE, null);
        cage(cages, "II", "H / 4", "Imports, VAT charged", BigDecimal.ZERO, "Customs imports are not recorded");
        cage(
                cages,
                "II",
                "I",
                "Local purchases, value",
                cageI,
                "Schedule 02 less supplier credit notes (Schedule 04, N)");
        cage(cages, "II", "6", "Local purchases, input tax", cage6, null);
        cage(cages, "II", "7", "Input tax (4+5+6)", cage7, null);
        cage(cages, "II", "J3", "Local purchases on which VAT is not charged", money(dec(input.get("untaxed"))), null);
        cage(cages, "II", "8", "Disallowable input tax", cage8, null);
        cage(cages, "II", "9", "Allowable input tax excluding brought forward (7−8)", cage9, null);
        cage(cages, "II", "10", "Brought forward input tax", cage10, "From cage 14 of your previous return");
        cage(cages, "III", "11", "Allowable input tax for zero-rated supplies", cage11, "Cage 9 × D ÷ (A + D)");
        cage(cages, "III", "12", "Other allowable input tax", cage12, "Lower of 9 + 10 − 11 and cage 3");
        cage(cages, "III", "13", "Allowable input tax (11+12)", cage13, null);
        cage(cages, "III", "14", "Unabsorbed excess input tax carried forward", cage14, null);
        cage(cages, "IV", "15", "Gross refund due", cage15, null);
        cage(cages, "IV", "16", "Tax payable", cage16, null);
        out.put("cages", cages);
        out.put("payable", cage16);
        out.put("refund", cage15);

        var files = new ArrayList<Map<String, Object>>();
        file(files, profile, p, "01", "Output VAT", sch01.size(), "A and 0");
        file(files, profile, p, "02", "Input VAT", sch02.size(), "I and 6");
        file(files, profile, p, "04", "Credit and debit notes", sch04.size(), "A, 0, I and 6 adjustments");
        out.put("schedules", files);

        long noTin = sch01.stream()
                .filter(r -> IrdRules.INCLUSIVE_TIN.equals(r.get("tin")))
                .count();
        if (noTin > 0)
            warnings.add("Sales to buyers without a nine-digit TIN are grouped as VAT-inclusive invoices with TIN "
                    + IrdRules.INCLUSIVE_TIN
                    + ", as the IRD guide prescribes. Add the TIN of any VAT-registered buyer.");
        long supplierNoTin = sch02.stream()
                .filter(r -> !IrdRules.validTin((String) r.get("tin")))
                .count();
        if (supplierNoTin > 0)
            warnings.add(supplierNoTin + (supplierNoTin == 1 ? " supplier invoice has" : " supplier invoices have")
                    + " no valid supplier TIN. RAMIS matches input VAT by TIN, so it may be disallowed.");
        long badNumbers = sch01.stream()
                .filter(r -> !String.valueOf(r.get("invoice_no")).startsWith("INCL"))
                .filter(r -> !IrdRules.invoiceNumberFits((String) r.get("invoice_no")))
                .count();
        if (badNumbers > 0)
            warnings.add(badNumbers + " invoice numbers contain spaces or exceed 40 characters, which the revised"
                    + " tax invoice format (Gazette 2481/22, as summarised) does not allow.");
        if (cageD.signum() > 0)
            warnings.add("Zero-rated exports need Schedule 06 with the CUSDEC details from Sri Lanka Customs.");
        if (profile.companyTin() == null)
            warnings.add("Add the company's TIN under IRD filing to name the schedule files for upload.");
        out.put("warnings", warnings);
        out.put("due", due(a, p, profile, cage16));
        out.put("thresholds", thresholds(a, p, profile));
        return out;
    }

    private Map<String, Object> header(Actor a, IrdRules.Period p, Profile profile) {
        var out = new LinkedHashMap<String, Object>();
        out.put("period_code", p.code());
        out.put("period", p.label());
        out.put("from", p.from().toString());
        out.put("to", p.to().toString());
        out.put("quarterly", p.quarter());
        out.put("company_tin", profile.companyTin());
        out.put("vat_filing", profile.vatFiling());
        out.put(
                "currency",
                s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()).get("currency"));
        out.put("disclaimer", IrdRules.DISCLAIMER);
        out.put("sources", IrdRules.SOURCES);
        if (p.quarter() != quarterly(profile))
            out.put(
                    "frequency_note",
                    "The profile files VAT " + profile.vatFiling().toLowerCase() + "; this is a "
                            + (p.quarter() ? "quarterly" : "monthly") + " period.");
        return out;
    }

    private static void cage(
            List<Map<String, Object>> out, String part, String cage, String label, BigDecimal value, String note) {
        var m = new LinkedHashMap<String, Object>();
        m.put("part", part);
        m.put("cage", cage);
        m.put("label", label);
        m.put("value", money(value));
        m.put("note", note);
        out.add(m);
    }

    private static void file(
            List<Map<String, Object>> out,
            Profile profile,
            IrdRules.Period p,
            String schedule,
            String name,
            int rows,
            String cages) {
        var m = new LinkedHashMap<String, Object>();
        m.put("schedule", schedule);
        m.put("name", "VAT Schedule " + schedule + ": " + name);
        m.put("rows", rows);
        m.put("cages", cages);
        m.put("required", !schedule.equals("04") || rows > 0);
        m.put(
                "file_name",
                profile.companyTin() == null
                        ? null
                        : IrdRules.fileName(profile.companyTin(), schedule, p, Store.today()));
        m.put("url", "/api/tax/ird/schedules/" + schedule + "?period=" + p.code());
        out.add(m);
    }

    /**
     * The IRD schedule files a user can download for a period: none unless the user is FINANCE or ADMIN and the company
     * TIN is set; Schedule 04 only when it has records.
     */
    public List<Map<String, Object>> files(Actor a, IrdRules.Period p) {
        if (!a.role().equals("ADMIN") && !List.of(READERS).contains(a.role())) return List.of();
        var profile = load(a.tenant());
        if (profile.companyTin() == null) return List.of();
        var out = new ArrayList<Map<String, Object>>();
        file(out, profile, p, "01", "Output VAT", schedule01(a, p).size(), "A and 0");
        file(out, profile, p, "02", "Input VAT", schedule02(a, p).size(), "I and 6");
        int notes = schedule04(a, p).size();
        if (notes > 0) file(out, profile, p, "04", "Credit and debit notes", notes, "adjustments");
        return out;
    }

    // ------------------------------------------------------------------ schedules
    // The buyer's or supplier's name and TIN are the document's as posted (its V100 snapshot); the live partner only
    // for a document without one.

    /** Schedule 01: one record per tax invoice to a buyer with a TIN, plus one per rate for the inclusive invoices. */
    List<Map<String, Object>> schedule01(Actor a, IrdRules.Period p) {
        var rows = s.list("""
                        SELECT l.source_id,l.source_number AS invoice_no,i.invoice_date,
                               CASE WHEN ds.id IS NULL THEN p.name ELSE ds.party_name END AS partner,
                               btrim(CASE WHEN ds.id IS NULL THEN p.tax_id ELSE ds.tax_id END) AS tin,
                               (SELECT string_agg(x.description,'; ' ORDER BY x.line_no) FROM customer_invoice_lines x
                                WHERE x.tenant_id=i.tenant_id AND in_company(x.company_id) AND x.invoice_id=i.id) AS description,
                               COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0) AS value,
                               COALESCE(SUM(l.tax) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0) AS vat,
                               MAX(l.rate) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL) AS rate
                        FROM tax_lines l
                        JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND in_company(i.company_id) AND i.id=l.source_id
                        LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        LEFT JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.partner_id
                        LEFT JOIN document_snapshots ds ON ds.tenant_id=l.tenant_id
                             AND ds.document_type='CUSTOMER_INVOICE' AND ds.document_id=l.source_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='CUSTOMER_INVOICE' AND l.direction='OUTPUT'
                          AND l.posting_date BETWEEN ? AND ?
                        GROUP BY l.source_id,l.source_number,i.id,i.tenant_id,i.invoice_date,p.name,p.tax_id,ds.id,
                                 ds.party_name,ds.tax_id
                        HAVING COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)<>0
                        ORDER BY i.invoice_date,l.source_number""", a.tenant(), p.from(), p.to());
        var out = new ArrayList<Map<String, Object>>();
        var inclusive = new LinkedHashMap<BigDecimal, BigDecimal[]>();
        for (var r : rows) {
            BigDecimal value = money(dec(r.get("value"))), vat = money(dec(r.get("vat")));
            if (!IrdRules.validTin((String) r.get("tin"))) {
                BigDecimal rate = dec(r.get("rate")).stripTrailingZeros();
                var t = inclusive.computeIfAbsent(rate, x -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                t[0] = t[0].add(value);
                t[1] = t[1].add(vat);
                continue;
            }
            var m = new LinkedHashMap<String, Object>();
            m.put("invoice_date", IrdRules.date(TaxService.toDate(r.get("invoice_date"))));
            m.put("invoice_no", r.get("invoice_no"));
            m.put("tin", r.get("tin"));
            m.put("name", r.get("partner"));
            m.put("description", clip((String) r.get("description"), 200));
            m.put("value", value);
            m.put("vat", vat);
            out.add(m);
        }
        int n = 0;
        for (var e : inclusive.entrySet()) {
            n++;
            var m = new LinkedHashMap<String, Object>();
            m.put("invoice_date", IrdRules.date(p.to()));
            m.put("invoice_no", String.format("INCL%02d_%s", n, p.code()));
            m.put("tin", IrdRules.INCLUSIVE_TIN);
            m.put("name", "Inclusive Invoices at " + e.getKey().toPlainString() + "%");
            m.put(
                    "description",
                    "Total of VAT-inclusive invoices at " + e.getKey().toPlainString() + "%");
            m.put("value", e.getValue()[0]);
            m.put("vat", e.getValue()[1]);
            out.add(m);
        }
        number(out);
        return out;
    }

    /** Schedule 02: one record per supplier tax invoice with recorded input tax. */
    List<Map<String, Object>> schedule02(Actor a, IrdRules.Period p) {
        var rows = s.list("""
                        SELECT si.supplier_reference AS invoice_no,si.invoice_date,
                               CASE WHEN ds.id IS NULL THEN p.name ELSE ds.party_name END AS partner,
                               btrim(CASE WHEN ds.id IS NULL THEN p.tax_id ELSE ds.tax_id END) AS tin,
                               si.notes AS description,si.number,si.non_recoverable_tax,
                               COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0) AS value,
                               COALESCE(SUM(l.tax) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0) AS vat
                        FROM tax_lines l
                        JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.source_id
                        LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        LEFT JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.partner_id
                        LEFT JOIN document_snapshots ds ON ds.tenant_id=l.tenant_id
                             AND ds.document_type='SUPPLIER_INVOICE' AND ds.document_id=l.source_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='SUPPLIER_INVOICE' AND l.direction='INPUT'
                          AND l.posting_date BETWEEN ? AND ?
                        GROUP BY si.id,si.supplier_reference,si.invoice_date,p.name,p.tax_id,si.notes,si.number,
                                 si.non_recoverable_tax,ds.id,ds.party_name,ds.tax_id
                        HAVING COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)<>0
                        ORDER BY si.invoice_date,si.supplier_reference""", a.tenant(), p.from(), p.to());
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            BigDecimal disallowed = money(dec(r.get("non_recoverable_tax")));
            var m = new LinkedHashMap<String, Object>();
            m.put("invoice_date", IrdRules.date(TaxService.toDate(r.get("invoice_date"))));
            m.put("invoice_no", r.get("invoice_no"));
            m.put("tin", r.get("tin"));
            m.put("name", r.get("partner"));
            String note = (String) r.get("description");
            m.put("description", clip(note == null || note.isBlank() ? "Purchases, " + r.get("number") : note, 200));
            m.put("value", money(dec(r.get("value"))));
            m.put("vat", money(dec(r.get("vat"))).add(disallowed));
            m.put("disallowed", disallowed);
            out.add(m);
        }
        number(out);
        return out;
    }

    /** Schedule 04: credit notes issued to customers (Y) and supplier credits received, our debit notes (N). */
    List<Map<String, Object>> schedule04(Actor a, IrdRules.Period p) {
        var rows = s.list("""
                        SELECT btrim(CASE WHEN ds.id IS NULL THEN pt.tax_id ELSE ds.tax_id END) AS tin,
                               i.invoice_date,i.number AS invoice_no,'Credit' AS kind,
                               c.credit_date AS note_date,c.number AS note_no,'Y' AS issued,
                               ABS(COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)) AS value,
                               ABS(COALESCE(SUM(l.tax) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)) AS vat
                        FROM tax_lines l
                        JOIN customer_credit_notes c ON c.tenant_id=l.tenant_id AND in_company(c.company_id) AND c.id=l.source_id
                        JOIN customer_invoices i ON i.tenant_id=c.tenant_id AND in_company(i.company_id) AND i.id=c.invoice_id
                        LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        LEFT JOIN partners pt ON pt.tenant_id=l.tenant_id AND pt.id=l.partner_id
                        LEFT JOIN document_snapshots ds ON ds.tenant_id=l.tenant_id
                             AND ds.document_type='CUSTOMER_CREDIT_NOTE' AND ds.document_id=l.source_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='CUSTOMER_CREDIT_NOTE' AND l.posting_date BETWEEN ? AND ?
                        GROUP BY pt.tax_id,ds.id,ds.tax_id,i.invoice_date,i.number,c.credit_date,c.number
                        HAVING COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)<>0
                        UNION ALL
                        SELECT btrim(CASE WHEN ds.id IS NULL THEN pt.tax_id ELSE ds.tax_id END),si.invoice_date,
                               si.supplier_reference,'Credit',d.note_date,
                               COALESCE(NULLIF(btrim(d.supplier_reference),''),d.number),'N',
                               ABS(COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)),
                               ABS(COALESCE(SUM(l.tax) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0))
                        FROM tax_lines l
                        JOIN supplier_debit_notes d ON d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.id=l.source_id
                        LEFT JOIN supplier_invoices si ON si.tenant_id=d.tenant_id AND in_company(si.company_id) AND si.id=d.invoice_id
                        LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        LEFT JOIN partners pt ON pt.tenant_id=l.tenant_id AND pt.id=l.partner_id
                        LEFT JOIN document_snapshots ds ON ds.tenant_id=l.tenant_id
                             AND ds.document_type='SUPPLIER_DEBIT_NOTE' AND ds.document_id=l.source_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='SUPPLIER_DEBIT_NOTE' AND l.posting_date BETWEEN ? AND ?
                        GROUP BY pt.tax_id,ds.id,ds.tax_id,si.invoice_date,si.supplier_reference,d.note_date,
                                 d.supplier_reference,d.number
                        HAVING COALESCE(SUM(l.base) FILTER (WHERE l.kind='STANDARD' AND k.levy_code IS NULL),0)<>0
                        ORDER BY 5,6""", a.tenant(), p.from(), p.to(), a.tenant(), p.from(), p.to());
        var out = new ArrayList<Map<String, Object>>();
        for (var r : rows) {
            var m = new LinkedHashMap<String, Object>();
            m.put("tin", r.get("tin"));
            m.put("invoice_date", IrdRules.date(TaxService.toDate(r.get("invoice_date"))));
            m.put("invoice_no", r.get("invoice_no"));
            m.put("kind", r.get("kind"));
            m.put("note_date", IrdRules.date(TaxService.toDate(r.get("note_date"))));
            m.put("note_no", r.get("note_no"));
            m.put("value", money(dec(r.get("value"))));
            m.put("vat", money(dec(r.get("vat"))));
            m.put("issued", r.get("issued"));
            out.add(m);
        }
        number(out);
        return out;
    }

    private static final Map<String, List<String[]>> COLUMNS = Map.of(
            "01",
            List.of(
                    new String[] {"serial", "Serial No"},
                    new String[] {"invoice_date", "Invoice Date"},
                    new String[] {"invoice_no", "Tax Invoice No"},
                    new String[] {"tin", "Purchaser's TIN"},
                    new String[] {"name", "Name of the Purchaser"},
                    new String[] {"description", "Description"},
                    new String[] {"value", "Value of supply"},
                    new String[] {"vat", "VAT Amount"}),
            "02",
            List.of(
                    new String[] {"serial", "Serial No"},
                    new String[] {"invoice_date", "Invoice Date"},
                    new String[] {"invoice_no", "Tax Invoice No"},
                    new String[] {"tin", "Supplier's TIN"},
                    new String[] {"name", "Name of the Supplier"},
                    new String[] {"description", "Description"},
                    new String[] {"value", "Value of purchase"},
                    new String[] {"vat", "VAT Amount"},
                    new String[] {"disallowed", "Disallowed VAT Amount"}),
            "04",
            List.of(
                    new String[] {"serial", "Serial No"},
                    new String[] {"tin", "TIN No"},
                    new String[] {"invoice_date", "Invoice Date"},
                    new String[] {"invoice_no", "Invoice No"},
                    new String[] {"kind", "Tax Credit / Tax Debit Note"},
                    new String[] {"note_date", "Date of Tax Credit / Tax Debit Note"},
                    new String[] {"note_no", "Tax Credit / Tax Debit Note No"},
                    new String[] {"value", "Value of Tax Credit Note / Tax Debit Note"},
                    new String[] {"vat", "VAT Amount"},
                    new String[] {"issued", "Issued by Me"}));

    /** A schedule on screen: its columns, rows and file name. */
    public Map<String, Object> schedule(Actor a, String schedule, String code) {
        a.allow(READERS);
        var p = period(code);
        var rows = rows(a, schedule, p);
        var out = new LinkedHashMap<String, Object>();
        out.put("schedule", schedule);
        out.put("period_code", p.code());
        out.put(
                "columns",
                COLUMNS.get(schedule).stream()
                        .map(c -> Map.of("key", c[0], "label", c[1]))
                        .toList());
        out.put("rows", rows);
        var tin = load(a.tenant()).companyTin();
        out.put("file_name", tin == null ? null : IrdRules.fileName(tin, schedule, p, Store.today()));
        return out;
    }

    public record Csv(String schedule, IrdRules.Period period, String fileName, String body, int rows) {}

    /**
     * A schedule as the IRD upload CSV: the IRD column order, MM/DD/YYYY dates, amounts to two decimals, a header row
     * (the IRD templates label their columns; remove it if the verification tool rejects it) and the IRD file name.
     */
    public Csv scheduleCsv(Actor a, String schedule, String code) {
        a.allow(READERS);
        var p = period(code);
        var tin = load(a.tenant()).companyTin();
        require(tin != null, "Add the company's TIN under Accounting → Taxes → IRD filing first");
        var rows = rows(a, schedule, p);
        var cols = COLUMNS.get(schedule);
        var out = new StringBuilder();
        out.append(String.join(",", cols.stream().map(c -> cell(c[1])).toList()))
                .append("\r\n");
        for (var r : rows) {
            var cells = new ArrayList<String>();
            for (var c : cols) {
                Object v = r.get(c[0]);
                cells.add(
                        v instanceof BigDecimal b
                                ? b.setScale(2, RoundingMode.HALF_UP).toPlainString()
                                : cell(v));
            }
            out.append(String.join(",", cells)).append("\r\n");
        }
        return new Csv(schedule, p, IrdRules.fileName(tin, schedule, p, Store.today()), out.toString(), rows.size());
    }

    private List<Map<String, Object>> rows(Actor a, String schedule, IrdRules.Period p) {
        return switch (schedule) {
            case "01" -> schedule01(a, p);
            case "02" -> schedule02(a, p);
            case "04" -> schedule04(a, p);
            default ->
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Schedules 01, 02 and 04 are available");
        };
    }

    // ------------------------------------------------------------------ SSCL return

    /** The quarterly SSCL return for the quarter that holds the period: turnover, liable turnover and levy by month. */
    public Map<String, Object> ssclReturn(Actor a, String code) {
        a.allow(READERS);
        return ssclReturn(a, period(code));
    }

    public Map<String, Object> ssclReturn(Actor a, IrdRules.Period p) {
        var profile = load(a.tenant());
        var q = IrdRules.quarter(p.from().getYear(), IrdRules.quarterOf(p.from()));
        BigDecimal percent = IrdRules.SSCL_LIABLE_PERCENT.get(profile.ssclActivity());
        var months = new ArrayList<Map<String, Object>>();
        BigDecimal turnover = BigDecimal.ZERO,
                liable = BigDecimal.ZERO,
                levy = BigDecimal.ZERO,
                exports = BigDecimal.ZERO;
        for (var m : q.months()) {
            BigDecimal t = turnover(a, m.atDay(1), m.atEndOfMonth());
            BigDecimal x = exports(a, m.atDay(1), m.atEndOfMonth());
            BigDecimal l = money(t.multiply(percent).divide(HUNDRED, 10, RoundingMode.HALF_UP));
            BigDecimal v = money(l.multiply(IrdRules.SSCL_RATE).divide(HUNDRED, 10, RoundingMode.HALF_UP));
            var row = new LinkedHashMap<String, Object>();
            row.put("month", m.toString());
            row.put("turnover", t);
            row.put("zero_rated", x);
            row.put("liable", l);
            row.put("levy", v);
            row.put("due", IrdRules.ssclPaymentDue(m).toString());
            row.put("started", !m.atDay(1).isAfter(Store.today()));
            months.add(row);
            turnover = turnover.add(t);
            liable = liable.add(l);
            levy = levy.add(v);
            exports = exports.add(x);
        }
        BigDecimal charged = money(dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(l.tax),0) FROM tax_lines l
                        JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.direction='OUTPUT' AND k.levy_code='SSCL'
                          AND l.posting_date BETWEEN ? AND ?""", BigDecimal.class, a.tenant(), q.from(), q.to())));
        BigDecimal fourQuarters = turnover(a, q.from().minusMonths(9), q.to());
        BigDecimal qThreshold = IrdRules.ssclQuarterThreshold(q.from());
        BigDecimal yThreshold = IrdRules.ssclYearThreshold(q.from());
        var out = new LinkedHashMap<String, Object>();
        out.put("quarter", q.label());
        out.put("quarter_code", q.code());
        out.put("activity", IrdRules.SSCL_ACTIVITY_LABELS.get(profile.ssclActivity()));
        out.put("liable_percent", percent);
        out.put("rate", IrdRules.SSCL_RATE);
        out.put("months", months);
        out.put("turnover", turnover);
        out.put("zero_rated", exports);
        out.put("liable", liable);
        out.put("levy", levy);
        out.put("levy_charged_on_invoices", charged);
        out.put("return_due", IrdRules.ssclReturnDue(q).toString());
        out.put("quarter_threshold", qThreshold);
        out.put("year_threshold", yThreshold);
        out.put("four_quarter_turnover", fourQuarters);
        out.put("registration_required", turnover.compareTo(qThreshold) > 0 || fourQuarters.compareTo(yThreshold) > 0);
        var notes = new ArrayList<String>();
        notes.add(
                "Turnover is the net (excluding VAT) of posted customer invoices less credit notes, by document date.");
        if (exports.signum() > 0)
            notes.add("Zero-rated (export) turnover of " + exports.toPlainString()
                    + " is included; confirm with your accountant whether it is liable.");
        if (charged.signum() > 0 && charged.compareTo(levy) != 0)
            notes.add("SSCL charged on invoices (" + charged.toPlainString() + ") differs from the levy on liable"
                    + " turnover (" + levy.toPlainString() + ").");
        out.put("notes", notes);
        return out;
    }

    private BigDecimal turnover(Actor a, LocalDate from, LocalDate to) {
        return money(dec(s.db().queryForObject("""
                        SELECT COALESCE((SELECT SUM(net_amount) FROM customer_invoices
                                         WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND status NOT IN ('DRAFT','CANCELLED')
                                           AND invoice_date BETWEEN ? AND ?),0)
                             - COALESCE((SELECT SUM(net_amount) FROM customer_credit_notes
                                         WHERE tenant_id=? AND in_company(customer_credit_notes.company_id) AND credit_date BETWEEN ? AND ?),0)""", BigDecimal.class, a.tenant(), from, to, a.tenant(), from, to)));
    }

    private BigDecimal exports(Actor a, LocalDate from, LocalDate to) {
        return money(dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(base),0) FROM tax_lines
                        WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='OUTPUT' AND kind='ZERO_RATED' AND component_seq<=1
                          AND posting_date BETWEEN ? AND ?""", BigDecimal.class, a.tenant(), from, to)));
    }

    // ------------------------------------------------------------------ calendar and thresholds

    private List<Map<String, Object>> due(Actor a, IrdRules.Period p, Profile profile, BigDecimal vatPayable) {
        var out = new ArrayList<Map<String, Object>>();
        LocalDate today = Store.today();
        for (YearMonth m : p.months()) {
            BigDecimal vat = quarterly(profile) ? monthlyVat(a, m) : vatPayable;
            due(out, "VAT", "70", "VAT payment for " + m.atDay(1).format(MONTH), IrdRules.vatPaymentDue(m), vat, today);
            BigDecimal liable = money(turnover(a, m.atDay(1), m.atEndOfMonth())
                    .multiply(IrdRules.SSCL_LIABLE_PERCENT.get(profile.ssclActivity()))
                    .divide(HUNDRED, 10, RoundingMode.HALF_UP));
            BigDecimal sscl = money(liable.multiply(IrdRules.SSCL_RATE).divide(HUNDRED, 10, RoundingMode.HALF_UP));
            due(
                    out,
                    "SSCL",
                    "32",
                    "SSCL payment for " + m.atDay(1).format(MONTH),
                    IrdRules.ssclPaymentDue(m),
                    sscl,
                    today);
            BigDecimal wht =
                    money(dec(s.db().queryForObject("""
                            SELECT COALESCE(SUM(tax),0) FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='WITHHELD'
                              AND posting_date BETWEEN ? AND ?""", BigDecimal.class, a.tenant(), m.atDay(1), m.atEndOfMonth())));
            due(
                    out,
                    "AIT/WHT",
                    "44",
                    "WHT on fees and others for " + m.atDay(1).format(MONTH),
                    IrdRules.whtPaymentDue(m),
                    wht,
                    today);
        }
        due(out, "VAT", null, "VAT return for " + p.label(), IrdRules.vatReturnDue(p), null, today);
        if (p.to().equals(IrdRules.quarter(p.from().getYear(), IrdRules.quarterOf(p.from()))
                .to())) {
            var q = IrdRules.quarter(p.from().getYear(), IrdRules.quarterOf(p.from()));
            due(out, "SSCL", null, "SSCL return for " + q.label(), IrdRules.ssclReturnDue(q), null, today);
        }
        out.sort((x, y) -> ((String) x.get("due")).compareTo((String) y.get("due")));
        return out;
    }

    private static final java.time.format.DateTimeFormatter MONTH =
            java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.ENGLISH);

    private static void due(
            List<Map<String, Object>> out,
            String tax,
            String code,
            String what,
            LocalDate due,
            BigDecimal amount,
            LocalDate today) {
        var m = new LinkedHashMap<String, Object>();
        m.put("tax", tax);
        m.put("payment_code", code);
        m.put("what", what);
        m.put("due", due.toString());
        m.put("amount", amount);
        m.put("status", due.isBefore(today) ? "PAST" : "UPCOMING");
        out.add(m);
    }

    private BigDecimal monthlyVat(Actor a, YearMonth m) {
        return money(dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(l.tax) FILTER (WHERE l.direction='OUTPUT' AND k.levy_code IS NULL),0)
                             - COALESCE(SUM(l.tax) FILTER (WHERE l.direction='INPUT' AND k.levy_code IS NULL),0)
                        FROM tax_lines l
                        LEFT JOIN tax_components k ON k.tenant_id=l.tenant_id AND k.id=l.component_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.kind='STANDARD' AND l.posting_date BETWEEN ? AND ?""", BigDecimal.class, a.tenant(), m.atDay(1), m.atEndOfMonth())))
                .max(BigDecimal.ZERO);
    }

    private Map<String, Object> thresholds(Actor a, IrdRules.Period p, Profile profile) {
        var q = IrdRules.quarter(p.from().getYear(), IrdRules.quarterOf(p.from()));
        String sql = """
                SELECT COALESCE(SUM(base),0) FROM tax_lines
                WHERE tenant_id=? AND in_company(tax_lines.company_id) AND direction='OUTPUT' AND kind IN ('STANDARD','ZERO_RATED') AND component_seq<=1
                  AND posting_date BETWEEN ? AND ?""";
        BigDecimal quarter = money(dec(s.db().queryForObject(sql, BigDecimal.class, a.tenant(), q.from(), q.to())));
        BigDecimal year = money(dec(s.db().queryForObject(
                        sql, BigDecimal.class, a.tenant(), p.to().minusYears(1).plusDays(1), p.to())));
        var out = new LinkedHashMap<String, Object>();
        out.put("vat_quarter_supplies", quarter);
        out.put("vat_quarter_threshold", IrdRules.VAT_QUARTER_THRESHOLD);
        out.put("vat_year_supplies", year);
        out.put("vat_year_threshold", IrdRules.VAT_YEAR_THRESHOLD);
        out.put(
                "vat_registration_required",
                quarter.compareTo(IrdRules.VAT_QUARTER_THRESHOLD) > 0
                        || year.compareTo(IrdRules.VAT_YEAR_THRESHOLD) > 0);
        out.put("vat_registered", profile.companyTin() != null);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static void number(List<Map<String, Object>> rows) {
        int i = 0;
        for (var r : rows) {
            var copy = new LinkedHashMap<String, Object>();
            copy.put("serial", ++i);
            copy.putAll(r);
            r.clear();
            r.putAll(copy);
        }
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String key, String issued) {
        BigDecimal total = BigDecimal.ZERO;
        for (var r : rows) if (issued == null || issued.equals(r.get("issued"))) total = total.add(dec(r.get(key)));
        return money(total);
    }

    static BigDecimal dec(Object v) {
        if (v == null) return BigDecimal.ZERO;
        return v instanceof BigDecimal b ? b : new BigDecimal(v.toString());
    }

    static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static String clip(String v, int max) {
        if (v == null) return "";
        String t = v.replaceAll("\\s+", " ").strip();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    /** A CSV cell: quoted when it holds a comma, quote or line break; a leading formula character is neutralised. */
    static String cell(Object v) {
        if (v == null) return "";
        String t = v.toString().replace("\r", " ").replace("\n", " ");
        if (!t.isEmpty() && "=+-@\t".indexOf(t.charAt(0)) >= 0) t = "'" + t;
        return t.contains(",") || t.contains("\"") ? "\"" + t.replace("\"", "\"\"") + "\"" : t;
    }
}
