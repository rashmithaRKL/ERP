package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Only packaged in the disposable sample container. The build closes the two fixture shifts before
 * taking the snapshot. The running simulation opens them for the local business day. Only simulated
 * cash is counted, always using the normal same-day close. No recovery or review is automated.
 */
@Component
@Profile("owner-sample")
@Order(Integer.MAX_VALUE)
public class SampleCounters implements ApplicationRunner {
    private final Store store;
    private final WorkspaceLookup lookup;
    private final PosSessionService sessions;
    private final PosLedger ledger;
    private final TransactionTemplate tx;
    private volatile boolean serving;

    public SampleCounters(Store store, WorkspaceLookup lookup, PosSessionService sessions,
            PosLedger ledger, PlatformTransactionManager manager) {
        this.store = store;
        this.lookup = lookup;
        this.sessions = sessions;
        this.ledger = ledger;
        tx = new TransactionTemplate(manager);
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!"jdbc:postgresql://127.0.0.1:5432/dexlanka".equals(System.getenv("DATABASE_URL")))
            throw new IllegalStateException("Sample container requires its own local database");
        String mode = System.getenv("DISPOSABLE_SAMPLE_STAGE");
        switch (mode) {
            case "seed" -> change(false);
            case "check" -> {
                change(true);
                change(false);
                change(true);
            }
            case "serve" -> {
                if (!closingTime()) change(true);
                serving = true;
            }
            default -> throw new IllegalStateException("Unknown sample stage");
        }
        System.out.println("Sample counter lifecycle verified for " + mode + " at " + Store.today());
    }

    static boolean closingTime() {
        return !LocalTime.now(Store.BUSINESS_ZONE).isBefore(LocalTime.of(23, 59, 30));
    }

    @Scheduled(cron = "30,40,50 59 23 * * *", zone = "Asia/Colombo")
    public void closeDay() {
        if (serving && closingTime()) change(false);
    }

    @Scheduled(cron = "0,10,20 0 0 * * *", zone = "Asia/Colombo")
    public void openDay() {
        if (serving && !closingTime()) change(true);
    }

    private void change(boolean open) {
        String tenant = lookup.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        TenantScope.run(tenant, "sample-counters", () -> tx.executeWithoutResult(status -> {
            store.one("SELECT id FROM tenants WHERE id=? AND demo AND name='Choice Of Collection' FOR UPDATE", tenant);
            counter(tenant, "CAKE", DemoAccounts.CLIENT_OWNER_EMAIL, "ADMIN", "3000.00", open);
            counter(tenant, "FRONT", DemoAccounts.CLIENT_CASHIER_EMAIL, "CASHIER", "5000.00", open);
        }));
    }

    private void counter(String tenant, String code, String email, String role, String amount, boolean open) {
        var person = store.one("SELECT id,name FROM users WHERE tenant_id=? AND lower(email)=? AND role=? AND active",
                tenant, email, role);
        Actor actor = new Actor(str(person, "id"), tenant, email, str(person, "name"), role);
        store.lock(actor);
        String register = str(store.one("SELECT id FROM pos_registers WHERE tenant_id=? AND code=?", tenant, code), "id");
        List<Map<String,Object>> current = store.list(
                "SELECT id,business_date FROM pos_sessions WHERE tenant_id=? AND register_id=? AND cashier_id=? AND status='OPEN'",
                tenant, register, actor.id());
        if (current.isEmpty()) {
            if (open) sessions.open(actor, new PosCommands.OpenSession(register, new BigDecimal(amount), null), Store.id());
            return;
        }
        var row = current.getFirst();
        if (!Store.today().equals(PosAccess.businessDate(row)))
            throw new IllegalStateException("Unexpected earlier-day sample shift");
        if (open) return;
        String id = str(row, "id");
        String cash = str(store.one("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code='CASH'", tenant), "id");
        var counts = List.of(new PosCommands.Count(cash, ledger.drawer(actor, id), null));
        var closed = sessions.close(actor, id,
                new PosCommands.CloseSession(counts, null, "Disposable demo — simulated cash count"), Store.id());
        if (!"CLOSED".equals(closed.get("status"))) throw new IllegalStateException("Sample close requires review");
    }
}
