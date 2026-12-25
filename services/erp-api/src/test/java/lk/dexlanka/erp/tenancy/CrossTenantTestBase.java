package lk.dexlanka.erp.tenancy;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.jobs.BackgroundJobTestWorker;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxTestRelay;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.pos.CrossTenantSeeds;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * MB-1g: the cross-tenant suite's shared fixture. Workspace B is the Choice Of Collection sample with every demo seed's data
 * ({@link CrossTenantSeeds}), the richest workspace the test database holds; workspace A is a fresh workspace on every
 * module with an administrator (ADMIN passes every role check, so A's requests reach as deep as any can). Built once per
 * test JVM: all classes share one Spring context and one database. Everything runs as the runtime role (non-owner,
 * NOBYPASSRLS), so row-level security is the real wall; the fixture role only reads B's ids and fingerprints.
 */
abstract class CrossTenantTestBase extends IntegrationTestBase {
    private static final Pattern UUID_TOKEN =
            Pattern.compile("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /**
     * Tables that the scheduled workers and the job runner keep changing while a test runs, whatever A does; left out of
     * B's fingerprint. A change A could cause there is still caught: by the outbox and job tests, and here by B's audit
     * trail and outbox events, which are in the fingerprint.
     */
    static final Set<String> MAINTAINED_BY_WORKERS = Set.of(
            "background_jobs", // the job runner leases, retries and finishes B's own jobs
            "licence_status", // licence bookkeeping raises every workspace's latest trusted time every five minutes
            "notification_messages", // the send job delivers B's own queued messages
            "notification_attempts", // and records each attempt
            "shop_servers", // the shop server watch job clears its own flag
            "pos_pickup_orders"); // the pickup expiry job expires B's own overdue pickups

    @Autowired
    protected ApplicationContext context;

    @Autowired
    protected OutboxDeliveryService outbox;

    @Autowired
    protected BackgroundJobQueue jobQueue;

    /** A, the attacker's workspace, and its administrator; B, the target, and its owner. */
    protected record Workspaces(TestTenant attackers, Actor attacker, String b, Actor victim) {
        String a() {
            return attackers.id();
        }
    }

    private static Workspaces shared;

    protected Workspaces workspaces() {
        synchronized (CrossTenantTestBase.class) {
            if (shared == null) {
                Actor victim = CrossTenantSeeds.cakeRBakers(context, db());
                var a = createTenant("Cross-tenant attacker");
                shared = new Workspaces(a, createUser(a.id(), "ADMIN"), victim.tenant(), victim);
            }
            return shared;
        }
    }

    /** Base tables with a workspace column, in name order. */
    protected List<String> workspaceTables() {
        return db().queryForList("""
                SELECT c.table_name::text FROM information_schema.columns c
                JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'
                ORDER BY 1""", String.class);
    }

    /** Every text or uuid {@code id} of {@code tenant}'s rows that looks like a generated id, and the workspace id. */
    protected Set<String> idsOf(String tenant) {
        var ids = new HashSet<String>();
        ids.add(tenant.toLowerCase());
        for (String table : db().queryForList("""
                SELECT c.table_name::text FROM information_schema.columns c
                JOIN information_schema.columns w ON w.table_schema=c.table_schema AND w.table_name=c.table_name
                     AND w.column_name='tenant_id'
                JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name
                WHERE c.table_schema=current_schema() AND c.column_name='id' AND t.table_type='BASE TABLE'
                  AND c.data_type IN ('text','uuid','character varying')""", String.class))
            for (String id :
                    db().queryForList("SELECT id::text FROM " + table + " WHERE tenant_id=?", String.class, tenant))
                if (UUID_TOKEN.matcher(id).find()) ids.add(id.toLowerCase());
        // V129: the persons behind the workspace's users (a platform table, so not found above).
        for (String id : db().queryForList(
                        "SELECT DISTINCT person_id::text FROM users WHERE tenant_id=? AND person_id IS NOT NULL",
                        String.class,
                        tenant)) ids.add(id.toLowerCase());
        return ids;
    }

    /**
     * Text only {@code tenant} has, lower case: its name, its users' e-mail addresses and its item SKUs that no other
     * workspace uses. Catches a leak that carries no id, such as a CSV export or a PDF.
     */
    protected Set<String> markersOf(String tenant) {
        var out = new HashSet<String>();
        out.add(db().queryForObject("SELECT lower(name) FROM tenants WHERE id=?", String.class, tenant));
        out.addAll(db().queryForList("SELECT lower(email) FROM users WHERE tenant_id=?", String.class, tenant));
        out.addAll(db().queryForList("""
                SELECT lower(i.sku) FROM items i WHERE i.tenant_id=? AND length(i.sku)>=5
                  AND NOT EXISTS (SELECT 1 FROM items j WHERE j.tenant_id<>i.tenant_id AND lower(j.sku)=lower(i.sku))""", String.class, tenant));
        return out;
    }

    /**
     * The ids of {@code foreign} (see {@link #idsOf}) that {@code body} contains, other than those the request itself
     * sent. Ids are random UUIDs, and ids derived from a workspace id contain it, so any hit is the other workspace's data.
     */
    protected static Set<String> leaked(String body, Set<String> foreign, String sent) {
        var found = new TreeSet<String>();
        if (body == null || body.isEmpty()) return found;
        String request = sent == null ? "" : sent.toLowerCase();
        var tokens = UUID_TOKEN.matcher(body);
        while (tokens.find()) {
            String token = tokens.group().toLowerCase();
            if (foreign.contains(token) && !request.contains(token)) found.add(token);
        }
        return found;
    }

    /** Per table, B's row count and a hash of its rows, except {@link #MAINTAINED_BY_WORKERS}. */
    protected Map<String, String> fingerprint(String tenant) {
        var out = new TreeMap<String, String>();
        for (String table : workspaceTables()) {
            if (MAINTAINED_BY_WORKERS.contains(table)) continue;
            out.put(
                    table,
                    db().queryForObject(
                                    "SELECT count(*) || ':' || COALESCE(sum(hashtext(x::text)::bigint),0) FROM " + table
                                            + " x WHERE tenant_id=?",
                                    String.class,
                                    tenant));
        }
        return out;
    }

    /**
     * Runs the production outbox consumers and job handlers until no work of {@code tenant} is due (at most 30 s), so a
     * fingerprint taken next is not moved by B's own queued work.
     */
    protected void drain(String tenant) throws InterruptedException {
        var consumers = context.getBeansOfType(OutboxConsumer.class).values();
        var handlers =
                context.getBeansOfType(BackgroundJobHandler.class).values().toArray(BackgroundJobHandler[]::new);
        long until = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < until) {
            for (var consumer : consumers) OutboxTestRelay.relay(outbox, consumer);
            BackgroundJobTestWorker.poll(jobQueue, handlers);
            long due = count(
                    "SELECT count(*) FROM background_jobs WHERE tenant_id=? AND status IN ('QUEUED','RUNNING')"
                            + " AND next_action_at<=now()",
                    tenant);
            long unrelayed = count(
                    "SELECT count(*) FROM outbox_deliveries d JOIN outbox_events e ON e.id=d.event_id"
                            + " WHERE e.tenant_id=? AND d.job_id IS NULL",
                    tenant);
            if (due == 0 && unrelayed == 0) return;
            Thread.sleep(100);
        }
    }
}
