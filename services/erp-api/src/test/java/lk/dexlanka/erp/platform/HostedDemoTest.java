package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles({"test", "hosted-demo"})
class HostedDemoTest extends IntegrationTestBase {
    @Test
    void visitorsCanSeeOnlySampleWorkspacesAndCannotPostChanges() throws Exception {
        mvc.perform(get("/api/auth/config")).andExpect(jsonPath("$.publicDemo").value(true));
        var session = (MockHttpSession) mvc.perform(post("/api/auth/demo").with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.tenant.id").value("demo"))
                .andExpect(jsonPath("$.role").value("PLANNER"));
        mvc.perform(get("/api/state").session(session)).andExpect(status().isOk());
        mvc.perform(post("/api/organization").session(session).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DEMO_READ_ONLY"));
        for (String role : new String[] {"admin", "platform", "trial"})
            mvc.perform(post("/api/auth/demo").session(session).with(csrf()).param("role", role))
                    .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("DEMO_READ_ONLY"));
        // V97: the public demo has no private workspace to activate.
        for (String path : new String[] {"/api/auth/activation/check", "/api/auth/activation"})
            mvc.perform(post(path).with(csrf()).contentType("application/json").content("{\"token\":\"x\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("DEMO_READ_ONLY"));
        mvc.perform(post("/api/auth/logout").session(session).with(csrf())).andExpect(status().isNoContent());
        assertThat(count("SELECT COUNT(*) FROM tenants")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM platform_operators")).isZero();
    }
}
