package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.bakery.BakeryDemoSeed;
import lk.dexlanka.erp.branches.BranchDemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.pos.CakeRBakersDemoSeed;
import lk.dexlanka.erp.waste.WasteDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * V134: on the Choice Of Collection sample (shop, bake plan, waste book, second branch and wholesale customers), the
 * owner's questions in Sinhala, Singlish and English are answered with no model, in the question's language, with the
 * same figures as the pages they come from; a role without the page gets the note in its language, the cashier sees
 * only their own receipts, and the Ask box offers tap-to-ask examples per language (bakery ones only with recipes).
 */
@TestPropertySource(properties = "app.assistant.openrouter-api-key=")
class AssistantOwnerAnswersTest extends IntegrationTestBase {
    private static final List<AssistantLanguage> LANGUAGES =
            List.of(AssistantLanguage.SINHALA, AssistantLanguage.SINGLISH, AssistantLanguage.ENGLISH);
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    BakeryDemoSeed bakery;

    @Autowired
    WasteDemoSeed waste;

    @Autowired
    BranchDemoSeed branchSeed;

    @Autowired
    WorkspaceLookup workspaces;

    @Autowired
    AskRateLimit limit;

    @Test
    void answersTheOwnersQuestionsInThreeLanguagesWithTheShopsOwnFigures() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        // Each question a minute apart for the limiter: the limit itself is unchanged.
        var clock = new AtomicLong(System.currentTimeMillis());
        limit.clock(() -> clock.addAndGet(61_000));
        try {
            cakeRBakers.seed();
            bakery.seed();
            waste.seed();
            branchSeed.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            Actor owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
            LocalDate today = Store.today();
            var week = ReportPeriod.parse("this week", today);

            // Cash difference today, from the sessions on the till report.
            var report = page(owner, "/api/pos/reports/summary?from=" + today + "&to=" + today);
            var sessions = list(report.get("sessions"));
            var counted =
                    sessions.stream().filter(r -> r.get("counted_cash") != null).toList();
            BigDecimal variance =
                    counted.stream().map(r -> dec(r.get("variance"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            long open = sessions.stream()
                    .filter(r -> "OPEN".equals(r.get("status")))
                    .count();
            assertThat(counted).as("the morning shift is counted").isNotEmpty();
            assertThat(open).as("the afternoon shifts are open").isPositive();
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "අද සල්ලි වෙනසක් තියෙනවද?",
                        "ada salli wenasak thiyenawada?",
                        "What is today's cash difference?");
                expectData(answer, lang, "/pos?tab=sessions");
                assertThat(fact(answer, p.t("fact.closed_shifts"))).isEqualTo(String.valueOf(counted.size()));
                assertThat(fact(answer, p.t("fact.open_shifts"))).isEqualTo(String.valueOf(open));
                String result = variance.signum() == 0
                        ? p.t("cash.exact")
                        : p.t(
                                variance.signum() < 0 ? "cash.short" : "cash.over",
                                "amount",
                                AssistantPhrases.money("LKR", variance.abs()));
                assertThat(fact(answer, p.t("fact.difference"))).isEqualTo(result);
                assertThat(summary(answer)).contains(result, p.t("cash.open", "count", String.valueOf(open)));
            }

            // Sales and receipts today, from the same till report.
            BigDecimal net = sum(list(report.get("days")), "net_amount");
            BigDecimal takings = sum(list(report.get("days")), "net_sales");
            long receipts = sum(list(report.get("days")), "receipts").longValue();
            assertThat(receipts).as("the demo sold today").isPositive();
            for (var lang : LANGUAGES) {
                var answer = ask(owner, lang, "අද විකුණුම් කීයද?", "ada sales keeyada?", "What are today's sales?");
                expectLanguage(answer, lang);
                assertThat(summary(answer))
                        .contains(
                                lang == AssistantLanguage.ENGLISH
                                        ? Report.money("LKR", net)
                                        : AssistantPhrases.money("LKR", net) + " ")
                        .contains(String.valueOf(receipts));
                var till =
                        ask(owner, lang, "අද රිසිට් කීයක්ද?", "ada bill keeyak gahuwada?", "How many receipts today?");
                expectLanguage(till, lang);
                assertThat(summary(till))
                        .contains(
                                lang == AssistantLanguage.ENGLISH
                                        ? Report.money("LKR", takings)
                                        : AssistantPhrases.money("LKR", takings))
                        .contains(String.valueOf(receipts));
            }

            // Tomorrow's bake, from the bake plan page.
            var tomorrow = today.plusDays(1);
            var plan = page(owner, "/api/bakery/plan?date=" + tomorrow);
            var lines = new ArrayList<BigDecimal>();
            @SuppressWarnings("unchecked")
            var saved = (Map<String, Object>) plan.get("plan");
            if (saved != null) {
                for (var l : list(saved.get("lines")))
                    if (dec(l.get("planned_quantity")).signum() > 0) lines.add(dec(l.get("planned_quantity")));
            } else
                for (var l : list(plan.get("suggestions")))
                    if (dec(l.get("suggested_quantity")).signum() > 0) lines.add(dec(l.get("suggested_quantity")));
            assertThat(lines).as("something to bake tomorrow").isNotEmpty();
            BigDecimal units = lines.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "හෙට මොනවද බේක් කරන්න ඕන?",
                        "heta mokakda bake karanna one?",
                        "What do we bake tomorrow?");
                expectData(answer, lang, "/bake-plan");
                assertThat(fact(answer, p.t("fact.products"))).isEqualTo(String.valueOf(lines.size()));
                assertThat(fact(answer, p.t("fact.units"))).isEqualTo(Report.quantity(units));
                assertThat(summary(answer)).contains(tomorrow.toString());
            }

