package lk.dexlanka.erp.tax;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Plans and applies a {@link TaxRegime} version for a tenant (V41; V25's template application is the first version).
 *
 * <p>The plan compares the version with the tenant's codes: a missing code is created with its components and rate
 * history; a code the template created and nobody edited gets the version's missing components and rate versions,
 * except rates dated on or before tax already recorded on the component (the database refuses them too, so recorded
 * tax keeps the rate it used); any other code with the same name is kept untouched. The same plan is shown read-only as
 * the preview and executed by {@link #apply}. Not transactional itself: callers run it inside their command (after the
 * tenant lock) or their read-only snapshot.
 */
@Component
class RegimeEngine {
    private final Store s;
    private final Map<String, TaxRegime> regimes = new LinkedHashMap<>();

    RegimeEngine(Store s, List<TaxRegime> regimes) {
        this.s = s;
        for (var r : regimes) {
            RegimeRules.validate(r);
            require(this.regimes.put(r.code(), r) == null, "Two tax regimes use the code " + r.code());
        }
    }

    Map<String, TaxRegime> regimes() {
        return regimes;
    }

    TaxRegime regime(String code, String unknown) {
        var r = regimes.get(code);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, unknown);
        return r;
    }

    static TaxRegime.Version version(TaxRegime r, String id) {
        return r.versions().stream()
                .filter(v -> v.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown regime version"));
    }

    // ------------------------------------------------------------------ which regime and version the tenant follows

    /** The followed regime (null = none) and the applied version (the first one when applied before V41). */
    record Following(String regime, String version) {}

    Following following(String tenant) {
        var rows = s.list(
                "SELECT regime,regime_version FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id)",
                tenant);
        if (rows.isEmpty() || rows.getFirst().get("regime") == null) return new Following(null, null);
        String regime = str(rows.getFirst(), "regime");
        String version = (String) rows.getFirst().get("regime_version");
        var r = regimes.get(regime);
        if (version == null && r != null) version = r.versions().getFirst().id();
        return new Following(regime, version);
    }

    /**
     * {@code APPLIED}, {@code EARLIER} (older than the applied one), {@code AVAILABLE} (newer and in force today),
     * {@code UPCOMING} (effective later) or {@code OTHER_REGIME} (the tenant follows another regime).
     */
    static String status(TaxRegime r, TaxRegime.Version v, Following f, LocalDate today) {
        if (f.regime() != null && !f.regime().equals(r.code())) return "OTHER_REGIME";
        if (f.regime() != null) {
            var ids = RegimeRules.ids(r);
            int applied = ids.indexOf(f.version());
            int index = ids.indexOf(v.id());
            if (index == applied) return "APPLIED";
            if (index < applied) return "EARLIER";
        }
        return v.effectiveFrom().isAfter(today) ? "UPCOMING" : "AVAILABLE";
    }

    /** The newest version of the followed regime in force today and newer than the applied one, or null. */
    TaxRegime.Version pendingVersion(String tenant, LocalDate today) {
        var f = following(tenant);
        var r = f.regime() == null ? null : regimes.get(f.regime());
        if (r == null) return null;
        TaxRegime.Version pending = null;
        for (var v : r.versions()) if (status(r, v, f, today).equals("AVAILABLE")) pending = v;
        return pending;
    }

    // ------------------------------------------------------------------ the plan

    record RatePlan(LocalDate effectiveFrom, BigDecimal rate, String note, String action, BigDecimal tenantRate) {}

    record ComponentPlan(
            int seq,
            String name,
            boolean compound,
            String levyCode,
            String componentId,
            String action,
            List<RatePlan> rates) {}

    record CodePlan(
            TaxRegime.TemplateCode template, String codeId, String action, String reason, List<ComponentPlan> parts) {
        long added() {
            return parts.stream().filter(p -> p.action().equals("CREATE")).count() + rates("ADD");
        }

        long rates(String action) {
            return parts.stream()
                    .flatMap(p -> p.rates().stream())
                    .filter(r -> r.action().equals(action))
                    .count();
        }
    }

    record Plan(TaxRegime regime, TaxRegime.Version version, List<CodePlan> codes) {
        List<String> codes(String action) {
            return codes.stream()
                    .filter(c -> c.action().equals(action))
                    .map(c -> c.template().code())
                    .toList();
        }

        long rates(String action) {
            return codes.stream()
                    .filter(c -> !c.action().equals("KEPT"))
                    .mapToLong(c -> c.rates(action))
                    .sum();
        }
    }

    Plan plan(String tenant, TaxRegime r, TaxRegime.Version v) {
        var codes = new ArrayList<CodePlan>();
        for (var tc : v.codes()) {
            var existing = s.list("SELECT * FROM tax_codes WHERE tenant_id=? AND code=?", tenant, tc.code());
            if (existing.isEmpty()) {
                var parts = new ArrayList<ComponentPlan>();
                int seq = 1;
                for (var k : tc.components())
                    parts.add(new ComponentPlan(
                            seq++,
                            k.name(),
                            k.compound(),
                            k.levyCode(),
                            null,
                            "CREATE",
                            k.rates().stream()
                                    .map(x -> new RatePlan(x.effectiveFrom(), x.rate(), x.note(), "ADD", null))
                                    .toList()));
                codes.add(new CodePlan(tc, null, "CREATE", null, parts));
                continue;
            }
            var code = existing.getFirst();
            String reason = null;
            if (!r.code().equals(code.get("template_regime")) || !tc.code().equals(code.get("template_code")))
                reason = "CREATED_HERE";
            else if (code.get("edited_at") != null) reason = "EDITED";
            else if (!tc.kind().equals(code.get("kind")) || !tc.category().equals(code.get("category")))
                reason = "DIFFERENT_KIND";
            boolean ours = reason == null;
            var parts = new ArrayList<ComponentPlan>();
            int seq = 1;
            for (var k : tc.components()) {
                var components = s.list(
                        "SELECT * FROM tax_components WHERE tenant_id=? AND tax_code_id=? AND seq=?",
                        tenant,
                        code.get("id"),
                        seq);
                String componentId = components.isEmpty() ? null : str(components.getFirst(), "id");
                LocalDate taxed = componentId == null ? null : lastTaxed(tenant, componentId);
                var rates = new ArrayList<RatePlan>();
                for (var x : k.rates()) {
                    BigDecimal present = componentId == null ? null : rateOn(tenant, componentId, x.effectiveFrom());
                    String action;
                    if (present != null) action = present.compareTo(x.rate()) == 0 ? "PRESENT" : "DIFFERS";
                    else if (!ours) action = "NOT_APPLIED";
                    else if (taxed != null && !x.effectiveFrom().isAfter(taxed)) action = "SKIPPED_TAXED";
                    else action = "ADD";
                    rates.add(new RatePlan(x.effectiveFrom(), x.rate(), x.note(), action, present));
                }
                parts.add(new ComponentPlan(
                        seq++,
                        k.name(),
                        k.compound(),
                        k.levyCode(),
                        componentId,
                        componentId == null ? (ours ? "CREATE" : "NOT_APPLIED") : "EXISTING",
                        rates));
            }
            var plan = new CodePlan(tc, str(code, "id"), ours ? "UNCHANGED" : "KEPT", reason, parts);
            if (ours && plan.added() > 0) plan = new CodePlan(tc, plan.codeId(), "ADD_RATES", null, parts);
            codes.add(plan);
        }
        return new Plan(r, v, codes);
    }

    // ------------------------------------------------------------------ preview

    /** The read-only preview: every code's action, every rate's action, the settings that change and a summary. */
    Map<String, Object> preview(Actor a, TaxRegime r, TaxRegime.Version v) {
        var f = following(a.tenant());
        var plan = plan(a.tenant(), r, v);
        String status = status(r, v, f, TaxService.today());
        var out = new LinkedHashMap<String, Object>();
        out.put("regime", Map.of("code", r.code(), "name", r.name(), "country", r.country()));
        out.put("version", versionRow(v));
        out.put("status", status);
        out.put("following", followingRow(f));
        out.put("disclaimer", TaxRegime.DISCLAIMER);
        String blocked = blocked(r, f, v);
        if (blocked == null
                && r.code().equals(f.regime())
                && v.id().equals(f.version())
                && plan.codes("CREATE").isEmpty()
                && plan.rates("ADD") == 0) {
            blocked = "This version is already applied and has nothing left to add";
        }
        out.put("can_apply", blocked == null);
        out.put("blocked_reason", blocked);
        var codes = new ArrayList<Map<String, Object>>();
        for (var c : plan.codes()) {
            var row = new LinkedHashMap<String, Object>();
            var tc = c.template();
            row.put("code", tc.code());
            row.put("name", tc.name());
            row.put("category", tc.category());
            row.put("kind", tc.kind());
            row.put("applies_to", tc.appliesTo());
            row.put("withholding_base", tc.withholdingBase());
            row.put("action", c.action());
            row.put("reason", c.reason());
            row.put("tax_code_id", c.codeId());
            var parts = new ArrayList<Map<String, Object>>();
            for (var p : c.parts()) {
                var part = new LinkedHashMap<String, Object>();
                part.put("seq", p.seq());
                part.put("name", p.name());
                part.put("compound", p.compound());
                part.put("levy_code", p.levyCode());
                part.put("action", p.action());
                var rates = new ArrayList<Map<String, Object>>();
                for (var x : p.rates()) {
                    var rate = new LinkedHashMap<String, Object>();
                    rate.put("effective_from", x.effectiveFrom().toString());
                    rate.put("rate", x.rate());
                    rate.put("note", x.note());
                    rate.put("action", x.action());
                    rate.put("tenant_rate", x.tenantRate());
                    rates.add(rate);
                }
                part.put("rates", rates);
                parts.add(part);
            }
            row.put("components", parts);
            codes.add(row);
        }
        out.put("codes", codes);
        out.put("settings", settingChanges(a.tenant(), r, v, plan, f));
        var summary = new LinkedHashMap<String, Object>();
        summary.put("created", plan.codes("CREATE"));
        summary.put("updated", plan.codes("ADD_RATES"));
        summary.put("unchanged", plan.codes("UNCHANGED"));
        summary.put("kept", plan.codes("KEPT"));
        summary.put("added_rates", plan.rates("ADD"));
        summary.put("skipped_rates", plan.rates("SKIPPED_TAXED"));
        summary.put(
                "changes", plan.codes("CREATE").size() + plan.codes("ADD_RATES").size());
        out.put("summary", summary);
        return out;
    }

    /** Why a version cannot be applied to this tenant, or null. */
    static String blocked(TaxRegime r, Following f, TaxRegime.Version v) {
        if (f.regime() != null && !f.regime().equals(r.code()))
            return "This workspace follows the " + f.regime() + " tax regime; versions of " + r.name()
                    + " cannot be applied to it";
        if (f.regime() != null) {
            var ids = RegimeRules.ids(r);
            if (ids.indexOf(v.id()) < ids.indexOf(f.version()))
                return "Version " + f.version() + " is already applied; an earlier version cannot be applied after it";
        }
        return null;
    }

    private List<Map<String, Object>> settingChanges(
            String tenant, TaxRegime r, TaxRegime.Version v, Plan plan, Following f) {
        var out = new ArrayList<Map<String, Object>>();
        var rows =
                s.list("SELECT * FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id)", tenant);
        var st = rows.isEmpty() ? Map.<String, Object>of() : rows.getFirst();
        if (!r.code().equals(f.regime())) out.add(change("Regime", f.regime(), r.code() + " · " + r.name()));
        if (!v.id().equals(f.version())) out.add(change("Applied version", f.version(), v.id()));
        if (f.regime() == null) {
            out.add(change("Rounding", str(st, "rounding"), r.rounding()));
            out.add(change(
                    "Document prices",
                    st.isEmpty()
                            ? null
                            : Boolean.TRUE.equals(st.get("prices_include_tax")) ? "include tax" : "exclude tax",
                    r.pricesIncludeTax() ? "include tax" : "exclude tax"));
        }
        for (var c : plan.codes()) {
            var tc = c.template();
            if (tc.salesDefault() && st.get("default_sales_code_id") == null)
                out.add(change("Default sales tax code", null, tc.code()));
            if (tc.purchaseDefault() && st.get("default_purchase_code_id") == null)
                out.add(change("Default purchase tax code", null, tc.code()));
            if (tc.exemptionCode() && st.get("exempt_code_id") == null)
                out.add(change("Exemption code", null, tc.code()));
        }
        return out;
    }

    private static Map<String, Object> change(String setting, String from, String to) {
        var row = new LinkedHashMap<String, Object>();
        row.put("setting", setting);
        row.put("from", from);
        row.put("to", to);
        return row;
    }

    static Map<String, Object> versionRow(TaxRegime.Version v) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", v.id());
        row.put("effective_from", v.effectiveFrom().toString());
        row.put("title", v.title());
        row.put("changes", v.changes());
        row.put("sources", v.sources());
        return row;
    }

    static Map<String, Object> followingRow(Following f) {
        var row = new LinkedHashMap<String, Object>();
        row.put("regime", f.regime());
        row.put("version", f.version());
        return row;
    }

    // ------------------------------------------------------------------ apply

    record Applied(Plan plan, String applicationId) {}

    /**
     * Executes the plan inside the caller's command (tenant locked, permission and idempotency checked): creates codes,
     * adds components and rate versions, updates the settings (regime, applied version, rounding and price convention
     * when no regime was followed yet, defaults where none were chosen) and records the application. {@code setVersion}
     * false keeps a newer applied version (the V25 template endpoint re-applying the first version).
     */
    Applied apply(Actor a, TaxRegime r, TaxRegime.Version v, boolean setVersion) {
        var f = following(a.tenant());
        require(
                f.regime() == null || r.code().equals(f.regime()),
                "This workspace follows the " + f.regime() + " tax regime");
        var plan = plan(a.tenant(), r, v);
        Map<String, String> ids = new LinkedHashMap<>();
        for (var c : plan.codes()) {
            var tc = c.template();
            String codeId = c.codeId();
            if (c.action().equals("CREATE")) {
                codeId = Store.id();
                String account = tc.category().equals("WHT") ? "WHT_PAYABLE" : null;
                if (account != null) WithholdingService.validateAccount(s, a, account);
                s.db().update(
                                """
                                INSERT INTO tax_codes(id,tenant_id,code,name,applies_to,kind,output_account_code,input_account_code,
                                                      template_regime,template_code,category,withholding_base,created_by)
                                VALUES(?,?,?,?,?,?,COALESCE(?,'OUTPUT_TAX'),COALESCE(?,'INPUT_TAX'),?,?,?,?,?)""",
                                codeId,
                                a.tenant(),
                                tc.code(),
                                tc.name(),
                                tc.appliesTo(),
                                tc.kind(),
                                account,
                                account,
                                r.code(),
                                tc.code(),
                                tc.category(),
                                tc.withholdingBase(),
                                a.id());
            }
            ids.put(tc.code(), codeId);
            if (c.action().equals("KEPT")) continue;
            for (var p : c.parts()) {
                String component = p.componentId();
                if (p.action().equals("CREATE")) {
                    component = Store.id();
                    s.db().update(
                                    "INSERT INTO tax_components(id,tenant_id,tax_code_id,seq,name,compound,levy_code) VALUES(?,?,?,?,?,?,?)",
                                    component,
                                    a.tenant(),
                                    codeId,
                                    p.seq(),
                                    p.name(),
                                    p.compound(),
                                    p.levyCode());
                }
                for (var x : p.rates())
                    if (x.action().equals("ADD"))
                        s.db().update(
                                        "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate,note,created_by) VALUES(?,?,?,?,?,?,?)",
                                        Store.id(),
                                        a.tenant(),
                                        component,
                                        x.effectiveFrom(),
                                        x.rate(),
                                        x.note(),
                                        a.id());
            }
        }
        var settings = s.list(
                "SELECT * FROM tax_settings WHERE tenant_id=? AND in_company(tax_settings.company_id) FOR UPDATE",
                a.tenant());
        boolean fresh = settings.isEmpty() || settings.getFirst().get("regime") == null;
        var st = settings.isEmpty() ? Map.<String, Object>of() : settings.getFirst();
        String sales = (String) st.get("default_sales_code_id");
        String purchase = (String) st.get("default_purchase_code_id");
        String exempt = (String) st.get("exempt_code_id");
        for (var tc : v.codes()) {
            String id = ids.get(tc.code());
            if (sales == null && tc.salesDefault() && usable(a, id, "SALES")) sales = id;
            if (purchase == null && tc.purchaseDefault() && usable(a, id, "PURCHASES")) purchase = id;
            if (exempt == null && tc.exemptionCode() && activeExempt(a, id)) exempt = id;
        }
        boolean inclusive = fresh ? r.pricesIncludeTax() : Boolean.TRUE.equals(st.get("prices_include_tax"));
        String rounding = fresh ? r.rounding() : str(st, "rounding");
        boolean sameRegime = r.code().equals(f.regime());
        String version = setVersion || !sameRegime ? v.id() : (String) st.get("regime_version");
        s.db().update("""
                        INSERT INTO tax_settings(tenant_id,prices_include_tax,rounding,regime,regime_version,default_sales_code_id,
                                                 default_purchase_code_id,exempt_code_id,updated_by,updated_at)
                        VALUES(?,?,?,?,?,?,?,?,?,now())
                        ON CONFLICT (tenant_id,company_id) DO UPDATE SET prices_include_tax=EXCLUDED.prices_include_tax,
                            rounding=EXCLUDED.rounding,regime=EXCLUDED.regime,regime_version=EXCLUDED.regime_version,
                            default_sales_code_id=EXCLUDED.default_sales_code_id,
                            default_purchase_code_id=EXCLUDED.default_purchase_code_id,
                            exempt_code_id=EXCLUDED.exempt_code_id,
                            updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), inclusive, rounding, r.code(), version, sales, purchase, exempt, a.id());
        String applicationId = Store.id();
        s.db().update(
                        """
                        INSERT INTO tax_regime_applications(id,tenant_id,regime,version,effective_from,title,created_codes,
                                                            added_rates,kept_codes,skipped_rates,summary,applied_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                        applicationId,
                        a.tenant(),
                        r.code(),
                        v.id(),
                        v.effectiveFrom(),
                        v.title(),
                        plan.codes("CREATE").size(),
                        plan.rates("ADD"),
                        plan.codes("KEPT").size(),
                        plan.rates("SKIPPED_TAXED"),
                        summary(plan),
                        a.id());
        return new Applied(plan, applicationId);
    }

    static String summary(Plan plan) {
        return "created " + list(plan.codes("CREATE")) + " · updated " + list(plan.codes("ADD_RATES")) + " · kept "
                + list(plan.codes("KEPT")) + " · " + plan.rates("ADD") + " rate versions added"
                + (plan.rates("SKIPPED_TAXED") > 0
                        ? " · " + plan.rates("SKIPPED_TAXED") + " skipped (tax already recorded after their date)"
                        : "");
    }

    static String list(List<String> codes) {
        return codes.isEmpty() ? "none" : String.join(", ", codes);
    }

    // ------------------------------------------------------------------ helpers

    private LocalDate lastTaxed(String tenant, String componentId) {
        Object d = s.list(
                        "SELECT max(document_date) AS d FROM tax_lines WHERE tenant_id=? AND in_company(tax_lines.company_id) AND component_id=?",
                        tenant,
                        componentId)
                .getFirst()
                .get("d");
        return d == null ? null : TaxService.toDate(d);
    }

    private BigDecimal rateOn(String tenant, String componentId, LocalDate from) {
        var rows = s.list(
                "SELECT rate FROM tax_rate_versions WHERE tenant_id=? AND component_id=? AND effective_from=?",
                tenant,
                componentId,
                from);
        return rows.isEmpty() ? null : (BigDecimal) rows.getFirst().get("rate");
    }

    private boolean usable(Actor a, String id, String side) {
        if (id == null) return false;
        var rows = s.list(
                "SELECT * FROM tax_codes WHERE tenant_id=? AND id=? AND active AND category='VAT'", a.tenant(), id);
        if (rows.isEmpty()) return false;
        String to = str(rows.getFirst(), "applies_to");
        return to.equals("BOTH") || to.equals(side);
    }

    private boolean activeExempt(Actor a, String id) {
        return id != null
                && !s.list(
                                "SELECT 1 FROM tax_codes WHERE tenant_id=? AND id=? AND kind='EXEMPT' AND active",
                                a.tenant(),
                                id)
                        .isEmpty();
    }
}
