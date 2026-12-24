package lk.dexlanka.erp.serials;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * V112 review (L4): two transactions that both read a unit IN_STOCK, without the workspace lock every command takes,
 * still change it once: the second waits on the first's row lock and its {@code WHERE status=?} update then matches no
 * row ("changed meanwhile"), so no second history event or status is written.
 */
class SerialUnitRaceTest extends IntegrationTestBase {
    static final String IMEI = "358472110000147";

    @Autowired
    SerialUnits units;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void twoStaleWritersWithoutTheWorkspaceLockChangeAUnitOnce() throws Exception {
        var t = createTenant("Serial race");
        Actor admin = createUser(t.id(), "ADMIN");
        Actor planner = createUser(t.id(), "PLANNER");
        Actor warehouse = createUser(t.id(), "WAREHOUSE");
        String phone = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,'PH-R','Phone','TRADING_GOOD','pcs',100,0)",
                phone,
                t.id());
        command(planner, "/api/serials/items/" + phone + "/settings", SerialTrackingTest.imei(null))
                .andExpect(status().isOk());
        String lot = openingStock(admin, phone, t.rawWarehouse(), "1", "100");
        command(warehouse, "/api/serials/registrations", new SerialCommands.Registration(lot, List.of(IMEI)))
                .andExpect(status().isOk());
        String unitId = str(row("SELECT id FROM serial_units WHERE tenant_id=?", t.id()), "id");

        var tx = new TransactionTemplate(transactions);
        var bothRead = new CountDownLatch(2);
        var firstUpdated = new CountDownLatch(1);
        var firstPid = new AtomicLong();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> TenantContext.call(
                    t.id(),
                    () -> tx.execute(st -> {
                        firstPid.set(db().queryForObject("SELECT pg_backend_pid()", Long.class));
                        var unit = row("SELECT * FROM serial_units WHERE tenant_id=? AND id=?", t.id(), unitId);
                        await(bothRead);
                        units.change(warehouse, unit, change("DEFECTIVE", unit, "first"));
                        firstUpdated.countDown();
                        // Commit only once the second writer is queued behind this transaction's row lock.
                        awaitBlockedBy(firstPid.get());
                        return "changed";
                    })));
            var second = pool.submit(() -> {
                try {
                    return TenantContext.call(
                            t.id(),
                            () -> tx.execute(st -> {
                                var unit = row("SELECT * FROM serial_units WHERE tenant_id=? AND id=?", t.id(), unitId);
                                await(bothRead);
                                waitFor(firstUpdated);
                                units.change(warehouse, unit, change("SCRAPPED", unit, "second"));
                                return "changed";
                            }));
                } catch (ResponseStatusException e) {
                    return e.getReason();
                }
            });
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("changed");
            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo("Serial " + IMEI + " changed meanwhile; try again");
        } finally {
            pool.shutdownNow();
        }
        assertThat(row("SELECT status,version FROM serial_units WHERE tenant_id=? AND id=?", t.id(), unitId))
                .containsEntry("status", "DEFECTIVE")
                .containsEntry("version", 2);
        assertThat(rows(
                        "SELECT note FROM serial_unit_events WHERE tenant_id=? AND unit_id=? ORDER BY seq",
                        t.id(),
                        unitId))
                .extracting(r -> r.get("note"))
                .containsExactly("", "first");
    }

    static SerialUnits.Change change(String status, java.util.Map<String, Object> unit, String note) {
        return new SerialUnits.Change(
                status,
                (String) unit.get("warehouse_id"),
                (String) unit.get("lot_id"),
                null,
                "STATUS_CHANGED",
                (String) unit.get("serial_no"),
                null,
                null,
                note);
    }

    static void await(CountDownLatch latch) {
        try {
            latch.countDown();
            if (!latch.await(20, TimeUnit.SECONDS)) throw new AssertionError("The other writer never arrived");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new AssertionError("The first writer never updated");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** Polls the lock manager (live, not a statistics snapshot) until a backend waits on {@code pid}. */
    void awaitBlockedBy(long pid) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (db().queryForObject(
                                "SELECT COUNT(*) FROM pg_locks l WHERE NOT l.granted AND ? = ANY(pg_blocking_pids(l.pid))",
                                Long.class,
                                pid)
                == 0) {
            if (System.nanoTime() > deadline) throw new AssertionError("The second writer never queued");
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
