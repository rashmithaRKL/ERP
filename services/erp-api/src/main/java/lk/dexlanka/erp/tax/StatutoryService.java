package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Statutory tax commands (V41; FINANCE and ADMIN): apply a regime version, create a withholding code, set a supplier's
 * WHT profile, mark a component as a levy, and record schedule and certificate exports. Every command follows the
 * write-command pattern (permission, tenant lock and idempotency, 409 rules, audit) in one transaction.
 */
@Service
public class StatutoryService {
    private final Store s;
    private final RegimeEngine engine;

    StatutoryService(Store s, RegimeEngine engine) {
        this.s = s;
        this.engine = engine;
    }

    /**
     * Applies version {@code versionId} of {@code regimeCode}: creates its missing codes and appends its rate versions
     * from their effective dates (history and recorded tax untouched; rates dated on or before recorded tax are
     * skipped), records the application and makes it the applied version. 409 when the workspace follows another
     * regime, a later version is already applied, or this version is applied with nothing left to add.
     */
    @Transactional
    public Map<String, Object> applyVersion(Actor a, String regimeCode, String versionId, String key) {
        a.allow(TaxAdminService.MANAGERS);
        var regime = engine.regime(regimeCode, "Unknown tax regime");
        var version = RegimeEngine.version(regime, versionId);
        return s.once(
                a,
                key,
                "tax-regime-apply:" + regime.code() + ":" + version.id(),
                Map.of("regime", regime.code(), "version", version.id()),
                () -> {
                    var f = engine.following(a.tenant());
                    String blocked = RegimeEngine.blocked(regime, f, version);
                    require(blocked == null, blocked);
                    var plan = engine.plan(a.tenant(), regime, version);
                    require(
                            !(regime.code().equals(f.regime()) && version.id().equals(f.version()))
                                    || !plan.codes("CREATE").isEmpty()
                                    || plan.rates("ADD") > 0,
                            "Version " + version.id() + " of " + regime.name()
                                    + " is already applied and has nothing left to add");
                    var applied = engine.apply(a, regime, version, true);
                    s.audit(
                            a,
                            "TAX_REGIME_VERSION_APPLIED",
                            regime.code() + " " + version.id(),
                            version.title() + " (effective " + version.effectiveFrom() + ") · "
                                    + RegimeEngine.summary(applied.plan()));
                    var out = new LinkedHashMap<String, Object>();
                    out.put("application_id", applied.applicationId());
                    out.put("regime", regime.code());
                    out.put("version", version.id());
                    out.put("created", applied.plan().codes("CREATE"));
                    out.put("updated", applied.plan().codes("ADD_RATES"));
                    out.put("kept", applied.plan().codes("KEPT"));
                    out.put("added_rates", applied.plan().rates("ADD"));
                    out.put("skipped_rates", applied.plan().rates("SKIPPED_TAXED"));
                    return out;
                });
    }