            // Cake orders due in the next 7 days, from the pickup monitor.
            var monitor = page(
                    owner,
                    "/api/pos/pickups/monitor?status=OPEN&kind=CAKE&limit=100&from=" + today + "T00:00&to="
                            + today.plusDays(8) + "T00:00");
            var cakes = list(monitor.get("items"));
            assertThat(cakes).as("custom cakes this week").isNotEmpty();
            BigDecimal balance = sum(cakes, "balance_due");
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "මේ සතියේ කේක් ඇණවුම් මොනවද?",
                        "me sathiye cake orders monawada?",
                        "Which cake orders are due this week?");
                expectData(answer, lang, "/pos?tab=pickup-monitor");
                assertThat(fact(answer, p.t("fact.cake_orders"))).isEqualTo(String.valueOf(cakes.size()));
                assertThat(fact(answer, p.t("fact.balance_due"))).isEqualTo(AssistantPhrases.money("LKR", balance));
                assertThat(summary(answer)).contains(Store.str(cakes.getFirst(), "number"));
            }

            // Waste this week, from the waste report.
            var wasteReport = page(owner, "/api/waste/report?from=" + week.from() + "&to=" + week.to() + "&group=day");
            @SuppressWarnings("unchecked")
            var headline = (Map<String, Object>) wasteReport.get("headline");
            assertThat(dec(headline.get("money_lost")))
                    .as("the waste book has entries")
                    .isPositive();
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "මේ සතියේ නාස්තිය කීයද?",
                        "me sathiye nasthiya kochchara?",
                        "How much did we waste this week?");
                expectData(answer, lang, "/waste?tab=report");
                assertThat(fact(answer, p.t("fact.waste_value")))
                        .isEqualTo(AssistantPhrases.money("LKR", headline.get("money_lost")));
                assertThat(fact(answer, p.t("fact.period"))).isEqualTo(p.period(week, today));
            }

            // Margin alerts, the open alerts of the margins page.
            long alerts = count("SELECT COUNT(*) FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", tenant);
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner, lang, "ලාභ ආන්තිකය අඩු බඩු මොනවද?", "margin adu badu monawada?", "Any margin alerts?");
                expectData(answer, lang, "/margins");
                assertThat(fact(answer, p.t("fact.margin_alerts"))).isEqualTo(String.valueOf(alerts));
                assertThat(summary(answer)).contains(alerts == 0 ? p.t("margin.none") : String.valueOf(alerts));
            }

            // Payments to verify, the pending bank transfers.
            var pending = list(page(owner, "/api/pos/bank-transfers?status=PENDING&limit=200")
                    .get("items"));
            assertThat(pending).as("the afternoon's bank transfers").isNotEmpty();
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "තහවුරු කළ යුතු ගෙවීම් මොනවද?",
                        "thahawuru karanna thiyena gewim monawada?",
                        "Which payments need verifying?");
                expectData(answer, lang, "/pos?tab=bank-transfers");
                assertThat(fact(answer, p.t("fact.pending"))).isEqualTo(String.valueOf(pending.size()));
                assertThat(fact(answer, p.t("fact.pending_amount")))
                        .isEqualTo(AssistantPhrases.money("LKR", sum(pending, "amount")));
            }

            // Branches this week, from branch performance.
            var branches = list(page(owner, "/api/branches/performance?from=" + week.from() + "&to=" + week.to())
                    .get("branches"));
            assertThat(branches).hasSize(2);
            for (var lang : LANGUAGES) {
                var answer = ask(
                        owner,
                        lang,
                        "මේ සතියේ ශාඛා සංසන්දනය කරන්න",
                        "me sathiye shakha compare karanna",
                        "Compare the branches this week");
                expectData(answer, lang, "/branches?tab=performance");
                for (var b : branches) {
                    assertThat(fact(answer, Store.str(b, "name")))
                            .startsWith(AssistantPhrases.of(lang)
                                    .t(
                                            "branches.fact",
                                            "amount",
                                            AssistantPhrases.money("LKR", b.get("net_sales")),
                                            "receipts",
                                            Report.count(b.get("receipts")),
                                            "waste",
                                            AssistantPhrases.money("LKR", b.get("waste_value"))));
                    assertThat(summary(answer)).contains(Store.str(b, "name"));
                }
            }

            // Wholesale credit, the customers' receivables.
            List<Map<String, Object>> customers = mapper.readValue(
                    query(owner, "/api/wholesale/customers")
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString(),
                    mapper.getTypeFactory().constructCollectionType(List.class, Map.class));
            BigDecimal owed = customers.stream()
                    .filter(c -> Boolean.TRUE.equals(c.get("active")))
                    .map(c -> dec(((Map<?, ?>) c.get("credit")).get("receivables")))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(owed).as("the supermarket was invoiced").isPositive();
            for (var lang : LANGUAGES) {
                var p = AssistantPhrases.of(lang);
                var answer = ask(
                        owner,
                        lang,
                        "හෝල්සේල් ණය කීයද?",
                        "wholesale naya kochchara thiyenawada?",
                        "How much wholesale credit is due?");
                expectData(answer, lang, "/wholesale?tab=customers");
                assertThat(fact(answer, p.t("fact.owed"))).isEqualTo(AssistantPhrases.money("LKR", owed));
                assertThat(summary(answer)).contains(AssistantPhrases.money("LKR", owed));
            }

            // The earlier questions keep their pages, in the question's language.
            for (var q : List.of(
                    new String[] {"මේ සතියේ වැඩියෙන්ම විකුණුණු බඩු මොනවද?", "si"},
                    new String[] {"me sathiye hondatama yana badu monawada?", "si-Latn"},
                    new String[] {"අඩු වෙලා තියෙන බඩු මොනවද?", "si"},
                    new String[] {"iwara wenna yana badu monawada?", "si-Latn"},
                    new String[] {"මේ සතියේ කල් ඉකුත් වන බඩු මොනවද?", "si"},
                    new String[] {"me sathiye expire wena badu monawada?", "si-Latn"})) {
                var answer = ask(owner, q[0]);
                assertThat(answer.get("scope")).as(q[0]).isEqualTo("DATA");
                assertThat(answer.get("language")).as(q[0]).isEqualTo(q[1]);
                assertThat(answer.get("model")).as(q[0]).isNull();
                assertThat(answer.get("notice")).as(q[0]).isNull();
            }

            // A role without the page gets the note, in the question's language.
            Actor accounts = actor(tenant, DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
            if (!lk.dexlanka.erp.platform.ReadAccess.allows(accounts.role(), "/api/bakery/plan")) {
                var si = AssistantPhrases.of(AssistantLanguage.SINHALA);
                assertThat(summary(ask(accounts, "හෙට මොනවද බේක් කරන්න ඕන?")))
                        .isEqualTo(si.t("note.role", "role", OwnerAnswers.role(accounts)));
            }
            // The cashier hears only their own receipts.
            Actor cashier = actor(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL);
            var own = ask(cashier, "ada bill keeyak gahuwada?");
            assertThat(own.get("language")).isEqualTo("si-Latn");
            assertThat(summary(own)).contains("Anith cashierslage receipts pennanne na");

            // Tap-to-ask examples: one set per language, the bakery ones with recipes; none for the cashier.
            var settings = page(owner, "/api/assistant/settings");
            var examples = list(settings.get("examples"));
            assertThat(examples).extracting(e -> e.get("language")).containsExactly("en", "si", "si-Latn");
            assertThat(examples.get(1).get("label")).isEqualTo("සිංහල");
            assertThat(strings(examples.get(1).get("questions")))
                    .contains(
                            AssistantPhrases.of(AssistantLanguage.SINHALA).t("example.sales_today"),
                            AssistantPhrases.of(AssistantLanguage.SINHALA).t("example.bake"));
            assertThat(strings(examples.get(2).get("questions")))
                    .contains(AssistantPhrases.of(AssistantLanguage.SINGLISH).t("example.bake"));
            // The till-only cashier has no Ask box settings at all (V84).
            mvc.perform(get("/api/assistant/settings").with(as(cashier))).andExpect(status().isForbidden());
            var plain = createTenant();
            var plainAdmin = createUser(plain.id(), "ADMIN");
            for (var set : list(page(plainAdmin, "/api/assistant/settings").get("examples")))
                assertThat(strings(set.get("questions")))
                        .doesNotContain(
                                AssistantPhrases.of(AssistantLanguage.ENGLISH).t("example.bake"),
                                AssistantPhrases.of(AssistantLanguage.SINHALA).t("example.bake"),
                                AssistantPhrases.of(AssistantLanguage.SINGLISH).t("example.bake"));
        } finally {
            limit.clock(null);
            forget();
        }
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> ask(Actor actor, AssistantLanguage lang, String si, String singlish, String en)
            throws Exception {
        return ask(
                actor,
                switch (lang) {
                    case SINHALA -> si;
                    case SINGLISH -> singlish;
                    default -> en;
                });
    }

    private Map<String, Object> ask(Actor actor, String question) throws Exception {
        return json(mvc.perform(post("/api/assistant/ask")
                        .with(as(actor))
                        .with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("question", question))))
                .andExpect(status().isOk()));
    }

    private Map<String, Object> page(Actor actor, String path) throws Exception {
        return json(mvc.perform(get(path).with(as(actor))).andExpect(status().isOk()));
    }

    private static void expectLanguage(Map<String, Object> answer, AssistantLanguage lang) {
        assertThat(answer.get("scope")).as(summary(answer)).isEqualTo("DATA");
        assertThat(answer.get("language")).as(summary(answer)).isEqualTo(lang.code);
        assertThat(answer.get("model")).as("no model was asked").isNull();
        assertThat(answer.get("notice")).as(summary(answer)).isNull();
    }

    private static void expectData(Map<String, Object> answer, AssistantLanguage lang, String source) {
        expectLanguage(answer, lang);
        assertThat(list(answer.get("sources"))).extracting(s -> s.get("path")).contains(source);
    }

    private static String summary(Map<String, Object> answer) {
        return String.valueOf(answer.get("summary"));
    }

    private static String fact(Map<String, Object> answer, String label) {
        return list(answer.get("facts")).stream()
                .filter(f -> label.equals(f.get("label")))
                .map(f -> String.valueOf(f.get("value")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no fact " + label + " in " + answer.get("facts")));
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String key) {
        return rows.stream().map(r -> dec(r.get(key))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return value instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object value) {
        return value instanceof List<?> l ? (List<String>) l : List.of();
    }

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }
}
