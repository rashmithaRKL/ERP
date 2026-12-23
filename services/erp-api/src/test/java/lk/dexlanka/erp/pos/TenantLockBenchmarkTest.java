package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import lk.dexlanka.erp.accounting.AccountingCommands;
import lk.dexlanka.erp.admin.ImportJobService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.sales.SalesCommands;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * MB-27e: what does the one tenant-row lock of {@code Store.once} cost? Skipped in the normal suite; run it with
 *
 * <pre>node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=TenantLockBenchmarkTest -Derp.lockBenchmark=true -DargLine=-Xmx768m</pre>
 *
 * <p>About 23 minutes; {@code -Derp.lockBenchmark.only=import} runs only the import scenarios (about 5 minutes).
 *
 * <p>It drives the real HTTP commands (MockMvc: security, module check, validation, service, database) from many threads
 * against one workspace on embedded PostgreSQL ({@code synchronous_commit} on; the embedded server is started with
 * {@code fsync} off, so the same-host numbers omit the disk flush of a commit), through a Hikari pool of 10 (the
 * production default). A wrapper around the data source measures, for every command, the wait for the
 * workspace lock, the time the lock is held (from the {@code SELECT ... FOR UPDATE} until commit or rollback returns),
 * the statements executed and the wait for a pooled connection. Two profiles add a delay to every database round trip
 * and to every commit, because the lock is held across them and a database server is often not on the app's host.
 *
 * <p>The method, the recorded numbers and the decision are in {@code docs/operations/LOCK_BENCHMARK.md}; the Markdown
 * tables are also written to {@code target/lock-benchmark.md}.
 */
@Tag("benchmark")
@EnabledIfSystemProperty(named = "erp.lockBenchmark", matches = "true")
// The benchmark runs the import chunks itself, on one thread like the job runner; the runner must not join in.
@TestPropertySource(properties = "app.jobs.poll-interval=PT24H")
class TenantLockBenchmarkTest extends PosTestSupport {
    private static final String LOCK_SQL = "SELECT id FROM tenants WHERE id=? FOR UPDATE";
    private static final String SCAN = "Barcode scan (read)";
    private static final int TILLS = 16;
    private static final int BASKET = 8;
    private static final int PURCHASE_ORDERS = 4;
    private static final int[] WRITERS = {1, 4, 8, 16};
    private static final int OPERATIONS = 240;
    private static final int IMPORT_ROWS = 1_000;
    private static final int ONE_SHOT_ROWS = 500;
    private static final boolean IMPORTS_ONLY = "import".equals(System.getProperty("erp.lockBenchmark.only"));
    /** A short run that only proves the harness: {@code -Derp.lockBenchmark.scale=0.1}. Record numbers at 1. */
    private static final double SCALE = Double.parseDouble(System.getProperty("erp.lockBenchmark.scale", "1"));

    // S = POS sale, R = goods receipt, O = sales order (create, confirm), J = journal (create, submit, approve).
    private static final char[] POS = "S".toCharArray();
    private static final char[] BACK_OFFICE = "ROJRORJO".toCharArray();
    private static final char[] MIXED = "SSRSOSSJSRSOSSJSRSOS".toCharArray();

    /** A delay added to every database round trip and, on top, to every commit: where the database server is. */
    private record Network(String name, long roundTripMicros, long commitMillis) {}

    private static final Network SAME_HOST = new Network("same host", 0, 0);
    private static final Network LAN = new Network("separate server, 0.5 ms", 500, 2);
    private static final Network SLOW = new Network("slow link, 1 ms", 1_000, 5);

    private static volatile long roundTripNanos;
    private static volatile long commitFlushNanos;
    private static final AtomicLong overshootNanos = new AtomicLong();
    private static final AtomicLong delays = new AtomicLong();
    private static final ThreadLocal<Sample> CURRENT = new ThreadLocal<>();

    private static final class Sample {
        long lockWait;
        long hold;
        long poolWait;
        int statements;
    }

    private record Row(
            String scenario, String label, long latency, long lockWait, long hold, long poolWait, int statements) {}

    private record Till(Actor cashier, String register, String session) {}

    private record OpenOrder(String id, String line) {}