    /** A withholding code (category WHT, purchases, one component "WHT" with its first rate). */
    @Transactional
    public Map<String, Object> createWithholdingCode(Actor a, StatutoryCommands.WithholdingCode c, String key) {
        a.allow(TaxAdminService.MANAGERS);
        LocalDate from = TaxAdminService.date(c.effectiveFrom());
        return s.once(a, key, "tax-wht-code-create:" + c.code(), c, () -> {
            require(
                    s.list("SELECT 1 FROM tax_codes WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "Tax code " + c.code() + " already exists");
            String account = c.accountCode() == null || c.accountCode().isBlank() ? "WHT_PAYABLE" : c.accountCode();
            WithholdingService.validateAccount(s, a, account);
            String id = Store.id();
            s.db().update("""
                            INSERT INTO tax_codes(id,tenant_id,code,name,applies_to,kind,output_account_code,input_account_code,
                                                  category,withholding_base,created_by)
                            VALUES(?,?,?,?,'PURCHASES','STANDARD',?,?,'WHT',?,?)""", id, a.tenant(), c.code(), c.name().strip(), account, account, c.base(), a.id());
            String component = Store.id();
            s.db().update(
                            "INSERT INTO tax_components(id,tenant_id,tax_code_id,seq,name,compound) VALUES(?,?,?,1,'WHT',false)",
                            component,
                            a.tenant(),
                            id);
            s.db().update(
                            "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate,note,created_by) VALUES(?,?,?,?,?,?,?)",
                            Store.id(),
                            a.tenant(),
                            component,
                            from,
                            c.rate(),
                            null,
                            a.id());
            s.audit(
                    a,
                    "TAX_CODE_CREATED",
                    c.code(),
                    c.name().strip() + " · withholding " + WithholdingService.pct(c.rate()) + " of "
                            + (c.base().equals("NET") ? "invoice amounts without tax" : "invoice amounts with tax")
                            + " from " + from + " · account " + account);
            return Map.of("id", id, "code", c.code());
        });
    }

    /**
     * A supplier's WHT profile. Subject suppliers need an active withholding code; an exemption certificate (reference
     * and valid-to, valid-from optional) suspends withholding on payment dates inside it.
     */
    @Transactional
    public Map<String, Object> updatePartnerWithholding(
            Actor a, String partnerId, StatutoryCommands.PartnerWithholding c, String key) {
        a.allow(TaxAdminService.MANAGERS);
        String reference = blank(c.exemptionReference());
        String code = blank(c.taxCodeId());
        LocalDate from = blank(c.exemptionFrom()) == null ? null : TaxAdminService.date(c.exemptionFrom());
        LocalDate to = blank(c.exemptionTo()) == null ? null : TaxAdminService.date(c.exemptionTo());
        require(
                (reference == null) == (to == null),
                "An exemption needs both a certificate reference and a valid-to date");
        require(from == null || reference != null, "A valid-from date belongs to an exemption certificate");
        require(from == null || !from.isAfter(to), "The exemption ends before it starts");
        require(!c.subject() || code != null, "Choose the withholding code for a supplier subject to WHT");
        return s.once(a, key, "partner-wht:" + partnerId, c, () -> {
            var p = s.one("SELECT * FROM partners WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), partnerId);
            require(p.get("type").equals("SUPPLIER"), p.get("name") + " is a customer; WHT applies to suppliers");
            String codeLabel = "none";
            if (code != null) {
                var tc = s.one("SELECT * FROM tax_codes WHERE tenant_id=? AND id=?", a.tenant(), code);
                require("WHT".equals(tc.get("category")), "Tax code " + tc.get("code") + " is not a withholding code");
                require(
                        !c.subject() || Boolean.TRUE.equals(tc.get("active")),
                        "Withholding code " + tc.get("code") + " is inactive");
                codeLabel = str(tc, "code");
            }
            var rows = s.list(
                    "SELECT * FROM partner_withholding WHERE tenant_id=? AND partner_id=? FOR UPDATE",
                    a.tenant(),
                    partnerId);
            var old = rows.isEmpty() ? Map.<String, Object>of() : rows.getFirst();
            var changed = new ArrayList<String>();
            if (c.subject() != Boolean.TRUE.equals(old.get("subject")))
                changed.add(c.subject() ? "subject to WHT" : "not subject to WHT");
            if (!Objects.equals(code, old.get("tax_code_id"))) changed.add("code " + codeLabel);
            if (!Objects.equals(reference, old.get("exemption_reference"))
                    || !Objects.equals(from, date(old.get("exemption_from")))
                    || !Objects.equals(to, date(old.get("exemption_to"))))
                changed.add(
                        reference == null
                                ? "exemption removed"
                                : "exemption " + reference + (from == null ? "" : " from " + from) + " until " + to);
            s.db().update("""
                            INSERT INTO partner_withholding(tenant_id,partner_id,subject,tax_code_id,exemption_reference,
                                                            exemption_from,exemption_to,updated_by,updated_at)
                            VALUES(?,?,?,?,?,?,?,?,now())
                            ON CONFLICT (tenant_id,partner_id) DO UPDATE SET subject=EXCLUDED.subject,
                                tax_code_id=EXCLUDED.tax_code_id,exemption_reference=EXCLUDED.exemption_reference,
                                exemption_from=EXCLUDED.exemption_from,exemption_to=EXCLUDED.exemption_to,
                                updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), partnerId, c.subject(), code, reference, from, to, a.id());
            s.audit(
                    a,
                    "PARTNER_WHT_UPDATED",
                    str(p, "name"),
                    "WHT profile" + (changed.isEmpty() ? " unchanged" : " · " + String.join(", ", changed)));
            return Map.of("id", partnerId);
        });
    }

    /**
     * Marks a component of a sales VAT code as a statutory levy reported under {@code levyCode} (blank clears it).
     * Refused once the component has recorded tax (the database refuses it too).
     */
    @Transactional
    public Map<String, Object> setComponentLevy(Actor a, String componentId, StatutoryCommands.Levy c, String key) {
        a.allow(TaxAdminService.MANAGERS);
        String levy = blank(c.levyCode());
        return s.once(a, key, "tax-component-levy:" + componentId, c, () -> {
            var k = s.one("""
                    SELECT k.*,c.code,c.category,c.applies_to FROM tax_components k
                    JOIN tax_codes c ON c.tenant_id=k.tenant_id AND c.id=k.tax_code_id
                    WHERE k.tenant_id=? AND k.id=? FOR UPDATE OF k""", a.tenant(), componentId);
            require(
                    levy == null || ("VAT".equals(k.get("category")) && "SALES".equals(k.get("applies_to"))),
                    "Levies belong to sales tax codes; " + k.get("code") + " is not one");
            require(
                    !Objects.equals(levy, k.get("levy_code")),
                    levy == null
                            ? "Component " + k.get("name") + " is not a levy"
                            : "Component " + k.get("name") + " is already levy " + levy);
            require(
                    s.list(
                                    "SELECT 1 FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND component_id=? LIMIT 1",
                                    a.tenant(),
                                    componentId)
                            .isEmpty(),
                    "Component " + k.get("name") + " of " + k.get("code")
                            + " has recorded tax; its levy code cannot change. Add a new code instead");
            s.db().update(
                            "UPDATE tax_components SET levy_code=? WHERE tenant_id=? AND id=?",
                            levy,
                            a.tenant(),
                            componentId);
            s.db().update(
                            "UPDATE tax_codes SET edited_at=now(),updated_at=now() WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            k.get("tax_code_id"));
            s.audit(
                    a,
                    "TAX_LEVY_UPDATED",
                    str(k, "code"),
                    "Component " + k.get("name")
                            + (levy == null ? " is no longer a levy" : " reported as levy " + levy));
            return Map.of("id", componentId, "levy_code", levy == null ? "" : levy);
        });
    }

    /** Records a download of a statutory schedule (also audited); the compliance state reads the log. */
    @Transactional
    public void recordScheduleExport(Actor a, String schedule, LocalDate from, LocalDate to, long rows) {
        a.allow(TaxAdminService.MANAGERS);
        insertExport(a, schedule, from, to, null, rows);
        s.audit(
                a,
                "TAX_SCHEDULE_EXPORTED",
                schedule,
                StatutoryQuery.title(schedule) + " " + from + " to " + to + " · " + rows
                        + (rows == 1 ? " row" : " rows") + " · prepared for review, not an official filing format");
    }

    /** Records a download of an IRD VAT schedule upload file (V71; also audited). */
    @Transactional
    public void recordIrdExport(Actor a, IrdFiling.Csv csv) {
        a.allow(TaxAdminService.MANAGERS);
        insertExport(
                a,
                "IRD_VAT_SCHEDULE" + csv.schedule(),
                csv.period().from(),
                csv.period().to(),
                csv.fileName(),
                csv.rows());
        s.audit(
                a,
                "IRD_SCHEDULE_EXPORTED",
                csv.fileName(),
                "VAT Schedule " + csv.schedule() + " for " + csv.period().label() + " · " + csv.rows()
                        + (csv.rows() == 1 ? " row" : " rows") + " · prepared for review before upload");
    }

    /** Records a download of a WHT certificate (also audited). */
    @Transactional
    public void recordCertificateExport(Actor a, Map<String, Object> certificate) {
        a.allow(TaxAdminService.MANAGERS);
        LocalDate date = TaxService.toDate(certificate.get("payment_date"));
        insertExport(a, "WHT_CERTIFICATE", date, date, str(certificate, "number"), 1);
        s.audit(
                a,
                "WHT_CERTIFICATE_EXPORTED",
                str(certificate, "number"),
                "Certificate for payment " + certificate.get("payment_number") + " to "
                        + certificate.get("supplier_name") + " · "
                        + WithholdingService.rupees(
                                new BigDecimal(certificate.get("tax").toString())));
    }

    private void insertExport(Actor a, String schedule, LocalDate from, LocalDate to, String reference, long rows) {
        s.db().update(
                        "INSERT INTO tax_schedule_exports(id,tenant_id,schedule,period_from,period_to,reference,row_count,exported_by) VALUES(?,?,?,?,?,?,?,?)",
                        Store.id(),
                        a.tenant(),
                        schedule,
                        from,
                        to,
                        reference,
                        (int) Math.min(rows, Integer.MAX_VALUE),
                        a.id());
    }

    private static LocalDate date(Object value) {
        return value == null ? null : TaxService.toDate(value);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static List<String> schedules() {
        return List.of("VAT_OUTPUT", "VAT_INPUT", "WHT", "LEVY");
    }
}
