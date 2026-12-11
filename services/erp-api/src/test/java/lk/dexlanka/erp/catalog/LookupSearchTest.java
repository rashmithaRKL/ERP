package lk.dexlanka.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.ReadAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * EP-1e: {@code GET /api/lookups/partners} and {@code /api/lookups/items}, the search behind the web app's pickers —
 * keyset paging past the 250-row state cap, filters, selected records by id, tenant isolation, role refusal and field
 * visibility.
 */
class LookupSearchTest extends IntegrationTestBase {
    String t;
    Actor admin, sales, finance, quality, warehouse, operator, viewer, maintenance;

    @BeforeEach
    void workspace() {
        t = createTenant("Lookups").id();
        admin = createUser(t, "ADMIN");
        sales = createUser(t, "SALES");
        finance = createUser(t, "FINANCE");
        quality = createUser(t, "QUALITY");
        warehouse = createUser(t, "WAREHOUSE");
        operator = createUser(t, "OPERATOR");
        viewer = createUser(t, "VIEWER");
        maintenance = createUser(t, "MAINTENANCE");
        // 1,000 partners: odd numbers are suppliers, even numbers customers; no. 50, 150, … 950 are inactive.
        update(
                "INSERT INTO partners(id,tenant_id,name,type,active,email) SELECT ?||'-p'||g,?,"
                        + "'Partner '||lpad(g::text,4,'0'),CASE WHEN g%2=0 THEN 'CUSTOMER' ELSE 'SUPPLIER' END,"
                        + "g%100<>50,'p'||g||'@example.test' FROM generate_series(1,1000) g",
                t, t);
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level,active) SELECT ?||'-i'||g,?,"
                        + "'SKU-'||lpad(g::text,4,'0'),'Item '||g,CASE WHEN g%3=0 THEN 'PACKAGING' WHEN g%3=1 THEN "
                        + "'RAW_MATERIAL' ELSE 'FINISHED_GOOD' END,'kg',12.5,0,g<>298 FROM generate_series(1,400) g",
                t, t);
    }

    Map<String, Object> page(Actor actor, String path) throws Exception {
        return json(query(actor, path).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("items");
    }

    static List<Object> names(Map<String, Object> page) {
        return rows(page).stream().map(r -> r.get("name")).toList();
    }

    @Test
    void partnerNumber300IsFoundBySearchAndByPagingPastTheStateCap() throws Exception {
        var found = page(sales, "/api/lookups/partners?q=0300&type=CUSTOMER");
        assertThat(names(found)).containsExactly("Partner 0300");
        assertThat(found.get("next")).isEqualTo("");
        assertThat(names(page(sales, "/api/lookups/partners?q=0300&active=true")))
                .containsExactly("Partner 0300");
        // inactive partners are left out on request
        assertThat(rows(page(sales, "/api/lookups/partners?q=0150&active=true")))
                .isEmpty();

        // Paging through all customers by name reaches no. 300 and every customer exactly once.
        var seen = new ArrayList<Object>();
        String after = "";
        int pages = 0;
        do {
            var p = page(finance, "/api/lookups/partners?type=CUSTOMER&limit=100&after=" + after);
            seen.addAll(names(p));
            after = (String) p.get("next");
            pages++;
        } while (!after.isEmpty());
        assertThat(pages).isEqualTo(5);
        assertThat(seen).hasSize(500).doesNotHaveDuplicates().contains("Partner 0300");
        assertThat(seen.get(149)).isEqualTo("Partner 0300");

        // Search covers e-mail too, and suppliers can be asked for alone.
        assertThat(names(page(quality, "/api/lookups/partners?q=p301@&type=SUPPLIER")))
                .containsExactly("Partner 0301");
        assertThat(rows(page(admin, "/api/lookups/partners?type=SUPPLIER&limit=10")))
                .allSatisfy(r -> assertThat(r).containsEntry("type", "SUPPLIER"))
                .hasSize(10);
    }

    @Test
    void aSelectedRecordIsReturnedByIdWhateverTheFilters() throws Exception {
        // no. 950 is inactive and far beyond the first page; a form that already holds it still shows its name
        var p = page(warehouse, "/api/lookups/partners?id=" + t + "-p950," + t + "-p2&active=true&type=SUPPLIER");
        assertThat(names(p)).containsExactly("Partner 0002", "Partner 0950");
        assertThat(rows(p).getLast()).containsEntry("active", false);
        var i = page(viewer, "/api/lookups/items?id=" + t + "-i298");
        assertThat(rows(i))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .containsEntry("sku", "SKU-0298")
                        .containsEntry("active", false)
                        .containsKeys("uom", "type", "available", "on_hand"));
        query(
                        sales,
                        "/api/lookups/partners?id="
                                + String.join(
                                        ",",
                                        java.util.stream.IntStream.range(0, 51)
                                                .mapToObj(n -> "x" + n)
                                                .toList()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void itemsArePagedBySkuWithTypeAndActiveFilters() throws Exception {
        var first = page(operator, "/api/lookups/items?limit=50");
        assertThat(rows(first)).hasSize(50);
        assertThat(rows(first).getFirst()).containsEntry("sku", "SKU-0001");
        var seen = new ArrayList<Object>();
        String after = "";
        do {
            var p = page(
                    operator, "/api/lookups/items?type=RAW_MATERIAL,PACKAGING&active=true&limit=100&after=" + after);
            rows(p).forEach(r -> {
                assertThat(r.get("type")).isIn("RAW_MATERIAL", "PACKAGING");
                seen.add(r.get("sku"));
            });
            after = (String) p.get("next");
        } while (!after.isEmpty());
        // 134 raw materials + 133 packaging, less SKU-0298 (inactive raw material)
        assertThat(seen)
                .hasSize(266)
                .doesNotHaveDuplicates()
                .contains("SKU-0300")
                .doesNotContain("SKU-0298");
        assertThat(rows(page(operator, "/api/lookups/items?q=sku-0377")))
                .singleElement()
                .satisfies(r -> assertThat(r).containsEntry("name", "Item 377"));
        query(operator, "/api/lookups/items?type=GADGET").andExpect(status().isBadRequest());
        query(operator, "/api/lookups/items?active=maybe").andExpect(status().isBadRequest());
        query(operator, "/api/lookups/items?limit=101").andExpect(status().isConflict());
        query(sales, "/api/lookups/partners?type=EMPLOYEE").andExpect(status().isBadRequest());
    }

    @Test
    void searchIsTenantScoped() throws Exception {
        String other = createTenant("Other lookups").id();
        var stranger = createUser(other, "ADMIN");
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Partner 0300 elsewhere','CUSTOMER')",
                id(),
                other);
        assertThat(names(page(stranger, "/api/lookups/partners?q=Partner"))).containsExactly("Partner 0300 elsewhere");
        assertThat(rows(page(stranger, "/api/lookups/partners?id=" + t + "-p300")))
                .isEmpty();
        assertThat(rows(page(stranger, "/api/lookups/items?q=SKU-0001"))).isEmpty();
        assertThat(rows(page(stranger, "/api/lookups/items?id=" + t + "-i1"))).isEmpty();
        // another workspace's record is no cursor either
        assertThat(rows(page(stranger, "/api/lookups/partners?after=" + t + "-p1")))
                .isEmpty();
        assertThat(names(page(sales, "/api/lookups/partners?q=elsewhere"))).isEmpty();
    }

    @Test
    void partnerSearchIsRefusedToRolesWithoutAPartnerPicker() throws Exception {
        for (var actor : List.of(operator, viewer, maintenance))
            query(actor, "/api/lookups/partners?q=Partner").andExpect(status().isForbidden());
        for (var actor : List.of(admin, sales, finance, quality, warehouse, createUser(t, "PLANNER")))
            query(actor, "/api/lookups/partners?q=Partner").andExpect(status().isOk());
        for (String role : ReadAccess.ROLES)
            assertThat(ReadAccess.allows(role, "/api/lookups/items")).as(role).isTrue();
    }

    @Test
    void itemCostsFollowTheFieldTable() throws Exception {
        var planner = createUser(t, "PLANNER");
        assertThat(rows(page(planner, "/api/lookups/items?q=SKU-0001")).getFirst())
                .containsKeys("standard_cost", "stock_value");
        for (var actor : List.of(operator, viewer, quality))
            assertThat(rows(page(actor, "/api/lookups/items?q=SKU-0001")).getFirst())
                    .containsKey("sku")
                    .doesNotContainKeys("standard_cost", "stock_value");
        // EP-1c credit limits go with customer prices: QUALITY (recall supplier picker) does not see them.
        assertThat(rows(page(quality, "/api/lookups/partners?q=0002")).getFirst())
                .doesNotContainKey("credit_limit");
        assertThat(rows(page(sales, "/api/lookups/partners?q=0002")).getFirst()).containsKey("credit_limit");
    }
}
