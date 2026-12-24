package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The online check against an in-test fake licence server on a loopback ephemeral port (no vendor server exists yet;
 * the contract is {@code .openapi/licensing-server.json}).
 */
class OnlineCheckTest extends LicensingTestSupport {
    record Reply(int status, String body, long delayMillis) {}

    @Autowired
    OnlineValidator online;

    /** One check of {@code tenant}, in its context, as the scheduler and the admin's queued check run it (MB-1c). */
    OnlineValidator.Result onlineCheck(String tenant) {
        return TenantContext.call(tenant, () -> online.check(tenant));
    }

    @Autowired
    ObjectMapper json;

    HttpServer server;
    final List<String> requests = new CopyOnWriteArrayList<>();
    volatile Supplier<Reply> reply = () -> new Reply(500, "", 0);

    @BeforeEach
    void startFakeServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/check", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var r = reply.get();
            try {
                Thread.sleep(r.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = r.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(r.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopFakeServer() {
        server.stop(0);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/check";
    }

    record Licensed(TestTenant tenant, Actor admin, String licenceId) {}

    Licensed licensed() {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var p = payload(t, 365, 10).put("onlineCheckUrl", url());
        install(admin, signed(p));
        return new Licensed(t, admin, p.get("licenceId").asText());
    }

    ObjectNode answer(Licensed l, String action) {
        return LicenceSigner.response(l.licenceId(), licences.installationId(), Instant.now(), action);
    }

    void respond(ObjectNode payload) {
        String body = signed(payload);
        reply = () -> new Reply(200, body, 0);
    }

    Map<String, Object> statusRow(Licensed l) {
        return row("SELECT * FROM licence_status WHERE tenant_id=?", l.tenant().id());
    }

    @Test
    void anOkAnswerIsAcceptedAndTheRequestCarriesOnlyFourFields() throws Exception {
        var l = licensed();
        assertThat(statusRow(l).get("online_next_check_at")).isNotNull(); // first check scheduled after install
        var issued = Instant.now().plus(Duration.ofMinutes(3)).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        respond(LicenceSigner.response(l.licenceId(), licences.installationId(), issued, "OK")
                .put("message", "All good"));

        var result = onlineCheck(l.tenant().id());
        assertThat(result.result()).isEqualTo("OK");
        assertThat(result.message()).isEqualTo("All good");
        var sent = json.readTree(requests.getLast());
        assertThat(sent.properties())
                .extracting(Map.Entry::getKey)
                .containsExactlyInAnyOrder("licenceId", "installationId", "appVersion", "activeUsers");
        assertThat(sent.get("licenceId").asText()).isEqualTo(l.licenceId());
        assertThat(sent.get("activeUsers").asInt()).isEqualTo(1);

        var row = statusRow(l);
        assertThat(row).containsEntry("online_last_result", "OK").containsEntry("online_failures", 0);
        Instant next = LicenceService.instant(row.get("online_next_check_at"));
        assertThat(next)
                .isBetween(
                        Instant.now().plus(Duration.ofHours(23)), Instant.now().plus(Duration.ofHours(25)));
        // A signed answer is a trusted time source.
        assertThat(LicenceService.instant(row.get("latest_trusted_at"))).isAfterOrEqualTo(issued);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_ONLINE_CHECK' AND detail LIKE 'All good%'",
                        l.tenant().id()))
                .isEqualTo(1);
        assertThat(state(l.tenant())).isEqualTo("VALID");
    }

    @Test
    void aRenewalInstallsTheNewLicence() {
        var l = licensed();
        Instant now = Instant.now();
        var renewed = LicenceSigner.licence(
                        "LIC-RENEW-" + id().substring(0, 6),
                        l.tenant().plant(),
                        now.minusSeconds(60),
                        now.plus(Duration.ofDays(730)),
                        20)
                .put("onlineCheckUrl", url());
        var answer = answer(l, "RENEW");
        answer.set("licence", Canonical.parse(signed(renewed)));
        respond(answer);

        var result = onlineCheck(l.tenant().id());
        assertThat(result.result()).isEqualTo("RENEWED");
        var current = row(
                "SELECT * FROM licences WHERE tenant_id=? AND status='CURRENT'",
                l.tenant().id());
        assertThat(current)
                .containsEntry("licence_id", renewed.get("licenceId").asText())
                .containsEntry("source", "ONLINE")
                .containsEntry("installed_by", null)
                .containsEntry("installed_by_name", LicenceService.SYSTEM_NAME);
        assertThat(row(
                        "SELECT user_limit FROM licence_status WHERE tenant_id=?",
                        l.tenant().id()))
                .containsEntry("user_limit", 20);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_REPLACED' AND detail LIKE '%online licence service%'",
                        l.tenant().id()))
                .isEqualTo(1);

