package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * V114 (MB-0i) attack tests for the platform operator: exactly one operator, step-up, operator sessions (idle,
 * absolute, one session), sign-in delays that never lock the operator out, host and network gating, the hash-chained
 * platform audit and break-glass recovery. Client-admin routes: {@code operator.OperatorClientAdminsTest}.
 */
class OperatorHardeningTest extends IntegrationTestBase {
    static final String PASSWORD = "operator-hardening-password-1";
    static final String CONSOLE = "/api/operator";
    static final Map<String, String> REASON = Map.of("reason", "Approved support request");

    @Autowired
    OperatorMfaService mfa;

    @Autowired
    OperatorSessions sessions;

    @Autowired
    OperatorStepUp stepUp;

    @Autowired
    OperatorAccess access;

    @Autowired
    OperatorRecovery recovery;

    @AfterEach
    void restoreClocksAndGates() {
        mfa.clock(null);
        sessions.clock(null);
        stepUp.clock(null);
        access.configure("", "");
    }

    // ------------------------------------------------------------------ exactly one operator

    @Test
    void aSecondOperatorCannotBeCreatedRetiredOrDeleted() {
        var op = OperatorFixture.operator(s.db(), "unused");
        assertThatThrownBy(() -> update(
                        "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,'unused')",
                        id(),
                        id() + "@example.test",
                        "Second operator"))
                .hasMessageContaining("platform_operators_exactly_one");
        assertThatThrownBy(
                        () -> update("UPDATE platform_operators SET retired_at=now(),active=false WHERE id=?", op.id()))
                .hasMessageContaining("exactly one platform operator");
        assertThatThrownBy(() -> update("DELETE FROM platform_operators WHERE id=?", op.id()))
                .hasMessageContaining("cannot be deleted");
        // Not even the schema owner, with the guard triggers on.
        asOwnerRolledBack(db -> assertThatThrownBy(() -> db.update(
                        "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,'unused')",
                        id(),
                        id() + "@example.test",
                        "Owner's second operator"))
                .hasMessageContaining("platform_operators_exactly_one"));
        assertThat(count("SELECT count(*) FROM platform_operators WHERE retired_at IS NULL"))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ the boundary

    @Test
    void workspaceUsersAreRefusedOnEveryOperatorRouteAndOperatorsOnWorkspaceData() throws Exception {
        var tenant = createTenant("Operator boundary").id();
        var admin = createUser(tenant, "ADMIN");
        var planner = createUser(tenant, "PLANNER");
        for (var actor : List.of(admin, planner)) {
            for (String path :
                    List.of("/plans", "/workspaces", "/workspaces/" + tenant + "/admins", "/audit", "/audit/verify")) {
                query(actor, CONSOLE + path)
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("OPERATOR_ONLY"));
            }
            for (String path : List.of(
                    "/step-up",
                    "/session/keep-alive",
                    "/workspaces/" + tenant + "/admins",
                    "/workspaces/" + tenant + "/admins/" + actor.id() + "/disable",
                    "/workspaces/" + tenant + "/admins/" + actor.id() + "/reset-password",
                    "/workspaces/" + tenant + "/suspend")) {
                command(actor, CONSOLE + path, REASON).andExpect(status().isForbidden());
            }
            // An encoded spelling of the console reaches the same boundary.
            int encoded = mvc.perform(get(URI.create("/api/%6Fperator/workspaces/" + tenant + "/admins"))
                            .with(as(actor)))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            assertThat(encoded).isIn(400, 403);
        }
        var op = OperatorFixture.session(s.db(), OperatorFixture.operator(s.db(), "unused"));
        for (String path : List.of("/api/state", "/api/items", "/api/admin/users", "/api/receivables/invoices")) {
            mvc.perform(get(path).session(op))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("OPERATOR_FORBIDDEN"));
        }
    }

    // ------------------------------------------------------------------ step-up

    @Test
    void dangerousActionsNeedAFreshStepUpWhichExpiresAfterFiveMinutes() throws Exception {
        var enrolled = enrolledOperator();
        var tenant = createTenant("Step-up target").id();
        var session = OperatorFixture.sessionWithoutStepUp(s.db(), enrolled.op());
        String suspend = CONSOLE + "/workspaces/" + tenant + "/suspend";

        // No step-up: 401 problem+json STEP_UP_REQUIRED, checked before the Idempotency-Key and the body.
        mvc.perform(post(suspend).with(csrf()).session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value(OperatorStepUp.CODE))
                .andExpect(jsonPath("$.stepUpValidMinutes").value(5))
                .andExpect(jsonPath("$.message").value(OperatorStepUp.MESSAGE))
                .andExpect(jsonPath("$.detail").value(OperatorStepUp.MESSAGE))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.instance").value(suspend))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
        // Still signed in: a read works.
        mvc.perform(get(CONSOLE + "/plans").session(session)).andExpect(status().isOk());
        command(session, suspend, REASON).andExpect(status().isUnauthorized());
        // The same through an encoded spelling of the route.
        int encoded = mvc.perform(post(URI.create(CONSOLE + "/workspaces/" + tenant + "/susp%65nd"))
                        .with(csrf())
                        .session(session)
                        .header("Idempotency-Key", id())
                        .contentType("application/json")
                        .content(toJson(REASON)))
                .andReturn()
                .getResponse()
                .getStatus();
        assertThat(encoded).isIn(400, 401);
        // The operator's recovery-code regeneration needs it too.
        command(session, "/api/auth/mfa/recovery-codes", Map.of("currentPassword", PASSWORD, "code", "000000"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(OperatorStepUp.CODE));
        assertThat(row("SELECT status FROM tenants WHERE id=?", tenant)).containsEntry("status", "ACTIVE");

        // Wrong password or code: 409, recorded; no step-up.
        long time = enrolled.time() + 60_000;
        mfa.clock(() -> time);
        String code = Totp.code(enrolled.secret(), time / 1000 / Totp.STEP_SECONDS);
        stepUp(session, "wrong-password-123456", code).andExpect(status().isConflict());
        stepUp(session, PASSWORD, "123456").andExpect(status().isConflict());
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE event='MFA_FAILED' AND kind='OPERATOR' AND user_id=? AND detail LIKE 'Step-up refused%'",
                        enrolled.op().id()))
                .isGreaterThanOrEqualTo(2);
        command(session, suspend, REASON).andExpect(status().isUnauthorized());

        // Password and a fresh code: allowed for five minutes.
        stepUp(session, PASSWORD, code)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.method").value("TOTP"))
                .andExpect(jsonPath("$.stepUpUntil").isNotEmpty());
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE operator_id=? AND action='OPERATOR_STEP_UP'",
                        enrolled.op().id()))
                .isPositive();
        String key = id();
        mvc.perform(commandRequest(suspend, REASON, key).session(session)).andExpect(status().isOk());
        command(session, CONSOLE + "/workspaces/" + tenant + "/reactivate", REASON)
                .andExpect(status().isOk());

        // Six minutes later the step-up is over, even for a replay of the same command.
        long later = System.currentTimeMillis() + 6 * 60_000;
        stepUp.clock(() -> later);
        mvc.perform(commandRequest(suspend, REASON, key).session(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(OperatorStepUp.CODE));
        // Reads and the keep-alive never need one.
        mvc.perform(get(CONSOLE + "/plans").session(session)).andExpect(status().isOk());
        mvc.perform(post(OperatorSessions.KEEP_ALIVE).with(csrf()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.session.idleTimeoutMinutes").value(15))
                .andExpect(jsonPath("$.session.stepUpUntil").isEmpty());
    }

    @Test
    void stepUpNeedsCsrfAndAnOperator() throws Exception {
        var session = OperatorFixture.session(s.db(), OperatorFixture.operator(s.db(), "unused"));
        mvc.perform(post(OperatorStepUp.ROUTE)
                        .session(session)
                        .contentType("application/json")
                        .content(toJson(Map.of("password", PASSWORD, "code", "123456"))))
                .andExpect(status().isForbidden());
        mvc.perform(post(CONSOLE + "/workspaces/" + id() + "/admins")
                        .session(session)
                        .header("Idempotency-Key", id())
                        .contentType("application/json")
                        .content(toJson(REASON)))
                .andExpect(status().isForbidden());
        mvc.perform(post(OperatorStepUp.ROUTE)
                        .with(csrf())
                        .contentType("application/json")
                        .content(toJson(Map.of("password", PASSWORD, "code", "123456"))))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ sessions

    @Test
    void aCompletedSignInEndsTheOperatorsOtherSession() throws Exception {
        var enrolled = enrolledOperator();
        var first = enrolled.session();
        mvc.perform(get(CONSOLE + "/plans").session(first)).andExpect(status().isOk());

        // A password alone (no code yet) leaves the first session alone.
        var second = login(enrolled.op().email(), PASSWORD);
        mvc.perform(get(CONSOLE + "/plans").session(first)).andExpect(status().isOk());

        long time = enrolled.time() + 60_000;
        mfa.clock(() -> time);
        // The sign-in is complete (and recorded with this address) at the code step.
        mvc.perform(commandRequest(
                                "/api/auth/mfa/verify", Map.of("code", Totp.code(enrolled.secret(), time / 1000 / 30)))
                        .session(second)
                        .with(r -> {
                            r.setRemoteAddr("10.20.30.40");
                            return r;
                        }))
                .andExpect(status().isOk());
        mvc.perform(get(CONSOLE + "/plans").session(second)).andExpect(status().isOk());
        mvc.perform(get(CONSOLE + "/plans").session(first))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("OPERATOR_SESSION_ENDED"))
                .andExpect(jsonPath("$.reason").value("REPLACED"));

        var me = json(mvc.perform(get("/api/auth/me").session(second)).andExpect(status().isOk()));
        assertThat(me).containsKeys("lastLoginAddress", "previousSignIn", "session");
        assertThat(me).containsEntry("lastLoginAddress", "10.20.30.40");
        assertThat(me.get("previousSignIn")).isNotNull();
        @SuppressWarnings("unchecked")
        var info = (Map<String, Object>) me.get("session");
        assertThat(info).containsEntry("idleTimeoutMinutes", 15).containsKeys("startedAt", "expiresAt", "stepUpUntil");
        assertThat(info.get("stepUpUntil")).isNotNull();
    }

    @Test
    void anOperatorSessionEndsAfterFifteenIdleMinutesAndEightHoursInAll() throws Exception {
        var op = OperatorFixture.operator(s.db(), "unused");
        var idle = OperatorFixture.session(s.db(), op);
        long start = System.currentTimeMillis();
        sessions.clock(() -> start + 14 * 60_000);
        mvc.perform(get(CONSOLE + "/plans").session(idle)).andExpect(status().isOk());
        // The request above renewed the idle timer: 14 more minutes are fine, 16 are not.
        sessions.clock(() -> start + 28 * 60_000);
        mvc.perform(post(OperatorSessions.KEEP_ALIVE).with(csrf()).session(idle))
                .andExpect(status().isOk());
        sessions.clock(() -> start + 45 * 60_000);
        mvc.perform(get(CONSOLE + "/plans").session(idle))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.reason").value("IDLE"));

        var old = OperatorFixture.session(s.db(), op);
        old.setAttribute(OperatorSessions.STARTED, start - 8 * 3_600_000L - 60_000);
        sessions.clock(null);
        mvc.perform(get(CONSOLE + "/plans").session(old))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.reason").value("EXPIRED"));
        assertThat(old.isInvalid()).isTrue();
    }

    // ------------------------------------------------------------------ sign-in protection

    @Test
    void wrongPasswordsDelayTheirAddressButNeverLockTheOperatorOut() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        String attacker = SignInProtectionTest.address();
        for (int i = 0; i < 3; i++)
            signIn(attacker, op.email(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        signIn(attacker, op.email(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
                .andExpect(header().exists("Retry-After"));
        // The name itself is not locked: the operator's own address still signs in.
        signIn(SignInProtectionTest.address(), op.email(), PASSWORD).andExpect(status().isOk());
        assertThat(count("SELECT count(*) FROM sign_in_lockouts WHERE account=?", op.email()))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE action='OPERATOR_SIGN_IN_DELAYED' AND reference=?",
                        attacker))
                .isPositive();
    }

    @Test
    void aRecoveryCodeStillWorksWhileAuthenticatorCodesAreRefused() throws Exception {
        var enrolled = enrolledOperator();
        var pending = login(enrolled.op().email(), PASSWORD);
        for (int i = 0; i < 6; i++) {
            int status = command(pending, "/api/auth/mfa/verify", Map.of("code", "00000" + i))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            assertThat(status).isIn(409, 429);
        }
        command(pending, "/api/auth/mfa/verify", Map.of("code", "111111")).andExpect(status().isTooManyRequests());
        command(
                        pending,
                        "/api/auth/mfa/verify",
                        Map.of("code", enrolled.recoveryCodes().getFirst()))
                .andExpect(status().isOk());
        mvc.perform(get(CONSOLE + "/plans").session(pending)).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ host and networks

    @Test
    void theConsoleAnswersOnlyOnTheOperatorHostFromAllowedNetworks() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        var workspaceAdmin = createUser(createTenant("Host gate").id(), "ADMIN", PASSWORD);
        access.configure("ops.example.test", "203.0.113.0/24");

        var inside = OperatorFixture.session(s.db(), op);
        mvc.perform(from(get(CONSOLE + "/plans").session(inside), "ops.example.test", "203.0.113.7"))
                .andExpect(status().isOk());
        // Workspace routes are refused on the operator host, even for the operator.
        mvc.perform(from(get("/api/state").session(inside), "ops.example.test", "203.0.113.7"))
                .andExpect(status().isNotFound());
        // The wrong host, or an address outside the networks: 404, and the operator session ends.
        mvc.perform(from(get(CONSOLE + "/plans").session(inside), "erp.example.test", "203.0.113.7"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Not found"));
        assertThat(inside.isInvalid()).isTrue();
        var outside = OperatorFixture.session(s.db(), op);
        mvc.perform(from(get(CONSOLE + "/plans").session(outside), "ops.example.test", "198.51.100.9"))
                .andExpect(status().isNotFound());
        assertThat(outside.isInvalid()).isTrue();
        // Without a session the console is the same 404, not a 401 that confirms it exists.
        mvc.perform(from(get(CONSOLE + "/plans"), "erp.example.test", "198.51.100.9"))
                .andExpect(status().isNotFound());

        // The operator's sign-in from outside: refused like a wrong password, without checking or counting it.
        long failures = count("SELECT count(*) FROM platform_operator_sign_in_failures");
        mvc.perform(from(signInRequest(op.email(), PASSWORD), "ops.example.test", "198.51.100.9"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Email or password is incorrect"));
        assertThat(count("SELECT count(*) FROM platform_operator_sign_in_failures"))
                .isEqualTo(failures);
        mvc.perform(from(signInRequest(op.email(), PASSWORD), "erp.example.test", "203.0.113.7"))
                .andExpect(status().isUnauthorized());
        mvc.perform(from(signInRequest(op.email(), PASSWORD), "ops.example.test", "203.0.113.8"))
                .andExpect(status().isOk());
        // Workspace users cannot sign in on the operator host, and still can on their own.
        mvc.perform(from(signInRequest(workspaceAdmin.email(), PASSWORD), "ops.example.test", "203.0.113.9"))
                .andExpect(status().isUnauthorized());
        mvc.perform(from(signInRequest(workspaceAdmin.email(), PASSWORD), "erp.example.test", "198.51.100.10"))
                .andExpect(status().isOk());
        assertThatThrownBy(() -> access.configure("", "not-a-network"))
                .hasMessageContaining("app.operator.allowed-networks");
    }

    // ------------------------------------------------------------------ audit chain

    @Test
    void theAuditChainVerifiesAndReportsTheFirstTamperedRow() throws Exception {
        var session = OperatorFixture.session(s.db(), OperatorFixture.operator(s.db(), "unused"));
        String tenant = createTenant("Audit chain").id();
        command(session, CONSOLE + "/workspaces/" + tenant + "/suspend", REASON).andExpect(status().isOk());
        var intact = json(
                mvc.perform(get(CONSOLE + "/audit/verify").session(session)).andExpect(status().isOk()));
        assertThat(intact).containsEntry("intact", true).containsEntry("firstBroken", null);

        var target = row(
                "SELECT id,chain_no,detail FROM platform_audit_events WHERE action='WORKSPACE_SUSPENDED' AND workspace_id=?",
                tenant);
        long chainNo = ((Number) target.get("chain_no")).longValue();
        assertThatThrownBy(
                () -> update("UPDATE platform_audit_events SET detail='edited' WHERE id=?", str(target, "id")));
        asOwnerRolledBack(db -> assertThatThrownBy(() ->
                        db.update("UPDATE platform_audit_events SET detail='edited' WHERE id=?", str(target, "id")))
                .hasMessageContaining("immutable"));
        try {
            withTriggersOff(db -> db.update(
                    "UPDATE platform_audit_events SET detail='Nothing happened' WHERE id=?", str(target, "id")));
            mvc.perform(get(CONSOLE + "/audit/verify").session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.intact").value(false))
                    .andExpect(jsonPath("$.firstBroken.chainNo").value(chainNo))
                    .andExpect(jsonPath("$.firstBroken.id").value(str(target, "id")))
                    .andExpect(jsonPath("$.firstBroken.reason").value("HASH_MISMATCH"));
        } finally {
            withTriggersOff(db -> db.update(
                    "UPDATE platform_audit_events SET detail=? WHERE id=?", target.get("detail"), str(target, "id")));
        }
        mvc.perform(get(CONSOLE + "/audit/verify").session(session))
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.head.hash").isNotEmpty());
        mvc.perform(get(CONSOLE + "/audit").param("limit", "5").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].action").value("PLATFORM_AUDIT_VERIFIED"))
                .andExpect(jsonPath("$.rows[0].chainNo").isNumber());
        mvc.perform(get(CONSOLE + "/audit").param("workspaceId", tenant).session(session))
                .andExpect(jsonPath("$.rows[0].action").value("WORKSPACE_SUSPENDED"))
                .andExpect(jsonPath("$.rows[0].changes.before.status").value("ACTIVE"))
                .andExpect(jsonPath("$.rows[0].changes.after.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.rows[0].ip").isNotEmpty())
                .andExpect(jsonPath("$.rows[0].requestId").isNotEmpty());
    }

    @Test
    void theAuditCanBeFilteredToOneWorkspaceWithPaging() throws Exception {
        var session = OperatorFixture.session(s.db(), OperatorFixture.operator(s.db(), "unused"));
        String tenant = createTenant("Audit filter").id();
        command(session, CONSOLE + "/workspaces/" + tenant + "/suspend", REASON).andExpect(status().isOk());
        command(session, CONSOLE + "/workspaces/" + tenant + "/reactivate", REASON)
                .andExpect(status().isOk());
        command(session, CONSOLE + "/workspaces/" + createTenant("Other").id() + "/suspend", REASON)
                .andExpect(status().isOk());
        var first = json(mvc.perform(get(CONSOLE + "/audit")
                        .param("workspaceId", tenant)
                        .param("limit", "1")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].action").value("WORKSPACE_REACTIVATED"))
                .andExpect(jsonPath("$.rows[0].workspaceId").value(tenant)));
        mvc.perform(get(CONSOLE + "/audit")
                        .param("workspaceId", tenant)
                        .param("limit", "1")
                        .param("cursor", str(first, "nextCursor"))
                        .session(session))
                .andExpect(jsonPath("$.rows[0].action").value("WORKSPACE_SUSPENDED"))
                .andExpect(jsonPath("$.rows[0].workspaceId").value(tenant));
        mvc.perform(get(CONSOLE + "/audit").param("workspaceId", "bad id!").session(session))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ break-glass recovery

    @Test
    void breakGlassRecoveryResetsEverythingAndIssuesOneServerSideLink() throws Exception {
        var enrolled = enrolledOperator();
        var result = recovery.recover(null, null);
        assertThat(result.operatorId()).isEqualTo(enrolled.op().id());
        assertThat(row("SELECT mfa_enabled_at,session_marker FROM platform_operators WHERE id=?", result.operatorId()))
                .containsEntry("mfa_enabled_at", null)
                .containsEntry("session_marker", null);
        assertThat(count(
                        "SELECT count(*) FROM platform_operator_recovery_codes WHERE operator_id=?",
                        result.operatorId()))
                .isZero();
        // Every old session and the old password are gone.
        mvc.perform(get(CONSOLE + "/plans").session(enrolled.session())).andExpect(status().isUnauthorized());
        signIn(SignInProtectionTest.address(), enrolled.op().email(), PASSWORD).andExpect(status().isUnauthorized());

        String token = result.link().path().substring(result.link().path().indexOf("token=") + 6);
        mvc.perform(post("/api/auth/activation/check")
                        .with(csrf())
                        .with(anywhere())
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceName").value(AccountActivation.PLATFORM));
        String fresh = "recovered-operator-password-2";
        mvc.perform(post("/api/auth/activation")
                        .with(csrf())
                        .with(anywhere())
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token, "password", fresh))))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/activation")
                        .with(csrf())
                        .with(anywhere())
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token, "password", "another-password-123"))))
                .andExpect(status().isBadRequest());
        var session = login(enrolled.op().email(), fresh);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.mfaSetupRequired").value(true));
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE action IN ('OPERATOR_RECOVERED','OPERATOR_ACTIVATED') AND reference=?",
                        enrolled.op().email()))
                .isGreaterThanOrEqualTo(2);
        var recovered = row(
                "SELECT changes::text AS changes FROM platform_audit_events WHERE action='OPERATOR_RECOVERED' ORDER BY chain_no DESC LIMIT 1");
        assertThat(str(recovered, "changes")).contains("\"mfaEnabled\": true").contains("\"mfaEnabled\": false");
        assertThat(OperatorRecoveryRunner.loopback("127.0.0.1")).isTrue();
        assertThat(OperatorRecoveryRunner.loopback("0.0.0.0")).isFalse();
        assertThat(OperatorRecoveryRunner.loopback("")).isFalse();
    }

    // ------------------------------------------------------------------ helpers

    /** The operator with two-step sign-in set up through the API; its session is the operator's current one. */
    record Enrolled(Operator op, MockHttpSession session, String secret, List<String> recoveryCodes, long time) {}

    Enrolled enrolledOperator() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        var session = login(op.email(), PASSWORD);
        long time = System.currentTimeMillis();
        mfa.clock(() -> time);
        String secret =
                str(json(command(session, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        var enabled = json(command(
                        session,
                        "/api/auth/mfa/enable",
                        Map.of("currentPassword", PASSWORD, "code", Totp.code(secret, time / 1000 / Totp.STEP_SECONDS)))
                .andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var codes = (List<String>) enabled.get("recoveryCodes");
        return new Enrolled(op, session, secret, codes, time);
    }

    ResultActions stepUp(MockHttpSession session, String password, String code) throws Exception {
        return mvc.perform(post(OperatorStepUp.ROUTE)
                .with(csrf())
                .session(session)
                .contentType("application/json")
                .content(toJson(Map.of("password", password, "code", code))));
    }

    ResultActions signIn(String address, String email, String password) throws Exception {
        return mvc.perform(signInRequest(email, password).with(r -> {
            r.setRemoteAddr(address);
            return r;
        }));
    }

    static MockHttpServletRequestBuilder signInRequest(String email, String password) {
        return post("/api/auth/login").with(csrf()).param("email", email).param("password", password);
    }

    static org.springframework.test.web.servlet.request.RequestPostProcessor anywhere() {
        String address = SignInProtectionTest.address();
        return r -> {
            r.setRemoteAddr(address);
            return r;
        };
    }

    static MockHttpServletRequestBuilder from(MockHttpServletRequestBuilder request, String host, String address) {
        return request.with(r -> {
            r.setServerName(host);
            r.setRemoteAddr(address);
            return r;
        });
    }
}
