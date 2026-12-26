package lk.dexlanka.erp.licensing;

import static lk.dexlanka.erp.platform.Store.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import lk.dexlanka.erp.licensing.LicenceEvaluator.State;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Optional online validation (offline-first). Only a licence that carries an {@code onlineCheckUrl} is ever checked, and
 * only from a background thread: requests never wait for the network.
 *
 * <p>The request ({@code POST onlineCheckUrl}, JSON) carries exactly {@code licenceId}, {@code installationId}, {@code
 * appVersion} and {@code activeUsers} — no business data, names or e-mail addresses. The answer must be a signed
 * document ({@link SignedDocument}, same key ring as licence files) of type {@code DEXLANKA_LICENCE_CHECK_RESPONSE} for
 * this licence and installation, newer than the last accepted answer (replay protection), with an {@code action}:
 *
 * <ul>
 *   <li>{@code OK}: nothing changes;
 *   <li>{@code RENEW}: {@code licence} holds a new signed licence file (renewal, extension, new limits), validated like an
 *       upload and installed as the current licence;
 *   <li>{@code REVOKE}: the licence is revoked at {@code revokedAt}: GRACE for its grace days, then read-only — never any
 *       deletion.
 * </ul>
 *
 * An unreachable server, an HTTP error or a rejected answer changes nothing but the check log (no penalty); checks back
 * off from 30 minutes up to the configured interval. Contract: {@code .openapi/licensing-server.json}.
 */
@Component
class OnlineValidator {
    static final String RESPONSE_TYPE = "DEXLANKA_LICENCE_CHECK_RESPONSE";
    static final int MAX_RESPONSE_BYTES = Canonical.MAX_CHARS;
    private static final Duration FIRST_RETRY = Duration.ofMinutes(30);
    private static final Set<String> FIELDS = Set.of(
            "formatVersion",
            "type",
            "licenceId",
            "installationId",
            "issuedAt",
            "action",
            "licence",
            "revokedAt",
            "reason",
            "nextCheckAfterSeconds",
            "message");
    private static final Pattern ACTION = Pattern.compile("OK|RENEW|REVOKE");
    private static final Logger log = LoggerFactory.getLogger(OnlineValidator.class);
    /** The worker name in logs (MB-1e). */
    private static final String WORKER = "Licence online check";

    /** Outcome of one check, as stored in {@code licence_status.online_last_result}. */
    record Result(String result, String message) {}

