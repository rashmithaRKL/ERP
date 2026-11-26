package lk.dexlanka.erp.licensing;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import lk.dexlanka.erp.platform.ErpUser;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.UrlPathHelper;

/**
 * Read-only enforcement: a Spring MVC interceptor on {@code /api/**} (registered by itself; it does not touch the
 * security configuration). For a signed-in user whose company's licence is EXPIRED, MISSING or INVALID after the
 * evaluation period, every business write command is refused before the controller runs with
 *
 * <pre>{@code 403 {"message": "Read-only: ... Your data is safe and can still be viewed and exported. ...",
 *      "code": "LICENCE_READ_ONLY", "state": "EXPIRED"}}</pre>
 *
 * Reads, exports, sign-in/out, password and MFA routes, licence upload and user deactivation are never blocked ({@link
 * ReadOnlyPolicy}). Unauthenticated requests are left to Spring Security. It also caps the licence upload request size
 * before the body is read (413).
 */
@Component
class LicenceEnforcement implements HandlerInterceptor, WebMvcConfigurer {
    static final String CODE = "LICENCE_READ_ONLY";
    static final long MAX_UPLOAD_BYTES = 256 * 1024;

    private final LicenceService licences;
    private final ReadOnlyPolicy policy;
    private final ObjectMapper json;
    private final UrlPathHelper paths = new UrlPathHelper();

    LicenceEnforcement(LicenceService licences, LicensingSettings settings, ObjectMapper json) {
        this.licences = licences;
        this.policy = new ReadOnlyPolicy(settings.readOnlyAllow());
        this.json = json;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
        if (ReadOnlyPolicy.SAFE_METHODS.contains(req.getMethod())) return true;
        if (!(handler instanceof HandlerMethod method)) return true;
        String route = route(req);
        if ("/api/licence".equals(route) && req.getContentLengthLong() > MAX_UPLOAD_BYTES) {
            write(res, 413, "The licence file is larger than 64 KB.", "LICENCE_TOO_LARGE", null);
            return false;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ErpUser user)) return true;
        boolean annotated = method.hasMethodAnnotation(ReadOnlyAllowed.class)
                || method.getBeanType().isAnnotationPresent(ReadOnlyAllowed.class);
        if (policy.allowed(req.getMethod(), route, annotated)) return true;
        var status = licences.status(user.actor().tenant());
        if (!status.readOnly()) return true;
        write(res, 403, licences.message(status), CODE, status.state().name());
        return false;
    }

    /** The route pattern Spring MVC matched ({@code /api/admin/users/{id}/deactivate}), else the lookup path. */
    private String route(HttpServletRequest req) {
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern != null ? pattern.toString() : paths.getLookupPathForRequest(req);
    }

    private void write(HttpServletResponse res, int status, String message, String code, String state)
            throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("message", message);
        body.put("code", code);
        if (state != null) body.put("state", state);
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        json.writeValue(res.getWriter(), body);
    }
}
