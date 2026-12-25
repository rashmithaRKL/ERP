package lk.dexlanka.erp.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.CrossTenantSeeds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * MB-1g, the boundaries the HTTP sweep cannot reach on its own: the role the suite runs as, the V126 shop server
 * credential (a device of A, not a signed-in user), and files (V119 product photos, CSV exports and PDFs) checked for
 * B's names and e-mail addresses as well as its ids. Report PDFs ({@code AssistantReportTest}), the public payment page
 * ({@code PosPaymentsTest}) and companies inside one workspace ({@code CompanyIsolationTest}, {@code
 * CompanyLeakSweepTest}) have their own cross-tenant tests.
 */
class CrossTenantBoundaryTest extends CrossTenantTestBase {
    private static final Set<Integer> REFUSED = Set.of(400, 401, 403, 404, 409, 422);

    @Autowired
    Store store;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    @Test
    void theSuiteRunsAsTheRuntimeRoleWhichRowLevelSecurityBinds() {
        var role = store.db().queryForMap("""
                SELECT current_user::text AS name, rolbypassrls AS bypass, rolsuper AS super
                FROM pg_roles WHERE rolname=current_user""");
        assertThat(role)
                .containsEntry("name", "dexlanka_app")
                .containsEntry("bypass", false)
                .containsEntry("super", false);
        assertThat(store.db()
                        .queryForObject(
                                "SELECT count(*) FROM pg_tables WHERE schemaname=current_schema() AND tableowner=current_user",
                                Long.class))
                .as("tables the runtime role owns (an owner is not bound by RLS without FORCE)")
                .isZero();
    }

    @Test
    void aShopServerCredentialOfAReachesNothingOfB() throws Exception {
        var w = workspaces();
        String bServer = db().queryForObject(
                        "SELECT id FROM shop_servers WHERE tenant_id=? AND status='PAIRED' ORDER BY id LIMIT 1",
                        String.class,
                        w.b());
        String bRegister = db().queryForObject(
                        "SELECT id FROM pos_registers WHERE tenant_id=? ORDER BY code LIMIT 1", String.class, w.b());
        String bCashier = db().queryForObject(
                        "SELECT id FROM users WHERE tenant_id=? AND role='CASHIER' AND active ORDER BY id LIMIT 1",
                        String.class,
                        w.b());
        String bItem =
                db().queryForObject("SELECT id FROM items WHERE tenant_id=? ORDER BY sku LIMIT 1", String.class, w.b());
        String serverRow = "SELECT status,last_heartbeat_at,last_address,version,paired_host FROM shop_servers"
                + " WHERE tenant_id=? AND id=?";
        var bServerBefore = db().queryForMap(serverRow, w.b(), bServer);
        Set<String> bIds = idsOf(w.b());

        var created = json(command(
                        w.attacker(),
                        "/api/pos/shop-servers",
                        Map.of(
                                "name",
                                "Attacker shop server",
                                "siteId",
                                w.attackers().plant()))
                .andExpect(status().isOk()));
        String aServer = str(created, "id");
        String credential = str(
                json(edge(
                                "POST",
                                "/pair",
                                null,
                                Map.of("pairingCode", str(created, "pairing_code"), "version", "0.1.0", "host", "A-PC"))
                        .andExpect(status().isOk())),
                "credential");
        String secret = CrossTenantSeeds.parts(credential)[2];
        drain(w.b());
        var before = fingerprint(w.b());

        // A's own device works: the refusals below are about B, not a broken credential.
        edge("POST", "/heartbeat", credential, beat()).andExpect(status().isOk());

        var failures = new ArrayList<String>();
        var aimed = new LinkedHashMap<String, Object[]>();
        aimed.put("GET /pack?registerId=" + bRegister, new Object[] {"GET", "/pack?registerId=" + bRegister, null});
        aimed.put("POST /blocks", new Object[] {"POST", "/blocks", Map.of("registerId", bRegister)});
        aimed.put("POST /sales", new Object[] {"POST", "/sales", forward(bRegister, bCashier, bItem)});
        for (var aim : aimed.entrySet()) {
            var call = aim.getValue();
            var r = answer(edge((String) call[0], (String) call[1], credential, call[2]));
            if (!REFUSED.contains(r.getStatus()))
                failures.add(aim.getKey() + " with A's credential -> " + r.getStatus());
            var leaked = leaked(body(r), bIds, bRegister + " " + bCashier + " " + bItem);
            if (!leaked.isEmpty()) failures.add(aim.getKey() + " leaks " + leaked);
        }

        // Credentials that name B (its workspace, its shop server or both) with A's secret are unknown.
        var forged = List.of(
                CrossTenantSeeds.credential(w.b(), aServer, secret),
                CrossTenantSeeds.credential(w.b(), bServer, secret),
                CrossTenantSeeds.credential(w.a(), bServer, secret));
        for (String token : forged) {
            for (var call : List.of(
                    new Object[] {"POST", "/heartbeat", beat()},
                    new Object[] {"GET", "/pack?registerId=" + bRegister, null},
                    new Object[] {"POST", "/blocks", Map.of("registerId", bRegister)},
                    new Object[] {"POST", "/syncs", Map.of("run", "cross-tenant-run", "sent", 0, "refused", 0)})) {
                var r = answer(edge((String) call[0], (String) call[1], token, call[2]));
                if (r.getStatus() != 401) failures.add(call[0] + " " + call[1] + " forged -> " + r.getStatus());
            }
        }
        // Every edge mapping is one of the calls above (a new one must be added here).
        var edgeRoutes = new java.util.TreeSet<String>();
        mappings.getHandlerMethods()
                .forEach((info, method) -> info.getPatternValues().stream()
                        .filter(p -> p.startsWith("/edge-api/"))
                        .forEach(p -> info.getMethodsCondition().getMethods().stream()
                                .map(RequestMethod::name)
                                .forEach(m -> edgeRoutes.add(m + " " + p))));
        assertThat(edgeRoutes)
                .containsExactlyInAnyOrder(
                        "POST /edge-api/v1/pair",
                        "POST /edge-api/v1/heartbeat",
                        "GET /edge-api/v1/pack",
                        "POST /edge-api/v1/blocks",
                        "POST /edge-api/v1/sales",
                        "POST /edge-api/v1/syncs");

        assertThat(failures).isEmpty();
        drain(w.b());
        assertThat(fingerprint(w.b())).isEqualTo(before);
        assertThat(db().queryForMap(serverRow, w.b(), bServer)).isEqualTo(bServerBefore);
    }