    private final ConcurrentLinkedQueue<Row> rows = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> failures = new ConcurrentLinkedQueue<>();
    private final StringBuilder report = new StringBuilder();
    private final List<Till> tills = new ArrayList<>();
    private final List<String> goods = new ArrayList<>();
    private final List<OpenOrder> purchaseOrders = new ArrayList<>();
    private final AtomicInteger sequence = new AtomicInteger();
    private PosCommands.Cart basket;
    private BigDecimal basketTotal;
    private Actor approver;
    private Actor journalApprover;
    private Actor warehouseUser;
    private String customer;
    private String warehouseCode;
    private String startLoad;

    @Autowired
    ImportJobService imports;

    @TestConfiguration
    static class Instrumentation {
        @Bean
        static BeanPostProcessor measureTheDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!name.equals("dataSource") || !(bean instanceof DataSource target)) return bean;
                    var config = new HikariConfig();
                    config.setDataSource(target);
                    config.setMaximumPoolSize(10);
                    config.setConnectionInitSql("SET synchronous_commit = on");
                    config.setPoolName("lock-benchmark");
                    return measured(new HikariDataSource(config));
                }
            };
        }
    }

    // ------------------------------------------------------------------ the benchmark

    @Test
    void measuresTheTenantLock() throws Exception {
        long begun = System.nanoTime();
        setUpShop();
        network(SAME_HOST);
        closedLoop("warm-up", MIXED, 4, scaled(300));
        rows.clear();
        startLoad = load();
        line("# MB-27e tenant lock benchmark, raw results");
        if (SCALE != 1) line("\nSMOKE RUN at scale " + SCALE + ": not for the record.");
        if (!IMPORTS_ONLY) checkout();

        // The scheduled job runner polls once, 15 s after start-up, and then not again: let that pass first.
        waitUntil(begun + TimeUnit.SECONDS.toNanos(25));
        line("\n## POS sales while a " + scaled(IMPORT_ROWS) + "-row product import runs (large peak, 3.33 sales/s)\n");
        int run = 0;
        for (var network : List.of(SAME_HOST, LAN)) {
            importInterference(network, "whole 100-row chunks", Duration.ofMinutes(10), "479" + (++run), 21);
            importInterference(network, "500 ms chunks", Duration.ofMillis(500), "479" + (++run), 21);
        }
        oneShotImport();
        network(SAME_HOST);

        environment();
        integrity();
        var out = Path.of("target", "lock-benchmark.md");
        Files.writeString(out, report);
        System.out.println("MB-27e report written to " + out.toAbsolutePath());
        assertThat(failures).isEmpty();
    }

    /** Sales by basket size, back-to-back writers and paced arrivals: everything except the imports. */
    private void checkout() throws Exception {
        line("\n## One till alone: the lock hold time of a sale by basket size\n");
        line(
                "| Database | Lines | Sales | Statements per sale | Hold mean ms | Hold p95 ms | Request p95 ms | Sales/s one workspace can post |");
        line("|---|---|---|---|---|---|---|---|");
        for (var network : List.of(SAME_HOST, LAN, SLOW)) basketSizes(network);

        line("\n## Saturation: writers send back to back in one workspace (basket of " + BASKET + " lines)\n");
        line(
                "| Database and mix | Writers | Commands | Commands/s | Command | n | p50 ms | p95 ms | max ms | Lock wait p95 ms | Hold mean ms | Pool wait p95 ms |");
        line("|---|---|---|---|---|---|---|---|---|---|---|---|");
        saturation(SAME_HOST, POS, "POS sales only", OPERATIONS);
        saturation(SAME_HOST, BACK_OFFICE, "back office", OPERATIONS);
        saturation(SAME_HOST, MIXED, "mixed, 60 % POS", OPERATIONS);
        saturation(LAN, POS, "POS sales only", OPERATIONS / 2);
        saturation(LAN, MIXED, "mixed, 60 % POS", OPERATIONS / 2);

        line("\n## Paced load (Poisson arrivals, latency from the scheduled arrival)\n");
        pacedHeader();
        for (var network : List.of(SAME_HOST, LAN, SLOW)) {
            network(network);
            String at = network.name() + ": ";
            paced(at + "8 tills, 1 sale each 10 s", 0.8, network == SAME_HOST ? 100 : 60, 8, 0, 11);
            paced(at + "large sustained (100 registers, 1 sale each 60 s)", 1.67, 60, TILLS, 0, 15);
            paced(at + "large peak (100 registers, 1 sale each 30 s)", 3.33, 60, TILLS, 0, 12);
            if (network == SLOW) continue;
            paced(at + "large peak plus back office 1 op/s", 3.33, 60, TILLS, 1.0, 13);
            paced(at + "twice the large peak", 6.67, 45, TILLS, 0, 14);
        }
    }

    // ------------------------------------------------------------------ fixture

    /** 16 tills, 25 goods with prices and stock, approved purchase orders, a customer and the other users. */
    private void setUpShop() throws Exception {
        for (int i = 1; i <= 25; i++) {
            String item = item("BM-%02d".formatted(i), "Benchmark product " + i, "FINISHED_GOOD", "pcs", "12");
            price(item, "pcs", "30.00");
            lot(item, "1000000", "12", null);
            goods.add(item);
        }
        update(
                "INSERT INTO item_barcodes(id,tenant_id,item_id,barcode) VALUES(?,?,?,'4790000000001')",
                id(),
                t.id(),
                goods.getFirst());
        tills.add(new Till(cashier, register, session));
        for (int i = 1; i < TILLS; i++) {
            Actor c = createUser(t.id(), "CASHIER");
            String code = "T%02d".formatted(i);
            String reg = str(ok(manager, "/api/pos/registers", registerCommand(code, code, true)), "id");
            ok(manager, "/api/pos/registers/" + reg + "/cashiers", new PosCommands.Cashiers(List.of(c.id())));
            tills.add(new Till(c, reg, open(c, reg)));
        }
        basket = basket(BASKET);
        basketTotal = quote(cashier, basket);

        approver = createUser(t.id(), "ADMIN");
        journalApprover = createUser(t.id(), "ADMIN");
        warehouseUser = createUser(t.id(), "WAREHOUSE");
        customer = id();
        String supplier = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Benchmark customer','CUSTOMER'),(?,?,'Benchmark supplier','SUPPLIER')",
                customer,
                t.id(),
                supplier,
                t.id());
        for (int i = 0; i < PURCHASE_ORDERS; i++) {
            var order = new ProcurementCommands.Order(
                    supplier,
                    null,
                    LocalDate.now().plusDays(30).toString(),
                    "",
                    List.of(new ProcurementCommands.OrderLine(null, resin, bd("1000000"), null, bd("1.00"), null)));
            String po = str(ok(admin, "/api/purchases/orders", order), "id");
            ok(admin, "/api/purchases/orders/" + po + "/submit", null);
            ok(approver, "/api/purchases/orders/" + po + "/approve", null);
            var line = row("SELECT id FROM purchase_order_lines WHERE tenant_id=? AND purchase_order_id=?", t.id(), po);
            purchaseOrders.add(new OpenOrder(po, str(line, "id")));
        }
        var warehouse = row("SELECT code FROM warehouses WHERE tenant_id=? AND id=?", t.id(), t.finishedWarehouse());
        warehouseCode = str(warehouse, "code");
    }

    private PosCommands.Cart basket(int lines) {
        var out = new PosCommands.Line[lines];
        for (int i = 0; i < lines; i++) out[i] = line(goods.get(i), "2");
        return cart(null, out);
    }

    // ------------------------------------------------------------------ scenarios

    private void basketSizes(Network network) throws Exception {
        network(network);
        for (int lines : new int[] {1, 8, 25}) {
            var cart = basket(lines);
            BigDecimal total = quote(cashier, cart);
            String scenario = "basket " + network.name() + " " + lines;
            for (int i = 0; i < scaled(25); i++) sale(scenario, tills.getFirst(), cart, total, 0);
            var found = of(scenario, "POS sale");
            double hold = mean(found, Row::hold);
            line("| %s | %d | %d | %.0f | %.1f | %.1f | %.1f | %.1f |"
                    .formatted(
                            network.name(),
                            lines,
                            found.size(),
                            mean(found, r -> r.statements()),
                            hold / 1e6,
                            percentile(found, Row::hold, 95),
                            percentile(found, Row::latency, 95),
                            1e9 / hold));
        }
    }

    private void saturation(Network network, char[] mix, String name, int planned) throws Exception {
        network(network);
        int operations = Math.max(16, scaled(planned));
        for (int writers : WRITERS) {
            String scenario = network.name() + " " + name + " " + writers;
            var probe = new Probe(scenario);
            probe.start();
            double seconds = closedLoop(scenario, mix, writers, operations);
            probe.stopAndJoin();
            long commands = rows.stream()
                    .filter(r -> r.scenario().equals(scenario) && !r.label().equals(SCAN))
                    .count();
            boolean first = true;
            for (String label : labels(scenario)) {
                var found = of(scenario, label);
                boolean scan = label.equals(SCAN);
                line("| %s | %d | %s | %s | %s | %d | %.0f | %.0f | %.0f | %s | %s | %.0f |"
                        .formatted(
                                network.name() + ": " + name,
                                writers,
                                first ? String.valueOf(commands) : "",
                                first ? "%.1f".formatted(commands / seconds) : "",
                                label,
                                found.size(),
                                percentile(found, Row::latency, 50),
                                percentile(found, Row::latency, 95),
                                percentile(found, Row::latency, 100),
                                scan ? "-" : "%.0f".formatted(percentile(found, Row::lockWait, 95)),
                                scan ? "-" : "%.1f".formatted(mean(found, Row::hold) / 1e6),
                                percentile(found, Row::poolWait, 95)));
                first = false;
            }
        }
    }

    /** {@code operations} business operations shared by {@code writers} threads; returns the wall time in seconds. */
    private double closedLoop(String scenario, char[] mix, int writers, int operations) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        try {
            var go = new CountDownLatch(1);
            var futures = new ArrayList<Future<?>>();
            for (int w = 0; w < writers; w++) {
                int writer = w;
                futures.add(pool.submit(() -> {
                    go.await();
                    for (int k = 0; k < operations / writers; k++)
                        business(scenario, mix[(k + writer * 7) % mix.length], writer);
                    return null;
                }));
            }
            long t0 = System.nanoTime();
            go.countDown();
            for (var f : futures) f.get(10, TimeUnit.MINUTES);
            return (System.nanoTime() - t0) / 1e9;
        } finally {
            pool.shutdownNow();
        }
    }

    private void pacedHeader() {
        line(
                "| Scenario | Command | n | Arrivals/s | p50 ms | p95 ms | p99 ms | max ms | Lock wait p95 ms | Hold mean ms | Lock busy % |");
        line("|---|---|---|---|---|---|---|---|---|---|---|");
    }

    /**
     * Open loop: sales arrive at random (Poisson) moments whether or not earlier ones are done, on {@code count} tills in
     * turn; optionally back-office operations arrive the same way. Latency counts from the arrival.
     */
    private void paced(String scenario, double salesPerSecond, int seconds, int count, double backOffice, long seed)
            throws Exception {
        var sales = arrivals(salesPerSecond, scaled(seconds), seed);
        var others = backOffice > 0 ? arrivals(backOffice, scaled(seconds), seed + 100) : List.<Long>of();
        ExecutorService pool = Executors.newFixedThreadPool(48);
        long wall;
        try {
            var futures = new ArrayList<Future<?>>();
            long start = System.nanoTime();
            int next = 0;
            int other = 0;
            while (next < sales.size() || other < others.size()) {
                boolean sale = other >= others.size() || (next < sales.size() && sales.get(next) <= others.get(other));
                long due = start + (sale ? sales.get(next) : others.get(other));
                waitUntil(due);
                if (sale) {
                    Till till = tills.get(next++ % count);
                    futures.add(pool.submit(() -> {
                        sale(scenario, till, basket, basketTotal, due);
                        return null;
                    }));
                } else {
                    int n = other++;
                    futures.add(pool.submit(() -> {
                        business(scenario, BACK_OFFICE[n % BACK_OFFICE.length], n);
                        return null;
                    }));
                }
            }
            for (var f : futures) f.get(5, TimeUnit.MINUTES);
            wall = System.nanoTime() - start;
        } finally {
            pool.shutdownNow();
        }
        pacedRows(scenario, salesPerSecond + backOffice, wall);
    }

    private static List<Long> arrivals(double rate, int seconds, long seed) {
        var random = new Random(seed);
        var out = new ArrayList<Long>();
        double at = 0;
        while ((at += -Math.log(1 - random.nextDouble()) / rate) < seconds) out.add((long) (at * 1e9));
        return out;
    }

    private static void waitUntil(long nanoTime) {
        long left;
        while ((left = nanoTime - System.nanoTime()) > 0) LockSupport.parkNanos(left);
    }

    private void pacedRows(String scenario, double rate, long wall) {
        double busy = rows.stream()
                        .filter(r -> r.scenario().equals(scenario))
                        .mapToLong(Row::hold)
                        .sum()
                * 100.0
                / wall;
        boolean first = true;
        for (String label : labels(scenario)) {
            var found = of(scenario, label);
            line("| %s | %s | %d | %.2f | %.0f | %.0f | %.0f | %.0f | %.0f | %.1f | %s |"
                    .formatted(
                            first ? scenario : "",
                            label,
                            found.size(),
                            rate,
                            percentile(found, Row::latency, 50),
                            percentile(found, Row::latency, 95),
                            percentile(found, Row::latency, 99),
                            percentile(found, Row::latency, 100),
                            percentile(found, Row::lockWait, 95),
                            mean(found, Row::hold) / 1e6,
                            first ? "%.0f".formatted(busy) : ""));
            first = false;
        }
    }

    /**
     * A product import (every tenth row with opening stock) started by an administrator, its chunks run back to back by
     * one worker thread (the production job runner also takes the next chunk at once, but rests 5 s after every 12),
     * while sales arrive at the large-tenant peak. {@code prefix} keeps each run's SKUs and barcodes apart.
     */
    private void importInterference(Network network, String chunks, Duration chunkTime, String prefix, long seed)
            throws Exception {
        network(network);
        Object target = AopTestUtils.getUltimateTargetObject(imports);
        ReflectionTestUtils.invokeMethod(target, "chunkTime", chunkTime);
        var csv =
                new StringBuilder("sku,name,uom,barcode,standard_cost,selling_price,opening_quantity,warehouse_code\n");
        for (int i = 0; i < scaled(IMPORT_ROWS); i++)
            csv.append("IMP%s-%06d,Imported product %d,pcs,".formatted(prefix, i, i))
                    .append(prefix)
                    .append("%09d,100.00,150.00,".formatted(i))
                    .append(i % 10 == 0 ? "5," + warehouseCode : ",")
                    .append('\n');
        String scenario = network.name() + ": import, " + chunks;
        var started = send(
                scenario,
                "Import start (all rows checked)",
                admin,
                "/api/admin/import-jobs/products",
                Map.of("fileName", prefix + ".csv", "content", csv.toString()),
                0);
        String job = str(started, "id");
        var done = new AtomicBoolean();
        var worker = new Thread(() -> {
            while (!done.get()) {
                var sample = new Sample();
                CURRENT.set(sample);
                long c0 = System.nanoTime();
                try {
                    imports.processChunk(t.id(), job);
                } catch (RuntimeException e) {
                    failures.add("import chunk " + e);
                    done.set(true);
                }
                long c1 = System.nanoTime();
                CURRENT.remove();
                rows.add(new Row(
                        scenario,
                        "Import chunk",
                        c1 - c0,
                        sample.lockWait,
                        sample.hold,
                        sample.poolWait,
                        sample.statements));
                if (Set.of("COMPLETED", "COMPLETED_WITH_ERRORS", "CANCELLED").contains(status(job))) done.set(true);
            }
        });
        var arrivals = arrivals(3.33, 900, seed);
        ExecutorService pool = Executors.newFixedThreadPool(48);
        long wall;
        double imported;
        try {
            var futures = new ArrayList<Future<?>>();
            long start = System.nanoTime();
            worker.start();
            for (int next = 0; next < arrivals.size() && !done.get(); next++) {
                long due = start + arrivals.get(next);
                waitUntil(due);
                Till till = tills.get(next % TILLS);
                futures.add(pool.submit(() -> {
                    sale(scenario, till, basket, basketTotal, due);
                    return null;
                }));
            }
            worker.join(TimeUnit.MINUTES.toMillis(10));
            imported = (System.nanoTime() - start) / 1e9;
            for (var f : futures) f.get(5, TimeUnit.MINUTES);
            wall = System.nanoTime() - start;
        } finally {
            pool.shutdownNow();
        }
        assertThat(status(job)).isEqualTo("COMPLETED");
        var taken = of(scenario, "Import chunk");
        line(
                "\n**%s, %s**: the import took %.0f s in %d chunks (%.0f rows each); lock held per chunk p50 %.0f ms, max %.0f ms\n"
                        .formatted(
                                network.name(),
                                chunks,
                                imported,
                                taken.size(),
                                (double) scaled(IMPORT_ROWS) / taken.size(),
                                percentile(taken, Row::hold, 50),
                                percentile(taken, Row::hold, 100)));
        pacedHeader();
        pacedRows(scenario, 3.33, wall);
    }

    /**
     * The one-request CSV import (items, partners, opening stock): validate and commit each run the whole file in one
     * transaction under the workspace lock.
     */
    private void oneShotImport() throws Exception {
        line("\n## The one-request CSV import (" + scaled(ONE_SHOT_ROWS) + " items): the lock hold of each step\n");
        line("| Database | Step | Statements | Lock held s | ms per row |");
        line("|---|---|---|---|---|");
        int run = 0;
        for (var network : List.of(SAME_HOST, LAN)) {
            network(network);
            var csv = new StringBuilder("sku,name,type,uom,standard_cost\n");
            for (int i = 0; i < scaled(ONE_SHOT_ROWS); i++)
                csv.append("ONE%d-%05d,Item %d,FINISHED_GOOD,pcs,10\n".formatted(run, i, i));
            run++;
            var file = Map.of("fileName", "items" + run + ".csv", "content", csv.toString());
            for (String step : new String[] {"validate", "commit"}) {
                String scenario = "one-shot " + network.name();
                send(scenario, step, admin, "/api/admin/imports/items/" + step, file, 0);
                var done = of(scenario, step).getFirst();
                line("| %s | %s | %d | %.1f | %.1f |"
                        .formatted(
                                network.name(),
                                step,
                                done.statements(),
                                done.hold() / 1e9,
                                done.hold() / 1e6 / scaled(ONE_SHOT_ROWS)));
            }
        }
    }

    private String status(String importJob) {
        return str(row("SELECT status FROM import_jobs WHERE id=?", importJob), "status");
    }

    /** A till-side read while others write: the barcode scan (plan target p95 under 200 ms). */
    private final class Probe extends Thread {
        private final String scenario;
        private final AtomicBoolean stop = new AtomicBoolean();

        Probe(String scenario) {
            this.scenario = scenario;
        }

        @Override
        public void run() {
            while (!stop.get()) {
                var sample = new Sample();
                CURRENT.set(sample);
                try {
                    long t0 = System.nanoTime();
                    int status = query(cashier, "/api/pos/scan?registerId=" + register + "&code=4790000000001")
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    rows.add(new Row(scenario, SCAN, System.nanoTime() - t0, 0, 0, sample.poolWait, 0));
                    if (status != 200) failures.add("scan " + status);
                } catch (Exception e) {
                    failures.add("scan " + e);
                } finally {
                    CURRENT.remove();
                }
                LockSupport.parkNanos(100_000_000);
            }
        }

        void stopAndJoin() throws InterruptedException {
            stop.set(true);
            join();
        }
    }

    // ------------------------------------------------------------------ operations

    private void business(String scenario, char kind, int writer) throws Exception {
        switch (kind) {
            case 'S' -> sale(scenario, tills.get(writer % TILLS), basket, basketTotal, 0);
            case 'R' -> receipt(scenario);
            case 'O' -> salesOrder(scenario);
            case 'J' -> journal(scenario);
            default -> throw new IllegalArgumentException("Unknown operation " + kind);
        }
    }

    private void sale(String scenario, Till till, PosCommands.Cart cart, BigDecimal total, long due) throws Exception {
        var tenders = List.of(cash(total.toPlainString()));
        var command = new PosCommands.Complete(till.session(), cart, tenders, total, null, null);
        send(scenario, "POS sale", till.cashier(), "/api/pos/sales", command, due);
    }

    private void receipt(String scenario) throws Exception {
        int n = sequence.incrementAndGet();
        var order = purchaseOrders.get(n % PURCHASE_ORDERS);
        var lines = List.of(new ProcurementCommands.ReceiptLine(order.line(), bd("10"), null, null));
        var command = new ProcurementCommands.GoodsReceipt(t.rawWarehouse(), "DN-" + n, lines);
        String path = "/api/purchases/orders/" + order.id() + "/receipts";
        send(scenario, "Goods receipt", warehouseUser, path, command, 0);
    }

    private void salesOrder(String scenario) throws Exception {
        var order = new SalesCommands.Order(
                customer,
                "BENCH-" + sequence.incrementAndGet(),
                LocalDate.now().plusDays(7).toString(),
                "",
                List.of(
                        new SalesCommands.Line(null, goods.get(0), bd("10"), bd("30"), null),
                        new SalesCommands.Line(null, goods.get(1), bd("5"), bd("30"), null),
                        new SalesCommands.Line(null, goods.get(2), bd("2"), bd("30"), null)));
        var created = send(scenario, "Sales order create", manager, "/api/sales/orders", order, 0);
        String path = "/api/sales/orders/" + str(created, "id") + "/confirm";
        send(scenario, "Sales order confirm", manager, path, null, 0);
    }

    private void journal(String scenario) throws Exception {
        var entry = new AccountingCommands.Journal(
                Store.today().toString(),
                "Benchmark transfer " + sequence.incrementAndGet(),
                List.of(
                        new AccountingCommands.Line("CASH", bd("100"), null, null),
                        new AccountingCommands.Line("BANK", null, bd("100"), null)));
        var created = send(scenario, "Journal create", finance, "/api/accounting/journals", entry, 0);
        String path = "/api/accounting/journals/" + str(created, "id");
        send(scenario, "Journal submit", finance, path + "/submit", null, 0);
        send(scenario, "Journal approve (posts)", journalApprover, path + "/approve", null, 0);
    }

    /** One measured write command; {@code due} is the scheduled arrival in paced runs, else zero. */
    private Map<String, Object> send(String scenario, String label, Actor actor, String path, Object body, long due)
            throws Exception {
        var sample = new Sample();
        CURRENT.set(sample);
        try {
            long t0 = due == 0 ? System.nanoTime() : due;
            var response = command(actor, path, body).andReturn().getResponse();
            long t1 = System.nanoTime();
            rows.add(new Row(
                    scenario, label, t1 - t0, sample.lockWait, sample.hold, sample.poolWait, sample.statements));
            if (response.getStatus() != 200) {
                failures.add(label + " " + response.getStatus() + " " + response.getContentAsString());
                return Map.of();
            }
            return s.decode(response.getContentAsString());
        } finally {
            CURRENT.remove();
        }
    }

    // ------------------------------------------------------------------ report

    private static int scaled(int value) {
        return Math.max(1, (int) Math.round(value * SCALE));
    }

    private static String load() {
        return "%.1f".formatted(ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage());
    }

    private void line(String text) {
        report.append(text).append('\n');
        System.out.println("MB-27e " + text);
    }

    private String setting(String name) {
        return str(row("SELECT current_setting(?) AS v", name), "v");
    }

    private void environment() {
        var runtime = Runtime.getRuntime();
        line("\n## Environment\n");
        line("- %s %s, %d logical processors, JVM %s, max heap %d MB"
                .formatted(
                        System.getProperty("os.name"),
                        System.getProperty("os.arch"),
                        runtime.availableProcessors(),
                        System.getProperty("java.version"),
                        runtime.maxMemory() >> 20));
        line("- PostgreSQL %s (embedded), fsync %s, synchronous_commit %s, Hikari pool 10"
                .formatted(setting("server_version"), setting("fsync"), setting("synchronous_commit")));
        line("- One-minute load average: " + startLoad + " at the start, " + load() + " at the end of the run");
        long n = delays.get();
        line("- Added delays overshot what was asked by %.0f microseconds on average (%d delays)"
                .formatted(n == 0 ? 0 : overshootNanos.get() / 1e3 / n, n));
    }

    /** The load must not have broken anything: balanced books, gap-free receipts, no negative stock. */
    private void integrity() {
        trialBalanceBalances();
        assertThat(count("SELECT COUNT(*) FROM stock_balances WHERE tenant_id=? AND quantity<0", t.id()))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_registers r WHERE r.tenant_id=? AND (r.last_receipt_no<>(SELECT COUNT(*) FROM pos_sales p WHERE p.tenant_id=r.tenant_id AND p.register_id=r.id) OR r.last_receipt_no<>(SELECT COALESCE(MAX(receipt_no),0) FROM pos_sales p WHERE p.tenant_id=r.tenant_id AND p.register_id=r.id))",
                        t.id()))
                .isZero();
        line("- After " + count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id())
                + " sales: trial balance balances, no negative stock, receipt numbers gap-free on every register, "
                + failures.size() + " failed requests");
    }

    private List<String> labels(String scenario) {
        return rows.stream()
                .filter(r -> r.scenario().equals(scenario))
                .map(Row::label)
                .distinct()
                .sorted()
                .toList();
    }

    private List<Row> of(String scenario, String label) {
        return rows.stream()
                .filter(r -> r.scenario().equals(scenario) && r.label().equals(label))
                .toList();
    }

    private interface Value {
        long of(Row row);
    }

    /** The p-th percentile (nearest rank) of a nanosecond value, in milliseconds. */
    private static double percentile(List<Row> found, Value value, int p) {
        if (found.isEmpty()) return 0;
        long[] sorted = found.stream().mapToLong(value::of).sorted().toArray();
        return sorted[Math.max(0, (int) Math.ceil(p / 100.0 * sorted.length) - 1)] / 1e6;
    }

    private static double mean(List<Row> found, Value value) {
        return found.stream().mapToLong(value::of).average().orElse(0);
    }

    // ------------------------------------------------------------------ the measured data source

    private static void network(Network network) {
        roundTripNanos = network.roundTripMicros() * 1_000;
        commitFlushNanos = network.commitMillis() * 1_000_000;
    }

    /** Parks, then spins for the last stretch: parking alone overshoots a sub-millisecond delay. */
    private static void travel(long nanos) {
        if (nanos <= 0) return;
        long end = System.nanoTime() + nanos;
        long left;
        while ((left = end - System.nanoTime()) > 100_000) LockSupport.parkNanos(left - 100_000);
        while (System.nanoTime() < end) Thread.onSpinWait();
        overshootNanos.addAndGet(System.nanoTime() - end);
        delays.incrementAndGet();
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(
                TenantLockBenchmarkTest.class.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
                    if (method.getName().equals("equals")) return self == args[0];
                    if (method.getName().equals("hashCode")) return System.identityHashCode(self);
                    return handler.invoke(self, method, args);
                }));
    }

    private static DataSource measured(DataSource target) {
        return proxy(DataSource.class, (self, method, args) -> {
            if (!method.getName().equals("getConnection")) return invoke(target, method, args);
            long t0 = System.nanoTime();
            var connection = (Connection) invoke(target, method, args);
            Sample sample = CURRENT.get();
            if (sample != null) sample.poolWait += System.nanoTime() - t0;
            return measured(connection);
        });
    }

    private static Connection measured(Connection target) {
        long[] lockedAt = {0};
        return proxy(Connection.class, (self, method, args) -> {
            String name = method.getName();
            if (name.equals("prepareStatement")) {
                var statement = (PreparedStatement) invoke(target, method, args);
                return measured(statement, PreparedStatement.class, (String) args[0], lockedAt);
            }
            if (name.equals("createStatement"))
                return measured((Statement) invoke(target, method, args), Statement.class, "", lockedAt);
            boolean commit = name.equals("commit");
            boolean end = commit || (name.equals("rollback") && args == null);
            if (end || name.equals("rollback") || name.equals("setSavepoint") || name.equals("releaseSavepoint"))
                travel(roundTripNanos + (commit ? commitFlushNanos : 0));
            Object result = invoke(target, method, args);
            if (end && lockedAt[0] != 0) {
                Sample sample = CURRENT.get();
                if (sample != null) sample.hold += System.nanoTime() - lockedAt[0];
                lockedAt[0] = 0;
            }
            return result;
        });
    }

    private static <T extends Statement> T measured(Statement target, Class<T> type, String sql, long[] lockedAt) {
        return proxy(type, (self, method, args) -> {
            if (!method.getName().startsWith("execute")) return invoke(target, method, args);
            travel(roundTripNanos);
            long t0 = System.nanoTime();
            Object result = invoke(target, method, args);
            Sample sample = CURRENT.get();
            if (sample != null) sample.statements++;
            if (lockedAt[0] == 0 && LOCK_SQL.equals(sql)) {
                lockedAt[0] = System.nanoTime();
                if (sample != null) sample.lockWait += lockedAt[0] - t0;
            }
            return result;
        });
    }
}
