package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Security review of MB-0h/0i, 22 December 2026: the fixes for M1 (one Unicode folding of sign-in names, the operator
 * gate and delay re-applied from the loaded account), M2 (the recovery link file), M3 (IPv6 per /64 and the global
 * ceiling that never delays the operator's own addresses), M4 (step-up on the operator's password change), L1 (no
 * platform audit write inside a snapshot), L2 (the chained audit is not flooded) and L3 (an anchored head).
 */
class OperatorSecurityReviewTest extends IntegrationTestBase {
    static final String PASSWORD = "operator-review-password-1";

    @Autowired
    OperatorAccess access;

    @Autowired
    SignInProtection protection;

    @Autowired
    SecurityEvents events;

    @Autowired
    PlatformAudit platformAudit;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void restore() {
        access.configure("", "");
        protection.clock(null);
        RequestContextHolder.resetRequestAttributes();
    }

    // ------------------------------------------------------------------ M1

    @Test
    void signInNamesAreFoldedOnceWithNfkcAndTheJavaRootLocale() {
        assertThat(SecurityEvents.account("  ＯＰＥＲＡＴＯＲ@Platform.Test ")).isEqualTo(OperatorFixture.EMAIL);
        // Java folds the dotted capital I to i + U+0307 whatever the database's locale; the lookup compares exactly
        // this value with lower(email), so the database never folds what was typed.
        assertThat(SecurityEvents.account("admİn@example.test")).isEqualTo("admi\u0307n@example.test");
        assertThat(SecurityEvents.account("   ")).isNull();
    }

    @Test
    void theOperatorGateAndDelayFollowTheLoadedAccountWhateverSpellingWasTyped() {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        int version = s.db().queryForObject(
                        "SELECT session_version FROM platform_operators WHERE id=?", Integer.class, op.id());
        // A database whose lower() folds 'İ' differently from Java could load the operator for a spelling like this,
        // while every check keyed on the Java folding of the typed name would miss it. Simulate that lookup.
        String spelling = "OPERATOR@PLATFORM.TEST".replace("OR@", "İR@");
        assertThat(SecurityEvents.account(spelling)).isNotEqualTo(op.email());
        UserDetailsService localeFolding = name -> new OperatorUser(op, passwords.encode(PASSWORD), version);
        var authentication = new LockAwareAuthentication(localeFolding, passwords, protection, access);
        access.configure("", "203.0.113.0/24");

        var outside = current("198.51.100.7");
        assertThatThrownBy(() -> authentication.authenticate(token(spelling)))
                .isInstanceOf(OperatorAccess.Refused.class)
                .hasMessage("Email or password is incorrect");
        assertThat(outside.getAttribute(SignInProtection.OPERATOR_ATTEMPT)).isEqualTo(Boolean.TRUE);

        current("203.0.113.7");
        assertThat(authentication.authenticate(token(spelling)).isAuthenticated())
                .isTrue();

        // A failure under that spelling is counted for the operator's address (never as a workspace lockout), and the
        // address then waits like any other.
        String waiting = "203.0.113.8";
        var req = current(waiting);
        req.setAttribute(SignInProtection.OPERATOR_ATTEMPT, Boolean.TRUE);
        for (int i = 0; i < 3; i++) protection.failed(spelling, req);
        assertThat(count("SELECT count(*) FROM platform_operator_sign_in_failures WHERE ip=?", waiting))
                .isEqualTo(3);
        assertThat(count("SELECT count(*) FROM sign_in_attempts WHERE account=?", SecurityEvents.account(spelling)))
                .isZero();
        current(waiting);
        assertThatThrownBy(() -> authentication.authenticate(token(spelling)))
                .isInstanceOf(LoginRateLimit.Locked.class);
    }

