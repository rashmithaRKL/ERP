package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.RoutingTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * MB-28a scenario F, generated against the real controller mappings: the primary company (A) holds a released and
 * scheduled manufacturing order on shared work centers, stock, sales and purchase orders, a customer receipt, a supplier
 * payment and a manual journal. An administrator of both companies working in a second, empty company (B) then calls
 * every {@code GET} endpoint of the API: without path variables (with and without the usual filters: a date range, the
 * shared customer, supplier, material, work center and warehouse), and with each path variable set to the id of one of
 * A's documents. No response may contain the id or number of any row A owns (any table with {@code company_id}), and no
 * read may fail with a server error. A new endpoint is covered without changing this test.
 */
class CompanyLeakSweepTest extends RoutingTestBase {
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void noReadOfAnotherCompanyShowsItsDocuments() throws Exception {
        primaryCompanyDocuments();
        String companyB = str(
                json(command(admin, "/api/admin/companies", Map.of("code", "EXPORT", "name", "Export (Pvt) Ltd"))
                        .andExpect(status().isOk())),
                "id");
        Actor b = admin.inCompany(companyB, "ADMIN");
        // B has a document of its own, so its lists are not trivially empty.
        command(b, "/api/sales/orders", salesOrder()).andExpect(status().isOk());

        var owned = ownedByA();
        assertThat(owned).as("identifiers of A's rows").hasSizeGreaterThan(40);
        var roots = rootIdsOfA();
        assertThat(roots).hasSizeGreaterThanOrEqualTo(8);

        // The usual filters (unknown ones are ignored): a date range around today, the shared customer, supplier,
        // material, work center and warehouse, so statements, reports and per-partner views are read too.
        String filters = "?from=" + LocalDate.now().minusDays(60) + "&to="
                + LocalDate.now().plusDays(30) + "&asOf="
                + LocalDate.now() + "&date=" + LocalDate.now() + "&customerId=" + customer + "&supplierId=" + supplier
                + "&itemId=" + resin + "&machineId=" + bm1 + "&machine=" + bm1 + "&warehouseId="
                + tenant.rawWarehouse() + "&status=all&limit=50";
        var leaks = new ArrayList<String>();
        var errors = new ArrayList<String>();
        int calls = 0;
        for (String pattern : readMappings()) {
            var variables = VARIABLE.matcher(pattern).results().count();
            List<String> paths = new ArrayList<>();
            if (variables == 0) {
                paths.add(pattern);
                paths.add(pattern + filters);
            } else if (variables == 1)
                for (String id : roots) paths.add(VARIABLE.matcher(pattern).replaceAll(id) + filters);
            else continue;
            for (String path : paths) {
                var response = mvc.perform(get(path).with(as(b))).andReturn().getResponse();
                calls++;
                int code = response.getStatus();
                if (code >= 500) errors.add(pattern + " -> " + code + " " + response.getContentAsString());
                if (code >= 300) continue;
                String body = response.getContentAsString();
                for (var e : owned.entrySet())
                    if (body.contains(e.getKey())) leaks.add(path + " shows " + e.getValue() + " " + e.getKey());
            }
        }
        assertThat(calls).as("reads made in company B").isGreaterThan(500);
        assertThat(errors).as("reads in company B that fail").isEmpty();
        assertThat(leaks).as("reads in company B that show company A's rows").isEmpty();

        // The primary company still sees its own documents.
        assertThat(query(admin, "/api/state").andReturn().getResponse().getContentAsString())
                .contains(roots.getFirst());
    }

