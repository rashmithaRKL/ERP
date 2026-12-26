package lk.dexlanka.erp.licensing;

import static lk.dexlanka.erp.platform.Store.str;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import lk.dexlanka.erp.licensing.LicenceEvaluator.Evaluation;
import lk.dexlanka.erp.licensing.LicenceEvaluator.Inputs;
import lk.dexlanka.erp.licensing.LicenceEvaluator.State;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Licence installation, evaluation and bookkeeping for one company (tenant) on this installation.
 *
 * <p><b>Evaluation</b> ({@link #status}) always re-verifies the stored signed document (cached by its SHA-256), so a
 * licence row edited in the database is INVALID, never "more valid". Time comes from the injectable {@link Clock}, raised
 * to the latest trusted time ({@link LicenceEvaluator}).
 *
 * <p><b>Install / replace</b> ({@link #install}) runs in two transactions on purpose: the file is validated first and a
 * rejected file is audited ({@code LICENCE_REJECTED}) in its own committed transaction; an accepted file is stored in the
 * write-command envelope (tenant lock, idempotency, audit + outbox) like every other command.
 *
 * <p>Nothing here deletes, hides or encrypts business data. Read-only mode is enforced by {@link LicenceEnforcement};
 * the user limit by the {@code users_licence_limit} database trigger, fed by {@code licence_status.user_limit}.
 */
@Service
public class LicenceService {
    static final String SYSTEM_NAME = "System (licensing)";
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Colombo");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    /** The worker name of the licence bookkeeping in logs (MB-1e). */
    private static final String WORKER = "Licence bookkeeping";

    private final Store s;
    private final KeyRing keys;
    private final LicensingSettings settings;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate separateTx;
    private final Map<String, Licence> verified = new ConcurrentHashMap<>();
    private volatile String installationId;

    @Autowired
    LicenceService(Store s, KeyRing keys, LicensingSettings settings, PlatformTransactionManager transactions) {
        this(s, keys, settings, transactions, Clock.systemUTC());
    }

    LicenceService(
            Store s, KeyRing keys, LicensingSettings settings, PlatformTransactionManager transactions, Clock clock) {
        this.s = s;
        this.keys = keys;
        this.settings = settings;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.separateTx = new TransactionTemplate(transactions);
        this.separateTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** The evaluated licence of a company. */
    record Status(
            Evaluation evaluation,
            Licence licence,
            LicenceException problem,
            Map<String, Object> row,
            String revocationReason,
            boolean enforced) {
        State state() {
            return evaluation.state();
        }

        boolean readOnly() {
            return evaluation.readOnly();
        }
    }

    /** A validated, not yet stored licence file. */
    record Validated(Licence licence, String keyId) {}

    // ------------------------------------------------------------------ public API for other packages

    /** True when the company's workspace is read-only (business writes refused; reads and exports always work). */
    public boolean readOnly(String tenant) {
        return status(tenant).readOnly();
    }

    // ------------------------------------------------------------------ evaluation

    Status status(String tenant) {
        var rows = s.list("""
                SELECT st.*, l.document, l.source, l.installed_at, l.installed_by_name, l.key_id,
                       r.revoked_at, r.reason AS revoke_reason
                FROM licence_status st
                LEFT JOIN licences l ON l.tenant_id=st.tenant_id AND l.status='CURRENT'
                LEFT JOIN licence_revocations r ON r.tenant_id=st.tenant_id AND r.licence_id=l.licence_id
                WHERE st.tenant_id=?""", tenant);
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.getFirst();
        Instant now = clock.instant();
        Licence licence = null;
        LicenceException problem = null;
        if (row.get("document") != null) {
            try {
                licence = verifyStored(tenant, row.get("document").toString());
            } catch (LicenceException e) {
                problem = e;
            }
        }
        var inputs = new Inputs(
                licence,
                problem,
                licence == null ? null : instant(row.get("revoked_at")),
                Objects.requireNonNullElse(instant(row.get("evaluation_started_at")), now),
                Objects.requireNonNullElse(instant(row.get("latest_trusted_at")), now),
                settings.enforce());
        var evaluation = LicenceEvaluator.evaluate(inputs, now, settings.evaluationDays(), settings.clockTolerance());
        return new Status(
                evaluation,
                licence,
                problem,
                row,
                licence == null ? null : (String) row.get("revoke_reason"),
                settings.enforce());
    }

    /** The stored document, verified (signature cached by SHA-256) and checked against this tenant and installation. */
    Licence verifyStored(String tenant, String document) {
        String hash = Canonical.sha256(document);
        Licence licence = verified.get(hash);
        if (licence == null) {
            licence = Licence.parse(
                    SignedDocument.verify(document, keys, Licence.TYPE).payload());
            if (verified.size() > 500) verified.clear();
            verified.put(hash, licence);
        }
        checkBinding(tenant, licence);
        return licence;
    }

    private void checkBinding(String tenant, Licence l) {
        if (l.tenantId() != null && !l.tenantId().equals(tenant))
            throw new LicenceException(
                    LicenceException.WRONG_TENANT,
                    "This licence was issued for a different company. Ask DexLanka for a licence for this company.");
        if (l.installationId() != null && !l.installationId().equals(installationId()))
            throw new LicenceException(
                    LicenceException.WRONG_INSTALLATION,
                    "This licence is bound to a different installation. Send DexLanka this installation's ID (Administration → Licence) for a new licence.");
        if (s.list("SELECT 1 FROM factories WHERE tenant_id=? AND id=?", tenant, l.siteId())
                .isEmpty())
            throw new LicenceException(
                    LicenceException.WRONG_SITE,
                    "This licence was issued for site \"" + Licence.clip(l.siteId(), 60)
                            + "\", which is not a site of this company. Send DexLanka the site ID shown under Administration → Licence.");
    }

    String installationId() {
        if (installationId == null)
            installationId = s.db().queryForObject("SELECT installation_id FROM licence_installation", String.class);
        return installationId;
    }

    Instant now() {
        return clock.instant();
    }

    // ------------------------------------------------------------------ install / replace

    /** Validates a licence file for {@code tenant} at the current (trusted) time; {@link LicenceException} otherwise. */
    Validated validate(String tenant, String document) {
        var signed = SignedDocument.verify(document, keys, Licence.TYPE);
        var licence = Licence.parse(signed.payload());
        checkBinding(tenant, licence);
        Instant now = status(tenant).evaluation().effectiveNow();
        if (now.isBefore(licence.validFrom()))
            throw new LicenceException(
                    LicenceException.NOT_YET_VALID,
                    "This licence is valid from " + day(licence.validFrom()) + ". Install it on or after that date.");
        if (!now.isBefore(licence.graceEndsAt()))
            throw new LicenceException(
                    LicenceException.EXPIRED,
                    "This licence expired on " + day(licence.expiresAt())
                            + " and its grace period has ended. Ask DexLanka for a renewal.");
        var revoked = s.list(
                "SELECT revoked_at FROM licence_revocations WHERE tenant_id=? AND licence_id=?",
                tenant,
                licence.licenceId());
        if (!revoked.isEmpty())
            throw new LicenceException(
                    LicenceException.REVOKED,
                    "Licence " + licence.licenceId() + " was revoked by DexLanka on "
                            + day(instant(revoked.getFirst().get("revoked_at")))
                            + ". Ask DexLanka for a new licence.");
        return new Validated(licence, signed.keyId());
    }

    /** {@code POST /api/licence}: install or replace the company's licence (ADMIN). */
    public Map<String, Object> install(Actor a, LicenceCommands.Install c, String key) {
        a.allow();
        Validated v;
        try {
            v = validate(a.tenant(), c.content());
        } catch (LicenceException e) {
            separateTx.executeWithoutResult(t -> s.audit(
                    a,
                    "LICENCE_REJECTED",
                    Licence.clip(c.fileName(), 120),
                    e.code() + ": " + Licence.clip(e.getMessage(), 300)));
            throw e;
        }
        return tx.execute(t -> s.once(a, key, "licence-install", c, () -> store(a, v, c.content(), "UPLOAD", a.id())));
    }

    /** Stores a validated licence as the company's current one. Runs inside the tenant lock. */
    Map<String, Object> store(Actor a, Validated v, String document, String source, String installedBy) {
        String tenant = a.tenant();
        Licence l = v.licence();
        String sha = Canonical.sha256(document);
        State before = status(tenant).state();
        var current = s.list(
                "SELECT id,licence_id,document_sha256 FROM licences WHERE tenant_id=? AND status='CURRENT' FOR UPDATE",
                tenant);
        var result = new LinkedHashMap<String, Object>();
        result.put("licenceId", l.licenceId());
        result.put("licensee", l.licensee());
        result.put("expiresAt", l.expiresAt().toString());
        result.put("maxActiveUsers", l.maxActiveUsers());
        if (!current.isEmpty() && sha.equals(current.getFirst().get("document_sha256"))) {
            result.put("alreadyInstalled", true);
            result.put("state", before.name());
            return result;
        }
        if (!current.isEmpty())
            s.db().update(
                            "UPDATE licences SET status='REPLACED',replaced_at=now() WHERE tenant_id=? AND id=?",
                            tenant,
                            current.getFirst().get("id"));
        s.db().update(
                        """
                        INSERT INTO licences(id,tenant_id,licence_id,document,document_sha256,key_id,licensee,site_id,edition,
                          max_active_users,valid_from,expires_at,grace_days,online_check_url,source,status,installed_by,installed_by_name)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'CURRENT',?,?)""",
                        Store.id(),
                        tenant,
                        l.licenceId(),
                        document,
                        sha,
                        v.keyId(),
                        l.licensee(),
                        l.siteId(),
                        l.edition(),
                        l.maxActiveUsers(),
                        Timestamp.from(l.validFrom()),
                        Timestamp.from(l.expiresAt()),
                        l.graceDays(),
                        l.onlineCheckUrl(),
                        source,
                        installedBy,
                        a.name());
        Instant firstCheck = l.onlineCheckUrl() == null || !settings.online().enabled()
                ? null
                : clock.instant().plus(Duration.ofMinutes(10));
        s.db().update(
                        """
                        UPDATE licence_status SET user_limit=?,online_next_check_at=?,online_failures=0,updated_at=now()
                        WHERE tenant_id=?""",
                        settings.enforce() ? l.maxActiveUsers() : null,
                        firstCheck == null ? null : Timestamp.from(firstCheck),
                        tenant);
        boolean replaced = !current.isEmpty();
        String detail = "licence " + l.licenceId() + " for " + l.licensee() + ", site " + l.siteId() + ": "
                + l.maxActiveUsers() + " active users, valid until " + day(l.expiresAt()) + " (" + l.graceDays()
                + " days' grace)" + ("ONLINE".equals(source) ? "; received from the online licence service" : "");
        if (replaced)
            s.audit(
                    a,
                    "LICENCE_REPLACED",
                    l.licenceId(),
                    "Replaced " + current.getFirst().get("licence_id") + " with " + detail);
        else s.audit(a, "LICENCE_INSTALLED", l.licenceId(), "Installed " + detail);
        State after = status(tenant).state();
        recordTransition(a, before, after);
        result.put("replaced", replaced);
        result.put("state", after.name());
        return result;
    }

    /** Records the state after a change made in this transaction (call inside the tenant lock). */
    void transition(Actor a, State before) {
        recordTransition(a, before, status(a.tenant()).state());
    }

    /** Writes {@code licence_status.last_state} and audits a change (call inside the tenant lock). */
    private void recordTransition(Actor a, State before, State after) {
        s.db().update(
                        "UPDATE licence_status SET last_state=?,last_state_at=now(),updated_at=now() WHERE tenant_id=?",
                        after.name(),
                        a.tenant());
        if (before != after)
            s.audit(
                    a,
                    "LICENCE_STATE_CHANGED",
                    "licence",
                    label(before) + " → " + label(after)
                            + (readOnlyState(after) && settings.enforce()
                                    ? "; the workspace is read-only (data stays available for viewing and export)"
                                    : ""));
    }

    // ------------------------------------------------------------------ background bookkeeping

    /**
     * Raises every company's latest trusted time to the system time and records state changes. Called by the scheduler
     * with the real clock. Never blocks data access.
     */
    void tickAll() {
        // MB-1c: one transaction per company, under its row-level security context. MB-1e: one company's failure no
        // longer ends the run for the companies after it.
        TenantScope.forEachTenant(
                s.db().queryForList("SELECT id FROM tenants ORDER BY id", String.class),
                WORKER,
                tenant -> tx.executeWithoutResult(t -> tickIn(tenant)));
    }

    /** {@link #tickAll} for one company (tests use it with a fixed clock), under its context. */
    void tick(String tenant) {
        TenantScope.run(tenant, WORKER, () -> tickIn(tenant));
    }

    private void tickIn(String tenant) {
        Timestamp now = Timestamp.from(clock.instant());
        s.db().update(
                        "UPDATE licence_status SET latest_trusted_at=? WHERE tenant_id=? AND latest_trusted_at<?",
                        now,
                        tenant,
                        now);
        recordState(tenant);
    }

    /** Audits a state change or a newly detected clock rollback since the last recorded state. */
    void recordState(String tenant) {
        var st = status(tenant);
        if (st.row().isEmpty()) return;
        Object last = st.row().get("last_state");
        boolean rollback = st.evaluation().clockBehind();
        boolean flagged = st.row().get("clock_rollback_at") != null;
        if (last == null && rollback == flagged) {
            s.db().update(
                            "UPDATE licence_status SET last_state=?,last_state_at=now() WHERE tenant_id=? AND last_state IS NULL",
                            st.state().name(),
                            tenant);
            return;
        }
        if (st.state().name().equals(last) && rollback == flagged) return;
        tx.executeWithoutResult(t -> {
            s.one("SELECT id FROM tenants WHERE id=? FOR UPDATE", tenant);
            var fresh = status(tenant);
            var row = s.one("SELECT * FROM licence_status WHERE tenant_id=? FOR UPDATE", tenant);
            var system = system(tenant);
            String previous = (String) row.get("last_state");
            State now = fresh.state();
            if (previous == null)
                s.db().update(
                                "UPDATE licence_status SET last_state=?,last_state_at=now() WHERE tenant_id=?",
                                now.name(),
                                tenant);
            else if (!previous.equals(now.name())) recordTransition(system, State.valueOf(previous), now);
            boolean behind = fresh.evaluation().clockBehind();
            if (behind && row.get("clock_rollback_at") == null) {
                s.db().update("UPDATE licence_status SET clock_rollback_at=now() WHERE tenant_id=?", tenant);
                s.audit(
                        system,
                        "LICENCE_CLOCK_ROLLBACK",
                        "licence",
                        "The system clock is " + duration(fresh.evaluation().clockBehindBy())
                                + " behind the latest trusted time; licence dates are evaluated with the trusted time. Correct the computer's date and time.");
            } else if (!behind && row.get("clock_rollback_at") != null)
                s.db().update("UPDATE licence_status SET clock_rollback_at=NULL WHERE tenant_id=?", tenant);
        });
    }

    /**
     * Sets every company's enforced user limit from its verified current licence (none when enforcement is off). Runs
     * at startup, so changing {@code app.licensing.enforce} takes effect on restart.
     */
    void syncUserLimits() {
        // MB-1c: the companies with a licence or a limit come from V120's platform_licensed_workspaces.
        TenantScope.forEachTenant(licensedWorkspaces(), WORKER, this::syncUserLimit);
    }

    /** V120 {@code platform_licensed_workspaces}: companies with a current licence or an enforced user limit. */
    private List<String> licensedWorkspaces() {
        return s.db().queryForList("SELECT * FROM platform_licensed_workspaces()", String.class);
    }

    private void syncUserLimit(String workspace) {
        for (var r : s.list("""
                SELECT st.tenant_id,st.user_limit,l.document FROM licence_status st
                LEFT JOIN licences l ON l.tenant_id=st.tenant_id AND l.status='CURRENT'
                WHERE st.tenant_id=? AND (l.id IS NOT NULL OR st.user_limit IS NOT NULL)""", workspace)) {
            String tenant = str(r, "tenant_id");
            Integer limit = null;
            if (settings.enforce() && r.get("document") != null) {
                try {
                    limit = verifyStored(tenant, r.get("document").toString()).maxActiveUsers();
                } catch (LicenceException e) {
                    limit = null;
                }
            }
            if (!Objects.equals(limit, r.get("user_limit")))
                s.db().update("UPDATE licence_status SET user_limit=? WHERE tenant_id=?", limit, tenant);
        }
    }

    static Actor system(String tenant) {
        return new Actor("system", tenant, "", SYSTEM_NAME, "SYSTEM");
    }

    // ------------------------------------------------------------------ read models

    /** {@code GET /api/licence} (ADMIN): everything the Licence section shows. */
    public Map<String, Object> detail(Actor a) {
        a.allow();
        String tenant = a.tenant();
        var st = status(tenant);
        var e = st.evaluation();
        var out = summary(st, true);
        Licence l = st.licence();
        if (l != null) {
            var licence = new LinkedHashMap<String, Object>();
            licence.put("licenceId", l.licenceId());
            licence.put("licensee", l.licensee());
            licence.put("tenantId", l.tenantId());
            licence.put("siteId", l.siteId());
            licence.put("siteName", siteName(tenant, l));
            licence.put("installationId", l.installationId());
            licence.put("edition", l.edition());
            licence.put("features", l.features());
            licence.put("maxActiveUsers", l.maxActiveUsers());
            licence.put("issuedAt", l.issuedAt());
            licence.put("validFrom", l.validFrom());
            licence.put("expiresAt", l.expiresAt());
            licence.put("graceDays", l.graceDays());
            licence.put("onlineCheck", l.onlineCheckUrl() != null);
            licence.put("keyId", st.row().get("key_id"));
            licence.put("source", st.row().get("source"));
            licence.put("installedAt", st.row().get("installed_at"));
            licence.put("installedBy", st.row().get("installed_by_name"));
            out.put("licence", licence);
        } else out.put("licence", null);
        out.put(
                "problem",
                st.problem() == null
                        ? null
                        : Map.of(
                                "code",
                                st.problem().code(),
                                "message",
                                st.problem().getMessage()));
        out.put("revocationReason", st.revocationReason());
        long active =
                s.db().queryForObject("SELECT count(*) FROM users WHERE tenant_id=? AND active", Long.class, tenant);
        var users = new LinkedHashMap<String, Object>();
        users.put("active", active);
        users.put("max", l == null ? null : l.maxActiveUsers());
        users.put("enforced", st.enforced() && st.row().get("user_limit") != null);
        out.put("users", users);
        var clockInfo = new LinkedHashMap<String, Object>();
        clockInfo.put("systemTime", clock.instant());
        clockInfo.put("trustedTime", st.row().get("latest_trusted_at"));
        clockInfo.put("behind", e.clockBehind());
        clockInfo.put("behindMinutes", e.clockBehindBy().toMinutes());
        out.put("clock", clockInfo);
        var online = new LinkedHashMap<String, Object>();
        online.put("configured", l != null && l.onlineCheckUrl() != null);
        online.put("enabled", settings.online().enabled());
        online.put("lastCheckAt", st.row().get("online_last_check_at"));
        online.put("lastResult", st.row().get("online_last_result"));
        online.put("lastMessage", st.row().get("online_last_message"));
        online.put("nextCheckAt", st.row().get("online_next_check_at"));
        online.put("failures", st.row().get("online_failures"));
        out.put("online", online);
        var installation = new LinkedHashMap<String, Object>();
        installation.put("installationId", installationId());
        installation.put("tenantId", tenant);
        installation.put(
                "company", s.one("SELECT name FROM tenants WHERE id=?", tenant).get("name"));
        installation.put(
                "sites", s.list("SELECT id,name,location FROM factories WHERE tenant_id=? ORDER BY name,id", tenant));
        installation.put("activeUsers", active);
        installation.put("devKeysTrusted", keys.trustsDevelopmentKeys());
        installation.put("vendorKeys", keys.vendorKeyCount());
        out.put("installation", installation);
        out.put("history", s.list("""
                        SELECT id,licence_id,licensee,site_id,edition,max_active_users,valid_from,expires_at,grace_days,
                               source,status,installed_by_name,installed_at,replaced_at,key_id
                        FROM licences WHERE tenant_id=? ORDER BY installed_at DESC,id DESC LIMIT 10""", tenant));
        return out;
    }

    /** The {@code licence} key of {@code /api/state}: what the header banner and attention center need. */
    public Map<String, Object> summary(Actor viewer) {
        return summary(status(viewer.tenant()), "ADMIN".equals(viewer.role()));
    }

    private Map<String, Object> summary(Status st, boolean admin) {
        var e = st.evaluation();
        var out = new LinkedHashMap<String, Object>();
        out.put("state", e.state().name());
        out.put("readOnly", e.readOnly());
        out.put("enforced", st.enforced());
        out.put("endsAt", e.endsAt());
        out.put("graceEndsAt", e.graceEndsAt());
        out.put("daysLeft", e.daysLeft());
        out.put("graceDaysLeft", e.graceDaysLeft());
        out.put("evaluationEndsAt", e.evaluationEndsAt());
        out.put("evaluationDaysLeft", e.evaluationDaysLeft());
        out.put("expiringSoon", e.expiringSoon());
        out.put("revoked", e.revoked());
        out.put("message", message(st));
        if (admin) out.put("clockWarning", e.clockBehind());
        return out;
    }

    private String siteName(String tenant, Licence l) {
        var rows = s.list("SELECT name FROM factories WHERE tenant_id=? AND id=?", tenant, l.siteId());
        return rows.isEmpty() ? l.siteName() : str(rows.getFirst(), "name");
    }

    // ------------------------------------------------------------------ wording

    static boolean readOnlyState(State state) {
        return state == State.EXPIRED || state == State.MISSING || state == State.INVALID;
    }

    static final String SAFE = "Your data is safe and can still be viewed and exported.";

    /** The plain-language sentence for the banner, the attention center and the read-only error. */
    String message(Status st) {
        var e = st.evaluation();
        return switch (e.state()) {
            case VALID ->
                e.expiringSoon()
                        ? "Your licence expires on " + day(e.endsAt()) + " (" + inDays(e.daysLeft())
                                + "). Ask DexLanka for a renewal and install it under Administration → Licence."
                        : "Licensed until " + day(e.endsAt()) + ".";
            case GRACE ->
                (e.revoked()
                                ? "Your licence was revoked by DexLanka on " + day(e.endsAt()) + "."
                                : "Your licence expired on " + day(e.endsAt()) + ".")
                        + " Everything keeps working during the grace period until " + day(e.graceEndsAt()) + " ("
                        + inDays(e.graceDaysLeft()) + "); after that the workspace becomes read-only. " + SAFE;
            case EXPIRED ->
                "Read-only: the licence "
                        + (e.revoked() ? "was revoked on " : "expired on ")
                        + day(e.endsAt()) + " and its grace period has ended. " + SAFE
                        + " An administrator can install a renewed licence under Administration → Licence.";
            case MISSING ->
                "Read-only: no licence is installed and the evaluation period ended on "
                        + day(e.evaluationEndsAt()) + ". " + SAFE
                        + " An administrator can install a licence under Administration → Licence.";
            case INVALID ->
                "Read-only: the installed licence is not valid for this installation"
                        + (st.problem() == null ? "" : " (" + st.problem().getMessage() + ")") + ". " + SAFE
                        + " An administrator can install a valid licence under Administration → Licence.";
            case EVALUATION ->
                "Evaluation period: " + inDays(e.evaluationDaysLeft()) + " left (until "
                        + day(e.evaluationEndsAt()) + ")"
                        + (st.problem() == null
                                ? ""
                                : "; the installed licence is not valid: "
                                        + st.problem().getMessage())
                        + ". Install a licence under Administration → Licence.";
            case DEMO -> "Demonstration: licensing is not enforced in this workspace.";
        };
    }

    static String label(State state) {
        return switch (state) {
            case VALID -> "Valid";
            case GRACE -> "Grace period";
            case EXPIRED -> "Expired (read-only)";
            case EVALUATION -> "Evaluation";
            case MISSING -> "No licence (read-only)";
            case INVALID -> "Invalid licence (read-only)";
            case DEMO -> "Demonstration";
        };
    }

    static String day(Instant instant) {
        return instant == null ? "—" : DAY.format(instant.atZone(BUSINESS_ZONE));
    }

    private static String inDays(long days) {
        return days == 0 ? "less than a day" : days == 1 ? "1 day" : days + " days";
    }

    private static String duration(Duration d) {
        if (d.toDays() >= 1) return d.toDays() + (d.toDays() == 1 ? " day" : " days");
        if (d.toHours() >= 1) return d.toHours() + (d.toHours() == 1 ? " hour" : " hours");
        return d.toMinutes() + " minutes";
    }

    static Instant instant(Object value) {
        return switch (value) {
            case null -> null;
            case Timestamp t -> t.toInstant();
            case java.time.OffsetDateTime o -> o.toInstant();
            case Instant i -> i;
            default -> Instant.parse(value.toString());
        };
    }

    List<String> tenantsToCheckOnline(Instant now) {
        var due = new ArrayList<String>();
        for (String workspace : licensedWorkspaces())
            due.addAll(TenantScope.call(
                    workspace, WORKER, () -> s.db().queryForList("""
                                    SELECT st.tenant_id FROM licence_status st
                                    JOIN licences l ON l.tenant_id=st.tenant_id AND l.status='CURRENT' AND l.online_check_url IS NOT NULL
                                    WHERE st.tenant_id=? AND st.online_next_check_at IS NOT NULL AND st.online_next_check_at<=?""", String.class, workspace, Timestamp.from(now))));
        return due;
    }

    LicensingSettings settings() {
        return settings;
    }

    KeyRing keys() {
        return keys;
    }

    TransactionTemplate tx() {
        return tx;
    }

    Store store() {
        return s;
    }
}
