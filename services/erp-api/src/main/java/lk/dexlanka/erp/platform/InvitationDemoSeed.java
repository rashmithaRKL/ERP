package lk.dexlanka.erp.platform;

import static lk.dexlanka.erp.platform.Store.str;

import lk.dexlanka.erp.demo.DemoSeed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * V129 (MB-2b) demo: one pending invitation in the Choice Of Collection workspace, sent by the owner to a new shop
 * assistant ({@value #EMAIL}, SALES), so Administration → Users shows an open invitation and the Test inbox holds the
 * e-mail with its link. Through the real command, once (key {@value #KEY}); only with the development inbox on, so nothing leaves
 * the computer. Accepting it in the demo creates the assistant's sign-in, like a real invitation.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1290)
public class InvitationDemoSeed implements ApplicationRunner {
    static final String KEY = "demo-cakerbakers-invite-assistant";
    static final String EMAIL = "assistant@choiceofcollection.demo";
    private static final Logger log = LoggerFactory.getLogger(InvitationDemoSeed.class);

    private final Store s;
    private final boolean demo;
    private final boolean devInbox;
    private final WorkspaceLookup workspaces;
    private final Invitations invitations;

    InvitationDemoSeed(
            Store s,
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.notifications.dev-inbox:false}") boolean devInbox,
            WorkspaceLookup workspaces,
            Invitations invitations) {
        this.s = s;
        this.demo = demo;
        this.devInbox = devInbox;
        this.workspaces = workspaces;
        this.invitations = invitations;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || !devInbox) return;
        String workspace = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (workspace == null) return;
        try {
            var owner = TenantContext.call(workspace, () -> {
                if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key=?", workspace, KEY)
                                .isEmpty()
                        || !s.list("SELECT 1 FROM users WHERE tenant_id=? AND lower(email)=?", workspace, EMAIL)
                                .isEmpty()) return null;
                var rows = s.list("""
                        SELECT u.id,u.tenant_id,u.email,u.name,u.role FROM users u JOIN tenants t ON t.id=u.tenant_id
                        WHERE u.tenant_id=? AND lower(u.email)=? AND t.name=? AND t.demo AND u.active AND u.role='ADMIN'""", workspace, DemoAccounts.CLIENT_OWNER_EMAIL, DemoAccounts.CLIENT);
                if (rows.size() != 1) return null;
                var u = rows.getFirst();
                return new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role"));
            });
            if (owner != null)
                invitations.invite(owner, new Invitations.Invite(EMAIL, "Shop assistant", "SALES", null), KEY);
        } catch (RuntimeException e) {
            log.warn(
                    "Choice Of Collection invitation demo was not seeded [{}]",
                    e.getClass().getSimpleName());
        }
    }
}