    @Test
    void aCompatibilitySpellingOfTheOperatorsNameMeetsTheSameGate() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        String fullWidth = "ＯＰＥＲＡＴＯＲ@platform.test";
        assertThat(SecurityEvents.account(fullWidth)).isEqualTo(op.email());
        access.configure("", "203.0.113.0/24");
        long failures = count("SELECT count(*) FROM platform_operator_sign_in_failures");
        signIn("198.51.100.20", fullWidth, PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Email or password is incorrect"));
        assertThat(count("SELECT count(*) FROM platform_operator_sign_in_failures"))
                .isEqualTo(failures);
        signIn("203.0.113.20", fullWidth, PASSWORD).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ M3

    @Test
    void ipv6FailuresAreCountedPerSlash64() throws Exception {
        assertThat(SignInProtection.addressKey("2001:db8:1:2::5")).isEqualTo("2001:db8:1:2::/64");
        assertThat(SignInProtection.addressKey("2001:DB8:1:2:ffff:ffff:ffff:9")).isEqualTo("2001:db8:1:2::/64");
        assertThat(SignInProtection.addressKey("2001:db8:1:3::5")).isEqualTo("2001:db8:1:3::/64");
        assertThat(SignInProtection.addressKey("::ffff:203.0.113.5")).isEqualTo("203.0.113.5");
        assertThat(SignInProtection.addressKey("203.0.113.5")).isEqualTo("203.0.113.5");
        assertThat(SignInProtection.addressKey(null)).isEqualTo("unknown");

        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        var random = ThreadLocalRandom.current();
        String network = "2001:db8:" + Integer.toHexString(random.nextInt(1, 0xffff)) + ":"
                + Integer.toHexString(random.nextInt(1, 0xffff));
        for (int i = 1; i <= 3; i++)
            signIn(network + "::" + i, op.email(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        // Another address of the same /64 waits too, even with the right password.
        signIn(network + ":aaaa:bbbb:cccc:dddd", op.email(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        signIn("2001:db8:ffff:" + Integer.toHexString(random.nextInt(1, 0xffff)) + "::1", op.email(), PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void aDistributedAttackDelaysEveryAddressButTheOperatorsOwn() {
        OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        // A ceiling of two failures an hour, then three failures from three addresses.
        var ceiling = new SignInProtection(s, events, platformAudit, access, transactions, 5, 15, 15, 3, 60, 2);
        for (int i = 0; i < 3; i++)
            update(
                    "INSERT INTO platform_operator_sign_in_failures(id,ip,created_at) VALUES(?,?,now())",
                    id(),
                    SignInProtectionTest.address());

        // A fresh address with no failures of its own waits until enough failures are an hour old.
        var fresh = ceiling.operatorDelay(current(SignInProtectionTest.address()));
        assertThat(fresh).isPositive().isLessThanOrEqualTo(Duration.ofHours(1));
        // Never the operator's networks, nor the address of a recent completed operator sign-in.
        access.configure("", "203.0.113.0/24");
        assertThat(ceiling.operatorDelay(current("203.0.113.50"))).isZero();
        update("UPDATE platform_operators SET last_login_ip='192.0.2.77',last_login_at=now() WHERE retired_at IS NULL");
        assertThat(ceiling.operatorDelay(current("192.0.2.77"))).isZero();
        // A sign-in more than 30 days ago no longer exempts its address.
        update("UPDATE platform_operators SET last_login_at=now()-interval '31 days' WHERE retired_at IS NULL");
        assertThat(ceiling.operatorDelay(current("192.0.2.77"))).isPositive();
        update("DELETE FROM platform_operator_sign_in_failures");
        assertThat(ceiling.operatorDelay(current(SignInProtectionTest.address())))
                .isZero();
    }

    // ------------------------------------------------------------------ L2

    @Test
    void theChainedAuditGetsOnlyTheStartOfAWaitAndOneGlobalEntryAnHour() {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        String attacker = SignInProtectionTest.address();
        var req = current(attacker);
        Instant start = Instant.now();
        for (int i = 0; i < 6; i++) {
            // Each failure after the wait it caused: every one of them is counted.
            Instant at = start.plus(Duration.ofMinutes(70L * i));
            protection.clock(() -> at);
            protection.failed(op.email(), req);
        }
        assertThat(count("SELECT count(*) FROM platform_operator_sign_in_failures WHERE ip=?", attacker))
                .isEqualTo(6);
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE action='OPERATOR_SIGN_IN_DELAYED' AND reference=?",
                        attacker))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE event='ACCOUNT_LOCKED' AND detail LIKE ?",
                        "%from " + attacker + " %"))
                .isEqualTo(4);
        protection.clock(null);

        // Over the global ceiling (two an hour here): one chained entry for all addresses, not one per address.
        var ceiling = new SignInProtection(s, events, platformAudit, access, transactions, 5, 15, 15, 3, 60, 2);
        long before = count(
                "SELECT count(*) FROM platform_audit_events WHERE action='OPERATOR_SIGN_IN_DELAYED' AND reference=? AND created_at>now()-interval '1 hour'",
                SignInProtection.GLOBAL_REFERENCE);
        long chained = count("SELECT count(*) FROM platform_audit_events");
        for (int i = 0; i < 6; i++) ceiling.failed(op.email(), current(SignInProtectionTest.address()));
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE action='OPERATOR_SIGN_IN_DELAYED' AND reference=? AND created_at>now()-interval '1 hour'",
                        SignInProtection.GLOBAL_REFERENCE))
                .isEqualTo(before == 0 ? 1 : before);
        assertThat(count("SELECT count(*) FROM platform_audit_events") - chained)
                .isLessThanOrEqualTo(1);
        update("DELETE FROM platform_operator_sign_in_failures");
    }

    // ------------------------------------------------------------------ M4

    @Test
    void theOperatorsPasswordChangeNeedsAFreshStepUp() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode(PASSWORD));
        var change = Map.of("currentPassword", PASSWORD, "newPassword", "operator-review-password-2");
        mvc.perform(commandRequest("/api/auth/password", change)
                        .session(OperatorFixture.sessionWithoutStepUp(s.db(), op)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(OperatorStepUp.CODE));
        assertThat(passwords.matches(PASSWORD, hash(op))).isTrue();

        mvc.perform(commandRequest("/api/auth/password", change).session(OperatorFixture.session(s.db(), op)))
                .andExpect(status().isOk());
        assertThat(passwords.matches("operator-review-password-2", hash(op))).isTrue();
    }

