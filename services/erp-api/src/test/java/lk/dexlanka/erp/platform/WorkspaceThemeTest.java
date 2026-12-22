package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

/** V110 (MB-3a): workspace theme tokens — validation, injection guards, defaults, tenant isolation and audit. */
class WorkspaceThemeTest extends IntegrationTestBase {
    private static final String PATH = "/api/admin/workspace-theme";

    @Test
    void defaultsAreTodaysLookAndPassContrast() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        query(admin, "/api/auth/me")
                .andExpect(jsonPath("$.theme").isMap())
                .andExpect(jsonPath("$.theme").isEmpty());
        query(admin, PATH)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokens").isEmpty())
                .andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.warnings", hasSize(0)))
                .andExpect(jsonPath("$.defaults.colors.light.surface").value("#ffffff"))
                .andExpect(jsonPath("$.defaults.colors.light.text").value("#243047"))
                .andExpect(jsonPath("$.defaults.colors.dark.background").value("#101724"))
                .andExpect(jsonPath("$.defaults.fontBody").value("DM_SANS"))
                .andExpect(jsonPath("$.defaults.radius").value(5))
                .andExpect(jsonPath("$.choices.fonts", hasSize(ThemeTokens.FONTS.size())));
        assertThat(ThemeTokens.contrastWarnings(Map.of())).isEmpty();
        // Sending every default explicitly stores nothing: the stored theme stays the empty object.
        command(admin, PATH, Map.of("tokens", ThemeTokens.defaults()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokens").isEmpty());
        query(admin, "/api/auth/me").andExpect(jsonPath("$.theme").isEmpty());
    }

    @Test
    void adminSavesNormalizedTokensMembersReceiveThemAndTheChangeIsAudited() throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        var planner = createUser(tenant, "PLANNER");
        var tokens = Map.of(
                "colors",
                Map.of("light", Map.of("surface", "#FFFFFF", "heading", "#0B1F3A"), "dark", Map.of("info", "#9DB8E0")),
                "fontBody",
                "SYSTEM",
                "fontScale",
                110,
                "radius",
                8.0,
                "density",
                "COMPACT",
                "navigation",
                "LIGHT",
                "signInLayout",
                "CENTERED");
        command(admin, PATH, Map.of("tokens", tokens), "theme-save-0001")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.tokens.colors.light.surface").doesNotExist())
                .andExpect(jsonPath("$.tokens.colors.light.heading").value("#0b1f3a"))
                .andExpect(jsonPath("$.tokens.colors.dark.info").value("#9db8e0"))
                .andExpect(jsonPath("$.tokens.radius").value(8))
                .andExpect(jsonPath("$.warnings", hasSize(0)));
        // Replay returns the stored response; the same key with another body is refused.
        command(admin, PATH, Map.of("tokens", tokens), "theme-save-0001")
                .andExpect(jsonPath("$.revision").value(1));
        command(admin, PATH, Map.of("tokens", Map.of()), "theme-save-0001").andExpect(status().isConflict());

        query(planner, "/api/auth/me")
                .andExpect(jsonPath("$.theme.fontBody").value("SYSTEM"))
                .andExpect(jsonPath("$.theme.fontScale").value(110))
                .andExpect(jsonPath("$.theme.signInLayout").value("CENTERED"));
        query(admin, PATH)
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.updatedBy").isNotEmpty());

        var audit = row(
                "SELECT detail,entity_type,changes::text AS changes FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_THEME_CHANGED'",
                tenant);
        assertThat(audit.get("entity_type")).isEqualTo("WORKSPACE_THEME");
        assertThat(audit.get("changes").toString()).contains("light.heading", "#0b1f3a", "fontScale");

        command(admin, PATH, Map.of("tokens", Map.of()))
                .andExpect(jsonPath("$.revision").value(2));
        query(planner, "/api/auth/me").andExpect(jsonPath("$.theme").isEmpty());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_THEME_CHANGED' AND detail LIKE 'Reset%'",
                        tenant))
                .isEqualTo(1);
    }

    @Test
    void onlyAdministratorsReadOrChangeTheTheme() throws Exception {
        var tenant = createTenant().id();
        var planner = createUser(tenant, "PLANNER");
        query(planner, PATH).andExpect(status().isForbidden());
        command(planner, PATH, Map.of("tokens", Map.of("radius", 3))).andExpect(status().isForbidden());
        assertThat(count("SELECT COUNT(*) FROM workspace_themes WHERE tenant_id=?", tenant))
                .isZero();
    }

    @Test
    void aThemeStaysInItsOwnWorkspace() throws Exception {
        var a = createUser(createTenant().id(), "ADMIN");
        var b = createUser(createTenant().id(), "ADMIN");
        command(a, PATH, Map.of("tokens", Map.of("density", "SPACIOUS"))).andExpect(status().isOk());
        query(a, "/api/auth/me").andExpect(jsonPath("$.theme.density").value("SPACIOUS"));
        query(b, "/api/auth/me").andExpect(jsonPath("$.theme").isEmpty());
        query(b, PATH)
                .andExpect(jsonPath("$.tokens").isEmpty())
                .andExpect(jsonPath("$.revision").value(0));
    }

    @Test
    void lowContrastIsSavedWithWarnings() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        var tokens =
                Map.of("colors", Map.of("light", Map.of("text", "#cccccc"), "dark", Map.of("sidebarText", "#1a2433")));
        command(admin, PATH, Map.of("tokens", tokens))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasSize(3)))
                .andExpect(jsonPath("$.warnings[0].mode").value("light"))
                .andExpect(jsonPath("$.warnings[0].foreground").value("text"))
                .andExpect(jsonPath("$.warnings[0].minimum").value(4.5))
                .andExpect(jsonPath("$.warnings[2].foreground").value("sidebarText"));
        // With the light navigation the dark sidebar colours are not used and not checked.
        command(admin, PATH, Map.of("tokens", Map.of("colors", tokens.get("colors"), "navigation", "LIGHT")))
                .andExpect(jsonPath("$.warnings", hasSize(2)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"tokens\":{\"colors\":{\"light\":{\"text\":\"red\"}}}}",
                "{\"tokens\":{\"colors\":{\"light\":{\"text\":\"#123\"}}}}",
                "{\"tokens\":{\"colors\":{\"light\":{\"text\":\"#123456;background:url(x)\"}}}}",
                "{\"tokens\":{\"colors\":{\"light\":{\"text\":\"rgb(1,2,3)\"}}}}",
                "{\"tokens\":{\"colors\":{\"light\":{\"backgroundImage\":\"#123456\"}}}}",
                "{\"tokens\":{\"colors\":{\"sepia\":{\"text\":\"#123456\"}}}}",
                "{\"tokens\":{\"colors\":[\"#123456\"]}}",
                "{\"tokens\":{\"fontBody\":\"'Comic Sans', url(https://evil.example/f.woff)\"}}",
                "{\"tokens\":{\"fontBody\":\"dm_sans\"}}",
                "{\"tokens\":{\"fontScale\":200}}",
                "{\"tokens\":{\"fontScale\":100.5}}",
                "{\"tokens\":{\"fontScale\":\"100\"}}",
                "{\"tokens\":{\"radius\":-1}}",
                "{\"tokens\":{\"radius\":13}}",
                "{\"tokens\":{\"density\":\"TIGHT\"}}",
                "{\"tokens\":{\"navigation\":\"TOP\"}}",
                "{\"tokens\":{\"signInLayout\":\"<script>\"}}",
                "{\"tokens\":{\"css\":\"body{display:none}\"}}",
                "{}"
            })
    void invalidOrInjectedTokensAreRefused(String body) throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        mvc.perform(commandRequest(PATH, null)
                        .contentType("application/json")
                        .content(body)
                        .with(as(admin)))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM workspace_themes WHERE tenant_id=?", tenant))
                .isZero();
    }

    @Test
    void theDatabaseRefusesUnsafeTokensWrittenAroundTheApi() {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        for (String tokens : List.of(
                "[]",
                "{\"colors\":{\"light\":{\"text\":\"#123456;color:red\"}}}",
                "{\"fontBody\":\"url(https://x)\"}",
                "{\"fontBody\":\"a b\"}",
                "{\"radius\":true}",
                "{\"radius\":null}",
                "{\"list\":[1]}",
                "{\"long\":\"" + "a".repeat(33) + "\"}")) {
            assertThatThrownBy(() -> update(
                            "INSERT INTO workspace_themes(tenant_id,tokens,updated_by) VALUES(?,?::jsonb,?)",
                            tenant,
                            tokens,
                            admin.id()))
                    .as(tokens)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        update(
                "INSERT INTO workspace_themes(tenant_id,tokens,updated_by) VALUES(?,?::jsonb,?)",
                tenant,
                "{\"colors\":{\"dark\":{\"text\":\"#a1b2c3\"}},\"fontScale\":95,\"density\":\"COMPACT\"}",
                admin.id());
    }

    @Test
    void normalizeDropsDefaultsAndSortsKeys() {
        var input = new HashMap<String, Object>();
        input.put("radius", 5);
        input.put("fontHeading", "SERIF");
        input.put("colors", Map.of("light", Map.of("focus", "#D72638", "danger", "#8F1D2C")));
        var out = ThemeTokens.normalize(input);
        assertThat(out).containsOnlyKeys("colors", "fontHeading");
        assertThat(ThemeTokens.colors(out, "light"))
                .containsEntry("danger", "#8f1d2c")
                .containsEntry("focus", "#d72638");
        assertThat(ThemeTokens.contrast("#000000", "#ffffff")).isEqualTo(21.0);
    }
}
