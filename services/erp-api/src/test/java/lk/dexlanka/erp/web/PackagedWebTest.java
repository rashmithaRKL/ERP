package lk.dexlanka.erp.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.ModuleCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "app.web.enabled=true")
class PackagedWebTest extends IntegrationTestBase {
    private static final String SHELL = "Packaged web fixture";
    private static final String SCRIPT = "/assets/index-aBcD_123.js";
    private static final String CSP = "Content-Security-Policy";

    @Autowired
    private ModuleCatalog modules;

    @Test
    void servesTheShellOnKnownRoutesAndDeepLinks() throws Exception {
        for (String page : modules.pages()) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML)).andExpect(status().isOk());
        }
        for (String page : List.of("/operator?tab=workspaces", "/settings/", "/index.html")) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                    .andExpect(content().string(containsString(SHELL)))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string(CSP, containsString("script-src 'self'")))
                    .andExpect(header().string(CSP, containsString("connect-src 'self'")))
                    .andExpect(header().string(CSP, containsString("frame-ancestors 'none'")))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        }
        mvc.perform(head("/operator"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(""));
    }

    @Test
    void cachesOnlyHashedAssetsAsImmutable() throws Exception {
        mvc.perform(get(SCRIPT))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("packagedWebFixture")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=31536000")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("immutable")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        mvc.perform(get("/assets/index-aBcD_123.css"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/css"));
        mvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
        mvc.perform(get("/assets/missing-aBcD_123.js"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString(SHELL))));
    }

    @Test
    void leavesApiAuthenticationCsrfAndUnknownRoutesIntact() throws Exception {
        for (String path : List.of(
                "/api",
                "/api/state",
                "/api/unknown",
                "/unknown",
                "/sales/unknown",
                "/application.yml",
                "/config/dexlanka.json",
                "/assets/config/application.yml",
                "/assets/index.html",
                "/packaged-web/index.html")) {
            mvc.perform(get(path).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        }
        mvc.perform(post("/api/auth/login"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
        mvc.perform(post("/sales").with(csrf())).andExpect(status().isUnauthorized());
        var actor = createUser(createTenant().id(), "PLANNER");
        mvc.perform(get("/api/unknown").with(as(actor)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void deliversTheShellWhileAnAccountStillOwesAPasswordChange() throws Exception {
        var actor = createUser(createTenant().id(), "PLANNER");
        update("UPDATE users SET must_change_password=true WHERE id=?", actor.id());
        query(actor, "/settings").andExpect(status().isOk()).andExpect(content().string(containsString(SHELL)));
        query(actor, "/api/state")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
    }
}
