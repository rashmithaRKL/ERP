package lk.dexlanka.erp.platform;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Who must use two-step sign-in (V17; MB-2g, V129). Platform operators always (V42: their sign-in has no other path).
 * Workspace administrators of a real workspace when {@code app.mfa.required-for-admins} is on: the default, and so the
 * production profile; the demo and test profiles turn it off ({@code MfaTest} and {@code MfaPolicyTest} turn it on for
 * their own cases). A demo workspace is exempt either way, so its persona switch and sample sign-ins keep working.
 * Anyone may still turn it on; other roles opt in from their profile.
 *
 * <p>A person (MB-2a) has one authenticator for every workspace: it is required when an active membership of the person
 * is an administrator's, in the home company or another company ({@link #requiredForPerson}). The sign-in then asks for
 * the set-up before anything else ({@code SessionGuard}, {@code MFA_SETUP_REQUIRED}), and turning it off is refused.
 */
@Component
public class MfaPolicy {
    private volatile boolean requiredForAdmins;

    MfaPolicy(@Value("${app.mfa.required-for-admins:true}") boolean requiredForAdmins) {
        this.requiredForAdmins = requiredForAdmins;
    }

    public boolean required(String role, boolean demoTenant) {
        return requiredForAdmins && !demoTenant && "ADMIN".equals(role);
    }

    /** Whether any of a person's membership roles ({@link Persons#roles}) requires two-step sign-in. */
    public boolean requiredForPerson(List<Persons.Role> roles) {
        return roles.stream().anyMatch(r -> required(r.role(), r.demoWorkspace()));
    }

    /** Platform operators always use two-step sign-in (V42); not configurable. */
    public boolean requiredForOperators() {
        return true;
    }

    public boolean requiredForAdmins() {
        return requiredForAdmins;
    }

    /** Tests only: the test profile turns the requirement off so the existing sign-in tests keep their shape. */
    public void requiredForAdmins(boolean required) {
        this.requiredForAdmins = required;
    }
}
