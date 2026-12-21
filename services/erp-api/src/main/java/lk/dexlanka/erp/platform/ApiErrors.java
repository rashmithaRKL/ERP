package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * Error bodies for every controller. Note: with {@code spring.mvc.problemdetails.enabled=true}, Spring Boot's
 * {@code ProblemDetailsExceptionHandler} has a higher precedence and answers {@link MethodArgumentNotValidException} and
 * {@link ResponseStatusException} (all {@code Store.require}/{@code Store.one} failures) with {@code
 * application/problem+json} ({@code detail} carries the message). Business rules raised by database triggers ({@code
 * RAISE EXCEPTION}, SQLSTATE {@code P0001}) are answered here as 409 problem responses carrying the trigger's message;
 * {@link DataIntegrityViolationException} (constraint violations, 409) and {@link AccessDeniedException} (403) are
 * answered with {@code {"message": ...}}. Keep exactly one advice.
 *
 * <p>EP-1b: every ProblemDetail body, whichever handler produced it, carries the request's correlation id as {@code
 * requestId} (the {@value RequestCorrelation#HEADER} response header has the same value). Every 5xx is logged at ERROR
 * with that id and, where there is one, the exception's stack trace: unexpected data-access failures, any other
 * unexpected exception (answered here as a 500 problem instead of escaping to the container) and the 5xx problems that
 * Spring Boot's handler produces.
 */
@RestControllerAdvice
class ApiErrors implements ResponseBodyAdvice<Object> {
    /** SQLSTATE of a PL/pgSQL {@code RAISE EXCEPTION} without an explicit {@code ERRCODE} ({@code raise_exception}). */
    static final String RAISE_EXCEPTION = "P0001";

    /** The detail of every unexpected 500: never SQL, class names or stack traces. */
    static final String UNEXPECTED = "The request could not be completed. Try again or contact your administrator.";

    /** Request attribute: this request's 5xx was already logged with its exception. */
    private static final String LOGGED = "dex.errorLogged";

    /** Where Spring Boot's {@link DefaultErrorAttributes} (a first-in-line exception resolver) keeps the exception. */
    private static final String RESOLVED_EXCEPTION = DefaultErrorAttributes.class.getName() + ".ERROR";

    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException e) {
        return ResponseEntity.badRequest()
                .body(Map.of(
                        "message",
                        e.getBindingResult().getFieldErrors().stream()
                                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                                .findFirst()
                                .orElse("Invalid input")));
    }

    /**
     * Constraint violations are 409. MB-27c (V98): a repeated bank transfer reference or cheque number answers a problem
     * with {@code code} {@value DuplicateReference#CODE} that says which reference rule was hit.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> conflict(DataIntegrityViolationException e) {
        var duplicate = DuplicateReference.problem(e);
        if (duplicate != null)
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(duplicate);
        return ResponseEntity.status(409)
                .body(
                        Map.of(
                                "message",
                                "This transaction violates a record, quantity or accounting constraint. Check for duplicate references and valid units."));
    }

    /**
     * Trigger-raised business rules (V1 immutable history and ledger checks, V2 approved BOMs, V4 item identity, V8 last
     * administrator...) surface as an uncategorized SQL exception, or as a commit failure for the deferred journal
     * balance trigger. They become 409 with the trigger's message; anything else stays a 500 without SQL details (EP-1b:
     * logged at ERROR with the correlation id).
     */
    @ExceptionHandler({DataAccessException.class, TransactionSystemException.class})
    ResponseEntity<ProblemDetail> database(Exception e) {
        String rule = businessRule(e);
        if (rule == null) return internal(e);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, rule);
        return ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    /**
     * EP-1b: any exception no other handler answers is a 500 problem without internal details, logged at ERROR with the
     * stack trace and the correlation id. Sign-in failures ({@link AuthenticationException}, answered 401 by the
     * security filter chain) and a client that went away are passed on unchanged.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e) throws Exception {
        if (e instanceof AuthenticationException || DisconnectedClientHelper.isClientDisconnectedException(e)) throw e;
        return internal(e);
    }

    private static ResponseEntity<ProblemDetail> internal(Exception e) {
        var req = RequestCorrelation.current();
        log.error(
                "Request {} {} failed with an unexpected error (request id {})",
                req == null ? "-" : req.getMethod(),
                req == null ? "-" : req.getRequestURI(),
                RequestCorrelation.currentRequestId(),
                e);
        if (req != null) req.setAttribute(LOGGED, true);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, UNEXPECTED);
        return ResponseEntity.status(problem.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(Map.of("message", Objects.toString(e.getReason(), "Request could not be completed")));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<?> denied(Exception e) {
        return ResponseEntity.status(403).body(Map.of("message", e.getMessage()));
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    /** EP-1b: adds {@code requestId} to every ProblemDetail and logs a 5xx that no handler above logged yet. */
    @Override
    public Object beforeBodyWrite(
            Object body,
            MethodParameter returnType,
            MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType,
            ServerHttpRequest request,
            ServerHttpResponse response) {
        if (!(body instanceof ProblemDetail problem)) return body;
        HttpServletRequest req =
                request instanceof ServletServerHttpRequest servlet ? servlet.getServletRequest() : null;
        String id = req == null ? null : RequestCorrelation.requestId(req);
        if (id == null) id = RequestCorrelation.currentRequestId();
        if (id != null) problem.setProperty("requestId", id);
        if (problem.getStatus() >= 500 && (req == null || req.getAttribute(LOGGED) == null)) {
            Object cause = req == null ? null : req.getAttribute(RESOLVED_EXCEPTION);
            log.error(
                    "Request {} {} answered {} \"{}\" (request id {})",
                    req == null ? "-" : req.getMethod(),
                    req == null ? "-" : req.getRequestURI(),
                    problem.getStatus(),
                    problem.getDetail(),
                    id,
                    cause instanceof Throwable t ? t : null);
            if (req != null) req.setAttribute(LOGGED, true);
        }
        return body;
    }

    /** The message of the first {@code P0001} database error in {@code e}'s causes, or null. */
    static String businessRule(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql)
                for (SQLException x = sql; x != null; x = x.getNextException())
                    if (RAISE_EXCEPTION.equals(x.getSQLState())) return serverMessage(x.getMessage());
            if (t.getCause() == t) break;
        }
        return null;
    }

    /** {@code "ERROR: Posted history is immutable…\n  Where: PL/pgSQL function…"} → the first line, without severity. */
    static String serverMessage(String message) {
        String first =
                Objects.toString(message, "").lines().findFirst().orElse("").strip();
        first = first.replaceFirst("^\\p{Lu}+:\\s*", "");
        return first.isEmpty() ? "This change violates a business rule" : first;
    }
}
