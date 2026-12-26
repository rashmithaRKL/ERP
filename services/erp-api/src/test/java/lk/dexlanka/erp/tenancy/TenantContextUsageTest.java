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
            Map.entry("jobs/BackgroundJobQueue.java", "worker: per claimed workspace and job"),
            Map.entry("outbox/OutboxDeliveryService.java", "worker: per relayed workspace and job"),
            Map.entry("licensing/LicenceService.java", "scheduler: per company bookkeeping"),
            Map.entry("licensing/OnlineValidator.java", "scheduler and queued check: per company"),
            Map.entry("pos/PosPickupExpiryJob.java", "scheduler: per workspace with overdue pickups"),
            Map.entry("demo/DemoSeed.java", "demo seed: the demo and first-start workspaces"),
            Map.entry("pos/CakeRBakersDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersImageSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("notifications/NotificationDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersDayRollover.java", "demo start and midnight: the Choice Of Collection workspace"),
            Map.entry("bakery/BakeryDemoSeed.java", "demo seed: the Choice Of Collection bake plan and recipes"),
            Map.entry("waste/WasteDemoSeed.java", "demo seed: the Choice Of Collection waste book and markdowns"),
            Map.entry("pos/ShopServerEdgeService.java", "V126 shop server: the workspace its credential or code names"),
            Map.entry("pos/ShopServerDemoSeed.java", "demo seed and heartbeat: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersPaymentsDemoSeed.java", "demo seed: the Choice Of Collection workspace"),
            Map.entry("pos/CakeRBakersRename.java", "demo start: renaming the sample client's rows"),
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

    private static final Pattern SCOPE = Pattern.compile("TenantContext\\.(call|run)\\(");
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
        found.remove("platform/WorkspaceId.java");
        found.remove("platform/SeedsWorkspace.java");
        return found;
    }

    /** The source without comments, so documentation may name the setting. */
    private static String code(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file);
    }
}