    /** A's documents: a released, routed and published order, stock, orders, money and a manual journal. */
    private void primaryCompanyDocuments() throws Exception {
        approvedRouting(bottle, "R1", op(10, "Blow", bm1), op(20, "Pack", pk1));
        releasedOrder("1000", bm1, "HIGH");
        String run = str(json(command(planner, "/api/schedule/runs", Map.of()).andExpect(status().isOk())), "id");
        command(planner, "/api/schedule/runs/" + run + "/publish", null).andExpect(status().isOk());
        String customer = id();
        String supplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Shared customer','CUSTOMER'),(?,?,'Shared supplier','SUPPLIER')",
                customer,
                t,
                supplier,
                t);
        this.customer = customer;
        this.supplier = supplier;
        command(admin, "/api/sales/orders", salesOrder()).andExpect(status().isOk());
        command(
                        admin,
                        "/api/purchases/orders",
                        Map.of(
                                "supplierId",
                                supplier,
                                "dueDate",
                                Store.today().plusDays(10).toString(),
                                "lines",
                                List.of(Map.of("itemId", resin, "quantity", 20, "unitCost", 5))))
                .andExpect(status().isOk());
        command(
                        admin,
                        "/api/receivables/receipts",
                        Map.of(
                                "customerId",
                                customer,
                                "receiptDate",
                                Store.today().toString(),
                                "amount",
                                2500,
                                "method",
                                "BANK_TRANSFER"))
                .andExpect(status().isOk());
        command(
                        admin,
                        "/api/payables/payments",
                        Map.of(
                                "supplierId",
                                supplier,
                                "paymentDate",
                                Store.today().toString(),
                                "amount",
                                750,
                                "method",
                                "BANK_TRANSFER",
                                "allocations",
                                List.of()))
                .andExpect(status().isOk());
        command(
                        admin,
                        "/api/accounting/journals",
                        Map.of(
                                "postingDate",
                                Store.today().toString(),
                                "narration",
                                "Primary company journal",
                                "lines",
                                List.of(
                                        Map.of("account", "CASH", "debit", 50),
                                        Map.of("account", "BANK", "credit", 50))))
                .andExpect(status().isOk());
    }

    private String customer;
    private String supplier;

    private Map<String, Object> salesOrder() {
        return Map.of(
                "customerId",
                customer,
                "dueDate",
                LocalDate.now().plusDays(10).toString(),
                "lines",
                List.of(Map.of("productId", bottle, "quantity", 5, "unitPrice", 100)));
    }

    /** Every id and document number of a row of A in a table with {@code company_id}, with its table. */
    private Map<String, String> ownedByA() {
        var out = new LinkedHashMap<String, String>();
        for (var table : rows("""
                SELECT c.table_name,
                       EXISTS (SELECT 1 FROM information_schema.columns x WHERE x.table_schema='public'
                               AND x.table_name=c.table_name AND x.column_name='id') AS has_id,
                       EXISTS (SELECT 1 FROM information_schema.columns x WHERE x.table_schema='public'
                               AND x.table_name=c.table_name AND x.column_name='number') AS has_number
                FROM information_schema.columns c
                WHERE c.table_schema='public' AND c.column_name='company_id'
                  AND c.table_name NOT IN ('companies','company_memberships')
                ORDER BY c.table_name""")) {
            String name = str(table, "table_name");
            for (String column : List.of("id", "number")) {
                if (!Boolean.TRUE.equals(table.get("has_" + column))) continue;
                for (var r : rows(
                        "SELECT " + column + "::text AS v FROM " + name + " WHERE tenant_id=? AND company_id=?", t, t))
                    if (r.get("v") != null && str(r, "v").length() >= 8) out.put(str(r, "v"), name + "." + column);
            }
        }
        return out;
    }

    /** One id of each kind of A's documents, to put into every path variable. */
    private List<String> rootIdsOfA() {
        var ids = new TreeSet<String>();
        for (String table : List.of(
                "manufacturing_orders",
                "mo_operations",
                "sales_orders",
                "purchase_orders",
                "lots",
                "customer_receipts",
                "supplier_payments",
                "manual_journals",
                "journal_entries",
                "audit_events"))
            for (var r :
                    rows("SELECT id FROM " + table + " WHERE tenant_id=? AND company_id=? ORDER BY id LIMIT 1", t, t))
                ids.add(str(r, "id"));
        var out = new ArrayList<String>();
        // The order first: the primary company's own snapshot must contain it (checked at the end).
        out.add(str(row("SELECT id FROM manufacturing_orders WHERE tenant_id=? LIMIT 1", t), "id"));
        for (String id : ids) if (!out.contains(id)) out.add(id);
        return out;
    }

    /** Every {@code /api} mapping that answers GET, except the platform operator console. */
    private List<String> readMappings() {
        var reads = new TreeSet<String>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            var methods = info.getMethodsCondition().getMethods();
            if (!methods.isEmpty() && !methods.contains(RequestMethod.GET)) return;
            for (String pattern : info.getPatternValues())
                if (pattern.startsWith("/api/") && !pattern.startsWith("/api/operator/")) reads.add(pattern);
        });
        return List.copyOf(reads);
    }
}
