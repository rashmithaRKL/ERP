package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * V114 (MB-0i): dangerous platform operator actions need a fresh password and authenticator code ("step-up") confirmed
 * within the last {@value #VALID_MINUTES} minutes in the same session; otherwise 401 problem+json {@code code}
 * {@value #CODE}.
 *
 * <p><b>Where it applies.</b> This interceptor covers every unsafe request ({@code POST}, {@code PUT}, {@code PATCH},
 * {@code DELETE}) under {@code /api/operator/**} except the step-up route itself and the session keep-alive ({@link
 * OperatorSessions#KEEP_ALIVE}), so a new console controller (for
 * example MB-0h's {@code OperatorModulesController}) is covered without any code of its own. A dangerous operator
 * action outside {@code /api/operator/**} calls {@link #require(HttpServletRequest)} first (the operator's recovery-code
 * regeneration in {@code MfaController} does). The check runs before the request body is read and before the
 * {@code Idempotency-Key} is looked at, so a replay after the window needs a new step-up too.
 *
 * <p>The step-up itself is {@code POST /api/operator/step-up} (password and code, {@code
 * OperatorMfaService#stepUp}); completing a sign-in counts as one ({@link OperatorSessions#complete}). The local demo's
 * platform persona (loopback only, no password or authenticator, ADR-008) is exempt.
 */
@Component
public class OperatorStepUp implements HandlerInterceptor, WebMvcConfigurer {
    public static final String CODE = "STEP_UP_REQUIRED";
    public static final int VALID_MINUTES = 5;
    public static final String ROUTE = "/api/operator/step-up";

    static final String CONFIRMED = "dex.operator.step-up";
    static final String MESSAGE = "Confirm your password and authenticator code to continue";
    private static final long VALID_MILLIS = Duration.ofMinutes(VALID_MINUTES).toMillis();
    private static final Set<String> UNSAFE = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final boolean demo;
    private LongSupplier clock = System::currentTimeMillis;

    OperatorStepUp(@Value("${app.demo:false}") boolean demo) {
        this.demo = demo;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this)
                .addPathPatterns("/api/operator/**")
                .excludePathPatterns(ROUTE, OperatorSessions.KEEP_ALIVE);
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!UNSAFE.contains(req.getMethod())) return true;
        if (!CanonicalApiPath.decodedPath(req).startsWith(SessionGuard.CONSOLE)) return true;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof OperatorUser)) return true;
        require(req);
        return true;
    }

    /**
     * Throws 401 {@value #CODE} unless the current request's operator session confirmed a step-up within the last
     * {@value #VALID_MINUTES} minutes (or is the local demo's platform persona). Call it first in any dangerous operator
     * handler outside {@code /api/operator/**}.
     */
    public void require(HttpServletRequest req) {
        var session = req.getSession(false);
        if (session != null && (demoPersona(session) || until(session) != null)) return;
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, MESSAGE);
        problem.setProperty("code", CODE);
        problem.setProperty("message", MESSAGE);
        problem.setProperty("stepUpValidMinutes", VALID_MINUTES);
        throw new ErrorResponseException(HttpStatus.UNAUTHORIZED, problem, null);
    }

    /** Marks a step-up confirmed now in {@code session}. */
    public void confirm(HttpSession session) {
        session.setAttribute(CONFIRMED, clock.getAsLong());
    }

    /** When the current step-up of {@code session} ends, or null when there is none. */
    public Instant until(HttpSession session) {
        if (!(session.getAttribute(CONFIRMED) instanceof Long at)) return null;
        long now = clock.getAsLong();
        if (now - at > VALID_MILLIS || at > now) return null;
        return Instant.ofEpochMilli(at + VALID_MILLIS);
    }

    private boolean demoPersona(HttpSession session) {
        if (!demo || !"platform".equals(session.getAttribute(OperatorMfaService.DEMO_PERSONA))) return false;
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null
                && auth.getPrincipal() instanceof OperatorUser user
                && OperatorBootstrap.DEMO_ID.equals(user.operator().id());
    }

    /** Tests only: a controllable clock in epoch millis ({@code null} restores the system clock). */
    public void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
