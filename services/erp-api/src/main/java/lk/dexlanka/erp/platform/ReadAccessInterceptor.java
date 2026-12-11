package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * EP-1a: applies the {@link ReadAccess} table to every {@code GET}/{@code HEAD} API handler for workspace users. A read
 * whose role is not listed, or a read endpoint without any rule (deny by default), is refused with 403 before the
 * handler runs. It runs after {@link EntitlementInterceptor} (principal boundary, modules) and leaves platform operators
 * and signed-out requests to it and to {@link SecurityConfig}.
 */
@Component
class ReadAccessInterceptor implements HandlerInterceptor {
    static final String DENIED = "Your role cannot view this information";

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;
        if (!"GET".equals(req.getMethod()) && !"HEAD".equals(req.getMethod())) return true;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ErpUser user)) return true;
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String path = pattern != null ? pattern.toString() : req.getRequestURI();
        if (!ReadAccess.allows(user.actor().role(), path)) throw new AccessDeniedException(DENIED);
        return true;
    }

    /** Registers the interceptor for every API route, after the entitlement interceptor (order -1). */
    @Configuration
    static class Registration implements WebMvcConfigurer {
        private final ReadAccessInterceptor interceptor;

        Registration(ReadAccessInterceptor interceptor) {
            this.interceptor = interceptor;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).addPathPatterns("/api/**").order(0);
        }
    }
}
