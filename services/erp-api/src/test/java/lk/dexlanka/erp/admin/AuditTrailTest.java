package lk.dexlanka.erp.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The administrators' audit trail: keyset paging without gaps or repeats, actor/action/text/date filters (calendar days
 * in Asia/Colombo), facets, the streamed and audited CSV export, permissions, tenant isolation and the removed
 * {@code /api/state} key.
 */
class AuditTrailTest extends AdminTestSupport {
    @BeforeEach
    void events() {
        // 2026-03-01T19:00Z is 2 March 00:30 in Colombo (UTC+05:30).
        event("e1", "Nimal Perera", "PO_CREATED", "PO-2026-AAA111", "Resin order", "2026-03-01T10:00:00Z");
        event("e2", "Nimal Perera", "PO_APPROVED", "PO-2026-AAA111", "Approved", "2026-03-01T19:00:00Z");
        event("e3", "Dilini Fernando", "MO_CREATED", "MO-2026-BBB222", "Bottles", "2026-03-02T08:00:00Z");
        event("e4", "Dilini Fernando", "MO_APPROVE", "MO-2026-BBB222", "=HYPERLINK(\"x\")", "2026-03-03T08:00:00Z");
        event(
                "e5",
                "Amal Jayasinghe",
                "GOODS_RECEIVED",
                "GRN-9",
                "Lot RM-1 for po-2026-aaa111",
                "2026-03-04T08:00:00Z");
        event("e6", "Amal Jayasinghe", "ADJUSTMENT_POSTED", "ADJ-2026-CCC333", "Damage", "2026-03-05T08:00:00Z");
        event("e7", "Nimal Perera", "USER_CREATED", "new@example.test", "Role PLANNER", "2026-03-05T08:00:00Z");
        var other = createTenant("Other");
        update(
                "INSERT INTO audit_events(id,tenant_id,actor,action,reference,detail,created_at) VALUES(?,?,'Intruder','PO_CREATED','PO-2026-AAA111','Elsewhere','2026-03-03T00:00:00Z')",
                id(),
                other.id());
    }

    private void event(String suffix, String actor, String action, String reference, String detail, String at) {
        update(
                "INSERT INTO audit_events(id,tenant_id,actor,action,reference,detail,created_at) VALUES(?,?,?,?,?,?,?::timestamptz)",
                t + "-" + suffix,
                t,
                actor,
                action,
                reference,
                detail,
                at);
    }

    @SuppressWarnings("unchecked")
    private List<String> actions(String query) throws Exception {
        var page = json(query(admin, "/api/admin/audit" + query).andExpect(status().isOk()));
        return ((List<Map<String, Object>>) page.get("items"))
                .stream().map(e -> e.get("action").toString()).toList();
    }

    @Test
    void pagesWalkTheWholeTrailNewestFirstWithoutGapsOrRepeats() throws Exception {
        var seen = new ArrayList<String>();
        String before = "";
        int pages = 0;
        do {
            var page = json(query(admin, "/api/admin/audit?limit=3&before=" + before));
            @SuppressWarnings("unchecked")
            var items = (List<Map<String, Object>>) page.get("items");
            items.forEach(e -> seen.add(e.get("id").toString()));
            before = page.get("next").toString();
            pages++;
        } while (!before.isEmpty());
        assertThat(pages).isEqualTo(3);
        // e6 and e7 share a timestamp: the id breaks the tie (descending).
        assertThat(seen).containsExactly(t + "-e7", t + "-e6", t + "-e5", t + "-e4", t + "-e3", t + "-e2", t + "-e1");
    }