    @Test
    void bsPhotosExportsAndDocumentsCannotBeDownloadedOrChangedByA() throws Exception {
        var w = workspaces();
        String item = db().queryForObject(
                        "SELECT item_id FROM item_images WHERE tenant_id=? AND image IS NOT NULL ORDER BY item_id LIMIT 1",
                        String.class,
                        w.b());
        String photo = "SELECT sha256,version FROM item_images WHERE tenant_id=? AND item_id=?";
        var photoBefore = db().queryForMap(photo, w.b(), item);
        var own = mvc.perform(get("/api/items/" + item + "/image").with(as(w.victim())))
                .andReturn()
                .getResponse();
        assertThat(own.getStatus()).isEqualTo(200);
        assertThat(own.getContentAsByteArray()).isNotEmpty();

        // No photo, no ETag (a 304 would confirm the photo exists), whatever the size or cache headers.
        for (String query : List.of("", "?size=thumb", "?size=full&v=1")) {
            var r = mvc.perform(get("/api/items/" + item + "/image" + query)
                            .header("If-None-Match", "*")
                            .with(as(w.attacker())))
                    .andReturn()
                    .getResponse();
            assertThat(r.getStatus()).as("photo " + query).isEqualTo(404);
            assertThat(r.getHeader("ETag")).isNull();
            assertThat(String.valueOf(r.getContentType())).doesNotStartWith("image/");
        }
        Object version = photoBefore.get("version");
        command(w.attacker(), "/api/items/" + item + "/image/remove", Map.of("version", version))
                .andExpect(status().isNotFound());
        command(
                        w.attacker(),
                        "/api/items/" + item + "/image",
                        Map.of("image", "data:image/png;base64,iVBORw0KGgo=", "version", version))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isIn(400, 404));
        assertThat(db().queryForMap(photo, w.b(), item)).isEqualTo(photoBefore);

