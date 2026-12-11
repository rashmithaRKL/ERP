package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

class WarehouseScopeTest extends InventoryTestSupport {
    private static final String INVENTORY = "/api/inventory";
    private static final String WAREHOUSES = INVENTORY + "/warehouses";
    private static final String LOTS = INVENTORY + "/lots";
    private static final String LEDGER = INVENTORY + "/ledger";
    private static final String COUNTS = INVENTORY + "/counts";
    private static final String SCOPE_ERROR = "WAREHOUSE_SCOPE_REQUIRED";

    @Test
    void sessionRefreshAppliesEmptyScopeAndUnionsSiteAndWarehouseGrants() throws Exception {
        String password = "Warehouse-operator-test-123";
        var account = createUser(t, "WAREHOUSE", password);
        var session = login(account.email(), password);
        String secondSite = id();
        String explicit = id();
        String hidden = id();
        update("INSERT INTO factories(id,tenant_id,name,location) VALUES(?,?,'Second site','Test')", secondSite, t);
        update("""
                INSERT INTO warehouses(id,tenant_id,factory_id,name,kind,code)
                VALUES(?,?,?,'Karadiyana annex','OTHER','ANNEX'),(?,?,?,'Hokandara store','OTHER','HIDE')
                """, explicit, t, secondSite, hidden, t, secondSite);

        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouseScoped").value(false));
        mvc.perform(get(WAREHOUSES).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.licence").doesNotExist());

        restrict(account);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouseScoped").value(true));
        mvc.perform(get("/api/state").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SCOPE_ERROR));
        mvc.perform(get(WAREHOUSES).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(LOTS + "/" + resinLot).session(session)).andExpect(status().isNotFound());

        update(
                "INSERT INTO user_site_grants(tenant_id,user_id,site_id) VALUES(?,?,?)",
                t,
                account.id(),
                tenant.plant());
        grant(account, raw); // Also included by the site grant.
        grant(account, explicit);
        var accessible = json(mvc.perform(get(WAREHOUSES).session(session)).andExpect(status().isOk()));
        assertThat(items(accessible)).extracting(r -> r.get("id")).containsExactlyInAnyOrder(raw, finished, explicit);
        assertThat(accessible).containsKey("licence");

        update("DELETE FROM user_site_grants WHERE tenant_id=? AND user_id=?", t, account.id());
        assertThat(items(json(mvc.perform(get(WAREHOUSES).session(session)).andExpect(status().isOk()))))
                .extracting(r -> r.get("id"))
                .containsExactlyInAnyOrder(raw, explicit);
        command(session, "/api/auth/mfa/setup", null).andExpect(status().isOk());
        command(session, "/api/auth/logout", null).andExpect(status().isNoContent());
        mvc.perform(get(WAREHOUSES)).andExpect(status().isUnauthorized());
    }

