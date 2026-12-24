package lk.dexlanka.erp.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class StatutoryRegimeTest extends TaxFixture {
    @Autowired
    StatutoryService statutory;

    @Autowired
    StatutoryQuery schedules;

    @Autowired
    Store store;

    @Test
    void previewsAnApplicableVersionAndKeepsRecordedHistory() throws Exception {
        var finance = createUser(t, "FINANCE");
        admin.applyTemplate(adminUser, "LK", id());
        record(
                "CUSTOMER_INVOICE",
                "INV-FICTIONAL-41",
                "OUTPUT",
                "2024-12-31",
                customer,
                line(1, bottle, "1", "1000", null));
        var recorded = row("SELECT * FROM tax_lines WHERE tenant_id=?", t);
        var rates = rows("SELECT * FROM tax_rate_versions WHERE tenant_id=? ORDER BY id", t);

        var preview = json(query(finance, "/api/tax/regimes/LK/versions/2025.1/preview"));
        assertThat(preview).containsEntry("can_apply", true);
        assertThat(map(preview, "summary")).containsEntry("created", List.of("VAT-SSCL", "WHT-SVC"));
        assertThat(count("SELECT COUNT(*) FROM tax_codes WHERE tenant_id=?", t)).isEqualTo(3);

        String key = id();
        var applied = json(command(finance, "/api/tax/regimes/LK/versions/2025.1/apply", null, key)
                .andExpect(status().isOk()));
        assertThat(applied).containsEntry("version", "2025.1");
        assertThat(json(command(finance, "/api/tax/regimes/LK/versions/2025.1/apply", null, key)
                        .andExpect(status().isOk())))
                .isEqualTo(applied);
        assertThat(row("SELECT * FROM tax_lines WHERE tenant_id=?", t)).isEqualTo(recorded);
        assertThat(rows("SELECT * FROM tax_rate_versions WHERE tenant_id=? ORDER BY id", t))
                .containsAll(rates);
        assertThat(map(json(query(finance, "/api/tax/regimes")), "following")).containsEntry("version", "2025.1");
        assertThat(json(query(finance, "/api/tax/regimes/LK/versions/2025.1/preview")))
                .containsEntry("can_apply", false);
        command(finance, "/api/tax/regimes/LK/versions/2024.1/apply", null).andExpect(status().isConflict());
        query(planner, "/api/tax/regimes").andExpect(status().isForbidden());
        assertThat(json(query(finance, "/api/state"))).containsKey("tax_compliance");
        assertThat(json(query(planner, "/api/state"))).doesNotContainKey("tax_compliance");
    }

    @Test
    void reportsTheLevySeparatelyFromCompoundVat() throws Exception {
        var finance = createUser(t, "FINANCE");
        statutory.applyVersion(finance, "LK", "2025.1", id());
        String code = str(row("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT-SSCL'", t), "id");
        update("UPDATE partners SET tax_id='TIN-FICTIONAL-41' WHERE tenant_id=? AND id=?", t, customer);
        record(
                "CUSTOMER_INVOICE",
                "INV-FICTIONAL-LEVY",
                "OUTPUT",
                "2025-04-05",
                customer,
                line(1, bottle, "1", "1000", code));
        var output = schedules.schedule(finance, "vat-output", "2025-04-01", "2025-04-30");
        assertThat(dec(map(output, "totals").get("vat"))).isEqualByComparingTo("183.83");
        assertThat(dec(map(output, "totals").get("levy"))).isEqualByComparingTo("21.25");
        assertThat(output.get("rows").toString()).contains("TIN-FICTIONAL-41", "INV-FICTIONAL-LEVY");

        var levies = schedules.schedule(finance, "levies", "2025-04-01", "2025-04-30");
        assertThat(dec(map(levies, "totals").get("levy"))).isEqualByComparingTo("21.25");
        assertThat(levies.get("rows").toString()).contains("SSCL");
        var vat = query.taxReturn(finance, "2025-04-01", "2025-04-30");
        assertThat(dec(map(vat, "totals").get("net_payable"))).isEqualByComparingTo("183.83");
        assertThat(dec(map(vat, "totals").get("output_levy"))).isEqualByComparingTo("21.25");
    }

    @Test
    void secondAdapterAppendsAnEffectiveRateWithoutRewritingItsEarlierRate() {
        var regime = new FictionalRegime();
        var engine = new RegimeEngine(store, List.of(regime));
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            store.once(
                    adminUser,
                    id(),
                    "fictional-regime",
                    Map.of(),
                    () -> Map.of(
                            "id",
                            engine.apply(adminUser, regime, regime.versions().getFirst(), true)
                                    .applicationId()));
        });
        record(
                "CUSTOMER_INVOICE",
                "INV-FICTIONAL-XX",
                "OUTPUT",
                "2025-01-31",
                customer,
                line(1, bottle, "1", "100", null));
        var first = row("SELECT * FROM tax_lines WHERE tenant_id=?", t);
        var next = regime.versions().getLast();
        assertThat(map(TenantContext.call(adminUser.tenant(), () -> engine.preview(adminUser, regime, next)), "summary")
                        .get("updated"))
                .isEqualTo(List.of("XX-STD"));
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            store.once(
                    adminUser,
                    id(),
                    "fictional-regime",
                    Map.of(),
                    () -> Map.of(
                            "id", engine.apply(adminUser, regime, next, true).applicationId()));
        });
        assertThat(row("SELECT * FROM tax_lines WHERE tenant_id=?", t)).isEqualTo(first);
        assertThat(calculate("OUTPUT", "2025-01-31", customer, line(1, bottle, "1", "100", null))
                        .lines()
                        .getFirst()
                        .components()
                        .getFirst()
                        .rate())
                .isEqualByComparingTo("10");
        assertThat(calculate("OUTPUT", "2025-02-01", customer, line(1, bottle, "1", "100", null))
                        .lines()
                        .getFirst()
                        .components()
                        .getFirst()
                        .rate())
                .isEqualByComparingTo("12");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> value, String key) {
        return (Map<String, Object>) value.get(key);
    }

    private static final class FictionalRegime implements TaxRegime {
        @Override
        public String code() {
            return "XX";
        }

        @Override
        public String country() {
            return "Fictional country";
        }

        @Override
        public String name() {
            return "XX test regime";
        }

        @Override
        public String rounding() {
            return "PER_LINE";
        }

        @Override
        public boolean pricesIncludeTax() {
            return false;
        }

        @Override
        public List<String> notes() {
            return List.of("Fictional test data");
        }

        @Override
        public List<Version> versions() {
            var first = TemplateRate.of("2025-01-01", "10", "Fictional baseline");
            var second = TemplateRate.of("2025-02-01", "12", "Fictional update");
            return List.of(
                    new Version(
                            "1", LocalDate.parse("2025-01-01"), "Baseline", List.of(), List.of(), List.of(code(first))),
                    new Version(
                            "2",
                            LocalDate.parse("2025-02-01"),
                            "Update",
                            List.of(),
                            List.of(),
                            List.of(code(first, second))));
        }

        private static TemplateCode code(TemplateRate... rates) {
            return new TemplateCode(
                    "XX-STD",
                    "Fictional tax",
                    "BOTH",
                    "STANDARD",
                    List.of(new TemplateComponent("Fictional VAT", false, List.of(rates))),
                    true,
                    true,
                    false);
        }
    }
}
