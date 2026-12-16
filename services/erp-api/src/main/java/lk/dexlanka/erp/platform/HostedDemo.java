package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** The public demo offers sample personas and read-only access to its dedicated database. */
@Component
@Profile("hosted-demo")
@Order(DemoSeed.ORDER - 1)
class HostedDemo implements ApplicationRunner {
    static final String DEFAULT_ROLE = "planner";
    static final Set<String> ROLES =
            Set.of("planner", "warehouse", "operator", "quality", "maintenance", "finance", "cashier");

    private final Store store;

    HostedDemo(Store store) {
        this.store = store;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!store.list("SELECT id FROM tenants WHERE id<>? OR NOT demo", DemoPersonas.TENANT)
                        .isEmpty()
                || !store.list("SELECT id FROM platform_operators LIMIT 1").isEmpty())
            throw new IllegalStateException(
                    "The hosted demo needs a dedicated database without private workspaces or operators");
    }

    static class ReadOnlyFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String method = request.getMethod();
            String path =
                    request.getRequestURI().substring(request.getContextPath().length());
            boolean sessionAction =
                    "POST".equals(method) && ("/api/auth/demo".equals(path) || "/api/auth/logout".equals(path));
            if (!"GET".equals(method) && !"HEAD".equals(method) && !"OPTIONS".equals(method) && !sessionAction) {
                response.setStatus(403);
                response.setContentType("application/json");
                response.getWriter()
                        .write(
                                "{\"code\":\"DEMO_READ_ONLY\",\"message\":\"The public demo uses read-only sample data.\"}");
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