    // ------------------------------------------------------------------ L1

    @Test
    void thePlatformAuditIsNeverWrittenInsideASnapshot() {
        var snapshot = new TransactionTemplate(transactions);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        long rows = count("SELECT count(*) FROM platform_audit_events");
        assertThatThrownBy(() -> snapshot.executeWithoutResult(
                        status -> platformAudit.log(null, "TEST_SNAPSHOT_WRITE", null, "test", "refused")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("READ COMMITTED");
        assertThat(count("SELECT count(*) FROM platform_audit_events")).isEqualTo(rows);
        // The read-only snapshot helper itself still reads.
        Long read = PlatformAudit.snapshot(transactions)
                .execute(status -> count("SELECT count(*) FROM platform_audit_events"));
        assertThat(read).isEqualTo(rows);
    }

    // ------------------------------------------------------------------ L3

    @Test
    void anAnchoredHeadIsCheckedOnVerify() throws Exception {
        var op = OperatorFixture.operator(s.db(), "unused");
        platformAudit.log(op, "TEST_ANCHOR", null, "test", "Anchor row");
        var head = row("SELECT chain_no,row_hash FROM platform_audit_events ORDER BY chain_no DESC LIMIT 1");
        var session = OperatorFixture.session(s.db(), op);
        String verify = "/api/operator/audit/verify?anchorChainNo=" + head.get("chain_no") + "&anchorHash=";
        mvc.perform(get(verify + head.get("row_hash")).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.anchor.found").value(true))
                .andExpect(jsonPath("$.anchor.matches").value(true));
        mvc.perform(get(verify + "0".repeat(64)).session(session))
                .andExpect(jsonPath("$.anchor.matches").value(false));
        mvc.perform(get("/api/operator/audit/verify?anchorChainNo=1").session(session))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ M2

    @Test
    void theRecoveryLinkFileIsNewAndReadableOnlyByItsOwner(@TempDir Path dir) throws Exception {
        var file = dir.resolve("operator-link.txt");
        OperatorRecoveryRunner.write(file, "<your web address>/activate#token\n");
        assertThat(Files.readString(file)).contains("/activate#token");
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix"))
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                    .isEqualTo("rw-------");
        assertThatThrownBy(() -> OperatorRecoveryRunner.write(file, "again"))
                .isInstanceOf(FileAlreadyExistsException.class);
    }

    // ------------------------------------------------------------------ helpers

    private String hash(Operator op) {
        return s.db().queryForObject("SELECT password_hash FROM platform_operators WHERE id=?", String.class, op.id());
    }

    private static UsernamePasswordAuthenticationToken token(String name) {
        return UsernamePasswordAuthenticationToken.unauthenticated(name, PASSWORD);
    }

    /** Makes a sign-in request from {@code address} the current request, as the security filters would see it. */
    private static MockHttpServletRequest current(String address) {
        var req = new MockHttpServletRequest("POST", "/api/auth/login");
        req.setRemoteAddr(address);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        return req;
    }

    private ResultActions signIn(String address, String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(address);
                    return r;
                })
                .param("email", email)
                .param("password", password));
    }
}
