package lk.dexlanka.erp.concurrency;

import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.Store;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27g: fires several API requests at one workspace at the same moment and proves they were in flight together.
 *
 * <p>Every write command of a workspace starts with {@code Store.once}, which locks the workspace's {@code tenants} row
 * before it reads anything. {@link #together} holds that row lock in a separate transaction, releases every request,
 * waits until the database shows all of them queued behind the lock (directly or behind each other), and only then
 * commits. The requests therefore overlap for certain, not by chance of thread timing, and each one then runs against
 * whatever its predecessor in the queue committed. A request that answers before it queues (validation, access) fails
 * the race with its status, so a test cannot silently degrade into sequential calls.
 */
public final class Race {
    private static final Duration QUEUE_TIMEOUT = Duration.ofSeconds(20);

    /**
     * Backends blocked, directly or through other waiters, by the backend {@code ?}: row-lock waiters after the first
     * wait on the first waiter's tuple lock, not on the holder.
     */
    private static final String QUEUED = """
            WITH RECURSIVE queued(pid) AS (
                SELECT pid FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))
                UNION
                SELECT a.pid FROM pg_stat_activity a JOIN queued q ON q.pid = ANY(pg_blocking_pids(a.pid))
            )
            SELECT count(*) FROM queued""";

    private Race() {}

    /** One answer: the HTTP status and the body as text. */
    public record Reply(int status, String body) {
        public boolean ok() {
            return status == 200;
        }

        public Map<String, Object> json(Store s) {
            return s.decode(body);
        }

        public Object get(Store s, String key) {
            return json(s).get(key);
        }
    }

    /** A request to race: one MockMvc call, not yet performed. */
    @FunctionalInterface
    public interface Request {
        ResultActions perform() throws Exception;
    }

    /** {@code copies} identical requests (for retries of the same {@code Idempotency-Key}). */
    public static List<Request> times(int copies, Request request) {
        var out = new ArrayList<Request>();
        for (int i = 0; i < copies; i++) out.add(request);
        return out;
    }

    /** Runs {@code requests} together against {@code tenant}; the replies come back in the order of the requests. */
    public static List<Reply> together(Store s, String tenant, List<Request> requests) throws Exception {
        return run(s, tenant, requests, false);
    }

    /** Queue the first request on the tenant lock before starting the second, then release both together. */
    public static List<Reply> inOrder(Store s, String tenant, Request first, Request second) throws Exception {
        return run(s, tenant, List.of(first, second), true);
    }

    private static List<Reply> run(Store s, String tenant, List<Request> requests, boolean ordered) throws Exception {
        int n = requests.size();
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try (Connection gate = s.db().getDataSource().getConnection()) {
            gate.setAutoCommit(false);
            long gatePid;
            try (var st = gate.prepareStatement("SELECT pg_backend_pid()");
                    var rs = st.executeQuery()) {
                rs.next();
                gatePid = rs.getLong(1);
            }
            try (var st = gate.prepareStatement("SELECT id FROM tenants WHERE id=? FOR UPDATE")) {
                st.setString(1, tenant);
                try (var rs = st.executeQuery()) {
                    if (!rs.next()) throw new IllegalArgumentException("No workspace " + tenant);
                }
            }
            var start = new CountDownLatch(ordered ? 0 : 1);
            var futures = new ArrayList<Future<Reply>>();
            for (var request : requests) {
                Callable<Reply> call = () -> {
                    start.await();
                    var response = request.perform().andReturn().getResponse();
                    return new Reply(response.getStatus(), response.getContentAsString());
                };
                futures.add(pool.submit(call));
                if (ordered && futures.size() == 1) awaitQueue(gate, gatePid, futures);
            }
            start.countDown();
            awaitQueue(gate, gatePid, futures);
            gate.commit();
            gate.setAutoCommit(true);
            var replies = new ArrayList<Reply>();
            for (var f : futures) replies.add(f.get(60, TimeUnit.SECONDS));
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void awaitQueue(Connection gate, long gatePid, List<Future<Reply>> futures) throws Exception {
        int n = futures.size();
        long deadline = System.nanoTime() + QUEUE_TIMEOUT.toNanos();
        long queued = 0;
        while (queued < n) {
            for (int i = 0; i < n; i++)
                if (futures.get(i).isDone()) {
                    gate.rollback();
                    var early = futures.get(i).get();
                    throw new AssertionError("Request " + i + " answered " + early.status()
                            + " before it queued for the workspace lock: " + early.body());
                }
            if (System.nanoTime() > deadline) {
                gate.rollback();
                throw new AssertionError(
                        "Only " + queued + " of " + n + " requests queued within " + QUEUE_TIMEOUT.toSeconds() + " s");
            }
            Thread.sleep(10);
            // Activity statistics are cached for the rest of a transaction; the gate is one.
            try (var st = gate.prepareStatement("SELECT pg_stat_clear_snapshot()")) {
                st.execute();
            }
            try (var st = gate.prepareStatement(QUEUED)) {
                st.setLong(1, gatePid);
                try (var rs = st.executeQuery()) {
                    rs.next();
                    queued = rs.getLong(1);
                }
            }
        }
    }

    public static List<Reply> together(Store s, String tenant, Request... requests) throws Exception {
        return together(s, tenant, List.of(requests));
    }

    /** The statuses of {@code replies}, in order. */
    public static List<Integer> statuses(List<Reply> replies) {
        return replies.stream().map(Reply::status).toList();
    }

    /** The replies with status 200. */
    public static List<Reply> successes(List<Reply> replies) {
        return replies.stream().filter(Reply::ok).toList();
    }
}
