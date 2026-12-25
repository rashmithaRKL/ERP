package lk.dexlanka.erp.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * MB-1c: the workspace of a request that arrives before anyone is signed in, so that the rest of it can run under that
 * workspace's row-level security context ({@link TenantContext#call}). Each method calls one of V120's reviewed
 * {@code SECURITY DEFINER} functions, which return a workspace id and nothing else.
 */
@Component
public class WorkspaceLookup {
    private final JdbcTemplate db;

    WorkspaceLookup(JdbcTemplate db) {
        this.db = db;
    }

    /** The workspace of the user with this sign-in name (any case), or {@code null}. */
    public String ofAccount(String account) {
        if (account == null || account.isBlank()) return null;
        return db.queryForObject("SELECT workspace_of_account(?)", String.class, account);
    }

    /** V129: the workspace of an invitation link, by the SHA-256 of its token, or {@code null}. */
    public String ofInvitationToken(String tokenHash) {
        return db.queryForObject("SELECT workspace_of_invitation_token(?)", String.class, tokenHash);
    }

    /** The workspace of an administrator activation link, by the SHA-256 of its token, or {@code null}. */
    public String ofActivationToken(String tokenHash) {
        return db.queryForObject("SELECT workspace_of_activation_token(?)", String.class, tokenHash);
    }
}
