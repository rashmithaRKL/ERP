package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.catalog.RetailDemoSeed;
import lk.dexlanka.erp.inventory.InventoryCommands;
import lk.dexlanka.erp.inventory.TransferService;
import lk.dexlanka.erp.inventory.WarehouseService;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.serials.SerialCommands;
import lk.dexlanka.erp.serials.SerialDemoSeed;
import lk.dexlanka.erp.serials.SerialService;
import lk.dexlanka.erp.snapshots.LegacyWorkspace;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V117 on a populated database. The demo workspace (real demo seeds) gets undated, dated, serial-tracked and multi-hop
 * transfers through the real services; it is then copied into a schema migrated to the version before V117, with the
 * destination dates dropped as transfers did before they copied them, and V117 runs.
 */
@InWorkspace(DemoPersonas.TENANT)
class LotExpiryBackfillUpgradeTest extends IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;
    private static final String SHOP = "demo-finished";
    private static final String BACK = "demo-raw";
    private static final String LOTS =
            "SELECT id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost::text AS unit_cost,"
                    + "created_at::text AS created_at,expiry_date::text AS expiry_date FROM lots ORDER BY id";

    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PosDemoSeed pos;

    @Autowired
    RetailDemoSeed retail;

    @Autowired
    SerialDemoSeed serialSeed;

    @Autowired
    WarehouseService warehouses;

    @Autowired
    TransferService transfers;

    @Autowired
    SerialService serials;

    @Autowired
    DailyReconciliationQuery reconciliation;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        removeTenant(T);
    }

    @Test
    @SuppressWarnings("unchecked")
    void upgradeRestoresOnlyTheDroppedDatesAndKeepsStockReconciled() throws Exception {
        seedDemo();
        LocalDate today = Store.today();
        String pkg = str(
                warehouses.create(
                        DemoPersonas.WAREHOUSE, new InventoryCommands.Warehouse("Packaging store", "PKG", "RAW"), id()),
                "id");
        // Undated stock moves as before: nothing is invented for it.
        String labels = transfer(BACK, pkg, "opening-label", "40000");
        String cartons = transfer(BACK, pkg, "opening-carton", "1200");

        // Dated opening lots: the retail seed dates the cream; the others stand for batches received with a date.
        String cream = retailLot("CN-CREAM");
        String icing = retailLot("CN-ICING");
        String balloon = retailLot("TG-BALLOON");
        String phone = str(row("SELECT id FROM lots WHERE tenant_id=? AND source_id='V112-OPENING'", T), "id");
        LocalDate creamExpiry = today.plusDays(21);
        LocalDate icingExpiry = today.minusDays(2);
        LocalDate balloonExpiry = today.plusDays(30);
        LocalDate balloonCorrected = today.plusDays(10);
        LocalDate phoneExpiry = today.plusDays(90);
        date(icing, icingExpiry);
        date(balloon, balloonExpiry);
        date(phone, phoneExpiry);

        var dropped = new ArrayList<String>();
        var restored = new LinkedHashMap<String, LocalDate>();

        // Two hops: the first destination loses its date before the lot moves on, so today's transfer copies nothing.
        String cream1 = transfer(SHOP, pkg, cream, "2");
        assertThat(expiry(cream1)).isEqualTo(creamExpiry.toString());
        date(cream1, null);
        String cream2 = transfer(pkg, BACK, cream1, "1");
        assertThat(expiry(cream2)).isNull();
        restored.put(cream1, creamExpiry);
        restored.put(cream2, creamExpiry);
        // A second move of the same source already carries its date and is left alone.
        String cream3 = transfer(SHOP, pkg, cream, "1");

        // An expired batch.
        String icing1 = transfer(SHOP, pkg, icing, "0.5");
        dropped.add(icing1);
        restored.put(icing1, icingExpiry);

        // A date recorded on a destination is kept and anchors the move after it.
        String balloon1 = transfer(SHOP, pkg, balloon, "6");
        date(balloon1, balloonCorrected);
        String balloon2 = transfer(pkg, BACK, balloon1, "2");
        dropped.add(balloon2);
        restored.put(balloon2, balloonCorrected);

        // A serial-tracked lot: the unit moves with its transfer (V112).
        String phone1 = transferOneSerial(pkg, phone);
        assertThat(expiry(phone1)).isEqualTo(phoneExpiry.toString());
        dropped.add(phone1);
        restored.put(phone1, phoneExpiry);

        // Claims a transfer source but no posted transfer line says so.
        String stray = id();
        update(
                "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)"
                        + " SELECT ?,tenant_id,'STRAY-1',item_id,?,status,'TRANSFER',id,unit_cost FROM lots"
                        + " WHERE tenant_id=? AND id=?",
                stray,
                pkg,
                T,
                cream);
        dropped.forEach(lot -> date(lot, null));

        try (var legacy = LegacyWorkspace.copy(s, transactions, testDatabase(), T, versionBeforeV117())) {
            var lotsBefore = legacy.rows(LOTS);
            var balances = legacy.rows("SELECT * FROM stock_balances");
            var ledger = legacy.rows("SELECT * FROM stock_ledger");
            var units = legacy.rows("SELECT * FROM serial_units");
            var journal = legacy.rows("SELECT * FROM journal_lines");

            legacy.migrate("117");

            var expected = lotsBefore.stream()
                    .map(r -> {
                        Map<String, Object> copy = new LinkedHashMap<>(r);
                        var date = restored.get(str(copy, "id"));
                        if (date != null) {
                            assertThat(copy.get("expiry_date"))
                                    .as("dropped before V117")
                                    .isNull();
                            copy.put("expiry_date", date.toString());
                        }
                        return copy;
                    })
                    .toList();
            assertThat(legacy.rows(LOTS)).containsExactlyElementsOf(expected);
            assertThat(expiryIn(legacy, cream3)).isEqualTo(creamExpiry.toString());
            assertThat(expiryIn(legacy, stray)).isNull();
            assertThat(expiryIn(legacy, labels)).isNull();
            assertThat(expiryIn(legacy, cartons)).isNull();
            assertThat(legacy.rows("SELECT * FROM stock_balances")).containsExactlyInAnyOrderElementsOf(balances);
            assertThat(legacy.rows("SELECT * FROM stock_ledger")).containsExactlyInAnyOrderElementsOf(ledger);
            assertThat(legacy.rows("SELECT * FROM serial_units")).containsExactlyInAnyOrderElementsOf(units);
            assertThat(legacy.rows("SELECT * FROM journal_lines")).containsExactlyInAnyOrderElementsOf(journal);
            // MB-27f: lots and serials still match the stock ledger. The report reads tables of later migrations
            // (V118 on), so the copy is upgraded to the newest version first; stock, ledger and journals are unchanged.
            legacy.migrate(newestVersion());
            assertThat(flagged(legacy, today)).noneMatch(l -> l.startsWith("STOCK_") || l.startsWith("SERIAL_"));

            var audit = legacy.rows(
                    "SELECT actor,reference,detail,entity_type FROM audit_events WHERE action='LOT_EXPIRY_RESTORED'");
            assertThat(audit).singleElement().satisfies(a -> {
                assertThat(a)
                        .containsEntry("actor", "System")
                        .containsEntry("reference", "V117")
                        .containsEntry("entity_type", "LOT");
                assertThat(str(a, "detail"))
                        .startsWith("5 transferred lot(s) got the expiry date of their source lot; 1 already past it: ")
                        .contains(number(icing1) + " (" + icingExpiry + ")", number(phone1), number(cream2))
                        .doesNotContain(number(cream3), "STRAY-1");
            });

            // Running the script again finds nothing to repair and records nothing.
            String script = new ClassPathResource("db/migration/V117__restore_transferred_lot_expiry.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            legacy.call(() -> {
                db().execute(script);
                return null;
            });
            assertThat(legacy.rows(LOTS)).containsExactlyElementsOf(expected);
            assertThat(legacy.rows("SELECT id FROM audit_events WHERE action='LOT_EXPIRY_RESTORED'"))
                    .hasSize(1);
        }
    }

    private void seedDemo() throws Exception {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());
        tx.executeWithoutResult(status -> retail.seed());
        tx.executeWithoutResult(status -> serialSeed.seed());
    }

    private String retailLot(String sku) {
        return str(
                row(
                        "SELECT l.id FROM lots l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id"
                                + " WHERE l.tenant_id=? AND i.sku=? AND l.source_id='V104-OPENING'",
                        T,
                        sku),
                "id");
    }

    private String draft(String from, String to, String lot, String quantity) {
        var command = new InventoryCommands.Transfer(
                from, to, "Upgrade check", List.of(new InventoryCommands.TransferLine(lot, bd(quantity))));
        return str(transfers.create(DemoPersonas.WAREHOUSE, command, id()), "id");
    }

    /** Posts the draft and returns the destination lot of its one line. */
    private String post(String transfer) {
        transfers.post(DemoPersonas.WAREHOUSE, transfer, id());
        return str(
                row(
                        "SELECT destination_lot_id FROM stock_transfer_lines WHERE tenant_id=? AND transfer_id=?",
                        T,
                        transfer),
                "destination_lot_id");
    }

    private String transfer(String from, String to, String lot, String quantity) {
        return post(draft(from, to, lot, quantity));
    }

    private String transferOneSerial(String to, String lot) {
        String transfer = draft(SHOP, to, lot, "1");
        String line =
                str(row("SELECT id FROM stock_transfer_lines WHERE tenant_id=? AND transfer_id=?", T, transfer), "id");
        String serial = str(
                row(
                        "SELECT serial_no FROM serial_units WHERE tenant_id=? AND lot_id=? AND status='IN_STOCK'"
                                + " ORDER BY serial_no LIMIT 1",
                        T,
                        lot),
                "serial_no");
        serials.assignTransfer(
                DemoPersonas.WAREHOUSE,
                transfer,
                new SerialCommands.TransferSerials(List.of(new SerialCommands.TransferLine(line, List.of(serial)))),
                id());
        return post(transfer);
    }

    private void date(String lot, LocalDate expiry) {
        update("UPDATE lots SET expiry_date=? WHERE tenant_id=? AND id=?", expiry, T, lot);
    }

    private String expiry(String lot) {
        return (String) row("SELECT expiry_date::text AS d FROM lots WHERE tenant_id=? AND id=?", T, lot)
                .get("d");
    }

    private static String expiryIn(LegacyWorkspace legacy, String lot) {
        return (String) legacy.rows("SELECT expiry_date::text AS d FROM lots WHERE id=?", lot)
                .getFirst()
                .get("d");
    }

    private String number(String lot) {
        return str(row("SELECT number FROM lots WHERE tenant_id=? AND id=?", T, lot), "number");
    }

    /** Today's flagged reconciliation lines in the copy (today's report includes the live lot and serial checks). */
    @SuppressWarnings("unchecked")
    private List<String> flagged(LegacyWorkspace legacy, LocalDate today) {
        var report = legacy.call(() -> reconciliation.daily(DemoPersonas.FINANCE, today.toString()));
        var lines = new ArrayList<Map<String, Object>>();
        for (var section : (List<Map<String, Object>>) report.get("sections"))
            lines.addAll((List<Map<String, Object>>) section.get("lines"));
        assertThat(lines).extracting(l -> l.get("code")).contains("STOCK_LOT_BALANCES", "SERIAL_LOT_UNITS");
        return lines.stream()
                .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                .map(l -> l.get("code") + " " + l.get("scope") + " " + l.get("source") + " vs " + l.get("ledger"))
                .toList();
    }

    /** The newest migration there is. */
    private String newestVersion() {
        return Arrays.stream(Flyway.configure()
                        .dataSource(testDatabase().owner())
                        .locations("classpath:db/migration")
                        .load()
                        .info()
                        .all())
                .map(MigrationInfo::getVersion)
                .filter(v -> v != null)
                .max(Comparator.naturalOrder())
                .orElseThrow()
                .getVersion();
    }

    /** The newest migration before V117 that exists (V115 and V116 merge before this one). */
    private String versionBeforeV117() {
        var all = Flyway.configure()
                .dataSource(testDatabase().owner())
                .locations("classpath:db/migration")
                .load()
                .info()
                .all();
        return Arrays.stream(all)
                .map(MigrationInfo::getVersion)
                .filter(v -> v != null && v.compareTo(MigrationVersion.fromVersion("117")) < 0)
                .max(Comparator.naturalOrder())
                .orElseThrow()
                .getVersion();
    }
}
