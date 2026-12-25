package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-2a/2b/2c/2g (V129): persons and memberships, the workspace switcher, invitations, password reset, e-mail
 * verification, the sign-in register (device list, lifetimes, revocation) and the two-step policy, through the HTTP API.
 */
class SignInFoundationTest extends IntegrationTestBase {
    private static final String PASSWORD = "correct-horse-battery-staple";
    private static final String NEW_PASSWORD = "a-brand-new-passphrase-2026";
    private static final Pattern TOKEN = Pattern.compile("#token=([A-Za-z0-9_-]{43})");
    private static final String MAC_BRAVE =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36 Brave/126";
    private static final String WINDOWS_EDGE =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36 Edg/126";

    @Autowired
    SignInSessions register;

    @Autowired
    MfaPolicy policy;

    @Autowired
    MfaService mfa;

    @Autowired
    PasswordEncoder encoder;

    private final AtomicLong now = new AtomicLong(System.currentTimeMillis());

    @BeforeEach
    void clocks() {
        mfa.clock(now::get);
    }

    @AfterEach
    void restore() {
        register.clock(null);
        mfa.clock(null);
        policy.requiredForAdmins(false);
    }

    // ------------------------------------------------------------------ MB-2a persons and workspaces

    @Test
    void everyMembershipHasAPersonAndAnAddressIsOnePersonAcrossWorkspaces() throws Exception {
        assertThat(count("SELECT count(*) FROM users WHERE person_id IS NULL")).isZero();
        assertThat(count("SELECT count(*) FROM (SELECT lower(email) FROM persons GROUP BY 1 HAVING count(*)>1) d"))
                .isZero();
        var a = createUser(createTenant("Persons A").id(), "PLANNER", PASSWORD);
        var person = personOf(a);
        // The address is the person's: a second plain account for it is refused, wherever it is created.
        var other = createTenant("Persons B").id();
        assertThat(count("SELECT count(*) FROM persons WHERE id=?", person)).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> update(
                        "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,?,?)",
                        id(),
                        other,
                        a.email().toUpperCase(),
                        "Copy",
                        "x",
                        "VIEWER"))
                .hasMessageContaining("invite it to the workspace");
        // A membership joined to the person copies the person's credentials into its deprecated columns.
        String second = join(person, other, "ADMIN");
        assertThat(row("SELECT password_hash,email FROM users WHERE id=?", second))
                .containsEntry(
                        "password_hash",
                        row("SELECT password_hash FROM persons WHERE id=?", person)
                                .get("password_hash"))
                .containsEntry("email", a.email());
    }

    @Test
    void onePersonSignsInOnceAndSwitchesBetweenWorkspaces() throws Exception {
        var homeTenant = createTenant("Switch home");
        var awayTenant = createTenant("Switch away");
        var planner = createUser(homeTenant.id(), "PLANNER", PASSWORD);
        String person = personOf(planner);
        String away = join(person, awayTenant.id(), "ADMIN");

        var session = signIn(planner.email(), PASSWORD, MAC_BRAVE, "Asia/Colombo");
        read(session, "/api/auth/me")
                .andExpect(jsonPath("$.tenant.id").value(homeTenant.id()))
                .andExpect(jsonPath("$.workspaces.length()").value(2));
        read(session, "/api/auth/workspaces").andExpect(jsonPath("$.length()").value(2));

        String before = session.getId();
        command(session, "/api/auth/workspace", Map.of("workspace", awayTenant.id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
        // A new session id at the privilege change.
        assertThat(session.getId()).isNotEqualTo(before);
        read(session, "/api/auth/me")
                .andExpect(jsonPath("$.tenant.id").value(awayTenant.id()))
                .andExpect(jsonPath("$.id").value(away))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE tenant_id=? AND event='WORKSPACE_SWITCHED'",
                        awayTenant.id()))
                .isEqualTo(1);
        // The register row moved with the session; the next sign-in starts in the last workspace.
        assertThat(row(
                        "SELECT workspace_id,user_id FROM person_sessions WHERE person_id=? AND ended_at IS NULL",
                        person))
                .containsEntry("workspace_id", awayTenant.id())
                .containsEntry("user_id", away);
        var again = signIn(planner.email(), PASSWORD, MAC_BRAVE, null);
        read(again, "/api/auth/me").andExpect(jsonPath("$.tenant.id").value(awayTenant.id()));
        command(again, "/api/auth/workspace", Map.of("workspace", awayTenant.id()))
                .andExpect(status().isConflict());
    }

    @Test
    void aMemberOfOneWorkspaceCannotSwitchOrActInAnother() throws Exception {
        var mine = createTenant("Isolation mine");
        var theirs = createTenant("Isolation theirs");
        var admin = createUser(mine.id(), "ADMIN", PASSWORD);
        var stranger = createUser(theirs.id(), "ADMIN", PASSWORD);
        var session = signIn(admin.email(), PASSWORD, MAC_BRAVE, null);

        read(session, "/api/auth/workspaces")
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(mine.id()));
        command(session, "/api/auth/workspace", Map.of("workspace", theirs.id()))
                .andExpect(status().isNotFound());
        command(session, "/api/admin/users/" + stranger.id() + "/reset-password", null)
                .andExpect(status().isNotFound());
        command(session, "/api/admin/users/" + stranger.id() + "/revoke-sessions", null)
                .andExpect(status().isNotFound());

        // A deactivated membership is neither listed nor reachable.
        String dormant = join(personOf(admin), theirs.id(), "VIEWER");
        update("UPDATE users SET active=false,deactivated_at=now() WHERE id=?", dormant);
        read(session, "/api/auth/workspaces").andExpect(jsonPath("$.length()").value(1));
        command(session, "/api/auth/workspace", Map.of("workspace", theirs.id()))
                .andExpect(status().isNotFound());

        // A workspace administrator cannot take over a person who also signs in elsewhere.
        var shared = createUser(mine.id(), "PLANNER", PASSWORD);
        join(personOf(shared), theirs.id(), "VIEWER");
        command(session, "/api/admin/users/" + shared.id() + "/reset-password", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Forgot password")));
    }

    // ------------------------------------------------------------------ MB-2b invitations

    @Test
    void aNewPersonAcceptsAnInvitationOnceAndIsSignedIn() throws Exception {
        var tenant = createTenant("Invite new");
        var admin = createUser(tenant.id(), "ADMIN", PASSWORD);
        String email = "new-" + id().substring(0, 8) + "@example.test";
        var invited = json(command(admin, "/api/admin/invitations", Map.of("email", email, "role", "SALES"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.delivery").value("EMAIL")));
        assertThat(invited).doesNotContainKey("link");
        String token = mailed(tenant.id(), "USER_INVITATION");
        assertThat(count("SELECT count(*) FROM user_invitations WHERE token_hash=?", Store.sha256(token)))
                .isEqualTo(1);

        mvc.perform(post("/api/auth/invitation/check")
                        .with(csrf())
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceName").value("Invite new"))
                .andExpect(jsonPath("$.existingAccount").value(false));

        var accepted = mvc.perform(post("/api/auth/invitation/accept")
                        .with(csrf())
                        .header("User-Agent", WINDOWS_EDGE)
                        .contentType("application/json")
                        .content(toJson(Map.of(
                                "token", token, "name", "Nimali", "password", PASSWORD, "timeZone", "Asia/Colombo"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SALES"))
                .andReturn();
        var session = (MockHttpSession) accepted.getRequest().getSession(false);
        read(session, "/api/auth/me")
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("SALES"))
                .andExpect(jsonPath("$.emailVerified").value(true));
        assertThat(count(
                        "SELECT count(*) FROM person_sessions WHERE method='INVITATION' AND ended_at IS NULL"
                                + " AND person_id=(SELECT id FROM persons WHERE email=?)",
                        email))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action IN ('USER_INVITED','USER_INVITATION_ACCEPTED')",
                        tenant.id()))
                .isEqualTo(2);

        // Single use.
        acceptAnonymously(token, "Again", PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LINK_INVALID"));
        signIn(email, PASSWORD, MAC_BRAVE, null);
    }

    @Test
    void acceptingAsANewPersonEndsAnotherSignInOfTheBrowser() throws Exception {
        var tenant = createTenant("Invite shared browser");
        var admin = createUser(tenant.id(), "ADMIN", PASSWORD);
        var colleague = createUser(tenant.id(), "PLANNER", PASSWORD);
        String email = "fresh-" + id().substring(0, 8) + "@example.test";
        command(admin, "/api/admin/invitations", Map.of("email", email, "role", "VIEWER"))
                .andExpect(status().isOk());
        String token = mailed(tenant.id(), "USER_INVITATION");
        var browser = signIn(colleague.email(), PASSWORD, MAC_BRAVE, null);
        var accepted = mvc.perform(post("/api/auth/invitation/accept")
                        .with(csrf())
                        .session(browser)
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token, "name", "Fresh", "password", NEW_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(browser.isInvalid()).isTrue();
        var session = (MockHttpSession) accepted.getRequest().getSession(false);
        assertThat(session).isNotSameAs(browser);
        read(session, "/api/auth/me").andExpect(jsonPath("$.email").value(email));
        assertThat(count(
                        "SELECT count(*) FROM person_sessions WHERE person_id=? AND end_reason='SIGNED_OUT'",
                        personOf(colleague)))
                .isEqualTo(1);
    }

    @Test
    void expiredRevokedAndUnknownInvitationsAreRefusedAlike() throws Exception {
        var tenant = createTenant("Invite refused");
        var admin = createUser(tenant.id(), "ADMIN", PASSWORD);
        var invited =
                json(command(admin, "/api/admin/invitations", Map.of("email", "revoked@example.test", "role", "VIEWER"))
                        .andExpect(status().isOk()));
        String revokedToken = mailed(tenant.id(), "USER_INVITATION");
        command(admin, "/api/admin/invitations/" + invited.get("id") + "/revoke", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        acceptAnonymously(revokedToken, "Revoked", PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LINK_INVALID"));

        String expiredToken = PersonLinks.token();
        update(
                """
                INSERT INTO user_invitations(id,tenant_id,email,role,default_company_id,token_hash,delivery,invited_by,created_at,expires_at)
                VALUES(?,?,'late@example.test','VIEWER',?,?,'EMAIL',?,?,?)""",
                id(),
                tenant.id(),
                tenant.id(),
                Store.sha256(expiredToken),
                admin.id(),
                Timestamp.from(Instant.now().minusSeconds(8 * 86_400)),
                Timestamp.from(Instant.now().minusSeconds(86_400)));
        var expired = acceptAnonymously(expiredToken, "Late", PASSWORD).andExpect(status().isBadRequest());
        var unknown = acceptAnonymously(PersonLinks.token(), "Nobody", PASSWORD).andExpect(status().isBadRequest());
        var expiredBody = json(expired);
        var unknownBody = json(unknown);
        expiredBody.remove("requestId");
        unknownBody.remove("requestId");
        assertThat(expiredBody).isEqualTo(unknownBody);
        assertThat(count("SELECT count(*) FROM persons WHERE email IN ('late@example.test','revoked@example.test')"))
                .isZero();
    }

    @Test
    void anExistingPersonJoinsOnlyWhenSignedInAsTheInvitedAddress() throws Exception {
        var inviting = createTenant("Invite existing");
        var home = createTenant("Existing home");
        var admin = createUser(inviting.id(), "ADMIN", PASSWORD);
        var invitee = createUser(home.id(), "PLANNER", PASSWORD);
        var someoneElse = createUser(home.id(), "VIEWER", PASSWORD);
        command(admin, "/api/admin/invitations", Map.of("email", invitee.email(), "role", "FINANCE"))
                .andExpect(status().isOk());
        String token = mailed(inviting.id(), "USER_INVITATION");

        acceptAnonymously(token, null, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SIGN_IN_REQUIRED"));
        var wrong = signIn(someoneElse.email(), PASSWORD, MAC_BRAVE, null);
        command(wrong, "/api/auth/invitation/accept", Map.of("token", token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SIGN_IN_REQUIRED"));

        var session = signIn(invitee.email(), PASSWORD, MAC_BRAVE, null);
        command(session, "/api/auth/invitation/accept", Map.of("token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspace").value(inviting.id()));
        read(session, "/api/auth/me")
                .andExpect(jsonPath("$.tenant.id").value(inviting.id()))
                .andExpect(jsonPath("$.role").value("FINANCE"))
                .andExpect(jsonPath("$.workspaces.length()").value(2));
        assertThat(count("SELECT count(*) FROM users WHERE person_id=?", personOf(invitee)))
                .isEqualTo(2);
        // The same password signs in to both.
        signIn(invitee.email(), PASSWORD, MAC_BRAVE, null);
    }

    @Test
    void anInvitationBelongsToItsOwnWorkspaceOnly() throws Exception {
        var a = createTenant("Invite A");
        var b = createTenant("Invite B");
        var adminA = createUser(a.id(), "ADMIN", PASSWORD);
        var adminB = createUser(b.id(), "ADMIN", PASSWORD);
        var invited =
                json(command(adminA, "/api/admin/invitations", Map.of("email", "only-a@example.test", "role", "VIEWER"))
                        .andExpect(status().isOk()));
        String token = mailed(a.id(), "USER_INVITATION");
        command(adminB, "/api/admin/invitations/" + invited.get("id") + "/revoke", null)
                .andExpect(status().isNotFound());
        query(adminB, "/api/admin/invitations").andExpect(jsonPath("$.length()").value(0));
        // Members and operators are not invited; only administrators invite.
        command(adminA, "/api/admin/invitations", Map.of("email", adminA.email(), "role", "VIEWER"))
                .andExpect(status().isConflict());
        command(
                        createUser(a.id(), "PLANNER"),
                        "/api/admin/invitations",
                        Map.of("email", "x@example.test", "role", "VIEWER"))
                .andExpect(status().isForbidden());

        acceptAnonymously(token, "Only A", PASSWORD).andExpect(status().isOk());
        String person = str(row("SELECT id FROM persons WHERE email='only-a@example.test'"), "id");
        assertThat(rows("SELECT tenant_id FROM users WHERE person_id=?", person))
                .extracting(r -> r.get("tenant_id"))
                .containsExactly(a.id());
    }

    // ------------------------------------------------------------------ MB-2b recovery

    @Test
    void aResetLinkWorksOnceEndsEverySessionAndRevokesTheRest() throws Exception {
        var tenant = createTenant("Reset");
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        var first = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        var second = signIn(user.email(), PASSWORD, WINDOWS_EDGE, null);

        requestReset(user.email()).andExpect(status().isAccepted());
        String older = mailed(tenant.id(), "PASSWORD_RESET");
        requestReset(user.email()).andExpect(status().isAccepted());
        String token = mailed(tenant.id(), "PASSWORD_RESET");
        assertThat(token).isNotEqualTo(older);
        assertThat(count("SELECT count(*) FROM person_tokens WHERE token_hash=?", Store.sha256(token)))
                .isEqualTo(1);

        publicCommand("/api/auth/password-reset/check", Map.of("token", older)).andExpect(status().isBadRequest());
        publicCommand("/api/auth/password-reset/check", Map.of("token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.email()));
        publicCommand("/api/auth/password-reset", Map.of("token", token, "password", "short"))
                .andExpect(status().isConflict());
        publicCommand("/api/auth/password-reset", Map.of("token", token, "password", NEW_PASSWORD))
                .andExpect(status().isOk());

        read(first, "/api/auth/me").andExpect(status().isUnauthorized());
        read(second, "/api/auth/me").andExpect(status().isUnauthorized());
        assertThat(count(
                        "SELECT count(*) FROM person_sessions WHERE person_id=? AND end_reason='PASSWORD_RESET'",
                        personOf(user)))
                .isEqualTo(2);
        loginAttempt(user.email(), PASSWORD).andExpect(status().isUnauthorized());
        signIn(user.email(), NEW_PASSWORD, MAC_BRAVE, null);
        publicCommand("/api/auth/password-reset", Map.of("token", token, "password", "yet-another-passphrase-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LINK_INVALID"));
        assertThat(row(
                        "SELECT must_change_password,email_verified_at IS NOT NULL AS verified FROM persons WHERE id=?",
                        personOf(user)))
                .containsEntry("must_change_password", false)
                .containsEntry("verified", true);
    }

    @Test
    void anExpiredResetLinkIsRefused() throws Exception {
        var tenant = createTenant("Reset expiry");
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        requestReset(user.email()).andExpect(status().isAccepted());
        String token = mailed(tenant.id(), "PASSWORD_RESET");
        withTriggersOff(db -> db.update(
                "UPDATE person_tokens SET created_at=now()-interval '2 hours',expires_at=now()-interval '1 hour' WHERE token_hash=?",
                Store.sha256(token)));
        publicCommand("/api/auth/password-reset", Map.of("token", token, "password", NEW_PASSWORD))
                .andExpect(status().isBadRequest());
        loginAttempt(user.email(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void resetRequestsAnswerAlikeWhetherOrNotTheAddressHasAnAccount() throws Exception {
        var tenant = createTenant("Reset enumeration");
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        long start = System.nanoTime();
        var known = json(requestReset(user.email()).andExpect(status().isAccepted()));
        long knownMillis = (System.nanoTime() - start) / 1_000_000;
        start = System.nanoTime();
        var unknown = json(requestReset("nobody-" + id() + "@example.test").andExpect(status().isAccepted()));
        long unknownMillis = (System.nanoTime() - start) / 1_000_000;
        var malformed = json(requestReset("not an address").andExpect(status().isAccepted()));
        assertThat(known).isEqualTo(unknown).isEqualTo(malformed);
        // Both wait for the configured floor (150 ms in tests), so neither answers measurably sooner.
        assertThat(knownMillis).isGreaterThanOrEqualTo(150);
        assertThat(unknownMillis).isGreaterThanOrEqualTo(150);

        // At most three links an hour per person; the fourth request answers the same and sends nothing.
        requestReset(user.email());
        requestReset(user.email());
        requestReset(user.email()).andExpect(status().isAccepted());
        assertThat(count(
                        "SELECT count(*) FROM person_tokens WHERE person_id=? AND purpose='PASSWORD_RESET'",
                        personOf(user)))
                .isEqualTo(3);
    }

    @Test
    void aLegacyAddressChangeMovesTheSignInUnlessAnotherWorkspaceUsesIt() throws Exception {
        var tenant = createTenant("Address change").id();
        var user = createUser(tenant, "SALES", PASSWORD);
        String person = personOf(user);
        update("UPDATE persons SET email_verified_at=now() WHERE id=?", person);
        requestReset(user.email()).andExpect(status().isAccepted());
        String moved = "moved-" + id().substring(0, 8) + "@example.test";

        // The demo client's rename writes users.email the old way: the person's address follows.
        update("UPDATE users SET email=? WHERE tenant_id=? AND id=?", moved, tenant, user.id());
        var p = row("SELECT email,email_verified_at FROM persons WHERE id=?", person);
        assertThat(p.get("email")).isEqualTo(moved);
        assertThat(p.get("email_verified_at")).isNull();
        assertThat(count(
                        "SELECT count(*) FROM person_tokens WHERE person_id=? AND used_at IS NULL AND revoked_at IS NULL",
                        person))
                .isZero();
        loginAttempt(moved, PASSWORD).andExpect(status().isOk());
        loginAttempt(user.email(), PASSWORD).andExpect(status().isUnauthorized());

        // Once another workspace uses the same sign-in, this workspace cannot move it.
        join(person, createTenant("Address change B").id(), "VIEWER");
        assertThatThrownBy(() -> update(
                        "UPDATE users SET email=? WHERE tenant_id=? AND id=?",
                        "elsewhere@example.test",
                        tenant,
                        user.id()))
                .hasMessageContaining("also used in another workspace");
        assertThat(row("SELECT email FROM persons WHERE id=?", person).get("email"))
                .isEqualTo(moved);
        assertThat(count("SELECT count(*) FROM users WHERE person_id=? AND email<>?", person, moved))
                .isZero();
    }

    @Test
    void anEmailedLinkConfirmsTheAddress() throws Exception {
        var tenant = createTenant("Verify");
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        var session = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        read(session, "/api/auth/me").andExpect(jsonPath("$.emailVerified").value(false));
        command(session, "/api/auth/email-verification/send", null).andExpect(status().isOk());
        String token = mailed(tenant.id(), "EMAIL_VERIFICATION");
        publicCommand("/api/auth/email-verification", Map.of("token", token)).andExpect(status().isOk());
        read(session, "/api/auth/me").andExpect(jsonPath("$.emailVerified").value(true));
        publicCommand("/api/auth/email-verification", Map.of("token", token)).andExpect(status().isBadRequest());
        command(session, "/api/auth/email-verification/send", null).andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ MB-2c sessions

    @Test
    void aPasswordChangeSignsOutEveryOtherSession() throws Exception {
        var user = createUser(createTenant("Change").id(), "PLANNER", PASSWORD);
        var kept = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        var other = signIn(user.email(), PASSWORD, WINDOWS_EDGE, null);
        command(kept, "/api/auth/password", Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD))
                .andExpect(status().isOk());
        read(kept, "/api/auth/me").andExpect(status().isOk());
        read(other, "/api/auth/me").andExpect(status().isUnauthorized());
        assertThat(count(
                        "SELECT count(*) FROM person_sessions WHERE person_id=? AND end_reason='PASSWORD_CHANGED'",
                        personOf(user)))
                .isEqualTo(1);
    }

    @Test
    void theDeviceListShowsAndRevokesThePersonsSessions() throws Exception {
        var tenant = createTenant("Devices");
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        var outsider = createUser(tenant.id(), "VIEWER", PASSWORD);
        var mac = signIn(user.email(), PASSWORD, MAC_BRAVE, "Asia/Colombo");
        var pc = signIn(user.email(), PASSWORD, WINDOWS_EDGE, "Europe/London");
        var third = signIn(user.email(), PASSWORD, WINDOWS_EDGE, null);
        var theirs = signIn(outsider.email(), PASSWORD, MAC_BRAVE, null);

        @SuppressWarnings("unchecked")
        var listed = (List<Map<String, Object>>)
                json(read(mac, "/api/auth/sessions")).get("sessions");
        assertThat(listed).hasSize(3);
        var current = listed.stream()
                .filter(m -> Boolean.TRUE.equals(m.get("current")))
                .toList();
        assertThat(current).hasSize(1);
        assertThat(current.getFirst())
                .containsEntry("device", "Mac")
                .containsEntry("browser", "Brave")
                .containsEntry("place", "Colombo")
                .containsEntry("workspace", "Devices");
        String pcId = listed.stream()
                .filter(m -> "London".equals(m.get("place")))
                .map(m -> m.get("id").toString())
                .findFirst()
                .orElseThrow();
        assertThat(listed.stream()
                        .filter(m -> "London".equals(m.get("place")))
                        .findFirst()
                        .orElseThrow())
                .containsEntry("device", "Windows PC")
                .containsEntry("browser", "Edge");

        command(mac, "/api/auth/sessions/" + pcId + "/revoke", null).andExpect(status().isOk());
        read(pc, "/api/auth/me").andExpect(status().isUnauthorized());
        // Another person's session and this session cannot be revoked here.
        String theirsId = str(
                row("SELECT id FROM person_sessions WHERE person_id=? AND ended_at IS NULL", personOf(outsider)), "id");
        command(mac, "/api/auth/sessions/" + theirsId + "/revoke", null).andExpect(status().isNotFound());
        String macId = str(
                row(
                        "SELECT id FROM person_sessions WHERE person_id=? AND ended_at IS NULL AND time_zone='Asia/Colombo'",
                        personOf(user)),
                "id");
        command(mac, "/api/auth/sessions/" + macId + "/revoke", null).andExpect(status().isConflict());

        command(mac, "/api/auth/sessions/revoke-others", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ended").value(1));
        read(third, "/api/auth/me").andExpect(status().isUnauthorized());
        read(mac, "/api/auth/me").andExpect(status().isOk());
        read(theirs, "/api/auth/me").andExpect(status().isOk());
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE tenant_id=? AND event='SESSION_REVOKED'",
                        tenant.id()))
                .isEqualTo(2);

        // Signing out ends the register row too.
        mvc.perform(post("/api/auth/logout").with(csrf()).session(mac));
        assertThat(count("SELECT count(*) FROM person_sessions WHERE id=? AND end_reason='SIGNED_OUT'", macId))
                .isEqualTo(1);
    }

    @Test
    void idleAndAbsoluteLifetimesAreEnforcedByTheServer() throws Exception {
        var user = createUser(createTenant("Lifetimes").id(), "PLANNER", PASSWORD);
        long start = System.currentTimeMillis();
        register.clock(() -> start);
        var idle = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        var busy = signIn(user.email(), PASSWORD, WINDOWS_EDGE, null);

        // Busy keeps working every 20 minutes; idle is not used for 31 minutes and ends.
        for (int minutes = 20; minutes <= 40; minutes += 20) {
            long at = start + minutes * 60_000L;
            register.clock(() -> at);
            read(busy, "/api/auth/me").andExpect(status().isOk());
        }
        read(idle, "/api/auth/me").andExpect(status().isUnauthorized());

        // However busy it is, a session ends at the absolute lifetime (12 hours by default).
        long late = start + register.absolute().toMillis() + 1;
        for (long at = start + 60 * 60_000L; at < start + register.absolute().toMillis(); at += 20 * 60_000L) {
            long t = at;
            register.clock(() -> t);
            read(busy, "/api/auth/me").andExpect(status().isOk());
        }
        register.clock(() -> late);
        read(busy, "/api/auth/me").andExpect(status().isUnauthorized());
        assertThat(rows("SELECT end_reason FROM person_sessions WHERE person_id=? ORDER BY end_reason", personOf(user)))
                .extracting(r -> r.get("end_reason"))
                .containsExactly("ABSOLUTE", "IDLE");
    }

    @Test
    void anAdministratorSignsAUserOutOfTheWorkspace() throws Exception {
        var tenant = createTenant("Admin revoke");
        var admin = createUser(tenant.id(), "ADMIN", PASSWORD);
        var user = createUser(tenant.id(), "PLANNER", PASSWORD);
        var session = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        read(session, "/api/auth/me").andExpect(status().isOk());
        command(admin, "/api/admin/users/" + user.id() + "/revoke-sessions", null)
                .andExpect(status().isOk());
        read(session, "/api/auth/me").andExpect(status().isUnauthorized());
        command(admin, "/api/admin/users/" + admin.id() + "/revoke-sessions", null)
                .andExpect(status().isConflict());
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='USER_SESSIONS_REVOKED'",
                        tenant.id()))
                .isEqualTo(1);
    }

    @Test
    void csrfStillGuardsTheNewRoutes() throws Exception {
        var user = createUser(createTenant("Csrf").id(), "PLANNER", PASSWORD);
        var session = signIn(user.email(), PASSWORD, MAC_BRAVE, null);
        mvc.perform(post("/api/auth/sessions/revoke-others").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/workspace")
                        .session(session)
                        .contentType("application/json")
                        .content(toJson(Map.of("workspace", "x"))))
                .andExpect(status().isForbidden());
        // A real token from GET /api/auth/csrf opens the public routes; none refuses them.
        mvc.perform(post("/api/auth/password-reset/request")
                        .contentType("application/json")
                        .content(toJson(Map.of("email", user.email()))))
                .andExpect(status().isForbidden());
        var issued = mvc.perform(get("/api/auth/csrf")).andReturn();
        var anonymous = (MockHttpSession) issued.getRequest().getSession(false);
        var token = s.decode(issued.getResponse().getContentAsString());
        mvc.perform(post("/api/auth/password-reset/request")
                        .session(anonymous)
                        .header(
                                token.get("headerName").toString(),
                                token.get("token").toString())
                        .contentType("application/json")
                        .content(toJson(Map.of("email", user.email()))))
                .andExpect(status().isAccepted());
    }

    // ------------------------------------------------------------------ MB-2g two-step policy

    @Test
    void administratorsMustSetUpTwoStepSignInWhenThePolicyIsOn() throws Exception {
        policy.requiredForAdmins(true);
        var tenant = createTenant("Policy");
        var admin = createUser(tenant.id(), "ADMIN", PASSWORD);
        var session = signIn(admin.email(), PASSWORD, MAC_BRAVE, null);
        read(session, "/api/auth/me").andExpect(jsonPath("$.mfaSetupRequired").value(true));
        read(session, "/api/state")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_SETUP_REQUIRED"));

        String secret =
                str(json(command(session, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        @SuppressWarnings("unchecked")
        var codes = (List<String>)
                json(command(session, "/api/auth/mfa/enable", Map.of("currentPassword", PASSWORD, "code", code(secret)))
                                .andExpect(status().isOk()))
                        .get("recoveryCodes");
        now.addAndGet(Totp.STEP_SECONDS * 1000L);
        read(session, "/api/state").andExpect(status().isOk());
        // Recovery codes are stored as SHA-256 only, on the person.
        String person = personOf(admin);
        assertThat(rows("SELECT code_hash FROM person_recovery_codes WHERE person_id=?", person))
                .hasSize(10)
                .allSatisfy(r -> assertThat(r.get("code_hash").toString()).matches("[0-9a-f]{64}"));
        assertThat(count(
                        "SELECT count(*) FROM person_recovery_codes WHERE person_id=? AND code_hash=?",
                        person,
                        codes.getFirst()))
                .isZero();
        assertThat(str(row("SELECT mfa_secret_bound_to FROM persons WHERE id=?", person), "mfa_secret_bound_to"))
                .isEqualTo(person);
        // Required: it cannot be turned off.
        command(session, "/api/auth/mfa/disable", Map.of("currentPassword", PASSWORD, "code", code(secret)))
                .andExpect(status().isConflict());

        // The next sign-in asks for the code; a recovery code works once.
        var next = signIn(admin.email(), PASSWORD, MAC_BRAVE, null);
        read(next, "/api/state").andExpect(status().isForbidden());
        command(next, "/api/auth/mfa/verify", Map.of("code", codes.getFirst())).andExpect(status().isOk());
        read(next, "/api/state").andExpect(status().isOk());
        var reuse = signIn(admin.email(), PASSWORD, MAC_BRAVE, null);
        command(reuse, "/api/auth/mfa/verify", Map.of("code", codes.getFirst())).andExpect(status().isConflict());

        // One authenticator for every workspace: an administrator elsewhere cannot turn it off here either.
        var planner = createUser(createTenant("Policy other").id(), "PLANNER", PASSWORD);
        join(personOf(planner), tenant.id(), "ADMIN");
        var plannerSession = signIn(planner.email(), PASSWORD, MAC_BRAVE, null);
        String plannerSecret = str(
                json(command(plannerSession, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        command(
                        plannerSession,
                        "/api/auth/mfa/enable",
                        Map.of("currentPassword", PASSWORD, "code", code(plannerSecret)))
                .andExpect(status().isOk());
        now.addAndGet(Totp.STEP_SECONDS * 1000L);
        command(
                        plannerSession,
                        "/api/auth/mfa/disable",
                        Map.of("currentPassword", PASSWORD, "code", code(plannerSecret)))
                .andExpect(status().isConflict());

        // Off (the demo and test default): the same administrator signs in without being asked to set it up.
        policy.requiredForAdmins(false);
        var other = createUser(tenant.id(), "ADMIN", PASSWORD);
        read(signIn(other.email(), PASSWORD, MAC_BRAVE, null), "/api/state").andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ fixture

    private String code(String secret) {
        return Totp.code(secret, now.get() / 1000 / Totp.STEP_SECONDS);
    }

    private String personOf(Actor a) {
        return str(row("SELECT person_id FROM users WHERE id=?", a.id()), "person_id");
    }

    /** A second membership of {@code person} in {@code tenant} (what an accepted invitation creates). */
    private String join(String person, String tenant, String role) {
        String uid = id();
        var p = row("SELECT email,name FROM persons WHERE id=?", person);
        update(
                "INSERT INTO users(id,tenant_id,email,name,password_hash,role,person_id) VALUES(?,?,?,?,'x',?,?)",
                uid,
                tenant,
                p.get("email"),
                p.get("name"),
                role,
                person);
        return uid;
    }

    private ResultActions loginAttempt(String email, String password) throws Exception {
        return loginAttempt(email, password, MAC_BRAVE, null);
    }

    private ResultActions loginAttempt(String email, String password, String agent, String timeZone) throws Exception {
        var random = ThreadLocalRandom.current();
        String address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
        var request = post("/api/auth/login")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(address);
                    return r;
                })
                .header("User-Agent", agent)
                .param("email", email)
                .param("password", password);
        if (timeZone != null) request.param("timeZone", timeZone);
        return mvc.perform(request);
    }

    private MockHttpSession signIn(String email, String password, String agent, String timeZone) throws Exception {
        return (MockHttpSession) loginAttempt(email, password, agent, timeZone)
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
    }

    private ResultActions read(MockHttpSession session, String path) throws Exception {
        return mvc.perform(get(path).session(session));
    }

    private ResultActions publicCommand(String path, Object body) throws Exception {
        var random = ThreadLocalRandom.current();
        String address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
        return mvc.perform(post(path)
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(address);
                    return r;
                })
                .contentType("application/json")
                .content(toJson(body)));
    }

    private ResultActions requestReset(String email) throws Exception {
        return publicCommand("/api/auth/password-reset/request", Map.of("email", email));
    }

    private ResultActions acceptAnonymously(String token, String name, String password) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("token", token);
        if (name != null) body.put("name", name);
        if (password != null) body.put("password", password);
        return publicCommand("/api/auth/invitation/accept", body);
    }

    /** The token in the newest {@code event} e-mail of the workspace (queued, or already in the development inbox). */
    private String mailed(String tenant, String event) {
        var m = row("""
                SELECT coalesce(m.body,(SELECT d.body FROM notification_dev_inbox d WHERE d.message_id=m.id)) AS body
                FROM notification_messages m WHERE m.tenant_id=? AND m.event_key=? ORDER BY m.created_at DESC,m.id DESC
                LIMIT 1""", tenant, event);
        var matcher = TOKEN.matcher(str(m, "body"));
        assertThat(matcher.find()).as("a link in the %s e-mail", event).isTrue();
        return matcher.group(1);
    }
}