    @Test
    void restrictedSessionDeniesUnreviewedRoutesAndMethodsBeforeTheirHandlers() throws Exception {
        restrict(warehouse);
        grant(warehouse, raw);
        for (String path : List.of(
                "/api/state",
                "/api/items",
                "/api/lookups/items",
                "/api/lookups/partners",
                "/api/traceability/search?q=Resin",
                "/api/admin/audit/export",
                INVENTORY + "/valuation",
                INVENTORY + "/settings",
                INVENTORY + "/transfers",
                INVENTORY + "/adjustments",
                INVENTORY + "/adjustments/" + id())) {
            query(warehouse, path)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(SCOPE_ERROR));
        }
        command(warehouse, WAREHOUSES, Map.of("name", "Blocked"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SCOPE_ERROR));
        command(warehouse, COUNTS + "/" + id() + "/post", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SCOPE_ERROR));
        mvc.perform(head(LOTS).with(as(warehouse))).andExpect(status().isForbidden());
        for (String path : List.of("/api/health", "/api/auth/config", "/api/auth/csrf", WAREHOUSES, LOTS, LEDGER)) {
            query(warehouse, path).andExpect(status().isOk());
        }
        query(admin, "/api/state?days=7").andExpect(status().isOk());
    }

    @Test
    void lotsAndLedgerScopeFiltersAndCursorsUseOnlyGrantedRows() throws Exception {
        String secondLocal = lot(carton, raw, "RELEASED", "OPENING", "11", "2");
        String hiddenLot = lot(bottle, finished, "RELEASED", "OPENING", "9", "5");
        String hiddenLedger =
                str(row("SELECT id FROM stock_ledger WHERE tenant_id=? AND lot_id=?", t, hiddenLot), "id");
        restrict(warehouse);
        grant(warehouse, raw);

        for (String path : List.of(LOTS, LEDGER)) {
            var first = json(query(warehouse, path + "?limit=1").andExpect(status().isOk()));
            var second = json(query(warehouse, path + "?limit=1&before=" + first.get("next"))
                    .andExpect(status().isOk()));
            assertThat(items(first))
                    .hasSize(1)
                    .allSatisfy(r -> assertThat(r.get("warehouse_id")).isEqualTo(raw));
            assertThat(items(second))
                    .hasSize(1)
                    .allSatisfy(r -> assertThat(r.get("warehouse_id")).isEqualTo(raw));
            assertThat(second).containsEntry("next", "");
            query(warehouse, path + "?warehouseId=" + finished)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(0)));
        }
        assertThat(items(json(query(warehouse, LOTS).andExpect(status().isOk()))))
                .extracting(r -> r.get("id"))
                .containsExactlyInAnyOrder(resinLot, secondLocal);
        query(warehouse, LOTS + "/" + hiddenLot).andExpect(status().isNotFound());
        query(warehouse, LOTS + "/" + id()).andExpect(status().isNotFound());
        for (String path : List.of(
                LOTS + "?before=" + hiddenLot,
                LOTS + "?sort=warehouse&direction=asc&before=" + hiddenLot,
                LOTS + "?sort=warehouse&direction=desc&before=" + hiddenLot,
                LOTS + "?q=" + number("lots", hiddenLot),
                LEDGER + "?before=" + hiddenLedger,
                LEDGER + "?lotId=" + hiddenLot)) {
            query(warehouse, path).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        }
        for (String direction : List.of("asc", "desc")) {
            String path = LOTS + "?sort=warehouse&direction=" + direction + "&limit=1";
            var first = json(query(warehouse, path).andExpect(status().isOk()));
            var second =
                    json(query(warehouse, path + "&before=" + first.get("next")).andExpect(status().isOk()));
            assertThat(List.of(
                            items(first).getFirst().get("id"),
                            items(second).getFirst().get("id")))
                    .containsExactlyInAnyOrder(resinLot, secondLocal);
            assertThat(second).containsEntry("next", "");
        }
    }

    @Test
    void warehouseSortIsGlobalAndStableAcrossMoreThanOneThousandLots() throws Exception {
        update("UPDATE warehouses SET name='A test store' WHERE tenant_id=? AND id=?", t, raw);
        update("UPDATE warehouses SET name='Z test store' WHERE tenant_id=? AND id=?", t, finished);
        // A shared date exercises the id tie-breaker. Alternating warehouses makes created-time order insufficient.
        update("""
                INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost,created_at)
                SELECT ?||'-lot-'||lpad(g::text,4,'0'),?,'SORT-'||lpad(g::text,4,'0'),?,
                       CASE WHEN g%2=0 THEN ? ELSE ? END,'RELEASED','OPENING','SORT-TEST',0,'2026-01-01'
                FROM generate_series(1,1005) g
                """, t, t, resin, raw, finished);
        var expected = new ArrayList<String>();
        for (int n = 2; n <= 1005; n += 2) expected.add("SORT-%04d".formatted(n));
        for (int n = 1; n <= 1005; n += 2) expected.add("SORT-%04d".formatted(n));

        for (String direction : List.of("asc", "desc")) {
            String path = LOTS + "?q=SORT-&includeEmpty=true&sort=warehouse&direction=" + direction + "&limit=100";
            var actual = new ArrayList<String>();
            String before = "";
            for (int p = 0; p < 11; p++) {
                var page = json(query(admin, path + "&before=" + before).andExpect(status().isOk()));
                for (var lot : items(page)) actual.add((String) lot.get("number"));
                before = (String) page.get("next");
                if (before.isEmpty()) break;
            }
            assertThat(before).isEmpty();
            assertThat(actual).containsExactlyElementsOf(direction.equals("asc") ? expected : expected.reversed());
        }
        query(admin, LOTS + "?sort=unknown").andExpect(status().isConflict());
        query(admin, LOTS + "?sort=warehouse&direction=unknown").andExpect(status().isConflict());
    }

    @Test
    void transferProvenanceCannotBeReadOrSearchedThroughVisibleLotsAndMovements() throws Exception {
        String hiddenLot = lot(resin, finished, "RELEASED", "OPENING", "9", "5");
        String incomingTransfer = transferDraft(warehouse, finished, raw, hiddenLot, "2");
        transfers.post(warehouse, incomingTransfer, id());
        String incomingLot = str(
                row(
                        "SELECT destination_lot_id FROM stock_transfer_lines WHERE tenant_id=? AND transfer_id=?",
                        t,
                        incomingTransfer),
                "destination_lot_id");
        String outgoingTransfer = transferDraft(warehouse, raw, finished, resinLot, "2");
        transfers.post(warehouse, outgoingTransfer, id());
        String hiddenNumber = number("lots", hiddenLot);
        String reference = number("stock_transfers", incomingTransfer);
        query(admin, LOTS + "/" + incomingLot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lot.source_lot").value(hiddenNumber));
        query(admin, LOTS + "/" + resinLot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transferredTo", hasSize(1)));

        restrict(warehouse);
        grant(warehouse, raw);
        var incoming = json(query(warehouse, LOTS + "/" + incomingLot).andExpect(status().isOk()));
        assertThat(incoming.toString()).doesNotContain(hiddenNumber, hiddenLot, reference);
        query(warehouse, LOTS + "/" + incomingLot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lot.number").value(incomingLot))
                .andExpect(jsonPath("$.lot.source_id").doesNotExist())
                .andExpect(jsonPath("$.movements[0].reason").value("TRANSFER_IN"));
        query(warehouse, LOTS + "/" + resinLot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transferredTo", hasSize(0)))
                .andExpect(jsonPath("$.inspections", hasSize(0)));
        for (String path : List.of(
                LOTS + "?q=" + hiddenNumber, LEDGER + "?q=" + hiddenNumber, LEDGER + "?reference=" + reference)) {
            query(warehouse, path).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(0)));
        }
        query(warehouse, LEDGER + "?lotId=" + incomingLot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].lot").value(incomingLot))
                .andExpect(jsonPath("$.items[0].reference").doesNotExist());
    }

    @Test
    void countsExposeOnlyGrantedHeadersAndLinesAndContinueToEnforceRolesAndLicence() throws Exception {
        lot(bottle, finished, "RELEASED", "OPENING", "9", "5");
        var rawCount = new InventoryCommands.Count(raw, null, null, true, "");
        var finishedCount = new InventoryCommands.Count(finished, null, null, false, "");
        String visible = str(counts.start(warehouse, rawCount, id()), "id");
        String hidden = str(counts.start(warehouse, finishedCount, id()), "id");
        restrict(warehouse);
        grant(warehouse, raw);
        query(warehouse, COUNTS)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(visible));
        query(warehouse, COUNTS + "/" + visible)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hidden").value(true))
                .andExpect(jsonPath("$.lines[0].lot_id").value(resinLot))
                .andExpect(jsonPath("$.lines[0].system_qty").doesNotExist())
                .andExpect(jsonPath("$.events", hasSize(0)));
        query(warehouse, COUNTS + "/" + hidden).andExpect(status().isNotFound());
        query(warehouse, COUNTS + "?before=" + hidden)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        restrict(operator);
        grant(operator, raw);
        command(operator, COUNTS, rawCount)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Your role cannot perform this action"));

        update("UPDATE licence_status SET latest_trusted_at=now()+interval '60 days' WHERE tenant_id=?", t);
        query(warehouse, WAREHOUSES)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.licence.readOnly").value(true))
                .andExpect(jsonPath("$.licence.clockWarning").doesNotExist());
        query(warehouse, COUNTS + "/" + visible).andExpect(status().isOk());
        command(warehouse, COUNTS + "/" + visible + "/cancel", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
    }

    private void restrict(Actor user) {
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, user.id());
    }

    private void grant(Actor user, String warehouseId) {
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t,
                user.id(),
                warehouseId);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> response) {
        return (List<Map<String, Object>>) response.get("items");
    }
}
