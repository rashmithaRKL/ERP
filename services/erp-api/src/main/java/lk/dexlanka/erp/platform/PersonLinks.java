package lk.dexlanka.erp.platform;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * MB-2b (V129): one-time links of a person ({@code person_tokens}) and of invitations. A token is 256 random bits
 * (base64url, 43 characters), only its SHA-256 is stored, and it is looked up by that hash (an indexed equality on a
 * hash of a high-entropy secret: no timing difference reveals anything about another token). Links are built from
 * {@code app.public-url}, never from the request's Host header.
 */
@Component
public class PersonLinks {
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    static final String INVALID = "LINK_INVALID";
    static final String INVALID_DETAIL = "This link is not valid. It may have expired or been used already.";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate db;
    private final String publicUrl;

    PersonLinks(JdbcTemplate db, @Value("${app.public-url:}") String publicUrl) {
        String url = publicUrl == null ? "" : publicUrl.strip();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (!url.isEmpty() && !url.startsWith("https://") && !url.startsWith("http://localhost"))
            throw new IllegalStateException(
                    "app.public-url must start with https:// (http://localhost in development)");
        this.db = db;
        this.publicUrl = url;
    }

    /** A new random token (256 bits, base64url). */
    static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** The SHA-256 of a well-formed token, or {@code null} for anything else (answered like an unknown link). */
    static String hash(String token) {
        return token != null && TOKEN.matcher(token).matches() ? Store.sha256(token) : null;
    }

    /** The absolute link for {@code path} ({@code /reset-password#token=...}), or {@code null} without a public URL. */
    String absolute(String path) {
        return publicUrl.isEmpty() ? null : publicUrl + path;
    }

    boolean hasPublicUrl() {
        return !publicUrl.isEmpty();
    }

    /** Issues a person link; returns the token (shown once, never stored). */
    String issue(String person, String purpose, String email, String workspace, String ip, Duration ttl) {
        String token = token();
        db.update(
                """
                INSERT INTO person_tokens(id,person_id,purpose,token_hash,email,workspace_id,requested_ip,created_at,expires_at)
                VALUES(?,?,?,?,?,?,?,?,?)""",
                Store.id(),
                person,
                purpose,
                Store.sha256(token),
                email,
                workspace,
                ip == null ? null : ip.length() > 64 ? ip.substring(0, 64) : ip,
                Timestamp.from(Instant.now()),
                Timestamp.from(Instant.now().plus(ttl)));
        return token;
    }

    /** Revokes the person's open links of {@code purpose} (a newer one replaces them, or the password changed). */
    int revokeOpen(String person, String purpose) {
        return db.update(
                "UPDATE person_tokens SET revoked_at=now() WHERE person_id=? AND purpose=? AND used_at IS NULL AND revoked_at IS NULL",
                person,
                purpose);
    }

    /** Links of {@code purpose} the person was sent within {@code window} (the per-person rate limit). */
    int recent(String person, String purpose, Duration window) {
        Integer n = db.queryForObject(
                "SELECT count(*) FROM person_tokens WHERE person_id=? AND purpose=? AND created_at>?",
                Integer.class,
                person,
                purpose,
                Timestamp.from(Instant.now().minus(window)));
        return n == null ? 0 : n;
    }

    /** The usable link with this token and purpose, locked, or {@code null} (unknown, used, revoked or expired). */
    Map<String, Object> usable(String token, String purpose) {
        String hash = hash(token);
        if (hash == null) return null;
        var rows = db.queryForList("""
                SELECT * FROM person_tokens WHERE token_hash=? AND purpose=? AND used_at IS NULL AND revoked_at IS NULL
                  AND expires_at>now() FOR UPDATE""", hash, purpose);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    void used(String id) {
        db.update("UPDATE person_tokens SET used_at=now() WHERE id=? AND used_at IS NULL", id);
    }

    /** The 400 answer to an unusable link: one shape for unknown, used, revoked and expired. */
    static ErrorResponseException invalid() {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, INVALID_DETAIL);
        problem.setProperty("code", INVALID);
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }
}
