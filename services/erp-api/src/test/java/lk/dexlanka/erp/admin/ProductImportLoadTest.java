package lk.dexlanka.erp.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V105 load evidence: 10,000 product rows (every tenth with an opening lot) as an XLSX workbook, validated and imported
 * as a chunked background job with the production chunk size on the embedded PostgreSQL. Skipped in the normal suite;
 * run it with
 *
 * <pre>node scripts/maven.mjs -f services/erp-api/pom.xml test -Dtest=ProductImportLoadTest -Derp.importLoad=true</pre>
 *
 * <p>It prints the timings and heap use that {@code docs/VERIFICATION.md} records.
 */
@EnabledIfSystemProperty(named = "erp.importLoad", matches = "true")
class ProductImportLoadTest extends AdminTestSupport {
    static final int ROWS = 10_000;
    static final int OPENING_EVERY = 10;

    @Autowired
    ImportJobService jobs;

    @Test
    void importsTenThousandProductsWithOpeningLots() throws Exception {
        update("INSERT INTO item_categories(id,tenant_id,name) VALUES(?,?,'Cakes')", id(), t);
        var headers = List.of(
                "sku",
                "name",
                "uom",
                "category",
                "barcode",
                "standard_cost",
                "selling_price",
                "opening_quantity",
                "warehouse_code");
        var csv = ProductImportJobTest.products(ROWS, OPENING_EVERY, "Cakes").split("\n");
        var rows = new java.util.ArrayList<List<String>>();
        for (int i = 1; i < csv.length; i++) rows.add(List.of(csv[i].split(",", -1)));
        byte[] workbook = XlsxWriter.workbook("Products", headers, rows, Set.of("sku", "barcode"));
        String content = Base64.getEncoder().encodeToString(workbook);
        var upload = new AdminCommands.ImportUpload("catalogue.xlsx", content, "XLSX", null, null, null);
        var memory = ManagementFactory.getMemoryMXBean();
        System.gc();
        long heapBefore = memory.getHeapMemoryUsage().getUsed();

        long t0 = System.nanoTime();
        var validation = json(command(admin, "/api/admin/import-jobs/products/validate", upload)
                .andExpect(status().isOk()));
        long t1 = System.nanoTime();
        assertThat(validation.get("validRows")).isEqualTo(ROWS);
        var started =
                json(command(admin, "/api/admin/import-jobs/products", upload).andExpect(status().isOk()));
        long t2 = System.nanoTime();
        String id = started.get("id").toString();
        long peak = 0;
        int chunks = 0;
        long slowest = 0;
        while (!Set.of("COMPLETED", "COMPLETED_WITH_ERRORS")
                .contains(row("SELECT status FROM import_jobs WHERE id=?", id).get("status"))) {
            long c0 = System.nanoTime();
            jobs.processChunk(t, id);
            slowest = Math.max(slowest, System.nanoTime() - c0);
            chunks++;
            peak = Math.max(peak, memory.getHeapMemoryUsage().getUsed());
        }
        long t3 = System.nanoTime();

        var job = json(query(admin, "/api/admin/import-jobs/" + id));
        assertThat(job).containsEntry("status", "COMPLETED").containsEntry("imported_rows", ROWS);
        String number = job.get("number").toString();
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(ROWS);
        assertThat(count("SELECT COUNT(*) FROM item_barcodes WHERE tenant_id=?", t))
                .isEqualTo(ROWS);
        assertThat(count("SELECT COUNT(*) FROM pos_price_entries WHERE tenant_id=?", t))
                .isEqualTo(ROWS);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND source_id=?", t, number))
                .isEqualTo(ROWS / OPENING_EVERY);
        BigDecimal expected = ProductImportJobTest.openingValue(ROWS, OPENING_EVERY);
        assertThat(decimal("SELECT SUM(value_delta) FROM stock_ledger WHERE tenant_id=? AND reference=?", t, number))
                .isEqualByComparingTo(expected);
        assertThat(decimal(
                        "SELECT SUM(l.debit)-SUM(l.credit) FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id WHERE e.tenant_id=? AND e.reference=?",
                        t,
                        number))
                .isEqualByComparingTo("0");
        assertThat(new BigDecimal(job.get("opening_value").toString())).isEqualByComparingTo(expected);

        System.out.printf(
                "V105 LOAD: rows=%d xlsxBytes=%d validate=%.1fs start=%.1fs import=%.1fs chunks=%d slowestChunk=%.2fs"
                        + " heapBefore=%dMB peakHeap=%dMB maxHeap=%dMB%n",
                ROWS,
                workbook.length,
                (t1 - t0) / 1e9,
                (t2 - t1) / 1e9,
                (t3 - t2) / 1e9,
                chunks,
                slowest / 1e9,
                heapBefore >> 20,
                peak >> 20,
                memory.getHeapMemoryUsage().getMax() >> 20);
    }
}
