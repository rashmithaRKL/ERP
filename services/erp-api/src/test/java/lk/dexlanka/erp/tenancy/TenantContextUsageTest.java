package lk.dexlanka.erp.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * MB-1c: the row-level security context is opened in reviewed places only ({@code docs/security/RLS.md}). Beyond the
 * signed-in workspace user and the methods that take an {@code Actor}, these are the explicit scopes; a new one needs a
 * review and an entry here. Nothing but {@code TenantContextDataSource} writes {@code app.tenant_id}, and nothing
 * outside V120's functions (and V129's person functions) opens {@code app.platform_access}.
 *
 * <p>MB-1e: every way work starts outside a request goes through {@code TenantScope} or is reviewed here with a reason
 * ({@code docs/security/ASYNC_TENANCY.md}): {@code @Scheduled} methods, job handlers and outbox consumers, worker
 * threads and executors, startup runners and listeners. A new one fails until it is added to its list.
 */
class TenantContextUsageTest {
    private static final Path MAIN = Path.of("src/main/java/lk/dexlanka/erp");
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    /** Files with {@code TenantContext.call}/{@code run}, and why each may open a workspace context. */
    static final Map<String, String> EXPLICIT_SCOPES = Map.ofEntries(
            Map.entry("platform/Persons.java", "MB-2a: a person's memberships, each in its own workspace"),
            Map.entry("platform/PasswordRecovery.java", "MB-2b: reset links, through the person's memberships"),
            Map.entry("platform/Invitations.java", "MB-2b: an invitation link's workspace"),
            Map.entry("platform/InvitationDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("platform/SecurityEvents.java", "sign-in events: the account's workspace"),
            Map.entry("platform/AccountActivation.java", "activation links: the link's workspace; operator issue"),
            Map.entry("platform/TenantSetup.java", "a new workspace's own rows"),
            Map.entry("platform/DemoAccounts.java", "sample sign-ins recorded at start (pre-sign-in page)"),
            Map.entry("operator/OperatorQuery.java", "the operator opens one workspace"),
            Map.entry("operator/ProvisioningService.java", "the operator creates a workspace"),
            Map.entry("operator/ProvisioningDemoSeed.java", "demo seed: the provisioned trial workspace"),
            Map.entry("operator/ClientModulesDemoSeed.java", "demo seed: the trial workspace"),
            Map.entry("demo/DemoSeed.java", "demo seed: the demo and first-start workspaces"),
            Map.entry("pos/CakeRBakersDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersImageSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("notifications/NotificationDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("bakery/BakeryDemoSeed.java", "demo seed: the Choice Of Collection bake plan and recipes"),
            Map.entry("waste/WasteDemoSeed.java", "demo seed: the Choice Of Collection waste book and markdowns"),
            Map.entry("branches/BranchDemoSeed.java", "demo seed: the Choice Of Collection branches and wholesale"),
            Map.entry("industry/StartPackDemoSeed.java", "demo seed: the Choice Of Collection shop type (V133)"),
            Map.entry(
                    "pos/ReceiptLanguageDemoSeed.java", "demo seed: the Choice Of Collection receipt languages (V135)"),
            Map.entry("pos/ShopServerEdgeService.java", "V126 shop server: the workspace its credential or code names"),
            Map.entry("pos/ShopServerDemoSeed.java", "demo seed and heartbeat: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersPaymentsDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry(
                    "payments/PaymentNotifications.java",
                    "PayHere notify: the order's workspace (after its signature)"),
            Map.entry("payments/PublicPayments.java", "payment page: the link's workspace"),
            Map.entry(
                    "cakeportal/PublicCakePortal.java",
                    "cake order page: the slug's, share link's or status link's workspace"),
            Map.entry("cakeportal/CakePortalDemoSeed.java", "demo seed: the Choice Of Collection workspace"));

    /** Files whose methods take a {@code @WorkspaceId} parameter: platform operator commands on one workspace. */
    static final Set<String> OPERATOR_WORKSPACE_METHODS = Set.of(
            "operator/ClientAdmins.java",
            "operator/OperatorModules.java",
            "operator/ProvisioningService.java",
            "operator/WorkspaceSubscriptions.java",
            "platform/WorkspaceBranding.java",
            "platform/WorkspaceTheme.java");

    /** MB-1e: files that open a {@code TenantScope} (background work bound to one workspace), and for what. */
    static final Map<String, String> BACKGROUND_SCOPES = Map.ofEntries(
            Map.entry("jobs/BackgroundJobQueue.java", "job worker: each claim and each run in the job's workspace"),
            Map.entry("outbox/OutboxDeliveryService.java", "outbox relay per workspace; each delivery in the event's"),
            Map.entry("licensing/LicenceService.java", "licence bookkeeping and user limits: per workspace"),
            Map.entry("licensing/OnlineValidator.java", "online licence checks: per due workspace, own thread"),
            Map.entry("pos/PosPickupExpiryJob.java", "pickup expiry: per workspace with overdue pickups"),
            Map.entry("pos/CakeRBakersDayRollover.java", "demo start and midnight: the Choice Of Collection workspace"),
            Map.entry("pos/ShopServerDemoSeed.java", "demo heartbeat: the Choice Of Collection shop server"),
            Map.entry("pos/CakeRBakersRename.java", "demo start: renames the sample client's rows in its workspace"));

    /** A reviewed entry point outside a request: the file that opens its workspace scope (or none), and why. */
    record Route(String through, String reason) {}

    private static final String NONE = "";

    private static Route via(String file, String reason) {
        return new Route(file, reason);
    }

    private static Route noWorkspaceData(String reason) {
        return new Route(NONE, reason);
    }

    /** Every file with a {@code @Scheduled} method. */
    static final Map<String, Route> SCHEDULED = Map.ofEntries(
            Map.entry("outbox/OutboxRelay.java", via("outbox/OutboxDeliveryService.java", "relay per workspace")),
            Map.entry("jobs/BackgroundJobRunner.java", via("jobs/BackgroundJobQueue.java", "claim and run per job")),
            Map.entry("pos/PosPickupExpiryJob.java", via("pos/PosPickupExpiryJob.java", "per workspace")),
            Map.entry(
                    "licensing/LicensingJobs.java",
                    via("licensing/LicenceService.java", "tickAll per workspace, then OnlineValidator.runDue")),
            Map.entry("pos/CakeRBakersDayRollover.java", via("pos/CakeRBakersDayRollover.java", "demo only")),
            Map.entry("pos/ShopServerDemoSeed.java", via("pos/ShopServerDemoSeed.java", "demo only")),
            Map.entry(
                    "edge/EdgeConfiguration.java",
                    noWorkspaceData("shop server (edge) mode: its own edge_* tables of one paired workspace; the cloud"
                            + " side checks the device credential (ShopServerEdgeService)")));

    /**
     * Every job handler and outbox consumer. The job queue runs each in a {@code TenantScope} of the job's workspace
     * ({@code BackgroundJobQueue.run}), and the outbox in the event's ({@code OutboxDeliveryService.deliver}).
     */
    static final Map<String, String> JOB_HANDLERS = Map.ofEntries(
            Map.entry("outbox/OutboxConsumer.java", "base of the outbox consumers: delivers under the event's scope"),
            Map.entry("admin/ImportJobHandler.java", "V105 import chunk: as the requester, in the import's company"),
            Map.entry("pos/ShopServerWatch.java", "V126 shop server watch: the job's workspace's system actor"),
            Map.entry("notifications/NotificationSendJob.java", "V124 send: checks the scope is the job's workspace"),
            Map.entry("notifications/NotificationDailyJob.java", "V124 daily summary and reminders: one workspace"),
            Map.entry("bakery/MarginWatchConsumer.java", "V125 margin watch: the event's workspace"),
            Map.entry("notifications/NotificationOutboxConsumer.java", "V124 notifications: the event's workspace"),
            Map.entry("notifications/NotificationShopServerConsumer.java", "V126 shop server alert: the event's"),
            Map.entry("waste/ExpiryWatch.java", "V128 07:00 expiry scan: the job's workspace, all its companies"),
            Map.entry(
                    "wholesale/StandingOrderJob.java",
                    "V132 14:00 standing orders: the job's workspace, one company at a time"),
            Map.entry(
                    "notifications/NotificationStockExpiryConsumer.java",
                    "V128 STOCK_EXPIRING to the owner: the event's workspace"),
            Map.entry(
                    "notifications/NotificationCakePortalConsumer.java",
                    "V131 online cake requests to the owner and the customer: the event's workspace"));

    /** Every file that starts a thread or hands work to an executor. */
    static final Map<String, Route> THREADS = Map.ofEntries(
            Map.entry(
                    "licensing/OnlineValidator.java",
                    via("licensing/OnlineValidator.java", "queued online check: the requester's workspace")),
            Map.entry(
                    "operations/Readiness.java",
                    noWorkspaceData("readiness probe: SELECT 1 and the Flyway history, no workspace table")),
            Map.entry(
                    "platform/DatabaseSessions.java",
                    noWorkspaceData("V129 Tomcat background expiry: http_sessions only, a platform table")));

    /** Every startup runner and application listener that is not a demo seed (those are pinned above). */
    static final Map<String, Route> STARTUP = Map.ofEntries(
            Map.entry(
                    "licensing/LicensingJobs.java",
                    via("licensing/LicenceService.java", "user limits and bookkeeping per workspace")),
            Map.entry("pos/CakeRBakersDayRollover.java", via("pos/CakeRBakersDayRollover.java", "demo only")),
            Map.entry("pos/CakeRBakersRename.java", via("pos/CakeRBakersRename.java", "demo only, the sample client")),
            Map.entry(
                    "platform/DemoAccounts.java", via("platform/DemoAccounts.java", "explicit scope, reviewed above")),
            Map.entry("operations/Readiness.java", noWorkspaceData("warms the readiness probe up")),
            Map.entry("platform/HostedDemo.java", noWorkspaceData("reads tenants and platform_operators only")),
            Map.entry("platform/OperatorBootstrap.java", noWorkspaceData("platform_operators only")),
            Map.entry("platform/OperatorRecoveryRunner.java", noWorkspaceData("platform operator recovery file")),
            Map.entry("platform/ReferenceIndexCheck.java", noWorkspaceData("catalogue (pg_index) check only")));

    private static final Pattern SCOPE = Pattern.compile("TenantContext\\.(call|run)\\(");
    private static final Pattern BACKGROUND = Pattern.compile("TenantScope\\.(call|run|forEachTenant)\\(");
    private static final Pattern SCHEDULED_METHOD = Pattern.compile("@Scheduled\\b");
    private static final Pattern HANDLER =
            Pattern.compile("implements\\s[^{]*\\bBackgroundJobHandler\\b|extends\\s+OutboxConsumer\\b");
    private static final Pattern THREAD =
            Pattern.compile("Executors\\.|new Thread\\(|Thread\\.(ofPlatform|ofVirtual|startVirtualThread)\\b|@Async\\b"
                    + "|CompletableFuture\\.(runAsync|supplyAsync)|\\b(TaskExecutor|TaskScheduler|ExecutorService)\\b"
                    + "|new Timer\\(|void\\s+(processExpires|backgroundProcess)\\(");
    private static final Pattern STARTUP_HOOK = Pattern.compile(
            "implements\\s[^{]*\\b(ApplicationRunner|CommandLineRunner|ApplicationListener|SmartLifecycle)\\b"
                    + "|@(Transactional)?EventListener\\b");
    private static final Pattern WORKSPACE_ID = Pattern.compile("@WorkspaceId\\s");
    private static final Pattern SEEDS = Pattern.compile("@SeedsWorkspace\\(");

    @Test
    void explicitWorkspaceScopesAreTheReviewedList() throws IOException {
        assertThat(filesMatching(SCOPE)).containsExactlyElementsOf(new TreeSet<>(EXPLICIT_SCOPES.keySet()));
        assertThat(filesMatching(WORKSPACE_ID)).containsExactlyElementsOf(new TreeSet<>(OPERATOR_WORKSPACE_METHODS));
        for (String file : filesMatching(WORKSPACE_ID))
            assertThat(file).as("@WorkspaceId is for the operator console").matches("(operator|platform)/.*");
    }

    @Test
    void backgroundWorkEntersAWorkspaceThroughTheScopeInReviewedPlacesOnly() throws IOException {
        assertThat(filesMatching(BACKGROUND)).containsExactlyElementsOf(new TreeSet<>(BACKGROUND_SCOPES.keySet()));
        // The queue runs every handler, and the outbox every consumer, bound to the job's and the event's workspace.
        assertThat(flat(MAIN.resolve("jobs/BackgroundJobQueue.java")))
                .contains("TenantScope.run(lease.tenantId(), \"JOB \" + lease.kind(), () -> runIn(lease, handler))");
        assertThat(flat(MAIN.resolve("outbox/OutboxDeliveryService.java")))
                .contains(
                        "TenantScope.run(job.tenantId(), \"OUTBOX \" + consumer.key(), () -> deliverIn(consumer, job))");
    }

    @Test
    void everyScheduledMethodJobHandlerOutboxConsumerThreadAndStartupHookIsReviewed() throws IOException {
        assertThat(filesMatching(SCHEDULED_METHOD))
                .as("@Scheduled methods: go through TenantScope and add the file to SCHEDULED")
                .containsExactlyElementsOf(new TreeSet<>(SCHEDULED.keySet()));
        assertThat(filesMatching(HANDLER))
                .as("job handlers and outbox consumers: add the file to JOB_HANDLERS after review")
                .containsExactlyElementsOf(new TreeSet<>(JOB_HANDLERS.keySet()));
        assertThat(filesMatching(THREAD))
                .as("threads and executors: run the work in a TenantScope and add the file to THREADS")
                .containsExactlyElementsOf(new TreeSet<>(THREADS.keySet()));
        var startup = filesMatching(STARTUP_HOOK);
        startup.removeIf(file -> file.endsWith("Seed.java"));
        assertThat(startup)
                .as("startup runners and listeners (demo seeds aside): add the file to STARTUP after review")
                .containsExactlyElementsOf(new TreeSet<>(STARTUP.keySet()));

        var routes = new TreeMap<String, Route>();
        SCHEDULED.forEach((file, route) -> routes.put("scheduled " + file, route));
        THREADS.forEach((file, route) -> routes.put("thread " + file, route));
        STARTUP.forEach((file, route) -> routes.put("startup " + file, route));
        routes.forEach((entry, route) -> {
            assertThat(route.reason()).as(entry).isNotBlank();
            if (route.through().isEmpty()) return;
            assertThat(BACKGROUND_SCOPES.containsKey(route.through()) || EXPLICIT_SCOPES.containsKey(route.through()))
                    .as(entry + " opens its workspace through " + route.through() + ", a reviewed scope")
                    .isTrue();
        });
    }

    @Test
    void onlyDemoSeedsDeclareAFixedWorkspace() throws IOException {
        var seeds = filesMatching(SEEDS);
        assertThat(seeds).isNotEmpty();
        for (String file : seeds) {
            assertThat(file).as("@SeedsWorkspace is for demo seeds").endsWith("DemoSeed.java");
            assertThat(read(MAIN.resolve(file))).contains("@SeedsWorkspace(DemoPersonas.TENANT)");
        }
    }

    @Test
    void onlyTheDataSourceWritesTheWorkspaceSettingAndOnlyV120OpensThePlatformGate() throws IOException {
        var writers = new TreeSet<String>();
        var gate = new TreeSet<String>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String text = code(read(file));
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                if (text.contains("app.tenant_id")) writers.add(name);
                if (text.contains("app.platform_access")) gate.add(name);
            }
        }
        assertThat(writers).containsExactly("platform/TenantContextDataSource.java");
        assertThat(gate).isEmpty();

        var migrations = new TreeMap<String, String>();
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) {
                String text = read(file);
                if (text.contains("app.tenant_id") || text.contains("app.platform_access"))
                    migrations.put(file.getFileName().toString(), text);
            }
        }
        // V127, V129 and V131 add reviewed lookups of the same shape (RLS.md, definer functions).
        assertThat(migrations.keySet())
                .containsExactly(
                        "V120__row_level_security.sql",
                        "V127__payments.sql",
                        "V129__persons_sign_in.sql",
                        "V131__cake_portal.sql");
        for (String text : migrations.values()) {
            // Never for the session: only transaction-local set_config(..., true), and no SET/ALTER ... app.* at all.
            assertThat(Pattern.compile("set_config\\('app\\.[a-z_]+', [^)]*, false\\)")
                            .matcher(text)
                            .find())
                    .isFalse();
            assertThat(Pattern.compile("(?i)\\b(SET|ALTER\\s+(ROLE|DATABASE)[^;]*SET)\\s+app\\.")
                            .matcher(text)
                            .find())
                    .isFalse();
        }
        // V129 opens only the platform gate, never another workspace's context.
        assertThat(migrations.get("V129__persons_sign_in.sql")).doesNotContain("app.tenant_id");
    }

    private static TreeSet<String> filesMatching(Pattern pattern) throws IOException {
        var found = new TreeSet<String>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList())
                if (pattern.matcher(code(read(file))).find())
                    found.add(MAIN.relativize(file).toString().replace('\\', '/'));
        }
        found.remove("platform/TenantContext.java");
        found.remove("platform/TenantContextConfig.java");
        found.remove("platform/TenantScope.java");
        found.remove("platform/WorkspaceId.java");
        found.remove("platform/SeedsWorkspace.java");
        return found;
    }

    /** The source without comments, so documentation may name the setting. */
    private static String code(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    /** The code on one line, single-spaced: what a formatter's line breaks do not change. */
    private static String flat(Path file) throws IOException {
        return code(read(file)).replaceAll("\\s+", " ").replace("( ", "(");
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file);
    }
}