        // Every export, template, statement and PDF without a path variable, as A: nothing that only B has.
        var markers = markersOf(w.b());
        Set<String> bIds = idsOf(w.b());
        // A's own audit trail records A's refused attempts (the HTTP sweep sends B's ids): those ids are A's own data.
        String ownTrail = String.join(
                " ", db().queryForList("SELECT x::text FROM audit_events x WHERE tenant_id=?", String.class, w.a()));
        var failures = new ArrayList<String>();
        int files = 0;
        for (var info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/") || pattern.contains("{")) continue;
                if (!pattern.matches(".*(export|pdf|template|statement|download|backup).*")) continue;
                if (!info.getMethodsCondition().getMethods().contains(RequestMethod.GET)) continue;
                files++;
                var r = mvc.perform(
                                get(pattern + "?from=2000-01-01&to=2100-12-31").with(as(w.attacker())))
                        .andReturn()
                        .getResponse();
                if (r.getStatus() >= 500) failures.add(pattern + " -> " + r.getStatus());
                String text = body(r).toLowerCase(Locale.ROOT);
                for (String marker : markers) if (text.contains(marker)) failures.add(pattern + " carries " + marker);
                var leaked = leaked(text, bIds, ownTrail);
                if (!leaked.isEmpty()) failures.add(pattern + " leaks " + leaked);
            }
        }
        assertThat(files).as("file routes checked").isGreaterThan(10);
        assertThat(failures).isEmpty();
    }

    @Test
    void aWorkspaceSwitchReachesOnlyThePersonsOwnMembershipsAndCarriesNothingAcross() throws Exception {
        var w = workspaces();
        Set<String> bIds = idsOf(w.b());
        String password = "Cross-tenant-switch-2026!";
        var planner = createUser(w.a(), "PLANNER", password);
        String person = str(row("SELECT person_id FROM users WHERE id=?", planner.id()), "person_id");
        var session = login(planner.email(), password);

        // B is not one of the person's workspaces: not listed, not reachable, and the session stays in A.
        command(session, "/api/auth/workspace", Map.of("workspace", w.b())).andExpect(status().isNotFound());
        for (String path : List.of("/api/auth/me", "/api/auth/workspaces", "/api/auth/sessions")) {
            String body = mvc.perform(get(path).session(session))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            assertThat(leaked(body, bIds, null)).as(path).isEmpty();
        }
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.tenant.id").value(w.a()));

        // A second membership (what an accepted invitation creates): the switch moves the whole session there, and
        // the new workspace's answers carry nothing of A's (other than the person's own membership) or of B's.
        var target = createTenant("Cross-tenant switch target");
        String member = id();
        update(
                "INSERT INTO users(id,tenant_id,email,name,password_hash,role,person_id)"
                        + " SELECT ?,?,email,name,'x','PLANNER',id FROM persons WHERE id=?",
                member,
                target.id(),
                person);
        command(session, "/api/auth/workspace", Map.of("workspace", target.id()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.tenant.id").value(target.id()))
                .andExpect(jsonPath("$.id").value(member));
        var aIds = new java.util.HashSet<>(idsOf(w.a()));
        aIds.removeAll(Set.of(w.a().toLowerCase(Locale.ROOT), planner.id().toLowerCase(Locale.ROOT)));
        for (String path : List.of("/api/items", "/api/state?days=7", "/api/warehouses", "/api/customers")) {
            var r = mvc.perform(get(path).session(session)).andReturn().getResponse();
            assertThat(r.getStatus()).as(path).isLessThan(500);
            assertThat(leaked(body(r), aIds, null))
                    .as(path + " carries A's objects")
                    .isEmpty();
            assertThat(leaked(body(r), bIds, null))
                    .as(path + " carries B's objects")
                    .isEmpty();
        }
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions edge(String method, String path, String credential, Object body) throws Exception {
        var request = method.equals("GET")
                ? MockMvcRequestBuilders.get("/edge-api/v1" + path)
                : MockMvcRequestBuilders.post("/edge-api/v1" + path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(body));
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        return mvc.perform(request);
    }

    private static MockHttpServletResponse answer(ResultActions result) {
        return result.andReturn().getResponse();
    }

    private static String body(MockHttpServletResponse r) {
        try {
            return r.getContentAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static Map<String, Object> beat() {
        return Map.of("version", "0.1.0", "queued", 0);
    }

    /** One offline sale for B's register, taken by B's cashier, of B's item: a well-formed forward. */
    private static Map<String, Object> forward(String register, String cashier, String item) {
        var sale = new LinkedHashMap<String, Object>();
        sale.put("registerId", register);
        sale.put("sessionId", "cross-tenant-session");
        sale.put("blockId", "cross-tenant-block");
        sale.put("deviceId", "cross-tenant-device");
        sale.put("offlineNo", 1);
        sale.put("number", "FRONT-O-000001");
        sale.put("soldAt", "2026-12-25T10:00:00+05:30");
        sale.put("packVersion", "1");
        sale.put("cart", Map.of("lines", List.of(Map.of("itemId", item, "quantity", 1, "unitPrice", 100))));
        sale.put("packPrices", List.of(100));
        sale.put("tenders", List.of(Map.of("methodId", "cross-tenant-cash", "amount", 100)));
        sale.put("expectedTotal", 100);
        return Map.of("run", "cross-tenant-run", "cashierId", cashier, "key", "cross-tenant-key-0001", "sale", sale);
    }
}
