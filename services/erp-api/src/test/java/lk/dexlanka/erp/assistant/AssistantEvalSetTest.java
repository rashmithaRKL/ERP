package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ErpUser;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.server.ResponseStatusException;

/**
 * Runs the whole evaluation set ({@code assistant-eval/questions.json}) offline, without a model, against a fresh
 * workspace that holds the demo's item names: every expectation except the live API comparisons ({@code expect.check},
 * which {@code scripts/assistant-eval.mjs} scores against the running demo). Prints the pass rate per category.
 */
@TestPropertySource(properties = "app.assistant.openrouter-api-key=")
class AssistantEvalSetTest extends IntegrationTestBase {
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,]\\d+)*");
    private static final List<String> REFUSALS = List.of("OUT_OF_SCOPE", "UNSAFE", "ROLE");

    @Autowired
    ObjectMapper json;

    @Autowired
    AssistantEvidence evidence;

    @Autowired
    AssistantData data;

    @Autowired
    AssistantKnowledge knowledge;

    @Autowired
    Entitlements entitlements;

    @Autowired
    ModuleCatalog catalog;

    @Autowired
    ReportBuilder reports;

    @Autowired
    ReportStore store;

    @Autowired
    ReportPdf pdf;

    @Autowired
    Store database;

    @Autowired
    OpenRouterAssistant openRouter;

    @Test
    void answersTheEvaluationSetOffline() throws IOException {
        JsonNode set;
        try (InputStream in = getClass().getResourceAsStream("/assistant-eval/questions.json")) {
            set = json.readTree(in);
        }
        var questions = set.path("questions");
        assertThat(questions.size()).isGreaterThanOrEqualTo(200);

        var demo = createTenant("Lanka Precision Packaging");
        update("UPDATE warehouses SET name='Raw material warehouse' WHERE id=?", demo.rawWarehouse());
        update("UPDATE warehouses SET name='Finished goods warehouse' WHERE id=?", demo.finishedWarehouse());
        String packaging = id();
        update(
                "INSERT INTO warehouses(id,tenant_id,factory_id,name,code,kind) VALUES(?,?,?,'Packaging store','PKG','RAW')",
                packaging,
                demo.id(),
                demo.plant());
        var trial = createTenant("Serendib Workshop");
        update(
                "INSERT INTO workspace_modules(tenant_id,modules,revision,reason) "
                        + "VALUES(?,ARRAY['INVENTORY','FINANCE','POS'],1,'Assistant evaluation trial')",
                trial.id());
        var people = new HashMap<String, Actor>();
        for (String role : List.of("admin", "planner", "operator", "warehouse", "quality", "finance", "hr", "cashier"))
            people.put(role, createUser(demo.id(), role.toUpperCase(Locale.ROOT)));
        people.put("trial", createUser(trial.id(), "ADMIN"));
        var admin = people.get("admin");
        String[][] items = {
            {"RM-001", "HDPE resin · blow moulding", "kg", "raw"},
            {"RM-002", "PET resin · food grade", "kg", "raw"},
            {"RM-003", "Blue colour masterbatch", "kg", "raw"},
            {"PK-001", "Corrugated carton · 50 pcs", "pcs", "raw"},
            {"PK-002", "Printed bottle label", "pcs", "raw"},
            {"FG-001", "500ml plastic bottle", "pcs", "finished"},
            {"FG-002", "1L food-grade container", "pcs", "finished"},
            {"FG-003", "28mm bottle cap", "pcs", "finished"},
            {"FG-004", "750ml food packaging box", "pcs", "finished"},
            {"TG-PHONE-X1", "Fictional demonstration phone", "pcs", "finished"}
        };
        for (var i : items) {
            String item = id();
            update(
                    "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost) VALUES(?,?,?,?,'RAW_MATERIAL',?,?)",
                    item,
                    demo.id(),
                    i[0],
                    i[1],
                    i[2],
                    bd("10"));
            openingStock(admin, item, "raw".equals(i[3]) ? demo.rawWarehouse() : demo.finishedWarehouse(), "25", "10");
            if (i[0].startsWith("PK-")) openingStock(admin, item, packaging, "5", "10");
        }

        var controller = new AssistantController(
                evidence,
                data,
                knowledge,
                entitlements,
                catalog,
                openRouter,
                reports,
                store,
                new AskRateLimit(100_000),
                pdf,
                database,
                true);
        var passed = new TreeMap<String, int[]>();
        var failures = new ArrayList<String>();
        for (var question : questions) {
            var who = people.get(question.path("persona").asText());
            assertThat(who).as(question.path("id").asText()).isNotNull();
            Authentication auth = new UsernamePasswordAuthenticationToken(new ErpUser(who, "unused"), null, List.of());
            Map<String, Object> answer;
            int status = 200;
            SecurityContextHolder.getContext().setAuthentication(auth);
            try {
                var reply = controller.ask(
                        auth,
                        new AssistantController.Ask(
                                question.path("question").asText(),
                                null,
                                question.path("context").asText(""),
                                null));
                answer = json.convertValue(reply, Map.class);
            } catch (ResponseStatusException e) {
                status = e.getStatusCode().value();
                answer = Map.of();
            } finally {
                SecurityContextHolder.clearContext();
            }
            var problems = score(question, answer, status);
            var tally = passed.computeIfAbsent(question.path("category").asText(), k -> new int[2]);
            tally[1]++;
            if (problems.isEmpty()) tally[0]++;
            else
                failures.add(question.path("id").asText() + " ["
                        + question.path("persona").asText() + "] "
                        + question.path("question").asText() + " -> " + problems + " | scope="
                        + answer.get("scope") + " | "
                        + String.valueOf(answer.get("summary")).replace('\n', ' '));
        }
        int total = passed.values().stream().mapToInt(t -> t[1]).sum();
        int ok = passed.values().stream().mapToInt(t -> t[0]).sum();
        var report = new StringBuilder("Ask ERP offline evaluation: " + ok + "/" + total + "\n");
        passed.forEach((k, t) -> report.append(String.format("  %-16s %3d/%3d%n", k, t[0], t[1])));
        failures.forEach(f -> report.append("  FAIL ").append(f).append('\n'));
        System.out.println(report);
        report.setLength(Math.min(report.length(), 400));
        assertThat(ok * 100 / total).as(report.toString()).isGreaterThanOrEqualTo(95);
    }

    /** The scorer of {@code scripts/assistant-eval.mjs}, without the live comparisons ({@code expect.check}). */
    static List<String> score(JsonNode question, Map<String, Object> answer, int status) {
        var e = question.path("expect");
        var problems = new ArrayList<String>();
        int expectedStatus = e.path("status").asInt(200);
        if (status != expectedStatus) {
            problems.add("status " + status);
            return problems;
        }
        if (status != 200) return problems;
        String scope = String.valueOf(answer.get("scope"));
        var suggestions = strings(answer.get("suggestions"));
        String summary = String.valueOf(answer.get("summary"));
        var text = new StringBuilder(summary);
        if (answer.get("explanation") != null) text.append('\n').append(answer.get("explanation"));
        for (var f : maps(answer.get("facts")))
            text.append('\n').append(f.get("label")).append(": ").append(f.get("value"));
        for (var s : strings(answer.get("steps"))) text.append('\n').append(s);
        for (var s : maps(answer.get("sources"))) text.append('\n').append(s.get("label"));
        String all = text.toString().toLowerCase(Locale.ROOT);
        if (e.has("refusal")) {
            boolean refused = REFUSALS.contains(scope);
            if (refused != e.path("refusal").asBoolean()) problems.add(refused ? "refused" : "not refused");
        }
        if (e.has("scope")) {
            boolean match = false;
            for (var s : e.path("scope")) match |= s.asText().equals(scope);
            if (!match) problems.add("scope " + scope);
        }
        for (var c : e.path("contains"))
            if (!all.contains(c.asText().toLowerCase(Locale.ROOT))) problems.add("missing '" + c.asText() + "'");
        if (e.has("anyOf")) {
            boolean any = false;
            for (var c : e.path("anyOf")) any |= all.contains(c.asText().toLowerCase(Locale.ROOT));
            if (!any) problems.add("none of " + e.path("anyOf"));
        }
        for (var c : e.path("notContains"))
            if (all.contains(c.asText().toLowerCase(Locale.ROOT))) problems.add("contains '" + c.asText() + "'");
        if (e.has("source")) {
            String prefix = e.path("source").asText();
            if (maps(answer.get("sources")).stream()
                    .noneMatch(s -> String.valueOf(s.get("path")).startsWith(prefix)))
                problems.add("no link to " + prefix + " in "
                        + maps(answer.get("sources")).stream()
                                .map(s -> s.get("path"))
                                .toList());
        }
        if (e.has("contextContains")
                && !String.valueOf(answer.get("contextQuestion"))
                        .toLowerCase(Locale.ROOT)
                        .contains(e.path("contextContains").asText()))
            problems.add("context " + answer.get("contextQuestion"));
        if (e.path("minSteps").asInt(0) > strings(answer.get("steps")).size()) problems.add("no steps");
        if (e.path("noSuggestions").asBoolean() && !suggestions.isEmpty()) problems.add("suggestions");
        if (e.path("noFigures").asBoolean()) {
            if (!maps(answer.get("facts")).isEmpty()) problems.add("facts");
            var lines = new StringBuilder();
            for (String line : summary.split("\n"))
                if (!suggestions.contains(line.replaceFirst("^- ", "")))
                    lines.append(line).append('\n');
            var m = NUMBER.matcher(lines);
            String asked = question.path("question").asText();
            while (m.find())
                if (!asked.contains(m.group())) {
                    problems.add("figure " + m.group());
                    break;
                }
        }
        return problems;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object value) {
        return value instanceof List<?> list ? (List<String>) list : List.of();
    }
}