    @Test
    void filtersByActorActionTextAndColomboCalendarDays() throws Exception {
        assertThat(actions("?actor=Dilini Fernando")).containsExactly("MO_APPROVE", "MO_CREATED");
        assertThat(actions("?action=PO_CREATED")).containsExactly("PO_CREATED");
        // Reference text, case-insensitive; it also matches the detail.
        assertThat(actions("?q=aaa111")).containsExactly("GOODS_RECEIVED", "PO_APPROVED", "PO_CREATED");
        assertThat(actions("?q=50%")).isEmpty(); // % is literal
        assertThat(actions("?from=2026-03-02&to=2026-03-02")).containsExactly("MO_CREATED", "PO_APPROVED");
        assertThat(actions("?from=2026-03-05")).containsExactly("USER_CREATED", "ADJUSTMENT_POSTED");
        assertThat(actions("?to=2026-03-01")).containsExactly("PO_CREATED");
        assertThat(actions("?actor=Nimal Perera&from=2026-03-02&q=po-")).containsExactly("PO_APPROVED");

        query(admin, "/api/admin/audit?from=03/02/2026").andExpect(status().isBadRequest());
        query(admin, "/api/admin/audit?from=2026-03-05&to=2026-03-01").andExpect(status().isConflict());
        query(admin, "/api/admin/audit?limit=0").andExpect(status().isConflict());

        var facets = json(query(admin, "/api/admin/audit/facets").andExpect(status().isOk()));
        assertThat(facets.get("actors")).isEqualTo(List.of("Amal Jayasinghe", "Dilini Fernando", "Nimal Perera"));
        assertThat(facets.get("actions"))
                .isEqualTo(List.of(
                        "ADJUSTMENT_POSTED",
                        "GOODS_RECEIVED",
                        "MO_APPROVE",
                        "MO_CREATED",
                        "PO_APPROVED",
                        "PO_CREATED",
                        "USER_CREATED"));
    }

