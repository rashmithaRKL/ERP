package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The sample client was renamed from CakeRBakers to {@value DemoAccounts#CLIENT} (sign-ins moved from {@value
 * #OLD_DOMAIN} to {@value #NEW_DOMAIN}). A demo database seeded before the rename gets the new visible names once: the
 * workspace, its MAIN company and its site, the receipt header and footer, the bank-transfer payee text, the LankaQR
 * merchant name, the notification sender and owner e-mail, a shop server named after the shop, and the sign-in e-mails
 * of the workspace's users. Only values still holding the old seeded text change, so anything the owner edited stays;
 * history (sent messages, posted journals, printed receipts) is never touched.
 *
 * <p>Runs before {@link DemoAccounts} ({@code ORDER + 2}) and every Choice Of Collection seed: they find the workspace by
 * its owner's e-mail and its name. Demo profile only (never the hosted demo); idempotent by its conditions, so a fresh
 * database (seeded with the new names) and a second start change nothing. It writes no {@code demo-cakerbakers-}
 * idempotency key, as {@link CakeRBakersDemoSeed} skips its data once one exists.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1)
public class CakeRBakersRename implements ApplicationRunner {
    static final String KEY = "demo-cakerbakers-rename-coc";
    static final String OLD_NAME = "CakeRBakers";
    static final String OLD_DOMAIN = "@cakerbakers.demo";
    static final String NEW_DOMAIN = "@choiceofcollection.demo";
    static final String OLD_FACTORY = "CakeRBakers bakery and shop";
    static final String NEW_FACTORY = "Choice Of Collection shop";
    static final String OLD_FOOTER = "Thank you for visiting CakeRBakers! Fresh bakes daily from 7 am.";
    static final String NEW_FOOTER = "Thank you for visiting Choice Of Collection! Fresh bakes daily from 7 am.";
    static final String OLD_PAYEE =
            "Pay to CakeRBakers, Lanka Commercial Bank (demo) ··7788, and quote the reference on the screen";
    static final String NEW_PAYEE =
            "Pay to Choice Of Collection, Lanka Commercial Bank (demo) ··7788, and quote the reference on the screen";
    static final String OLD_MERCHANT = "CakeRBakers Nugegoda";
    static final String NEW_MERCHANT = "Choice Of Collection";
    static final String OLD_SMS_SENDER = "CakeRBakers";
    static final String NEW_SMS_SENDER = "ChoiceOfCol";

    private static final Logger log = LoggerFactory.getLogger(CakeRBakersRename.class);

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final TransactionTemplate tx;
    private final boolean demo;

