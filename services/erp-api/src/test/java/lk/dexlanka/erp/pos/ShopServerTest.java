package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.edge.CloudLink;
import lk.dexlanka.erp.edge.EdgeService;
import lk.dexlanka.erp.edge.EdgeSettings;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V126 hybrid shop server, cloud side and an in-process shop server: the pairing code works once and only hashes are
 * stored; the device credential opens only {@code /edge-api/v1} of its own shop and revoking it stops sync; sales the
 * shop server took while the cloud was unreachable are forwarded in the order received, with the tills' keys, into
 * the V123 import, and a replay adds nothing; two tills cannot claim the same unit code; a silent shop server is marked
 * offline with an outbox event and an attention row; the demo shop server.
 */
class ShopServerTest extends PosTestSupport {
    static final String DEVICE = "till-front-0001";
    static final String OTHER_DEVICE = "till-front-0002";

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ShopServerService servers;

    @Autowired
    ShopServerDemoSeed demoSeed;

    @Autowired
    ApplicationContext context;

    @TempDir
    Path data;

    @BeforeEach
    void freshEdge() {
        // The edge_* tables belong to the shop-server mode of an installation (no workspace column): this class only.
        for (String table : List.of(
                "edge_unit_claims",
                "edge_sales",
                "edge_device_blocks",
                "edge_registers",
                "edge_sessions",
                "edge_sync_runs",
                "edge_link")) owner().update("DELETE FROM " + table);
    }

    Map<String, Object> create(String name) throws Exception {
        return ok(admin, "/api/pos/shop-servers", new ShopServerCommands.Create(name, t.plant()));
    }

    ResultActions edge(String method, String path, String credential, Object body) throws Exception {
        var request = method.equals("GET")
                ? MockMvcRequestBuilders.get("/edge-api/v1" + path)
                : MockMvcRequestBuilders.post("/edge-api/v1" + path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(body));
        if (credential != null) request.header("Authorization", "Bearer " + credential);
        return mvc.perform(request);
    }

    String pair(String code) throws Exception {
        return str(
                json(edge("POST", "/pair", null, new ShopServerCommands.Pair(code, "0.1.0", "FRONT-PC"))
                        .andExpect(status().isOk())),
                "credential");
    }

    static ShopServerCommands.Heartbeat beat() {
        return new ShopServerCommands.Heartbeat("0.1.0", 0, null, null);
    }

    // ------------------------------------------------------------------ pairing and the credential