    private final LicenceService licences;
    private final ObjectMapper json;
    private final HttpClient http;
    private final String appVersion;
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "licence-online-check");
        thread.setDaemon(true);
        return thread;
    });

    OnlineValidator(LicenceService licences, ObjectMapper json) {
        this.licences = licences;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(licences.settings().online().connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        String version = OnlineValidator.class.getPackage().getImplementationVersion();
        this.appVersion = version == null ? "0.1.0" : version;
    }

    @PreDestroy
    void stop() {
        background.shutdownNow();
    }

    /** {@code POST /api/licence/online-check} (ADMIN): queues a check of the company's licence now. */
    Map<String, Object> requestCheck(Actor a) {
        a.allow();
        require(licences.settings().online().enabled(), "Online licence checks are switched off on this installation");
        var licence = licences.status(a.tenant()).licence();
        require(
                licence != null && licence.onlineCheckUrl() != null,
                "The installed licence has no online check; it is validated offline only");
        String tenant = a.tenant();
        background.execute(() -> TenantScope.run(tenant, WORKER, () -> safely(tenant))); // MB-1e: a thread of its own
        return Map.of("queued", true);
    }

    /** Checks every company whose next check is due (scheduler thread). */
    void runDue() {
        if (!licences.settings().online().enabled()) return;
        TenantScope.forEachTenant(licences.tenantsToCheckOnline(licences.now()), WORKER, this::safely); // MB-1e
    }

    private void safely(String tenant) {
        try {
            check(tenant);
        } catch (RuntimeException e) {
            log.warn("Online licence check failed unexpectedly: {}", e.getMessage());
        }
    }

    /** One online check of {@code tenant}'s licence: network outside any transaction, then {@link #apply}. */
    Result check(String tenant) {
        if (!running.add(tenant)) return null;
        try {
            var licence = licences.status(tenant).licence();
            if (licence == null || licence.onlineCheckUrl() == null) return null;
            long active = licences.store()
                    .db()
                    .queryForObject("SELECT count(*) FROM users WHERE tenant_id=? AND active", Long.class, tenant);
            var request = new LinkedHashMap<String, Object>();
            request.put("licenceId", licence.licenceId());
            request.put("installationId", licences.installationId());
            request.put("appVersion", appVersion);
            request.put("activeUsers", active);
            String answer;
            try {
                var response = http.send(
                        HttpRequest.newBuilder(URI.create(licence.onlineCheckUrl()))
                                .timeout(licences.settings().online().requestTimeout())
                                .header("Content-Type", "application/json")
                                .header("Accept", "application/json")
                                .header("User-Agent", "DexLanka-Manufacturing-Pro/" + appVersion)
                                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request)))
                                .build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream body = response.body()) {
                    if (response.statusCode() != 200)
                        return apply(
                                tenant,
                                licence,
                                new Result(
                                        "UNREACHABLE",
                                        "The licence server answered HTTP " + response.statusCode()
                                                + "; nothing changed"),
                                null);
                    byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
                    if (bytes.length > MAX_RESPONSE_BYTES)
                        return apply(
                                tenant,
                                licence,
                                new Result("REJECTED", "The licence server's answer is too large"),
                                null);
                    answer = new String(bytes, StandardCharsets.UTF_8);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return apply(tenant, licence, unreachable(), null);
            } catch (IOException | IllegalArgumentException e) {
                return apply(tenant, licence, unreachable(), null);
            }
            return process(tenant, licence, answer);
        } finally {
            running.remove(tenant);
        }
    }

    private static Result unreachable() {
        return new Result(
                "UNREACHABLE", "The licence server could not be reached; nothing changed (the licence works offline)");
    }

    /** Verifies a server answer and applies it. Package-private so tests can feed answers without a network. */
    Result process(String tenant, Licence current, String answer) {
        Response response;
        try {
            response = parse(tenant, current, answer);
        } catch (LicenceException e) {
            return apply(
                    tenant,
                    current,
                    new Result("REJECTED", "The licence server's answer was rejected (" + e.code() + ")"),
                    null);
        }
        return apply(tenant, current, null, response);
    }

    /** A verified, well-formed answer for this licence and installation. */
    record Response(
            String action,
            Instant issuedAt,
            String licence,
            Instant revokedAt,
            String reason,
            Duration nextCheck,
            String message) {}

    private Response parse(String tenant, Licence current, String answer) {
        var signed = SignedDocument.verify(answer, licences.keys(), RESPONSE_TYPE);
        JsonNode p = signed.payload();
        SignedDocument.onlyFields(p, FIELDS, "the response");
        if (!current.licenceId().equals(p.path("licenceId").asText(null)))
            throw LicenceException.malformed("the response is for another licence");
        if (!licences.installationId().equals(p.path("installationId").asText(null)))
            throw new LicenceException(LicenceException.WRONG_INSTALLATION, "The response is for another installation");
        String action = p.path("action").asText("");
        if (!ACTION.matcher(action).matches()) throw LicenceException.malformed("the action is unknown");
        Instant issuedAt = time(p, "issuedAt", true);
        String licence = null;
        if (action.equals("RENEW")) {
            if (!p.path("licence").isObject()) throw LicenceException.malformed("the renewal has no licence");
            licence = p.get("licence").toString();
        }
        Instant revokedAt = action.equals("REVOKE") ? time(p, "revokedAt", false) : null;
        if (revokedAt == null && action.equals("REVOKE")) revokedAt = issuedAt;
        if (revokedAt != null && revokedAt.isAfter(issuedAt))
            throw LicenceException.malformed("the revocation is dated after the response");
        long seconds = p.path("nextCheckAfterSeconds").asLong(0);
        Duration next = seconds <= 0
                ? null
                : Duration.ofSeconds(
                        Math.max(3_600, Math.min(seconds, Duration.ofDays(7).toSeconds())));
        return new Response(
                action,
                issuedAt,
                licence,
                revokedAt,
                Licence.clip(p.path("reason").asText(""), 200),
                next,
                Licence.clip(p.path("message").asText(""), 200));
    }

    private static Instant time(JsonNode p, String field, boolean required) {
        JsonNode value = p.get(field);
        if (value == null || value.isNull()) {
            if (required) throw LicenceException.malformed(field + " is missing");
            return null;
        }
        try {
            // Database timestamps keep microseconds: compare (replay guard) and store at that precision.
            return OffsetDateTime.parse(value.asText()).toInstant().truncatedTo(ChronoUnit.MICROS);
        } catch (Exception e) {
            throw LicenceException.malformed(field + " is not an ISO-8601 date and time");
        }
    }

    /**
     * Records the outcome in one transaction under the tenant lock: the check log and schedule, the trusted time (from
     * a signed answer), a revocation or a renewal, and the audit trail ({@code LICENCE_ONLINE_CHECK}).
     */
    private Result apply(String tenant, Licence current, Result failure, Response response) {
        Store s = licences.store();
        var system = LicenceService.system(tenant);
        var settings = licences.settings().online();
        return licences.tx().execute(t -> {
            s.lock(system);
            var row = s.one("SELECT * FROM licence_status WHERE tenant_id=? FOR UPDATE", tenant);
            Instant now = licences.now();
            Result result = failure;
            if (result == null) result = accept(tenant, current, response, row, system);
            boolean ok = Set.of("OK", "RENEWED", "REVOKED").contains(result.result());
            int failures = ok ? 0 : ((Number) row.get("online_failures")).intValue() + 1;
            Duration wait = ok
                    ? (response != null && response.nextCheck() != null ? response.nextCheck() : settings.interval())
                    : backoff(failures, settings.interval());
            s.db().update(
                            """
                            UPDATE licence_status SET online_last_check_at=?,online_last_result=?,online_last_message=?,
                              online_failures=?,online_next_check_at=?,updated_at=now() WHERE tenant_id=?""",
                            Timestamp.from(now),
                            result.result(),
                            result.message(),
                            failures,
                            Timestamp.from(now.plus(wait)),
                            tenant);
            s.audit(
                    system,
                    "LICENCE_ONLINE_CHECK",
                    current.licenceId(),
                    result.message() + (ok ? "" : "; next attempt in " + wait.toMinutes() + " minutes"));
            return result;
        });
    }

    private Result accept(String tenant, Licence current, Response r, Map<String, Object> row, Actor system) {
        Store s = licences.store();
        Instant last = LicenceService.instant(row.get("online_last_response_at"));
        if (last != null && !r.issuedAt().isAfter(last))
            return new Result("REJECTED", "The licence server's answer is older than the last accepted one (replay)");
        if (r.action().equals("RENEW")) {
            LicenceService.Validated renewal;
            try {
                renewal = licences.validate(tenant, r.licence());
            } catch (LicenceException e) {
                return new Result("REJECTED", "The renewed licence was rejected (" + e.code() + "): " + e.getMessage());
            }
            trust(s, tenant, r.issuedAt());
            licences.store(system, renewal, r.licence(), "ONLINE", null);
            return new Result(
                    "RENEWED",
                    "Licence renewed online: " + renewal.licence().licenceId() + " valid until "
                            + LicenceService.day(renewal.licence().expiresAt()) + ", "
                            + renewal.licence().maxActiveUsers() + " active users");
        }
        trust(s, tenant, r.issuedAt());
        if (r.action().equals("REVOKE")) {
            State before = licences.status(tenant).state();
            s.db().update(
                            "INSERT INTO licence_revocations(tenant_id,licence_id,revoked_at,reason) VALUES(?,?,?,?) ON CONFLICT DO NOTHING",
                            tenant,
                            current.licenceId(),
                            Timestamp.from(r.revokedAt()),
                            r.reason().isEmpty() ? "Revoked by DexLanka" : r.reason());
            licences.transition(system, before);
            return new Result(
                    "REVOKED",
                    "Licence " + current.licenceId() + " was revoked by DexLanka on "
                            + LicenceService.day(r.revokedAt())
                            + (r.reason().isEmpty() ? "" : " (" + r.reason() + ")")
                            + "; the grace period applies, then the workspace becomes read-only (no data is deleted)");
        }
        return new Result("OK", r.message().isEmpty() ? "Licence confirmed by the licence server" : r.message());
    }

    /** A signed answer is a trusted time source: also record it as the latest accepted answer. */
    private static void trust(Store s, String tenant, Instant issuedAt) {
        s.db().update("""
                        UPDATE licence_status SET online_last_response_at=?,
                          latest_trusted_at=greatest(latest_trusted_at,?) WHERE tenant_id=?""", Timestamp.from(issuedAt), Timestamp.from(issuedAt), tenant);
    }

    /** 30 minutes after the first failure, doubling, at most {@code interval}. */
    static Duration backoff(int failures, Duration interval) {
        Duration wait = FIRST_RETRY;
        for (int i = 1; i < failures && wait.compareTo(interval) < 0; i++) wait = wait.multipliedBy(2);
        return wait.compareTo(interval) > 0 ? interval : wait;
    }
}