    CakeRBakersRename(
            Store s,
            WorkspaceLookup workspaces,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) rename();
    }

    /** The rows renamed now (0 when there is nothing left to rename); -1 when the run failed (logged). */
    public int rename() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) tenant = workspaces.ofAccount(old(DemoAccounts.CLIENT_OWNER_EMAIL));
        if (tenant == null) return 0;
        String t = tenant;
        // tenants has no row-level security; only the demo client, under either name, is ever touched.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name IN (?,?)", t, OLD_NAME, DemoAccounts.CLIENT)
                .isEmpty()) return 0;
        try {
            Integer changed = TenantScope.call(t, "Sample client rename", () -> tx.execute(status -> renameIn(t)));
            if (changed != null && changed > 0)
                log.info("Renamed {} rows of the sample client to {}", changed, DemoAccounts.CLIENT);
            return changed == null ? 0 : changed;
        } catch (RuntimeException e) {
            log.warn("The sample client was not renamed to {}: {}", DemoAccounts.CLIENT, e.getMessage());
            return -1;
        }
    }

    int renameIn(String t) {
        var changes = new ArrayList<String>();
        count(
                changes,
                "workspace",
                "UPDATE tenants SET name=? WHERE id=? AND demo AND name=?",
                DemoAccounts.CLIENT,
                t,
                OLD_NAME);
        count(
                changes,
                "company",
                "UPDATE companies SET name=?,updated_at=now() WHERE tenant_id=? AND code='MAIN' AND name=?",
                DemoAccounts.CLIENT,
                t,
                OLD_NAME);
        count(
                changes,
                "company legal name",
                "UPDATE companies SET legal_name=?,updated_at=now() WHERE tenant_id=? AND code='MAIN' AND legal_name=?",
                DemoAccounts.CLIENT,
                t,
                OLD_NAME);
        count(changes, "site", "UPDATE factories SET name=? WHERE tenant_id=? AND name=?", NEW_FACTORY, t, OLD_FACTORY);
        count(
                changes,
                "receipt header",
                "UPDATE pos_registers SET header_text=?||substr(header_text,?),updated_at=now() WHERE tenant_id=? AND header_text LIKE ?",
                DemoAccounts.CLIENT + " · ",
                OLD_NAME.length() + 4,
                t,
                OLD_NAME + " · %");
        count(
                changes,
                "receipt footer",
                "UPDATE pos_registers SET footer_text=?,updated_at=now() WHERE tenant_id=? AND footer_text=?",
                NEW_FOOTER,
                t,
                OLD_FOOTER);
        count(
                changes,
                "payee",
                "UPDATE pos_transfer_settings SET reference_hint=?,updated_at=now() WHERE tenant_id=? AND reference_hint=?",
                NEW_PAYEE,
                t,
                OLD_PAYEE);
        count(
                changes,
                "LankaQR merchant",
                "UPDATE payment_settings SET lankaqr_merchant_name=? WHERE tenant_id=? AND lankaqr_merchant_name=?",
                NEW_MERCHANT,
                t,
                OLD_MERCHANT);
        count(
                changes,
                "notification sender",
                "UPDATE notification_settings SET sender_name=? WHERE tenant_id=? AND sender_name=?",
                DemoAccounts.CLIENT,
                t,
                OLD_NAME);
        count(
                changes,
                "SMS sender",
                "UPDATE notification_settings SET sms_sender_id=? WHERE tenant_id=? AND sms_sender_id=?",
                NEW_SMS_SENDER,
                t,
                OLD_SMS_SENDER);
        count(
                changes,
                "owner e-mail",
                "UPDATE notification_settings SET owner_email=? WHERE tenant_id=? AND lower(owner_email)=?",
                DemoAccounts.CLIENT_OWNER_EMAIL,
                t,
                old(DemoAccounts.CLIENT_OWNER_EMAIL));
        count(
                changes,
                "shop server",
                "UPDATE shop_servers SET name=replace(name,?,?) WHERE tenant_id=? AND strpos(name,?)>0 AND length(replace(name,?,?))<=80",
                OLD_NAME,
                DemoAccounts.CLIENT,
                t,
                OLD_NAME,
                OLD_NAME,
                DemoAccounts.CLIENT);
        signIns(t, changes);
        if (changes.isEmpty()) return 0;
        var owner = s.list(
                "SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                t,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (owner.size() == 1) {
            var u = owner.getFirst();
            s.audit(
                    new Actor(str(u, "id"), t, str(u, "email"), str(u, "name"), str(u, "role")),
                    "DEMO_CLIENT_RENAMED",
                    KEY,
                    OLD_NAME + " renamed to " + DemoAccounts.CLIENT + ": " + String.join(", ", changes),
                    "TENANT",
                    t);
        }
        return changes.size();
    }

    /** The workspace's users still on the old demo domain move to the new one, unless that address is taken. */
    private void signIns(String t, List<String> changes) {
        var users = s.list(
                "SELECT id,email FROM users WHERE tenant_id=? AND lower(email) LIKE ? ORDER BY email",
                t,
                "%" + OLD_DOMAIN);
        for (var u : users) {
            String email = str(u, "email").toLowerCase(Locale.ROOT);
            String renamed = email.substring(0, email.length() - OLD_DOMAIN.length()) + NEW_DOMAIN;
            boolean taken = workspaces.ofAccount(renamed) != null
                    || !s.list("SELECT 1 FROM platform_operators WHERE lower(email)=?", renamed)
                            .isEmpty();
            if (taken) {
                log.warn("Sample sign-in {} was not renamed: {} is in use", email, renamed);
                continue;
            }
            s.db().update(
                            "UPDATE users SET email=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            renamed,
                            t,
                            str(u, "id"));
            changes.add("sign-in " + renamed);
        }
    }

    private void count(List<String> changes, String what, String sql, Object... args) {
        if (s.db().update(sql, args) > 0) changes.add(what);
    }

    static String old(String email) {
        return email.substring(0, email.length() - NEW_DOMAIN.length()) + OLD_DOMAIN;
    }
}
