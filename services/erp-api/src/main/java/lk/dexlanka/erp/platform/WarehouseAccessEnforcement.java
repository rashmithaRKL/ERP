package lk.dexlanka.erp.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Restricted sessions may call only reviewed handlers with an explicitly permitted method and MVC route.
 *
 * <p>Interceptor order (after {@link SessionGuard}): this one first ({@value #ORDER}), then the V42
 * {@link EntitlementInterceptor} (principal boundary, plan modules, an ended trial; order -1) and last the V36 licence
 * read-only interceptor (order 0). Each refuses on its own, so the order only decides which refusal a request that
 * fails several checks receives: a scoped account always learns first that the route is outside its warehouse scope.
 */
@Component
class WarehouseAccessEnforcement implements HandlerInterceptor, WebMvcConfigurer {
    static final String RESTRICTED = WarehouseAccessEnforcement.class.getName() + ".restricted";
    static final int ORDER = -2;

    private static final Set<String> GET = Set.of(
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/version",
            "/api/auth/config",
            "/api/auth/csrf",
            "/api/auth/me",
            "/api/auth/workspaces",
            "/api/auth/sessions",
            "/api/inventory/warehouses",
            "/api/inventory/lots",
            "/api/inventory/lots/{id}",
            "/api/inventory/ledger",
            "/api/inventory/counts",
            "/api/inventory/counts/{id}");
    private static final Set<String> POST = Set.of(
            "/api/auth/password",
            "/api/auth/demo",
            "/api/auth/activation",
            "/api/auth/activation/check",
            "/api/auth/mfa/setup",
            "/api/auth/mfa/enable",
            "/api/auth/mfa/verify",
            "/api/auth/mfa/recovery-codes",
            "/api/auth/mfa/disable",
            "/api/auth/workspace",
            "/api/auth/invitation/check",
            "/api/auth/invitation/accept",
            "/api/auth/email-verification/send",
            "/api/auth/sessions/{id}/revoke",
            "/api/auth/sessions/revoke-others",
            "/api/inventory/counts",
            "/api/inventory/counts/{id}/entries",
            "/api/inventory/counts/{id}/submit",
            "/api/inventory/counts/{id}/cancel");

    private final ObjectMapper json;

    WarehouseAccessEnforcement(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**").order(ORDER);
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ErpUser)) return true;
        if (Boolean.FALSE.equals(req.getAttribute(RESTRICTED))) return true;
        var routes = switch (req.getMethod()) {
            case "GET" -> GET;
            case "POST" -> POST;
            default -> Set.<String>of();
        };
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null
                && routes.contains(pattern.toString())
                && handler instanceof HandlerMethod method
                && method.hasMethodAnnotation(WarehouseScopedRoute.class)) return true;
        res.setStatus(403);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        json.writeValue(
                res.getWriter(),
                Map.of(
                        "message", "This account can only access its assigned warehouses",
                        "code", "WAREHOUSE_SCOPE_REQUIRED"));
        return false;
    }
}