        // A renewal that does not fit this installation is rejected and changes nothing.
        var foreign = LicenceSigner.licence(
                "LIC-FOREIGN", "another-site", now.minusSeconds(60), now.plus(Duration.ofDays(30)), 99);
        var bad = LicenceSigner.response(
                renewed.get("licenceId").asText(),
                licences.installationId(),
                Instant.now().plusSeconds(5),
                "RENEW");
        bad.set("licence", Canonical.parse(signed(foreign)));
        respond(bad);
        var rejected = onlineCheck(l.tenant().id());
        assertThat(rejected.result()).isEqualTo("REJECTED");
        assertThat(rejected.message()).contains("LICENCE_WRONG_SITE");
        assertThat(row(
                        "SELECT licence_id FROM licences WHERE tenant_id=? AND status='CURRENT'",
                        l.tenant().id()))
                .containsEntry("licence_id", renewed.get("licenceId").asText());
    }

    @Test
    void aRevocationMovesToGraceThenReadOnlyAndDeletesNothing() throws Exception {
        var l = licensed();
        Instant revoked = Instant.now().minus(Duration.ofHours(1));
        respond(answer(l, "REVOKE").put("revokedAt", revoked.toString()).put("reason", "Contract ended"));

        assertThat(onlineCheck(l.tenant().id()).result()).isEqualTo("REVOKED");
        assertThat(row(
                        "SELECT * FROM licence_revocations WHERE tenant_id=?",
                        l.tenant().id()))
                .containsEntry("licence_id", l.licenceId())
                .containsEntry("reason", "Contract ended");
        var status = licenceStatus(l.tenant().id());
        assertThat(status.state().name()).isEqualTo("GRACE");
        assertThat(status.evaluation().revoked()).isTrue();
        assertThat(licences.message(status)).contains("revoked by DexLanka", "Your data is safe");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_STATE_CHANGED' AND detail LIKE 'Valid → Grace period%'",
                        l.tenant().id()))
                .isEqualTo(1);
        // After the grace period: read-only, and the licence and its history are still there.
        assertThat(at(revoked.plus(Duration.ofDays(14))).readOnly(l.tenant().id()))
                .isTrue();
        assertThat(count(
                        "SELECT COUNT(*) FROM licences WHERE tenant_id=?",
                        l.tenant().id()))
                .isEqualTo(1);
        // The revoked licence file cannot be installed again.
        var again = row(
                        "SELECT document FROM licences WHERE tenant_id=?",
                        l.tenant().id())
                .get("document")
                .toString();
        upload(l.admin(), again.replace("\n", "\r\n"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("LICENCE_REVOKED"));
    }

    @Test
    void anUnreachableServerChangesNothingAndBacksOff() {
        var l = licensed();
        reply = () -> new Reply(503, "", 0);
        var first = onlineCheck(l.tenant().id());
        assertThat(first.result()).isEqualTo("UNREACHABLE");
        assertThat(first.message()).contains("HTTP 503");
        var row = statusRow(l);
        assertThat(row).containsEntry("online_failures", 1);
        assertThat(LicenceService.instant(row.get("online_next_check_at")))
                .isBetween(
                        Instant.now().plus(Duration.ofMinutes(29)),
                        Instant.now().plus(Duration.ofMinutes(31)));

        server.stop(0); // connection refused
        var second = onlineCheck(l.tenant().id());
        assertThat(second.result()).isEqualTo("UNREACHABLE");
        assertThat(statusRow(l)).containsEntry("online_failures", 2);
        assertThat(LicenceService.instant(statusRow(l).get("online_next_check_at")))
                .isBetween(
                        Instant.now().plus(Duration.ofMinutes(59)),
                        Instant.now().plus(Duration.ofMinutes(61)));
        assertThat(state(l.tenant())).isEqualTo("VALID");
        assertThat(count(
                        "SELECT COUNT(*) FROM licence_revocations WHERE tenant_id=?",
                        l.tenant().id()))
                .isZero();
    }

    @Test
    void forgedStaleOrForeignAnswersAreRejected() {
        var l = licensed();
        // Signed by a key the installation does not trust under this key id.
        reply = () -> new Reply(
                200,
                LicenceSigner.sign(
                        answer(l, "REVOKE"), KEY_ID, LicenceSigner.keyPair().getPrivate()),
                0);
        var forged = onlineCheck(l.tenant().id());
        assertThat(forged.result()).isEqualTo("REJECTED");
        assertThat(forged.message()).contains("LICENCE_BAD_SIGNATURE");
        // For another licence or installation.
        respond(LicenceSigner.response("LIC-OTHER", licences.installationId(), Instant.now(), "REVOKE"));
        assertThat(onlineCheck(l.tenant().id()).result()).isEqualTo("REJECTED");
        respond(LicenceSigner.response(l.licenceId(), "another-installation", Instant.now(), "REVOKE"));
        assertThat(onlineCheck(l.tenant().id()).message()).contains("LICENCE_WRONG_INSTALLATION");
        // A licence file is not a response.
        respond(payload(l.tenant(), 365, 10));
        assertThat(onlineCheck(l.tenant().id()).message()).contains("LICENCE_MALFORMED");
        // Not JSON at all.
        reply = () -> new Reply(200, "<html>captive portal</html>", 0);
        assertThat(onlineCheck(l.tenant().id()).result()).isEqualTo("REJECTED");
        // Replay: an answer not newer than the last accepted one.
        var accepted = answer(l, "OK");
        respond(accepted);
        assertThat(onlineCheck(l.tenant().id()).result()).isEqualTo("OK");
        respond(accepted.put("action", "REVOKE"));
        var replay = onlineCheck(l.tenant().id());
        assertThat(replay.result()).isEqualTo("REJECTED");
        assertThat(replay.message()).contains("replay");
        // Nothing of the above changed the licence.
        assertThat(state(l.tenant())).isEqualTo("VALID");
        assertThat(count(
                        "SELECT COUNT(*) FROM licence_revocations WHERE tenant_id=?",
                        l.tenant().id()))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_ONLINE_CHECK'",
                        l.tenant().id()))
                .isEqualTo(7);
    }

    @Test
    void aSlowServerTimesOutQuickly() {
        var l = licensed();
        var quick = new LicensingSettings(
                true,
                false,
                "dev-licensing",
                14,
                Duration.ofMinutes(10),
                new LicensingSettings.Online(true, Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofDays(1)),
                List.of());
        var validator = new OnlineValidator(with(quick), json);
        try {
            respond(answer(l, "OK"));
            var body = reply.get().body();
            reply = () -> new Reply(200, body, 4_000);
            long started = System.nanoTime();
            assertThat(TenantContext.call(
                                    l.tenant().id(),
                                    () -> validator.check(l.tenant().id()))
                            .result())
                    .isEqualTo("UNREACHABLE");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
        } finally {
            validator.stop();
        }
    }

    @Test
    void administratorsCanQueueACheckWithoutWaitingForTheNetwork() throws Exception {
        var l = licensed();
        respond(answer(l, "OK"));
        var planner = createUser(l.tenant().id(), "PLANNER");
        postAs(planner, "/api/licence/online-check").andExpect(status().isForbidden());
        postAs(l.admin(), "/api/licence/online-check")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queued").value(true));
        long deadline = System.currentTimeMillis() + 10_000;
        while (statusRow(l).get("online_last_check_at") == null && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        assertThat(statusRow(l)).containsEntry("online_last_result", "OK");

        // A licence without an online check URL is validated offline only.
        var offline = createTenant();
        var offlineAdmin = createUser(offline.id(), "ADMIN");
        install(offlineAdmin, signed(payload(offline, 365, 5)));
        postAs(offlineAdmin, "/api/licence/online-check").andExpect(status().isConflict());
        assertThat(onlineCheck(offline.id())).isNull();
    }

    @Test
    void backoffDoublesFromThirtyMinutesUpToTheInterval() {
        var day = Duration.ofDays(1);
        assertThat(OnlineValidator.backoff(1, day)).isEqualTo(Duration.ofMinutes(30));
        assertThat(OnlineValidator.backoff(2, day)).isEqualTo(Duration.ofMinutes(60));
        assertThat(OnlineValidator.backoff(3, day)).isEqualTo(Duration.ofMinutes(120));
        assertThat(OnlineValidator.backoff(12, day)).isEqualTo(day);
        assertThat(OnlineValidator.backoff(2, Duration.ofMinutes(45))).isEqualTo(Duration.ofMinutes(45));
    }
}
