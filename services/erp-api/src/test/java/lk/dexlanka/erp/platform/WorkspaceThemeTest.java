package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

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
        // Between 3:1 and 4.5:1: below WCAG AA, readable enough to save.
        var tokens =
                Map.of("colors", Map.of("light", Map.of("text", "#888888"), "dark", Map.of("sidebarText", "#6b7486")));
        command(admin, PATH, Map.of("tokens", tokens))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasSize(4)))
                .andExpect(jsonPath("$.warnings[0].mode").value("light"))
                .andExpect(jsonPath("$.warnings[0].foreground").value("text"))
                .andExpect(jsonPath("$.warnings[0].background").value("surface"))
                .andExpect(jsonPath("$.warnings[0].minimum").value(4.5))
                .andExpect(jsonPath("$.warnings[0].blocking").value(false))
                .andExpect(jsonPath("$.warnings[1].background").value("background"))
                .andExpect(jsonPath("$.warnings[2].background").value("soft"))
                .andExpect(jsonPath("$.warnings[3].foreground").value("sidebarText"));
        // With the light navigation the dark sidebar colours are not used and not checked.
        command(admin, PATH, Map.of("tokens", Map.of("colors", tokens.get("colors"), "navigation", "LIGHT")))
                .andExpect(jsonPath("$.warnings", hasSize(3)));
    }

    @Test
    void unreadableCorePairsAreRefused() throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        command(admin, PATH, Map.of("tokens", Map.of("colors", Map.of("light", Map.of("text", "#cccccc")))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("light text on surface")));
        command(admin, PATH, Map.of("tokens", Map.of("colors", Map.of("dark", Map.of("background", "#c8d0dc")))))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("dark heading on background")));
        var sidebar = Map.of("colors", Map.of("light", Map.of("sidebar", "#ffffff", "sidebarText", "#f4f4f4")));
        command(admin, PATH, Map.of("tokens", sidebar))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("sidebarText on sidebar")));
        assertThat(count("SELECT COUNT(*) FROM workspace_themes WHERE tenant_id=?", tenant))
                .isZero();
        // The light navigation does not use the sidebar colours, so the same pair is accepted (and the web skips it).
        command(admin, PATH, Map.of("tokens", Map.of("colors", sidebar.get("colors"), "navigation", "LIGHT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasSize(0)));
    }

    @Test
    void expectedRevisionGuardsAgainstLostUpdatesAndIdenticalSavesChangeNothing() throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        var first = Map.of("radius", 8);
        command(admin, PATH, Map.of("tokens", first, "expectedRevision", 0))
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.changed").value(true));
        command(admin, PATH, Map.of("tokens", Map.of("radius", 9), "expectedRevision", 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Someone else changed")));
        command(admin, PATH, Map.of("tokens", Map.of("radius", 8.0, "fontScale", 100), "expectedRevision", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.changed").value(false));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_THEME_CHANGED'",
                        tenant))
                .isEqualTo(1);
        assertThat(count("SELECT revision FROM workspace_themes WHERE tenant_id=?", tenant))
                .isEqualTo(1);
    }

    @Test
    void concurrentSavesFromTheSameRevisionLetExactlyOneThrough() throws Exception {
        var tenant = createTenant().id();
        var admins = List.of(createUser(tenant, "ADMIN"), createUser(tenant, "ADMIN"), createUser(tenant, "ADMIN"));
        var statuses = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(admins.size());
        for (int i = 0; i < admins.size(); i++) {
            var admin = admins.get(i);
            int radius = i + 1;
            pool.submit(() -> {
                start.await();
                statuses.add(command(admin, PATH, Map.of("tokens", Map.of("radius", radius), "expectedRevision", 0))
                        .andReturn()
                        .getResponse()
                        .getStatus());
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS))
                .isTrue();
        assertThat(statuses).containsExactlyInAnyOrder(200, 409, 409);
        assertThat(count("SELECT revision FROM workspace_themes WHERE tenant_id=?", tenant))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_THEME_CHANGED'",
                        tenant))
                .isEqualTo(1);
    }

    @Test
    void requestsWithoutSessionCsrfKeyOrWritableSubscriptionAreRefused() throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        var body = toJson(Map.of("tokens", Map.of("radius", 3)));
        assertThat(mvc.perform(get(PATH)).andReturn().getResponse().getStatus()).isIn(401, 403);
        assertThat(mvc.perform(commandRequest(PATH, Map.of("tokens", Map.of("radius", 3))))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isIn(401, 403);
        mvc.perform(post(PATH)
                        .contentType("application/json")
                        .content(body)
                        .header("Idempotency-Key", id())
                        .with(as(admin)))
                .andExpect(status().isForbidden());
        assertThat(mvc.perform(post(PATH)
                                .contentType("application/json")
                                .content(body)
                                .with(csrf())
                                .with(as(admin)))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isBetween(400, 499);
        assertThat(count("SELECT COUNT(*) FROM workspace_themes WHERE tenant_id=?", tenant))
                .isZero();

        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Theme trial',ARRAY[]::text[])",
                plan,
                "THEME_" + id().substring(0, 8).toUpperCase(java.util.Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,?,platform_business_date(),platform_business_date(),'Theme trial ended')
                """, id(), tenant, plan);
        command(admin, PATH, Map.of("tokens", Map.of("radius", 3)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        query(admin, PATH).andExpect(status().isOk());
    }

    @Test
    void operatorsCannotOpenTheWorkspaceThemeButCanResetIt() throws Exception {
        var tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        command(admin, PATH, Map.of("tokens", Map.of("density", "COMPACT"))).andExpect(status().isOk());
        var operator = operatorSession();
        mvc.perform(get(PATH).session(operator)).andExpect(status().isForbidden());
        mvc.perform(commandRequest(PATH, Map.of("tokens", Map.of())).session(operator))
                .andExpect(status().isForbidden());

        String reset = "/api/operator/workspaces/" + tenant + "/theme/reset";
        command(admin, reset, null).andExpect(status().isForbidden());
        mvc.perform(commandRequest(reset, null).session(operator)).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM workspace_themes WHERE tenant_id=?", tenant))
                .isZero();
        query(admin, "/api/auth/me").andExpect(jsonPath("$.theme").isEmpty());
        assertThat(count(
                        "SELECT COUNT(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_THEME_RESET'",
                        tenant))
                .isEqualTo(1);
        mvc.perform(commandRequest("/api/operator/workspaces/no-such-workspace/theme/reset", null)
                        .session(operator))
                .andExpect(status().isNotFound());
    }

    @Test
    void javaDefaultsMatchTheWebDefaults() throws Exception {
        String ts = java.nio.file.Files.readString(
                java.nio.file.Path.of("../../apps/erp-web/src/features/branding/themeTokens.ts"));
        String block = ts.substring(ts.indexOf("export const defaultColors"), ts.indexOf("export const themeDefaults"));
        for (String mode : List.of("light", "dark")) {
            String colors =
                    block.substring(block.indexOf(mode + ": {"), block.indexOf("}", block.indexOf(mode + ": {")));
            var web = new java.util.LinkedHashMap<String, String>();
            var matcher =
                    java.util.regex.Pattern.compile("(\\w+): '(#[0-9a-f]{6})'").matcher(colors);
            while (matcher.find()) web.put(matcher.group(1), matcher.group(2));
            assertThat(web).as(mode).isEqualTo(mode.equals("light") ? ThemeTokens.LIGHT : ThemeTokens.DARK);
        }
        String defaults = ts.substring(ts.indexOf("export const themeDefaults"));
        ThemeTokens.defaults().forEach((key, value) -> {
            if (!key.equals("colors")) assertThat(defaults).as(key).containsPattern(key + ": '?" + value + "'?,");
        });
        assertThat(ts).contains("export const themeFonts = ['" + String.join("', '", ThemeTokens.FONTS) + "']");
    }

    @Test
    void storedValuesThatAreNotHexColoursNeverBreakReads() {
        var tokens = Map.<String, Object>of("colors", Map.of("light", Map.of("text", 123, "surface", "#zzzzzz")));
        assertThat(ThemeTokens.colors(tokens, "light"))
                .containsEntry("text", "#243047")
                .containsEntry("surface", "#ffffff");
        assertThat(ThemeTokens.contrastWarnings(tokens)).isEmpty();
        assertThat(ThemeTokens.luminance("not a colour")).isNaN();
    }

    private MockHttpSession operatorSession() {
        String id = id();
        var op = new Operator(id, id + "@example.test", "Theme test operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                id,
                op.email(),
                op.name(),
                "unused");
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        return session;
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
                "{\"long\":\"" + "a".repeat(33) + "\"}",
                "{\"colors\":{\"light\":{\"text\":123}}}",
                "{\"colors\":{\"light\":\"#123456\"}}",
                "{\"colors\":\"#123456\"}",
                "{\"colors\":{\"dark\":{\"text\":\"abc_12\"}}}")) {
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
