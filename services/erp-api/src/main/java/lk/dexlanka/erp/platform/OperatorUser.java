package lk.dexlanka.erp.platform;

import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * V42: the Spring Security principal of a platform operator's session, the counterpart of {@link ErpUser}. Signs in on
 * the same login page; {@link SessionGuard} keeps the session inside {@code /api/operator/**} and requires two-step
 * sign-in, and re-checks {@code platform_operators.session_version} on every request.
 */
public record OperatorUser(Operator operator, String hash, int sessionVersion) implements UserDetails {
    public static final String AUTHORITY = "ROLE_PLATFORM_OPERATOR";

    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority(AUTHORITY));
    }

    public String getPassword() {
        return hash;
    }

    public String getUsername() {
        return operator.email();
    }
}
