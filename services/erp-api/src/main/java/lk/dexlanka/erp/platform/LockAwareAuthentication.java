package lk.dexlanka.erp.platform;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Security hardening review, 22 December 2026 (H1): the password sign-in's authentication, which refuses a sign-in name
 * locked by {@link SignInProtection} before the account is loaded or the password checked, for names with and without
 * an account alike. {@link LoginRateLimit} refuses a locked name earlier; this check keeps the lock in force for any
 * request that reaches the form login some other way. The refusal ({@link LoginRateLimit.Locked}) is answered by the
 * sign-in failure handler with the same 429 {@code ACCOUNT_LOCKED} and is not counted as another failure.
 *
 * <p>Set as the security filter chain's only authentication manager by {@link SecurityConfig} (no parent), so a wrong
 * password is checked once, not again by the global manager Spring Boot builds from the {@link UserDetailsService}.
 */
class LockAwareAuthentication extends DaoAuthenticationProvider {
    private final SignInProtection accounts;
    private final OperatorAccess access;

    LockAwareAuthentication(
            UserDetailsService users, PasswordEncoder passwords, SignInProtection accounts, OperatorAccess access) {
        super(users);
        setPasswordEncoder(passwords);
        this.accounts = accounts;
        this.access = access;
    }

    /**
     * Security review 22 December 2026 (M1): once the account is loaded, and before its password is checked, the rules
     * that depend on <i>whose</i> account it is are applied again from the loaded principal, not from the entered name:
     * the platform operator's account only on the operator host and networks ({@link OperatorAccess}, refused like a
     * wrong password and not counted) and only when its address is not waiting ({@link
     * SignInProtection#operatorDelay(HttpServletRequest)}); a workspace account never on the operator host. A failure
     * is then counted for the operator whatever spelling of its name was entered.
     */
    @Override
    protected void additionalAuthenticationChecks(UserDetails user, UsernamePasswordAuthenticationToken authentication)
            throws AuthenticationException {
        var req = RequestCorrelation.current();
        if (req != null) {
            boolean operator = user instanceof OperatorUser;
            if (operator) req.setAttribute(SignInProtection.OPERATOR_ATTEMPT, Boolean.TRUE);
            if (operator ? !access.consoleAllowed(req) : access.onOperatorHost(req)) {
                // The password is still hashed, so the refusal takes as long as a wrong password.
                try {
                    super.additionalAuthenticationChecks(user, authentication);
                } catch (AuthenticationException ignored) {
                    // refused either way
                }
                throw new OperatorAccess.Refused();
            }
            if (operator) {
                var left = accounts.operatorDelay(req);
                if (!left.isZero()) throw new LoginRateLimit.Locked(left);
            }
        }
        super.additionalAuthenticationChecks(user, authentication);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        var left = accounts.lockedFor(authentication.getName());
        if (!left.isZero()) throw new LoginRateLimit.Locked(left);
        return super.authenticate(authentication);
    }
}
