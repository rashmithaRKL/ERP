package lk.dexlanka.erp.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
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
                    // Print frames (srcdoc) inherit the policy and carry their own <style> block.
                    .andExpect(header().string(CSP, containsString("style-src 'self' 'unsafe-inline'")))
                    .andExpect(header().string(CSP, containsString("default-src 'none'")))
                    .andExpect(header().string("Referrer-Policy", "same-origin"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string("X-Frame-Options", "DENY"))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        }
        // V127: the payment link page, whose form posts to PayHere's hosted checkout only.
        mvc.perform(get("/pay?result=return").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(SHELL)))
                .andExpect(header().string(
                                CSP,
                                containsString(
                                        "form-action 'self' https://sandbox.payhere.lk https://www.payhere.lk;")));
        // V131: a shop's cake order page, its share link and the customer's status page: the shell, no session.
        for (String page : List.of("/order/choice-of-collection", "/order", "/cake-order")) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString(SHELL)))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        }
        for (String page : List.of("/order/Not-A-Slug", "/order/a/b", "/order/-x-"))
            mvc.perform(get(page).accept(MediaType.TEXT_HTML)).andExpect(status().isUnauthorized());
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
        mvc.perform(get(SCRIPT)).andExpect(content().contentTypeCompatibleWith("text/javascript"));
        mvc.perform(head(SCRIPT))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("immutable")))
                .andExpect(content().string(""));
        mvc.perform(get("/assets/index-aBcD_123.css"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/css"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("immutable")));
        mvc.perform(get("/assets/font-aBcD_123.woff2"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("font/woff2"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("immutable")));
        mvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
        mvc.perform(get("/assets/missing-aBcD_123.js"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString(SHELL))));
    }

    @Test
    void servesTheAppShellWorkerManifestAndIconsForOfflineStart() throws Exception {
        mvc.perform(get("/index.html").accept(MediaType.TEXT_HTML))
                .andExpect(header().string(CSP, containsString("manifest-src 'self'")))
                .andExpect(header().string(CSP, containsString("worker-src 'self'")));
        mvc.perform(get("/sw.js"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/javascript"))
                .andExpect(content().string(containsString("packagedWebWorker")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"))
                .andExpect(header().string(CSP, containsString("default-src 'none'")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mvc.perform(get("/manifest.webmanifest"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/manifest+json"))
                .andExpect(content().string(containsString("packagedWebManifest")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
        mvc.perform(get("/icons/icon-192.png"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("image/png"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
        for (String path : List.of("/icons/missing.png", "/icons/../sw.js", "/icons/icon.js", "/sw.js.map")) {
            mvc.perform(get(URI.create(path)))
                    .andExpect(status().is4xxClientError())
                    .andExpect(content().string(not(containsString(SHELL))))
                    .andExpect(content().string(not(containsString("packagedWebWorker"))));
        }
    }

    @Test
    void leavesApiAuthenticationCsrfAndUnknownRoutesIntact() throws Exception {
        for (String path : List.of(
                "/api",
                "/api/state",
                "/api/unknown",
                "/actuator/health",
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
    void refusesEncodedTraversalAndBackslashesBeforeAnyResourceLookup() throws Exception {
        for (String path : List.of(
                "/assets/..%2Fapplication.yml",
                "/assets/..%2f..%2fapplication.yml",
                "/assets/%2e%2e/application.yml",
                "/assets/%2E%2E%2Fpackaged-web%2Findex.html",
                "/assets/..%5Capplication.yml",
                "/assets/..%5c..%5capplication.yml",
                "/assets/%252e%252e%252fapplication.yml",
                "/assets/index-aBcD_123.js%00",
                "/assets/index-aBcD_123.js;x=y",
                "/assets//index-aBcD_123.js",
                "/%2e%2e/application.yml",
                "/sales/%2e%2e/api/state",
                "/settings%2f..%2fapi%2fstate")) {
            mvc.perform(get(URI.create(path)))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().string(not(containsString(SHELL))))
                    .andExpect(content().string(not(containsString("packagedWebFixture"))));
        }
    }

    @Test
    void neverServesTheShellOrClasspathFilesForUnknownPathsOfASignedInUser() throws Exception {
        var actor = createUser(createTenant().id(), "PLANNER");
        for (String path : List.of(
                "/api/unknown",
                "/api/x",
                "/api/sales/unknown",
                "/actuator",
                "/actuator/health",
                "/unknown",
                "/sales/unknown",
                "/settings/profile",
                "/index.htm",
                "/application.yml",
                "/packaged-web/index.html",
                "/assets/index.html",
                "/assets/missing-aBcD_123.js",
                "/assets/index-aBcD_123.js.map",
                "/assets/index-aBcD_123.html",
                "/assets/sub/index-aBcD_123.js",
                "/favicon.ico")) {
            mvc.perform(get(path).with(as(actor)).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isNotFound())
                    .andExpect(content().string(not(containsString(SHELL))))
                    .andExpect(content().string(not(containsString("packagedWebFixture"))));
        }
        mvc.perform(get("/api/unknown").with(as(actor)).accept(MediaType.TEXT_HTML))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(CSP, "default-src 'none'; frame-ancestors 'none'"));
        mvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void servesTheShellOnlyForReads() throws Exception {
        var actor = createUser(createTenant().id(), "PLANNER");
        for (var request :
                List.of(post("/settings"), put("/settings"), delete("/sales"), patch(SCRIPT), post("/index.html"))) {
            mvc.perform(request.with(as(actor)).with(csrf()))
                    .andExpect(status().is4xxClientError())
                    .andExpect(content().string(not(containsString(SHELL))));
        }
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
