package lk.dexlanka.erp.platform;

import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.AbstractJackson2HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * EP-1a: removes the cost, value and price fields a workspace user's role may not see ({@link FieldAccess}) from every
 * JSON response under {@code /api}, so lists, details, JSON exports and {@code /api/state} follow one table. CSV exports
 * are written by role-gated endpoints whose readers all see the fields they contain.
 *
 * <p>Security hardening review, 22 December 2026 (H2): the decision uses the handler's pattern, or else the decoded
 * path, never the raw request URI, so an encoded spelling such as {@code /%61pi/state} is redacted like {@code
 * /api/state} ({@link CanonicalApiPath} refuses such spellings before any handler anyway).
 */
@RestControllerAdvice
class FieldAccessAdvice implements ResponseBodyAdvice<Object> {
    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return AbstractJackson2HttpMessageConverter.class.isAssignableFrom(converterType);
    }

    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        if (body == null || !(request instanceof ServletServerHttpRequest servlet)) return body;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof ErpUser user)) return body;
        var req = servlet.getServletRequest();
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String path = pattern == null ? CanonicalApiPath.decodedPath(req) : pattern.toString();
        if (!CanonicalApiPath.api(path)) return body;
        return FieldAccess.redact(user.actor(), path, body);
    }
}
