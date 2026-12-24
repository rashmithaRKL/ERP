package lk.dexlanka.erp.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Set;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * V42: the one place that applies principal boundaries and subscription entitlements to every API handler, keyed on
 * the controller's package and the request path (never per-endpoint code). It runs after {@link SessionGuard} and the
 * V37 {@link WarehouseAccessEnforcement} (order -2), before the licence read-only interceptor and before the request
 * body is read:
 *
 * <ol>
 *   <li><b>Principal boundary</b> — handlers in {@code lk.dexlanka.erp.operator} serve platform operators only
 *       ({@code OPERATOR_ONLY}); every other handler except the shared account routes of this package
 *       ({@code /api/auth/**}) serves workspace users only ({@code OPERATOR_FORBIDDEN}). {@link SessionGuard} enforces
 *       the same boundary on paths, and {@link Actor#of}/{@link Operator#of} refuse the wrong principal again.
 *   <li><b>Modules</b> — a path of an optional module ({@link ModuleCatalog}) the workspace's plan does not include is
 *       refused with 403 {@code MODULE_NOT_ENTITLED}.
 *   <li><b>Expired trial</b> — the workspace is read-only: GET/HEAD/OPTIONS work, mutation requests are refused with
 *       403 {@code SUBSCRIPTION_EXPIRED}. Account actions and explicitly read-only POST previews stay open.
 * </ol>
 */
@Component
class EntitlementInterceptor implements HandlerInterceptor {
    static final String OPERATOR_PACKAGE = "lk.dexlanka.erp.operator";
    static final String ACCOUNT_PACKAGE = "lk.dexlanka.erp.platform";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> READ_PREVIEWS = Set.of(
            "/api/tax/calculate",
            "/api/tax/withholding/preview",
            "/api/telemetry/preview",
            "/api/receivables/invoices/preview",
            // V80: validates a bank statement without storing anything (the import itself stays a refused mutation).
            "/api/banking/accounts/{id}/imports/preview",
            // MB-28a: switching the session's company changes no business data.
            "/api/auth/company");

    private final Entitlements entitlements;
    private final ModuleCatalog catalog;
    private final ObjectMapper json;

    EntitlementInterceptor(Entitlements entitlements, ModuleCatalog catalog, ObjectMapper json) {
        this.entitlements = entitlements;
        this.catalog = catalog;
        this.json = json;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod method)) return true;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return true;
        String pkg = method.getBeanType().getPackageName();
        boolean console = pkg.equals(OPERATOR_PACKAGE) || pkg.startsWith(OPERATOR_PACKAGE + ".");
        String path = path(req);
        boolean account = pkg.equals(ACCOUNT_PACKAGE) && SessionGuard.OPERATOR_PATHS.contains(path);
        Object principal = auth.getPrincipal();
        if (principal instanceof OperatorUser) {
            if (console || account) return true;
            return deny(res, "Platform operators cannot open workspace data", "OPERATOR_FORBIDDEN", null);
        }
        if (console) return deny(res, "Only platform operators can use the operator console", "OPERATOR_ONLY", null);
        if (!(principal instanceof ErpUser user) || account) return true;

        var module = catalog.moduleFor(path);
        boolean mutation = !SAFE_METHODS.contains(req.getMethod()) && !READ_PREVIEWS.contains(path);
        if (module.isEmpty() && !mutation) return true;
        var entitlement = entitlements.of(user.actor().tenant());
        if (module.isPresent() && !entitlement.includes(module.get().code()))
            return deny(
                    res,
                    module.get().label() + " is not included in your plan. Ask your service provider to add it.",
                    "MODULE_NOT_ENTITLED",
                    module.get().code());
        if (mutation && entitlement.readOnly())
            return deny(
                    res,
                    "Your trial ended on " + entitlement.trialEndsOn()
                            + ". The workspace is read-only until your service provider changes your plan.",
                    "SUBSCRIPTION_EXPIRED",
                    null);
        return true;
    }

    /** Use the selected handler pattern, with the request path as a fallback. */
    private static String path(HttpServletRequest req) {
        Object matched = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (matched != null) return matched.toString();
        return ServletRequestPathUtils.hasParsedRequestPath(req)
                ? ServletRequestPathUtils.getParsedRequestPath(req)
                        .pathWithinApplication()
                        .value()
                : req.getRequestURI();
    }

    private boolean deny(HttpServletResponse res, String message, String code, String module) throws IOException {
        var body = new LinkedHashMap<String, Object>();
        body.put("message", message);
        body.put("code", code);
        if (module != null) body.put("module", module);
        res.setStatus(403);
        res.setContentType("application/json");
        res.getWriter().write(json.writeValueAsString(body));
        return false;
    }

    /** Registers the interceptor for every API route. */
    @Configuration
    static class Registration implements WebMvcConfigurer {
        private final EntitlementInterceptor interceptor;

        Registration(EntitlementInterceptor interceptor) {
            this.interceptor = interceptor;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).addPathPatterns("/api/**").order(-1);
        }
    }
}
