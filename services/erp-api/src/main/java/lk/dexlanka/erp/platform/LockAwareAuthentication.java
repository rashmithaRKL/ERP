package lk.dexlanka.erp.platform;

import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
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

    LockAwareAuthentication(UserDetailsService users, PasswordEncoder passwords, SignInProtection accounts) {
        super(users);
        setPasswordEncoder(passwords);
        this.accounts = accounts;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        var left = accounts.lockedFor(authentication.getName());
        if (!left.isZero()) throw new LoginRateLimit.Locked(left);
        return super.authenticate(authentication);
    }
}