    @Test
    void thePairingCodeWorksOnceOnlyHashesAreKeptAndRevokingStopsSync() throws Exception {
        command(manager, "/api/pos/shop-servers", new ShopServerCommands.Create("Front", t.plant()))
                .andExpect(status().isForbidden());
        var created = json(command(
                        admin,
                        "/api/pos/shop-servers",
                        new ShopServerCommands.Create("Front shop server", t.plant()),
                        "shop-server-create-1")
                .andExpect(status().isOk()));
        String code = str(created, "pairing_code");
        String id = str(created, "id");
        assertThat(code).startsWith(ShopServerService.PAIRING_PREFIX);
        assertThat(created).containsEntry("status", "PENDING").containsEntry("site_id", t.plant());
        // A replay of the request does not show the code again.
        assertThat(json(command(
                                admin,
                                "/api/pos/shop-servers",
                                new ShopServerCommands.Create("Front shop server", t.plant()),
                                "shop-server-create-1")
                        .andExpect(status().isOk())))
                .containsEntry("id", id)
                .containsEntry("pairing_code", null);
        // One shop server per site.
        command(admin, "/api/pos/shop-servers", new ShopServerCommands.Create("Second", t.plant()))
                .andExpect(status().isConflict());

        String secret = ShopServerService.parse(ShopServerService.PAIRING_PREFIX, code)[2];
        var row = row("SELECT * FROM shop_servers WHERE tenant_id=? AND id=?", t.id(), id);
        assertThat(row.get("pairing_hash")).isEqualTo(Store.sha256(secret));
        assertThat(row.get("credential_hash")).isNull();
        assertThat(count(
                        "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND response::text LIKE ?",
                        t.id(),
                        "%" + secret + "%"))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND (detail LIKE ? OR changes::text LIKE ?)",
                        t.id(),
                        "%" + secret + "%",
                        "%" + secret + "%"))
                .isZero();

        String credential = pair(code);
        assertThat(credential).startsWith(ShopServerService.CREDENTIAL_PREFIX);
        String credentialSecret = ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, credential)[2];
        row = row("SELECT * FROM shop_servers WHERE tenant_id=? AND id=?", t.id(), id);
        assertThat(row)
                .containsEntry("status", "PAIRED")
                .containsEntry("pairing_hash", null)
                .containsEntry("paired_host", "FRONT-PC")
                .containsEntry("connectivity", "ONLINE");
        assertThat(row.get("credential_hash")).isEqualTo(Store.sha256(credentialSecret));
        assertThat(row.toString()).doesNotContain(credentialSecret);
        // The code works once.
        edge("POST", "/pair", null, new ShopServerCommands.Pair(code, "0.1.0", "OTHER-PC"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PAIRING_CODE_INVALID"));

        edge("POST", "/heartbeat", credential, beat())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registers[0].id").value(register))
                .andExpect(jsonPath("$.update_required").value(false));
        edge("POST", "/heartbeat", credential.substring(0, credential.length() - 2) + "xx", beat())
                .andExpect(status().isUnauthorized());
        edge("POST", "/heartbeat", null, beat()).andExpect(status().isUnauthorized());
        var block = json(edge("POST", "/blocks", credential, new ShopServerCommands.Block(register))
                .andExpect(status().isOk()));
        assertThat(((Number) block.get("last_no")).longValue() - ((Number) block.get("first_no")).longValue() + 1)
                .isEqualTo(ShopServerEdgeService.BLOCK_SIZE);

        // Revoking: the credential stops working at once and the shop server's blocks are retired.
        ok(admin, "/api/pos/shop-servers/" + id + "/revoke", new ShopServerCommands.Revoke("PC stolen"));
        edge("POST", "/heartbeat", credential, beat())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SHOP_SERVER_REVOKED"));
        edge("GET", "/pack?registerId=" + register, credential, null).andExpect(status().isUnauthorized());
        assertThat(str(
                        row(
                                "SELECT status FROM pos_offline_blocks WHERE tenant_id=? AND id=?",
                                t.id(),
                                block.get("id")),
                        "status"))
                .isEqualTo("RETIRED");
        assertThat(rows(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND entity_id=? ORDER BY created_at",
                        t.id(),
                        id))
                .extracting(r -> r.get("action"))
                .contains("SHOP_SERVER_CREATED", "SHOP_SERVER_PAIRED", "SHOP_SERVER_REVOKED");
        // A revoked row stays revoked.
        assertThatThrownBy(() -> update(
                        "UPDATE shop_servers SET status='PAIRED',credential_hash=? WHERE id=?", Store.sha256("x"), id))
                .rootCause()
                .hasMessageContaining("is revoked");
    }

    @Test
    void theCredentialOpensOnlyTheEdgeApiOfItsOwnShop() throws Exception {
        var created = create("Front shop server");
        String id = str(created, "id");
        // A new code replaces the first one.
        String fresh = code(id);
        edge("POST", "/pair", null, new ShopServerCommands.Pair(str(created, "pairing_code"), "0.1.0", null))
                .andExpect(status().isUnauthorized());
        String credential = pair(fresh);
        command(admin, "/api/pos/shop-servers/" + id + "/pairing-code", new ShopServerCommands.PairingCode(null))
                .andExpect(status().isConflict());
        // Nothing under /api: no session, so the workspace's API answers 401 to the bearer credential.
        mvc.perform(MockMvcRequestBuilders.get("/api/pos/registers").header("Authorization", "Bearer " + credential))
                .andExpect(status().isUnauthorized());
        mvc.perform(MockMvcRequestBuilders.get("/api/state?days=14").header("Authorization", "Bearer " + credential))
                .andExpect(status().isUnauthorized());
        // Another workspace's register is not this shop's.
        var other = createTenant("Other shop");
        var otherAdmin = createUser(other.id(), "SALES");
        String otherRegister = str(ok(otherAdmin, "/api/pos/registers", registerCommandFor(other, "OT")), "id");
        edge("GET", "/pack?registerId=" + otherRegister, credential, null).andExpect(status().isNotFound());
        edge("POST", "/blocks", credential, new ShopServerCommands.Block(otherRegister))
                .andExpect(status().isNotFound());
        // The credential names its workspace: pointed at another one, it is unknown there.
        String secret = ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, credential)[2];
        String forged = ShopServerService.token(ShopServerService.CREDENTIAL_PREFIX, other.id(), id, secret);
        edge("POST", "/heartbeat", forged, beat()).andExpect(status().isUnauthorized());
        // Outside /edge-api/v1 nothing answers under the prefix.
        mvc.perform(MockMvcRequestBuilders.get("/edge-api/v2/pack").header("Authorization", "Bearer " + credential))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isIn(401, 403, 404));
        edge("GET", "/pack?registerId=" + register, credential, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.register.id").value(register))
                .andExpect(jsonPath("$.session.cashier_id").value(cashier.id()));
    }

    /** A fresh pairing code for a pending shop server (the create answer's code is gone by now). */
    private String code(String id) throws Exception {
        return str(
                ok(admin, "/api/pos/shop-servers/" + id + "/pairing-code", new ShopServerCommands.PairingCode(null)),
                "pairing_code");
    }

    private static PosCommands.Register registerCommandFor(TestTenant tenant, String code) {
        return new PosCommands.Register(
                code,
                "Front counter " + code,
                tenant.finishedWarehouse(),
                code,
                "80",
                "Header",
                "Footer",
                true,
                bd("10"),
                false,
                bd("500"),
                bd("10000"),
                true);
    }

    // ------------------------------------------------------------------ an in-process shop server

    /** {@link CloudLink} into this application's own {@code /edge-api/v1} (one JVM); {@code reachable} cuts the line. */
    static final class LocalCloud implements CloudLink {
        private final MockMvc mvc;
        private final ObjectMapper json;
        volatile boolean reachable = true;

        LocalCloud(MockMvc mvc, ObjectMapper json) {
            this.mvc = mvc;
            this.json = json;
        }

        private JsonNode call(String method, String path, String credential, JsonNode body) {
            if (!reachable) throw new CloudException(0, "CLOUD_UNREACHABLE", "test: the line is cut");
            try {
                var request = method.equals("GET")
                        ? MockMvcRequestBuilders.get("/edge-api/v1" + path)
                        : MockMvcRequestBuilders.post("/edge-api/v1" + path)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body.toString());
                if (credential != null) request.header("Authorization", "Bearer " + credential);
                var response = mvc.perform(request).andReturn().getResponse();
                String text = response.getContentAsString(StandardCharsets.UTF_8);
                JsonNode answer = text.isBlank() ? json.createObjectNode() : json.readTree(text);
                if (response.getStatus() >= 400)
                    throw new CloudException(
                            response.getStatus(),
                            answer.path("code").asText("HTTP"),
                            answer.path("detail").asText());
                return answer;
            } catch (CloudException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public JsonNode pair(JsonNode body) {
            return call("POST", "/pair", null, body);
        }

        @Override
        public JsonNode heartbeat(String credential, JsonNode body) {
            return call("POST", "/heartbeat", credential, body);
        }

        @Override
        public JsonNode pack(String credential, String registerId) {
            return call("GET", "/pack?registerId=" + registerId, credential, null);
        }

        @Override
        public JsonNode block(String credential, String registerId) {
            return call("POST", "/blocks", credential, json.createObjectNode().put("registerId", registerId));
        }

        @Override
        public JsonNode forward(String credential, JsonNode body) {
            return call("POST", "/sales", credential, body);
        }

        @Override
        public JsonNode finish(String credential, JsonNode body) {
            return call("POST", "/syncs", credential, body);
        }
    }

    record Shop(EdgeService edge, LocalCloud cloud, String id) {}

    /** A shop server paired with this workspace's site, its packs and block downloaded. */
    Shop shop() throws Exception {
        var created = create("Front shop server");
        var cloud = new LocalCloud(mvc, objectMapper);
        var settings = new EdgeSettings(URI.create("http://localhost"), str(created, "pairing_code"), data, "0.1.0");
        var edge = new EdgeService(settings, cloud, s.db(), objectMapper, transactions);
        assertThat(edge.pair()).isTrue();
        edge.heartbeat();
        edge.refreshPacks();
        return new Shop(edge, cloud, str(created, "id"));
    }

    static String now() {
        return OffsetDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    JsonNode bottles(String block, String device, long no) {
        var sale = new PosOfflineCommands.Sale(
                register,
                session,
                block,
                device,
                no,
                "FC-O-" + String.format("%06d", no),
                now(),
                "pack-v1",
                cart(null, line(bottle, "2")),
                List.of(bd("30")),
                List.of(cash("100")),
                bd("60"));
        return objectMapper.valueToTree(sale);
    }

    EdgeService.User till(Actor a) {
        return new EdgeService.User(a.id(), a.name(), a.role());
    }

    @Test
    void salesTakenWhileTheCloudWasUnreachableAreForwardedInOrderOnceEach() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var shop = shop();
        var edge = shop.edge();
        assertThat(edge.online()).isTrue();
        assertThat(Path.of(data.toString(), "credential")).exists();

        shop.cloud().reachable = false;
        edge.heartbeat();
        assertThat(edge.state()).isEqualTo("OFFLINE");
        var block = edge.tillBlock(till(cashier), register, DEVICE);
        long first = ((Number) block.get("first_no")).longValue();
        assertThat(((Number) block.get("last_no")).longValue() - first + 1).isEqualTo(100);
        var pack = edge.tillPack(till(cashier), register, DEVICE);
        assertThat(((Map<?, ?>) pack.get("session")).get("id")).isEqualTo(session);
        assertThat(((Map<?, ?>) pack.get("session")).containsKey("cashier_id")).isFalse();
        assertThat(((Number) ((Map<?, ?>) pack.get("block")).get("first_no")).longValue())
                .isEqualTo(first);
        assertThat(((Map<?, ?>) pack.get("shop_server")).get("cloud")).isEqualTo("OFFLINE");
        // The manager has no shift on the register: no pack session, no numbers.
        assertThat(edge.tillPack(till(manager), register, OTHER_DEVICE).get("session"))
                .isNull();
        assertThatThrownBy(() -> edge.tillBlock(till(manager), register, OTHER_DEVICE))
                .isInstanceOfSatisfying(
                        EdgeService.EdgeProblem.class, e -> assertThat(e.code()).isEqualTo("NO_SHIFT"));

        String blockId = str(block, "id");
        // Received out of number order: forwarded in the order received.
        var second = edge.tillSale(till(cashier), "edge-sale-0002", bottles(blockId, DEVICE, first + 1));
        var one = bottles(blockId, DEVICE, first);
        var firstSale = edge.tillSale(till(cashier), "edge-sale-0001", one);
        assertThat(second).containsEntry("status", "QUEUED");
        assertThat(firstSale).containsEntry("status", "QUEUED");
        // A repeat with the same key is the same sale; the same number with another key is refused.
        assertThat(edge.tillSale(till(cashier), "edge-sale-0001", one).get("id"))
                .isEqualTo(firstSale.get("id"));
        assertThatThrownBy(() -> edge.tillSale(till(cashier), "edge-sale-0003", bottles(blockId, DEVICE, first)))
                .isInstanceOfSatisfying(
                        EdgeService.EdgeProblem.class, e -> assertThat(e.code()).isEqualTo("OFFLINE_NUMBER_USED"));
        // Numbers outside the part handed to this device are refused.
        assertThatThrownBy(() -> edge.tillSale(till(cashier), "edge-sale-0004", bottles(blockId, DEVICE, first + 150)))
                .isInstanceOfSatisfying(
                        EdgeService.EdgeProblem.class, e -> assertThat(e.code()).isEqualTo("OUTSIDE_RANGE"));
        assertThat(count("SELECT count(*) FROM edge_sales WHERE status='QUEUED'"))
                .isEqualTo(2);
        // Shop-wide stock: 4 bottles sold since the pack.
        var item = list(edge.tillPack(till(cashier), register, DEVICE), "items").stream()
                .filter(i -> bottle.equals(i.get("item_id")) && "pcs".equals(i.get("unit")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(item.get("available"))).isEqualByComparingTo("96");
        assertThat(count("SELECT count(*) FROM pos_offline_sales WHERE tenant_id=?", t.id()))
                .isZero();

        shop.cloud().reachable = true;
        edge.heartbeat();
        assertThat(edge.state()).isEqualTo("ONLINE");
        var run = edge.forward(Duration.ofSeconds(30));
        assertThat(run.sent()).isEqualTo(2);
        assertThat(run.refused()).isZero();
        assertThat(run.summary()).isEqualTo("2 offline sales synced");
        assertThat(rows(
                        "SELECT number,status,review_status FROM pos_offline_sales WHERE tenant_id=? ORDER BY received_at",
                        t.id()))
                .extracting(r -> r.get("number") + " " + r.get("status") + " " + r.get("review_status"))
                .containsExactly(
                        "FC-O-" + String.format("%06d", first + 1) + " POSTED NONE",
                        "FC-O-" + String.format("%06d", first) + " POSTED NONE");
        assertThat(onHand(lot)).isEqualByComparingTo("96");
        var sync = row("SELECT * FROM shop_server_syncs WHERE tenant_id=? AND shop_server_id=?", t.id(), shop.id());
        assertThat(sync)
                .containsEntry("status", "FINISHED")
                .containsEntry("sent", 2)
                .containsEntry("posted", 2);
        assertThat(count("SELECT count(*) FROM shop_server_forwards WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='SHOP_SERVER_SYNCED'",
                                t.id()),
                        "detail"))
                .isEqualTo("2 offline sales synced");
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='SHOP_SERVER_SYNCED'",
                        t.id()))
                .isEqualTo(1);

        // A replay (the answer was lost): the cloud returns the first result; nothing is imported twice.
        update("UPDATE edge_sales SET status='QUEUED',result=NULL,forwarded_at=NULL");
        assertThat(edge.forward(Duration.ofSeconds(30)).sent()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM pos_offline_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM pos_sales WHERE tenant_id=? AND offline_no IS NOT NULL", t.id()))
                .isEqualTo(2);
        assertThat(onHand(lot)).isEqualByComparingTo("96");
        trialBalanceBalances();

        // The admin screen shows the run.
        var detail = get(manager, "/api/pos/shop-servers/" + shop.id());
        assertThat(detail).containsEntry("connectivity", "ONLINE").containsEntry("silent", false);
        // Two runs: the first brought both sales; the replay brought none new (and no second "synced" event).
        assertThat(list(detail, "syncs"))
                .extracting(r -> r.get("sent") + "/" + r.get("posted"))
                .containsExactly("2/0", "2/2");
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='SHOP_SERVER_SYNCED'",
                        t.id()))
                .isEqualTo(1);
        assertThat(edge.status())
                .containsEntry("state", "ONLINE")
                .containsEntry("last_sync_summary", "2 offline sales already synced");
    }

    @Test
    void twoTillsCannotClaimTheSameUnitCode() throws Exception {
        var shop = shop();
        var edge = shop.edge();
        String item = bottle;
        // A pack with two unit codes in stock (as the cloud lists serial units).
        update(
                "UPDATE edge_registers SET pack=jsonb_set(pack,'{units}',?::jsonb) WHERE register_id=?",
                "[{\"item_id\":\"" + item + "\",\"serial\":\"U-1\"},{\"item_id\":\"" + item + "\",\"serial\":\"U-2\"}]",
                register);
        var units = objectMapper.createArrayNode();
        units.addObject().put("itemId", item).put("serial", "U-1");
        var front = objectMapper
                .createObjectNode()
                .put("registerId", register)
                .put("deviceId", DEVICE)
                .put("key", "sale-key-front");
        front.set("units", units);
        var back = objectMapper
                .createObjectNode()
                .put("registerId", register)
                .put("deviceId", OTHER_DEVICE)
                .put("key", "sale-key-other");
        back.set("units", units);

        assertThat(edge.claim(till(cashier), front)).containsEntry("claimed", 1);
        // The same cart again is fine; another till is refused and claims nothing.
        assertThat(edge.claim(till(cashier), front)).containsEntry("claimed", 1);
        assertThatThrownBy(() -> edge.claim(till(manager), back))
                .isInstanceOfSatisfying(EdgeService.EdgeProblem.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("UNIT_TAKEN");
                    assertThat(e.getMessage()).contains("U-1");
                });
        assertThat(count("SELECT count(*) FROM edge_unit_claims WHERE claim_key='sale-key-other'"))
                .isZero();
        // The other till's pack no longer offers U-1.
        assertThat(list(edge.tillPack(till(manager), register, OTHER_DEVICE), "units"))
                .extracting(u -> u.get("serial"))
                .containsExactly("U-2");
        // An abandoned cart's claim lapses.
        update("UPDATE edge_unit_claims SET expires_at=now()-interval '1 minute'");
        assertThat(edge.claim(till(manager), back)).containsEntry("claimed", 1);
        // A sale that arrived binds its codes: no lapse until the cloud has it and a fresh pack drops them.
        var range = edge.tillBlock(till(cashier), register, DEVICE);
        String blockId = str(range, "id");
        long no = ((Number) range.get("first_no")).longValue();
        var sale = (com.fasterxml.jackson.databind.node.ObjectNode) bottles(blockId, DEVICE, no);
        ((com.fasterxml.jackson.databind.node.ObjectNode)
                        sale.path("cart").path("lines").get(0))
                .putArray("serials")
                .add("U-2");
        shop.cloud().reachable = false;
        edge.heartbeat();
        edge.tillSale(till(cashier), "sale-key-front-2", sale);
        update("UPDATE edge_unit_claims SET expires_at=now()-interval '1 minute'");
        var units2 = objectMapper.createArrayNode();
        units2.addObject().put("itemId", item).put("serial", "U-2");
        var late = objectMapper
                .createObjectNode()
                .put("registerId", register)
                .put("deviceId", OTHER_DEVICE)
                .put("key", "sale-key-late");
        late.set("units", units2);
        assertThatThrownBy(() -> edge.claim(till(manager), late)).isInstanceOf(EdgeService.EdgeProblem.class);
    }

    // ------------------------------------------------------------------ owner visibility

    @Test
    void aSilentShopServerIsMarkedOfflineWithAnOutboxEventAnOwnerAlertAndAnAttentionRow() throws Exception {
        update(
                "INSERT INTO notification_settings(tenant_id,owner_phone,owner_email) VALUES(?,?,?)",
                t.id(),
                "+94771234567",
                "owner@front-shop.example");
        for (String channel : List.of("SMS", "EMAIL"))
            update(
                    "INSERT INTO notification_event_channels(tenant_id,event_key,channel,enabled) VALUES(?,'OWNER_SHOP_SERVER_OFFLINE',?,true)",
                    t.id(),
                    channel);
        var created = create("Front shop server");
        String id = str(created, "id");
        String credential = pair(str(created, "pairing_code"));
        edge("POST", "/heartbeat", credential, new ShopServerCommands.Heartbeat("0.1.0", 0, null, null))
                .andExpect(status().isOk());
        assertThat(count(
                        "SELECT count(*) FROM background_jobs WHERE tenant_id=? AND kind=?",
                        t.id(),
                        ShopServerService.WATCH_KIND))
                .isEqualTo(1);
        var system = new Actor("system", t.id(), "", "System", Store.SYSTEM);
        // Heard from recently: still online, watched again.
        servers.watch(system, id);
        assertThat(str(row("SELECT connectivity FROM shop_servers WHERE id=?", id), "connectivity"))
                .isEqualTo("ONLINE");
        // Silent for ten minutes, 37 sales waiting at its last heartbeat.
        update("UPDATE shop_servers SET last_heartbeat_at=now()-interval '10 minutes',queue_length=37 WHERE id=?", id);
        servers.watch(system, id);
        var row = row("SELECT * FROM shop_servers WHERE id=?", id);
        assertThat(row).containsEntry("connectivity", "OFFLINE");
        assertThat(row.get("offline_since")).isNotNull();
        String detail = str(
                row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='SHOP_SERVER_OFFLINE'", t.id()),
                "detail");
        assertThat(detail).startsWith("Front shop server offline since ").endsWith(" · 37 sales waiting");
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='SHOP_SERVER_OFFLINE'",
                        t.id()))
                .isEqualTo(1);
        // The owner's alert (V124), once per channel however often the event is delivered.
        var outbox = row(
                "SELECT id,reference,payload::text AS payload FROM outbox_events WHERE tenant_id=? AND event_type='SHOP_SERVER_OFFLINE'",
                t.id());
        var event = new OutboxEvent(
                str(outbox, "id"),
                t.id(),
                "SHOP_SERVER_OFFLINE",
                str(outbox, "reference"),
                objectMapper.readTree(str(outbox, "payload")),
                Instant.now());
        NotificationTestSupport.replay(context, event);
        NotificationTestSupport.replay(context, event);
        var alerts = rows(
                "SELECT channel,audience,source_type,source_id FROM notification_messages WHERE tenant_id=? AND event_key='OWNER_SHOP_SERVER_OFFLINE' ORDER BY channel",
                t.id());
        assertThat(alerts).extracting(m -> m.get("channel")).containsExactly("EMAIL", "SMS");
        assertThat(alerts)
                .allSatisfy(m -> assertThat(m)
                        .containsEntry("audience", "OWNER")
                        .containsEntry("source_type", "SHOP_SERVER")
                        .containsEntry("source_id", id));
        // The owner's attention data.
        @SuppressWarnings("unchecked")
        var state =
                (List<Map<String, Object>>) get(manager, "/api/state?days=14").get("shop_servers");
        assertThat(state).singleElement().satisfies(s -> {
            assertThat(s).containsEntry("name", "Front shop server").containsEntry("connectivity", "OFFLINE");
            assertThat(s).containsEntry("queue_length", 37).containsEntry("silent", true);
        });
        query(cashier, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shop_servers").doesNotExist());
        // Back: online again, with the outage recorded.
        edge("POST", "/heartbeat", credential, new ShopServerCommands.Heartbeat("0.0.9", 37, now(), now()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.update_required").value(true));
        assertThat(row("SELECT * FROM shop_servers WHERE id=?", id))
                .containsEntry("connectivity", "ONLINE")
                .containsEntry("offline_since", null);
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='SHOP_SERVER_ONLINE'",
                                t.id()),
                        "detail"))
                .contains("back online")
                .contains("37 sales waiting to sync");
        assertThat(list(get(admin, "/api/pos/shop-servers"), "items"))
                .singleElement()
                .satisfies(s ->
                        assertThat(s).containsEntry("update_required", true).containsEntry("version", "0.0.9"));
    }

    @Test
    void theDemoShopServerIsPairedOnlineWithItsSyncHistory() throws Exception {
        assertThat(TenantContext.call(t.id(), () -> demoSeed.seedInto(t.id(), "FC")))
                .isTrue();
        assertThat(TenantContext.call(t.id(), () -> demoSeed.seedInto(t.id(), "FC")))
                .isFalse();
        var items = list(get(manager, "/api/pos/shop-servers"), "items");
        assertThat(items).singleElement().satisfies(s -> {
            assertThat(s)
                    .containsEntry("name", ShopServerDemoSeed.NAME)
                    .containsEntry("status", "PAIRED")
                    .containsEntry("connectivity", "ONLINE")
                    .containsEntry("silent", false);
            assertThat(((Map<?, ?>) s.get("last_sync")).get("sent")).isEqualTo(6);
        });
        assertThat(count("SELECT count(*) FROM shop_server_syncs WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(rows("SELECT sent,flagged FROM shop_server_syncs WHERE tenant_id=? ORDER BY started_at", t.id()))
                .extracting(r -> r.get("sent") + "/" + r.get("flagged"))
                .containsExactly("37/2", "6/0");
    }

    @Test
    void tokensAreParsedStrictly() {
        String token =
                ShopServerService.token(ShopServerService.CREDENTIAL_PREFIX, "t1", "s1", ShopServerService.secret());
        assertThat(ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, token))
                .containsExactly("t1", "s1", token.substring(token.indexOf('.') + 1));
        assertThat(ShopServerService.parse(ShopServerService.PAIRING_PREFIX, token))
                .isNull();
        assertThat(ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, "dlss1_x.y"))
                .isNull();
        String noBar = ShopServerService.CREDENTIAL_PREFIX
                + Base64.getUrlEncoder().withoutPadding().encodeToString("t1s1".getBytes(StandardCharsets.UTF_8))
                + "." + ShopServerService.secret();
        assertThat(ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, noBar))
                .isNull();
        assertThat(ShopServerService.older("0.1.0", "0.1.1")).isTrue();
        assertThat(ShopServerService.older("0.2.0", "0.1.9")).isFalse();
        assertThat(ShopServerService.older("dev", "0.1.0")).isFalse();
        assertThat(ShopServerEdgeService.summary(37, 2, 0, 0)).isEqualTo("37 offline sales synced, 2 need review");
        assertThat(ShopServerEdgeService.summary(1, 1, 1, 0))
                .isEqualTo("1 offline sale synced, 1 needs review, 1 refused");
        assertThat(ShopServerEdgeService.summary(0, 0, 0, 2)).isEqualTo("2 offline sales already synced");
    }
}