    @Test
    void exportStreamsTheFilteredTrailAsEscapedCsvAndIsAudited() throws Exception {
        var response = mvc.perform(
                        get("/api/admin/audit/export?actor=Dilini Fernando").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("X-Export-Truncated", "false"))
                .andExpect(header().string(
                                "Content-Disposition",
                                org.hamcrest.Matchers.startsWith("attachment; filename=\"audit-trail-")))
                .andReturn()
                .getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var lines = response.replace("﻿", "").split("\r\n");
        // EP-1b appends eight columns after the original five; rows written before EP-1b leave them empty.
        String empty = ",\"\"".repeat(8);
        assertThat(lines)
                .containsExactly(
                        "Date and time (Asia/Colombo),Actor,Action,Reference,Detail,Actor email,Actor id,Record type,Record id,Changes,Client address,User agent,Request id",
                        "\"2026-03-03 13:30:00\",\"Dilini Fernando\",\"MO_APPROVE\",\"MO-2026-BBB222\",\"'=HYPERLINK(\"\"x\"\")\""
                                + empty,
                        "\"2026-03-02 13:30:00\",\"Dilini Fernando\",\"MO_CREATED\",\"MO-2026-BBB222\",\"Bottles\""
                                + empty);
        assertThat(row("SELECT * FROM audit_events WHERE tenant_id=? AND action='AUDIT_EXPORTED'", t))
                .containsEntry("actor", "ADMIN")
                .containsEntry("detail", "2 events · actor Dilini Fernando");

        mvc.perform(get("/api/admin/audit/export").with(as(planner))).andExpect(status().isForbidden());
        query(planner, "/api/admin/audit").andExpect(status().isForbidden());
        query(warehouse, "/api/admin/audit/facets").andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ EP-1b attribution and before/after values

    /** The newest audit row of {@code action} in this tenant. */
    private Map<String, Object> latest(String action) {
        return row(
                "SELECT e.*,e.changes::text AS changes FROM audit_events e WHERE e.tenant_id=? AND e.action=? ORDER BY e.created_at DESC,e.id DESC LIMIT 1",
                t,
                action);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> changes(Map<String, Object> row) {
        return s.decode(str(row, "changes"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void newRowsRecordTheActorIdEmailRequestIdClientAddressAndUserAgent() throws Exception {
        String requestId = "audit-" + id();
        mvc.perform(commandRequest("/api/admin/users/" + planner.id(), Map.of("name", "PLANNER", "role", "QUALITY"))
                        .with(as(admin))
                        .header("X-Request-Id", requestId)
                        .header("X-Forwarded-For", "203.0.113.77")
                        .header("User-Agent", "AuditTrailTest/2.0"))
                .andExpect(status().isOk());
        var event = latest("USER_UPDATED");
        assertThat(event)
                .containsEntry("actor", "ADMIN")
                .containsEntry("actor_id", admin.id())
                .containsEntry("actor_email", admin.email())
                .containsEntry("entity_type", "USER")
                .containsEntry("entity_id", planner.id())
                .containsEntry("request_id", requestId)
                .containsEntry("ip", "203.0.113.77")
                .containsEntry("user_agent", "AuditTrailTest/2.0");
        assertThat(changes(event))
                .isEqualTo(Map.of("before", Map.of("role", "PLANNER"), "after", Map.of("role", "QUALITY")));

        // The audit view shows the same fields, with the before/after document as JSON.
        var page = json(query(admin, "/api/admin/audit?action=USER_UPDATED").andExpect(status().isOk()));
        var item = ((List<Map<String, Object>>) page.get("items")).getFirst();
        assertThat(item)
                .containsEntry("actor_id", admin.id())
                .containsEntry("actor_email", admin.email())
                .containsEntry("actor_name", "ADMIN")
                .containsEntry("request_id", requestId)
                .containsEntry("ip", "203.0.113.77")
                .containsEntry("entity_type", "USER");
        assertThat((Map<String, Object>) item.get("changes")).containsKeys("before", "after");
        // Every row written through Store.audit has an actor id.
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND actor_id IS NULL AND id NOT LIKE ?",
                        t,
                        t + "-%"))
                .isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRenameDoesNotChangeWhoDidWhat() throws Exception {
        command(
                        planner,
                        "/api/partners",
                        Map.of("name", "Rename Test Supplier " + id(), "type", "SUPPLIER", "paymentDays", 30))
                .andExpect(status().isOk());
        command(admin, "/api/admin/users/" + planner.id(), Map.of("name", "Dilini Perera", "role", "PLANNER"))
                .andExpect(status().isOk());
        var renamed = new lk.dexlanka.erp.platform.Actor(
                planner.id(), planner.tenant(), planner.email(), "Dilini Perera", "PLANNER");
        command(
                        renamed,
                        "/api/partners",
                        Map.of("name", "Rename Test Customer " + id(), "type", "CUSTOMER", "paymentDays", 30))
                .andExpect(status().isOk());

        var page = json(query(admin, "/api/admin/audit?actorId=" + planner.id()).andExpect(status().isOk()));
        var items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).extracting(e -> e.get("action")).containsExactly("PARTNER_CREATED", "PARTNER_CREATED");
        // The name at the time stays on each row; the id and the current name tie both to one person.
        assertThat(items).extracting(e -> e.get("actor")).containsExactly("Dilini Perera", "PLANNER");
        assertThat(items)
                .allSatisfy(e -> assertThat(e)
                        .containsEntry("actor_id", planner.id())
                        .containsEntry("actor_name", "Dilini Perera"));
        var facets = json(query(admin, "/api/admin/audit/facets"));
        assertThat((List<Map<String, Object>>) facets.get("people"))
                .extracting(p -> p.get("id"))
                .contains(planner.id(), admin.id());
    }

    @Test
    @SuppressWarnings("unchecked")
    void sensitiveChangesRecordTheirBeforeAndAfterValues() throws Exception {
        // Credit limit (and the other partner fields) on a customer.
        String customer = str(
                json(command(
                                admin,
                                "/api/partners",
                                Map.of(
                                        "name",
                                        "Credit Test " + id(),
                                        "type",
                                        "CUSTOMER",
                                        "paymentDays",
                                        30,
                                        "creditLimit",
                                        100000))
                        .andExpect(status().isOk())),
                "id");
        assertThat(changes(latest("PARTNER_CREATED")))
                .containsEntry("before", null)
                .extractingByKey("after")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("credit_limit", 100000)
                .containsEntry("type", "CUSTOMER");
        String name = str(row("SELECT name FROM partners WHERE id=?", customer), "name");
        command(
                        admin,
                        "/api/partners/" + customer,
                        Map.of("name", name, "paymentDays", 30, "creditLimit", 250000, "active", true))
                .andExpect(status().isOk());
        var update = latest("PARTNER_UPDATED");
        assertThat(update).containsEntry("entity_type", "PARTNER").containsEntry("entity_id", customer);
        assertThat(changes(update))
                .isEqualTo(Map.of("before", Map.of("credit_limit", 100000), "after", Map.of("credit_limit", 250000)));

        // User activation.
        command(admin, "/api/admin/users/" + warehouse.id() + "/deactivate", null)
                .andExpect(status().isOk());
        command(admin, "/api/admin/users/" + warehouse.id() + "/reactivate", null)
                .andExpect(status().isOk());
        assertThat(changes(latest("USER_DEACTIVATED")))
                .isEqualTo(Map.of("before", Map.of("active", true), "after", Map.of("active", false)));
        assertThat(changes(latest("USER_REACTIVATED")))
                .isEqualTo(Map.of("before", Map.of("active", false), "after", Map.of("active", true)));

        // Approval policy.
        command(
                        admin,
                        "/api/admin/approval-policies/PURCHASE_ORDER",
                        Map.of("approvalRequired", true, "amountThreshold", 25000, "approverRoles", List.of("PLANNER")))
                .andExpect(status().isOk());
        var policy = latest("APPROVAL_POLICY_UPDATED");
        assertThat(policy).containsEntry("entity_type", "APPROVAL_POLICY").containsEntry("entity_id", "PURCHASE_ORDER");
        assertThat((Map<String, Object>) changes(policy).get("after")).containsEntry("amount_threshold", 25000);
        assertThat((Map<String, Object>) changes(policy).get("before")).containsKey("amount_threshold");

        // Period close and reopen.
        command(admin, "/api/admin/periods/close", Map.of("endDate", "2026-01-31"))
                .andExpect(status().isOk());
        command(admin, "/api/admin/periods/reopen", Map.of("reason", "Correcting a late supplier invoice"))
                .andExpect(status().isOk());
        var closed = latest("PERIOD_CLOSED");
        assertThat(closed).containsEntry("entity_type", "FINANCIAL_PERIOD").containsEntry("entity_id", "2026-01-31");
        assertThat(changes(closed))
                .isEqualTo(Map.of("before", Map.of("closed", false), "after", Map.of("closed", true)));
        // A field that only the new state has is listed with an empty (null) before value.
        var reopenedBefore = new java.util.HashMap<String, Object>();
        reopenedBefore.put("closed", true);
        reopenedBefore.put("reopen_reason", null);
        assertThat(changes(latest("PERIOD_REOPENED")))
                .isEqualTo(Map.of(
                        "before",
                        reopenedBefore,
                        "after",
                        Map.of("closed", false, "reopen_reason", "Correcting a late supplier invoice")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oldRowsDisplayUnchangedAndDocumentFeedsDoNotExposeTheRequestContext() throws Exception {
        var items = (List<Map<String, Object>>)
                json(query(admin, "/api/admin/audit?action=MO_CREATED")).get("items");
        assertThat(items).hasSize(1);
        assertThat(items.getFirst())
                .containsEntry("actor", "Dilini Fernando")
                .containsEntry("reference", "MO-2026-BBB222")
                .containsEntry("detail", "Bottles")
                .containsEntry("actor_id", null)
                .containsEntry("actor_name", null)
                .containsEntry("changes", null)
                .containsEntry("ip", null);

        String customer = str(
                json(command(
                                admin,
                                "/api/partners",
                                Map.of("name", "Feed Test " + id(), "type", "CUSTOMER", "paymentDays", 30))
                        .andExpect(status().isOk())),
                "id");
        var detail = json(query(admin, "/api/partners/" + customer).andExpect(status().isOk()));
        var activity = (List<Map<String, Object>>) detail.get("activity");
        assertThat(activity).isNotEmpty();
        assertThat(activity.getFirst().keySet())
                .containsExactlyInAnyOrder("id", "tenant_id", "actor", "action", "reference", "detail", "created_at");
    }

    @Test
    void anotherTenantsEventsStayInvisibleAndTheStateSnapshotNoLongerCarriesThem() throws Exception {
        assertThat(actions("?actor=Intruder")).isEmpty();
        assertThat(actions("?q=Elsewhere")).isEmpty();
        query(planner, "/api/state?days=7")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.audit").doesNotExist())
                .andExpect(jsonPath("$.sync.status").value("NOT_CONFIGURED"));
    }
}
