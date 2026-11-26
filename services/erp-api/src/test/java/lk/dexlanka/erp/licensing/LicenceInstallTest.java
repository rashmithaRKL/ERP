package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Installing and replacing a licence file through {@code POST /api/licence}, its validation, audit and read models. */
class LicenceInstallTest extends LicensingTestSupport {

    @Test
    void anAdministratorInstallsALicenceAndEveryoneSeesItsState() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var planner = createUser(t.id(), "PLANNER");
        assertThat(state(t)).isEqualTo("EVALUATION");
        var p = payload(t, 365, 10).put("tenantId", t.id()).put("installationId", licences.installationId());
        var result = json(upload(admin, signed(p)).andExpect(status().isOk()));
        assertThat(result)
                .containsEntry("licenceId", p.get("licenceId").asText())
                .containsEntry("state", "VALID")
                .containsEntry("replaced", false);

        var row = row("SELECT * FROM licences WHERE tenant_id=? AND status='CURRENT'", t.id());
        assertThat(row).containsEntry("source", "UPLOAD").containsEntry("installed_by", admin.id());
        assertThat(row("SELECT user_limit,last_state FROM licence_status WHERE tenant_id=?", t.id()))
                .containsEntry("user_limit", 10)
                .containsEntry("last_state", "VALID");
        var audit = row("SELECT * FROM audit_events WHERE tenant_id=? AND action='LICENCE_INSTALLED'", t.id());
        assertThat(audit.get("detail").toString())
                .contains(p.get("licenceId").asText(), "10 active users")
                .doesNotContain("signature", "Ed25519", KEY_ID);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='LICENCE_STATE_CHANGED' AND detail LIKE 'Evaluation → Valid%'",
                        t.id()))
                .isEqualTo(1);

        // GET /api/licence (administrators): licence, usage, installation identity; never the signature.
        var detail = json(query(admin, "/api/licence").andExpect(status().isOk()));
        assertThat(detail).containsEntry("state", "VALID").containsEntry("readOnly", false);
        assertThat((Map<String, Object>) detail.get("licence"))
                .containsEntry("maxActiveUsers", 10)
                .containsEntry("siteId", t.plant());
        assertThat((Map<String, Object>) detail.get("users"))
                .containsEntry("active", 2)
                .containsEntry("max", 10);
        assertThat((Map<String, Object>) detail.get("installation"))
                .containsEntry("installationId", licences.installationId())
                .containsEntry("tenantId", t.id());
        String body = query(admin, "/api/licence").andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("\"signature\"", "\"document\"", "\"value\"");
        query(planner, "/api/licence").andExpect(status().isForbidden());

        // /api/state licence key for every role (clockWarning only for administrators).
        var state =
                (Map<String, Object>) json(query(planner, "/api/state?days=7")).get("licence");
        assertThat(state)
                .containsEntry("state", "VALID")
                .containsEntry("readOnly", false)
                .doesNotContainKey("clockWarning");
        assertThat(state.get("message").toString()).startsWith("Licensed until");
        var adminState =
                (Map<String, Object>) json(query(admin, "/api/state?days=7")).get("licence");
        assertThat(adminState).containsEntry("clockWarning", false);
    }

    @Test
    void replacingKeepsTheOldLicenceAsHistory() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var first = payload(t, 30, 5);
        install(admin, signed(first));
        var soon = (Map<String, Object>) json(query(admin, "/api/state?days=7")).get("licence");
        assertThat(soon).containsEntry("expiringSoon", true);
        assertThat(soon.get("message").toString()).startsWith("Your licence expires on");
        var second = payload(t, 400, 25);
        var result = json(upload(admin, signed(second)).andExpect(status().isOk()));
        assertThat(result).containsEntry("replaced", true).containsEntry("state", "VALID");
        assertThat(rows("SELECT licence_id,status FROM licences WHERE tenant_id=? ORDER BY installed_at", t.id()))
                .extracting(r -> r.get("licence_id") + ":" + r.get("status"))
                .containsExactly(
                        first.get("licenceId").asText() + ":REPLACED",
                        second.get("licenceId").asText() + ":CURRENT");
        assertThat(decimal("SELECT user_limit FROM licence_status WHERE tenant_id=?", t.id()))
                .isEqualByComparingTo("25");
        assertThat(row("SELECT detail FROM audit_events WHERE tenant_id=? AND action='LICENCE_REPLACED'", t.id())
                        .get("detail")
                        .toString())
                .startsWith("Replaced " + first.get("licenceId").asText() + " with licence");
        // The same file again changes nothing.
        String again = signed(second);
        assertThat(json(upload(admin, again).andExpect(status().isOk()))).containsEntry("alreadyInstalled", true);
        assertThat(count("SELECT COUNT(*) FROM licences WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
    }

    @Test
    void installedLicencesCannotBeEditedOrDeleted() {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        install(admin, signed(payload(t, 365, 10)));
        assertThatThrownBy(() -> update("UPDATE licences SET max_active_users=999 WHERE tenant_id=?", t.id()))
                .hasMessageContaining("An installed licence cannot be changed");
        assertThatThrownBy(() -> update("DELETE FROM licences WHERE tenant_id=?", t.id()))
                .hasMessageContaining("cannot be deleted");
        assertThatThrownBy(() -> update(
                        "UPDATE licence_status SET evaluation_started_at=now()+interval '1 day' WHERE tenant_id=?",
                        t.id()))
                .hasMessageContaining("evaluation period cannot be restarted");
        assertThatThrownBy(() -> update("UPDATE licence_installation SET created_at=now()"))
                .hasMessageContaining("installation id never changes");
    }

    @Test
    void aTamperedStoredLicenceIsInvalidNotMoreValid() {
        var t = createTenant();
        String document = signed(payload(t, 365, 5));
        installRaw(
                t,
                document.replace("\"maxActiveUsers\" : 5", "\"maxActiveUsers\" : 500"),
                Instant.now(),
                Instant.now().plus(Duration.ofDays(365)));
        var status = licences.status(t.id());
        assertThat(status.licence()).isNull();
        assertThat(status.problem().code()).isEqualTo(LicenceException.BAD_SIGNATURE);
        assertThat(status.state().name()).isEqualTo("EVALUATION");
        endEvaluation(t);
        assertThat(state(t)).isEqualTo("INVALID");
        assertThat(licences.readOnly(t.id())).isTrue();
    }

    @Test
    void rejectedFilesAnswer422WithACodeAndAreAudited() throws Exception {
        var t = createTenant();
        var other = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        Instant now = Instant.now();
        String good = signed(payload(t, 365, 10));

        expectRejected(
                admin, good.replace("\"maxActiveUsers\" : 10", "\"maxActiveUsers\" : 11"), "LICENCE_BAD_SIGNATURE");
        expectRejected(
                admin,
                LicenceSigner.sign(payload(t, 365, 10), "test-unknown-key", VENDOR.getPrivate()),
                "LICENCE_UNKNOWN_KEY");
        expectRejected(
                admin,
                LicenceSigner.sign(payload(t, 365, 10), "dev-someone", VENDOR.getPrivate()),
                "LICENCE_UNTRUSTED_KEY");
        expectRejected(admin, signed(payload(t, 365, 10).put("formatVersion", 2)), "LICENCE_UNSUPPORTED_FORMAT");
        expectRejected(admin, "{ not json", "LICENCE_MALFORMED");
        expectRejected(admin, "{\"payload\":" + "1".repeat(70_000) + "}", "LICENCE_TOO_LARGE");
        expectRejected(admin, signed(payload(t, 365, 10).put("tenantId", other.id())), "LICENCE_WRONG_TENANT");
        expectRejected(
                admin,
                signed(LicenceSigner.licence(
                        "LIC-SITE", other.plant(), now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(9)), 5)),
                "LICENCE_WRONG_SITE");
        expectRejected(
                admin,
                signed(payload(t, 365, 10).put("installationId", "another-installation")),
                "LICENCE_WRONG_INSTALLATION");
        expectRejected(
                admin,
                signed(LicenceSigner.licence(
                        "LIC-LATER", t.plant(), now.plus(Duration.ofDays(2)), now.plus(Duration.ofDays(30)), 5)),
                "LICENCE_NOT_YET_VALID");
        expectRejected(
                admin,
                signed(LicenceSigner.licence(
                        "LIC-OLD", t.plant(), now.minus(Duration.ofDays(400)), now.minus(Duration.ofDays(15)), 5)),
                "LICENCE_EXPIRED");

        // Every rejection was audited in its own transaction (the command itself rolled back): code, file name, no
        // keys.
        var rejected = rows(
                "SELECT reference,detail FROM audit_events WHERE tenant_id=? AND action='LICENCE_REJECTED'", t.id());
        assertThat(rejected).hasSize(11);
        assertThat(rejected).allSatisfy(r -> {
            assertThat(r.get("reference")).isEqualTo("licence.json");
            assertThat(r.get("detail").toString())
                    .startsWith("LICENCE_")
                    .doesNotContain(VENDOR.getPublic().toString());
        });
        assertThat(count("SELECT COUNT(*) FROM licences WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(state(t)).isEqualTo("EVALUATION");

        // A licence within its grace period can still be installed.
        var inGrace = LicenceSigner.licence(
                "LIC-GRACE", t.plant(), now.minus(Duration.ofDays(400)), now.minus(Duration.ofDays(3)), 5);
        assertThat(json(upload(admin, signed(inGrace)).andExpect(status().isOk())))
                .containsEntry("state", "GRACE");
    }

    private void expectRejected(lk.dexlanka.erp.platform.Actor admin, String content, String code) throws Exception {
        upload(admin, content)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void onlyAdministratorsManageLicencesAndUploadsAreIdempotent() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var planner = createUser(t.id(), "PLANNER");
        String document = signed(payload(t, 365, 10));
        upload(planner, document).andExpect(status().isForbidden());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'LICENCE_%'", t.id()))
                .isZero();

        var body = Map.of("fileName", "licence.json", "content", document);
        String key = id();
        var first = json(command(admin, "/api/licence", body, key).andExpect(status().isOk()));
        var replay = json(command(admin, "/api/licence", body, key).andExpect(status().isOk()));
        assertThat(replay).isEqualTo(first);
        command(admin, "/api/licence", Map.of("fileName", "other.json", "content", document), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM licences WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        // Bean validation: a file name is required.
        command(admin, "/api/licence", Map.of("fileName", "", "content", document))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anOversizedUploadIsRefusedBeforeItIsRead() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        String huge = "x".repeat((int) LicenceEnforcement.MAX_UPLOAD_BYTES + 10);
        upload(admin, huge)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("LICENCE_TOO_LARGE"));
    }

    @Test
    void aRevokedLicenceCannotBeInstalledAgain() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var p = payload(t, 365, 10);
        update(
                "INSERT INTO licence_revocations(tenant_id,licence_id,revoked_at,reason) VALUES(?,?,now(),'Test')",
                t.id(),
                p.get("licenceId").asText());
        expectRejected(admin, signed(p), "LICENCE_REVOKED");
    }
}
