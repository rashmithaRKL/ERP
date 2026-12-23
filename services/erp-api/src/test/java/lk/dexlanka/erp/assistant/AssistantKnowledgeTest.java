package lk.dexlanka.erp.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The shipped help corpus loads, is consistent with the module catalog and the routes, and ranks well. */
class AssistantKnowledgeTest {
    private static final AssistantKnowledge KNOWLEDGE = new AssistantKnowledge();
    private static final Set<String> MODULES = Set.of(
            "CORE",
            "INVENTORY",
            "WAREHOUSE",
            "MANUFACTURING",
            "SALES_PROCUREMENT",
            "QUALITY",
            "MAINTENANCE",
            "SCHEDULING_PERFORMANCE",
            "FINANCE",
            "ANALYTICS",
            "TELEMETRY",
            "WORKFORCE",
            "POS");
    private static final Set<String> ROLES = Set.of(
            "ALL",
            "ADMIN",
            "PLANNER",
            "WAREHOUSE",
            "OPERATOR",
            "QUALITY",
            "SALES",
            "VIEWER",
            "MAINTENANCE",
            "FINANCE",
            "HR",
            "CASHIER");

    private static String best(String question) {
        var hits = KNOWLEDGE.search(AssistantScope.normalize(question), 3);
        return hits.isEmpty() ? null : hits.getFirst().entry().id();
    }

    @Test
    void everyEntryIsWellFormedAndPointsAtARealPage() throws Exception {
        var entries = KNOWLEDGE.entries();
        assertThat(entries).hasSizeGreaterThan(100);
        var ids = new HashSet<String>();
        String routes = Files.readString(Path.of("../../apps/erp-web/src/app/routes.tsx"));
        for (var e : entries) {
            assertThat(ids.add(e.id())).as("unique id " + e.id()).isTrue();
            assertThat(MODULES).as(e.id()).contains(e.module());
            assertThat(ROLES).as(e.id()).containsAll(e.roles());
            assertThat(e.answer()).as(e.id()).isNotBlank().doesNotContain("---", "](", "**");
            assertThat(e.steps()).as(e.id()).hasSizeLessThanOrEqualTo(8);
            String path = e.page().replaceAll("\\?.*$", "");
            assertThat(routes).as(e.id() + " page " + path).contains("path: '" + path + "'");
            assertThat(AssistantKnowledge.PAGES).containsKey(path);
        }
    }

    @Test
    void ranksTheRightEntryForTheOwnersExampleWorkflows() {
        var expected = Map.of(
                "How do I transfer stock between warehouses?", "warehouse.transfer-stock",
                "How do I register serial numbers?", "inventory.register-serials",
                "How do I set a reorder point?", "inventory.reorder-levels",
                "How do I close an accounting period?", "finance.close-period",
                "How do I start a stocktake?", "inventory.cycle-count",
                "What does quarantine mean?", "inventory.lot-quality-status",
                "How do I look up an IMEI?", "inventory.serial-lookup");
        expected.forEach((q, id) -> assertThat(best(q)).as(q).isEqualTo(id));
        assertThat(best("How do I add a client admin?")).isNotNull().startsWith("base.");
    }

    @Test
    void findsNothingForQuestionsOutsideTheProduct() {
        for (String q : List.of("asdf qwer", "purple elephants dancing", "the quick brown fox"))
            assertThat(best(q)).as(q).isNull();
    }

    @Test
    void parsesStepsTermsAndNotesAndRejectsAnIncompleteHeader() {
        var entries = AssistantKnowledge.parse("""
                ---
                id: test.one
                title: Do a thing
                module: INVENTORY
                page: /inventory?tab=counts
                roles: ADMIN, WAREHOUSE
                keywords: thing, do thing
                ---
                A direct answer.

                1. First step.
                2. Second step.

                Statuses:
                - OPEN: still open.
                - DONE: finished.

                A closing note.
                """, "test.md");
        var e = entries.getFirst();
        assertThat(e.answer()).isEqualTo("A direct answer.");
        assertThat(e.steps()).containsExactly("First step.", "Second step.");
        assertThat(e.terms()).extracting(AssistantEvidence.Fact::label).containsExactly("OPEN", "DONE");
        assertThat(e.notes()).isEqualTo("A closing note.");
        assertThat(e.source().label()).isEqualTo("Inventory → Counts");
        assertThat(e.allows("WAREHOUSE")).isTrue();
        assertThat(e.allows("VIEWER")).isFalse();
        assertThatThrownBy(() -> AssistantKnowledge.parse("---\nid: x\ntitle: y\n---\nbody\n", "bad.md"))
                .hasMessageContaining("bad.md");
        assertThat(Pattern.matches("\\d+ entries", KNOWLEDGE.version())).isTrue();
    }
}
