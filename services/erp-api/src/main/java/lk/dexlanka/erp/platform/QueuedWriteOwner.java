package lk.dexlanka.erp.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** A persisted LAN write can only be delivered by the session for which it was saved. */
@Component
public class QueuedWriteOwner implements HandlerInterceptor, WebMvcConfigurer {
    static final String TENANT = "X-Dex-Queue-Tenant";
    public static final String USER = "X-Dex-Queue-User";
    static final String SESSION_REQUIRED = "QUEUED_SESSION_REQUIRED";
    private static final Set<String> COMMANDS =
            Set.of("/api/operations/{id}/report", "/api/inventory/counts/{id}/entries");

    private final ObjectMapper json;

    QueuedWriteOwner(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).order(-3);
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!isQueued(req)) return true;
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (!"POST".equals(req.getMethod()) || pattern == null || !COMMANDS.contains(pattern.toString())) {
            return deny(res, 400, "QUEUED_WRITE_NOT_SUPPORTED", "This action cannot be sent from the write queue");
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.getPrincipal() instanceof ErpUser user
                && equalHeader(user.actor().tenant(), req.getHeader(TENANT))
                && equalHeader(user.actor().id(), req.getHeader(USER))) return true;
        return deny(res, 403, SESSION_REQUIRED, "Sign in with the account that saved this write");
    }

    static boolean isQueued(HttpServletRequest req) {
        return req.getHeader(TENANT) != null || req.getHeader(USER) != null;
    }

    private static boolean equalHeader(String id, String header) {
        if (header == null) return false;
        try {
            return id.equals(URLDecoder.decode(header, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException invalidEncoding) {
            return false;
        }
    }

    private boolean deny(HttpServletResponse res, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding("UTF-8");
        json.writeValue(res.getWriter(), Map.of("message", message, "code", code));
        return false;
    }
}
