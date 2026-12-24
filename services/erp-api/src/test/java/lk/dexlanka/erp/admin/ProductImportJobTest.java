package lk.dexlanka.erp.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.jobs.BackgroundJobTestWorker;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V105 product intake (Bakery POS Phase 2, P0.5a–c): inspect and column mapping, row validation (duplicates in the file
 * and against existing records, unit and category lookups, number formats), XLSX and CSV templates, the chunked
 * background import on the V86 job queue (items, barcodes, POS prices, variants and opening lots through the existing
 * opening-stock posting), crash and retry idempotency, the failed-row export, cancel, permissions and tenant isolation.
 */
class ProductImportJobTest extends AdminTestSupport {
    @Autowired
    ImportJobService jobs;

    @Autowired
    ImportJobHandler handler;

    @Autowired
    BackgroundJobQueue queue;

    @BeforeEach
    void smallChunks() {
        jobs.chunkSize(100);
        // The tests below rely on whole chunks of rows, however slow the machine is.
        jobs.chunkTime(Duration.ofMinutes(10));
    }

    @AfterEach
    void defaults() {
        jobs.chunkSize(ImportJobService.DEFAULT_CHUNK);
        jobs.chunkTime(ImportJobService.DEFAULT_CHUNK_TIME);
        jobs.beforeRow(null);
    }

    // ------------------------------------------------------------------ helpers

    /** The job worker runs a chunk in the job's workspace (MB-1c). */
    void processChunk(String tenant, String job) {
        TenantContext.run(tenant, () -> jobs.processChunk(tenant, job));
    }

    static AdminCommands.ImportUpload file(String name, String content) {
        return new AdminCommands.ImportUpload(name, content, null, null, null, null);
    }

    static AdminCommands.ImportUpload accepting(String name, String content) {
        return new AdminCommands.ImportUpload(name, content, null, null, null, true);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }

    String category(String name) {
        String id = id();
        update("INSERT INTO item_categories(id,tenant_id,name) VALUES(?,?,?)", id, t, name);
        return id;
    }

    Map<String, Object> validate(AdminCommands.ImportUpload f) throws Exception {
        return json(
                command(admin, "/api/admin/import-jobs/products/validate", f).andExpect(status().isOk()));
    }

    Map<String, Object> start(AdminCommands.ImportUpload f) throws Exception {
        return json(command(admin, "/api/admin/import-jobs/products", f).andExpect(status().isOk()));
    }

    Map<String, Object> job(String id) throws Exception {
        return json(query(admin, "/api/admin/import-jobs/" + id).andExpect(status().isOk()));
    }

    String jobStatus(String id) {
        return row("SELECT status FROM import_jobs WHERE id=?", id)
                .get("status")
                .toString();
    }

    boolean finished(String id) {
        return Set.of("COMPLETED", "COMPLETED_WITH_ERRORS", "CANCELLED").contains(jobStatus(id));
    }

    /** Runs chunks directly (one transaction each) until the job has finished. */
    void drain(String id) {
        for (int i = 0; i < 1000 && !finished(id); i++) processChunk(t, id);
        assertThat(finished(id)).as("import finished").isTrue();
    }

    /** Runs the job through the V86 queue and worker until it has finished. */
    void work(String id) throws InterruptedException {
        long until = System.currentTimeMillis() + 120_000;
        while (!finished(id) && System.currentTimeMillis() < until) {
            update(
                    "UPDATE background_jobs SET next_action_at=now() WHERE tenant_id=? AND kind=? AND status='QUEUED'",
                    t,
                    ImportJobService.JOB_KIND);
            BackgroundJobTestWorker.poll(queue, handler);
            if (!finished(id)) Thread.sleep(20);
        }
        assertThat(finished(id)).as("import finished").isTrue();
    }

    /** {@code n} products with SKUs and barcodes that start with 0; every {@code openingEvery}-th has opening stock. */
    static String products(int n, int openingEvery, String category) {
        var csv = new StringBuilder(
                "sku,name,uom,category,barcode,standard_cost,selling_price,opening_quantity,warehouse_code\n");
        for (int i = 0; i < n; i++) {
            int cost = 100 + i % 50;
            boolean opening = openingEvery > 0 && i % openingEvery == 0;
            csv.append(String.format("%07d", i + 1))
                    .append(",Product ")
                    .append(i + 1)
                    .append(",pcs,")
                    .append(category)
                    .append(',')
                    .append("0479")
                    .append(String.format("%09d", i))
                    .append(',')
                    .append(cost)
                    .append(".00,")
                    .append(cost + 50)
                    .append(".50,")
                    .append(opening ? String.valueOf(i % 7 + 1) : "")
                    .append(',')
                    .append(opening ? "FG" : "")
                    .append('\n');
        }
        return csv.toString();
    }

    static BigDecimal openingValue(int n, int openingEvery) {
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < n; i += openingEvery)
            total = total.add(BigDecimal.valueOf((long) (100 + i % 50) * (i % 7 + 1)));
        return total;
    }

    BigDecimal journal(String reference, String account, String side) {
        return decimal(
                "SELECT COALESCE(SUM(l." + side
                        + "),0) FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id WHERE e.tenant_id=? AND e.reference=? AND l.account=?",
                t,
                reference,
                account);
    }

    BigDecimal ledger(String reference) {
        return decimal(
                "SELECT COALESCE(SUM(value_delta),0) FROM stock_ledger WHERE tenant_id=? AND reference=?",
                t,
                reference);
    }

    void consistent(String id) {
        consistent(id, 0);
    }

    /** Items, lots, ledger and journals agree with the job's counters (also after a crash). */
    void consistent(String id, int otherItems) {
        var job = row("SELECT * FROM import_jobs WHERE id=?", id);
        String number = job.get("number").toString();
        long imported = count("SELECT COUNT(*) FROM import_job_rows WHERE job_id=? AND status='IMPORTED'", id);
        assertThat(((Number) job.get("imported_rows")).longValue()).isEqualTo(imported);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(imported + otherItems);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t))
                .isEqualTo(count("SELECT COUNT(DISTINCT lower(sku)) FROM items WHERE tenant_id=?", t));
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND source_id=?", t, number))
                .isEqualTo(count(
                        "SELECT COUNT(*) FROM import_job_rows WHERE job_id=? AND status='IMPORTED' AND result->>'lot_id' IS NOT NULL",
                        id));
        BigDecimal value = new BigDecimal(job.get("opening_value").toString());
        assertThat(ledger(number)).isEqualByComparingTo(value);
        assertThat(journal(number, "FG_INVENTORY", "debit")).isEqualByComparingTo(value);
        assertThat(journal(number, "OPENING_EQUITY", "credit")).isEqualByComparingTo(value);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void validationReportsEveryRowProblemAndPostsNothing() throws Exception {
        category("Cakes");
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost) VALUES(?,?,'0099','Old','FINISHED_GOOD','pcs',1)",
                id(),
                t);
        String item = row("SELECT id FROM items WHERE tenant_id=? AND sku='0099'", t)
                .get("id")
                .toString();
        update("INSERT INTO item_barcodes(id,tenant_id,item_id,barcode) VALUES(?,?,?,'0000777')", id(), t, item);
        update(
                "INSERT INTO item_templates(id,tenant_id,code,name,type,uom,attributes) VALUES(?,?,'CAKE','Cake','FINISHED_GOOD','pcs',?::jsonb)",
                id(),
                t,
                "[{\"name\":\"Size\",\"values\":[\"Small\",\"Large\"]}]");
        String file = """
                sku,name,uom,category,barcode,standard_cost,selling_price,tax_code,opening_quantity,warehouse_code,expiry_date,variant_family,variant_values
                0012,Cup cake,pcs,Cakes,0479000000011,50,80.50,,3,FG,2020-01-01,,
                0012,Duplicate,pcs,Cakes,,50,80,,,,,,
                0099,Exists,pcs,Cakes,,1,2,,,,,,
                0013,Barcode taken,pcs,Cakes,0000777,1,2,,,,,,
                0014,Bad unit,crate,Cakes,,1,2,,,,,,
                0015,Bad category,pcs,Party,,1,2,,,,,,
                0016,Bad price,pcs,Cakes,,1,2.345,,,,,,
                0017,Bad quantity,pcs,Cakes,,1,2,,1.5,FG,,,
                0018,No warehouse,pcs,Cakes,,1,2,,4,,,,
                0019,Bad tax,pcs,Cakes,,1,2,VAT99,,,,,
                0020,Large cake,,,,900,1200,,,,,CAKE,size=large
                0021,Odd cake,,,,900,1200,,,,,CAKE,Size=Huge
                ,No SKU,pcs,Cakes,,1,2,,,,,,
                """;
        var result = validate(file("products.csv", file));
        assertThat(result.get("rows")).isEqualTo(13);
        assertThat(result.get("validRows")).isEqualTo(2);
        assertThat(result.get("valid")).isEqualTo(false);
        var errors = list(result, "errors").stream()
                .map(e -> e.get("row") + " " + e.get("column") + " " + e.get("message"))
                .toList();
        assertThat(errors)
                .contains(
                        "3 sku SKU 0012 appears more than once (first on row 2)",
                        "4 sku SKU 0099 already exists",
                        "5 barcode Barcode 0000777 is already assigned to SKU 0099",
                        "6 uom No unit crate; add it under Item master → Units first",
                        "7 category No category named Party; add it under Item master → Categories first",
                        "8 selling_price Use at most 2 decimal places for a price",
                        "9 opening_quantity Quantities in pcs must be whole numbers",
                        "10 warehouse_code Required with an opening quantity",
                        "11 tax_code No tax code VAT99",
                        "13 variant_values Size must be one of Small, Large",
                        "14 sku Required");
        assertThat(list(result, "warnings"))
                .extracting(w -> w.get("row") + " " + w.get("message"))
                .contains("2 This lot has already expired");
        assertThat(list(result, "preview"))
                .extracting(p -> p.get("sku") + "|" + p.get("variant"))
                .containsExactly("0012|null", "0020|CAKE · Large");
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) result.get("summary");
        assertThat(summary).containsEntry("openingLots", 1).containsEntry("variants", 1);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM import_jobs WHERE tenant_id=?", t))
                .isZero();

        // File-level problems are reported as a single error; products are not a V8 validate/commit type.
        assertThat(list(validate(file("x.csv", "name\nCake\n")), "errors"))
                .extracting(e -> e.get("message"))
                .containsExactly("Missing required column(s): sku");
        command(admin, "/api/admin/imports/products/validate", new AdminCommands.ImportFile("x.csv", "sku,name\n1,A\n"))
                .andExpect(status().isNotFound());
        // Starting needs every row valid unless errors are accepted.
        command(admin, "/api/admin/import-jobs/products", file("products.csv", file))
                .andExpect(status().isConflict());
    }

    @Test
    void inspectSuggestsColumnsAndTheMappingRenamesThem() throws Exception {
        category("Cakes");
        String file = """
                Item Code,Product Name,Retail Price,Bar Code,Qty,Store,Group,Notes
                00421,Birthday candles,150,04790000421,12,FG,Cakes,ignore me
                """;
        var inspect = json(command(admin, "/api/admin/imports/products/inspect", file("legacy.csv", file))
                .andExpect(status().isOk()));
        assertThat(list(inspect, "headers"))
                .extracting(h -> h.get("source") + "→" + h.get("suggested"))
                .containsExactly(
                        "Item Code→sku",
                        "Product Name→name",
                        "Retail Price→selling_price",
                        "Bar Code→barcode",
                        "Qty→opening_quantity",
                        "Store→warehouse_code",
                        "Group→category",
                        "Notes→description");
        assertThat(list(inspect, "headers").getFirst().get("samples")).isEqualTo(List.of("00421"));

        // Without a mapping the headers are unknown; with it the row is valid and keeps its leading zeros.
        assertThat(list(validate(file("legacy.csv", file)), "errors")
                        .getFirst()
                        .get("message")
                        .toString())
                .startsWith("Missing required column(s): sku, name");
        var mapping = new LinkedHashMap<String, String>();
        for (var h : list(inspect, "headers"))
            mapping.put(h.get("source").toString(), h.get("suggested").toString());
        mapping.put("Notes", "");
        var mapped = new AdminCommands.ImportUpload("legacy.csv", file, "CSV", null, mapping, null);
        var result = validate(mapped);
        assertThat(result.get("valid")).isEqualTo(true);
        assertThat(list(result, "preview").getFirst())
                .containsEntry("sku", "00421")
                .containsEntry("barcode", "04790000421");
        // Two columns mapped to one name are refused.
        mapping.put("Notes", "name");
        assertThat(list(
                                validate(
                                        new AdminCommands.ImportUpload("legacy.csv", file, "CSV", null, mapping, null)),
                                "errors")
                        .getFirst()
                        .get("message"))
                .isEqualTo("Two columns are mapped to 'name'; map each column once");

        // Cells pasted from a spreadsheet are tab separated.
        String pasted = "sku\tname\tcategory\n000777\tGift bag\tCakes\n";
        var paste = validate(new AdminCommands.ImportUpload("Pasted cells", pasted, "PASTE", null, null, null));
        assertThat(paste.get("valid")).isEqualTo(true);
        assertThat(list(paste, "preview").getFirst()).containsEntry("sku", "000777");

        // A workbook whose SKU is a number cell imports but warns that leading zeros may be lost.
        byte[] book = XlsxWriter.workbook(
                "Sheet1",
                List.of("sku", "name"),
                List.of(List.of("421", "Candles"), List.of("0422", "Cake")),
                Set.of());
        var xlsx = validate(new AdminCommands.ImportUpload(
                "book.xlsx", Base64.getEncoder().encodeToString(book), null, null, null, null));
        assertThat(xlsx.get("valid")).isEqualTo(true);
        assertThat(xlsx.get("format")).isEqualTo("XLSX");
        assertThat(list(xlsx, "warnings"))
                .extracting(w -> w.get("row") + " " + w.get("column"))
                .containsExactly("2 sku");
        assertThat(list(xlsx, "preview")).extracting(p -> p.get("sku")).containsExactly("421", "0422");
    }

    @Test
    void templatesDownloadAsCsvAndXlsxAndRoundTrip() throws Exception {
        category("Cakes");
        var csv = mvc.perform(get("/api/admin/imports/products/template").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"products-template.csv\""))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).contains("sku,name,type,uom,category").contains("0012345");
        byte[] xlsx = mvc.perform(
                        get("/api/admin/imports/products/template?format=xlsx").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"products-template.xlsx\""))
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
        var result = validate(new AdminCommands.ImportUpload(
                "products-template.xlsx", Base64.getEncoder().encodeToString(xlsx), "XLSX", null, null, null));
        assertThat(result.get("valid")).as(result.toString()).isEqualTo(true);
        assertThat(list(result, "warnings")).isEmpty();
        assertThat(list(result, "preview").getFirst())
                .containsEntry("sku", "0012345")
                .containsEntry("barcode", "04791234567893");
        var textResult = validate(file("products-template.csv", csv));
        assertThat(textResult.get("valid")).isEqualTo(true);

        // Every import type has an XLSX template; a V8 type validates and commits a workbook too.
        for (String kind : List.of("items", "partners", "opening-stock"))
            mvc.perform(get("/api/admin/imports/" + kind + "/template?format=xlsx")
                            .with(as(admin)))
                    .andExpect(status().isOk());
        byte[] items = XlsxWriter.workbook(
                "Items",
                List.of("Item Code", "name", "type", "uom", "standard_cost"),
                List.of(List.of("000123", "Flour", "RAW_MATERIAL", "kg", "180")),
                Set.of("Item Code"));
        var body = new AdminCommands.ImportFile(
                "items.xlsx", Base64.getEncoder().encodeToString(items), "XLSX", null, Map.of("Item Code", "sku"));
        var preview =
                json(command(admin, "/api/admin/imports/items/validate", body).andExpect(status().isOk()));
        assertThat(preview.get("valid")).isEqualTo(true);
        command(admin, "/api/admin/imports/items/commit", body).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku='000123'", t))
                .isEqualTo(1);
    }

    @Test
    void chunkedImportCreatesItemsBarcodesPricesVariantsAndOpeningLots() throws Exception {
        category("Cakes");
        update(
                "INSERT INTO item_templates(id,tenant_id,code,name,type,uom,attributes) VALUES(?,?,'CAKE','Cake','FINISHED_GOOD','pcs',?::jsonb)",
                id(),
                t,
                "[{\"name\":\"Size\",\"values\":[\"Small\",\"Large\"]}]");
        var variantFile = "sku,name,variant_family,variant_values,standard_cost,selling_price\n"
                + "V-S,Small cake,CAKE,Size=Small,500,800\nV-L,Large cake,CAKE,Size=Large,900,1400\n";
        var started = start(file("catalogue.csv", products(450, 5, "Cakes")));
        String id = started.get("id").toString();
        assertThat(started)
                .containsEntry("status", "QUEUED")
                .containsEntry("total_rows", 450)
                .containsEntry("duplicate", false);
        work(id);
        var done = job(id);
        assertThat(done)
                .containsEntry("status", "COMPLETED")
                .containsEntry("imported_rows", 450)
                .containsEntry("failed_rows", 0)
                .containsEntry("progress", 100)
                .containsEntry("stalled", false);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(450);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku='0000001' AND type='FINISHED_GOOD'", t))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM item_barcodes WHERE tenant_id=? AND barcode LIKE '0479%'", t))
                .isEqualTo(450);
        assertThat(count("SELECT COUNT(*) FROM pos_price_entries WHERE tenant_id=? AND kind='ITEM'", t))
                .isEqualTo(450);
        assertThat(decimal(
                        "SELECT p.price FROM pos_price_entries p JOIN items i ON i.tenant_id=p.tenant_id AND i.id=p.item_id WHERE p.tenant_id=? AND i.sku='0000002'",
                        t))
                .isEqualByComparingTo("151.50");
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND source_id=?", t, done.get("number")))
                .isEqualTo(90);
        assertThat(new BigDecimal(done.get("opening_value").toString())).isEqualByComparingTo(openingValue(450, 5));
        consistent(id);
        // One journal per chunk with opening stock, all balanced against opening equity.
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference=?",
                        t,
                        done.get("number")))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('IMPORT_JOB_STARTED','IMPORT_JOB_FINISHED') AND reference=?",
                        t,
                        done.get("number")))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_CREATED'", t))
                .isEqualTo(450);

        // Variants through the variant family, with their prices.
        var variants = start(file("variants.csv", variantFile));
        drain(variants.get("id").toString());
        assertThat(job(variants.get("id").toString())).containsEntry("status", "COMPLETED");
        assertThat(rows(
                        "SELECT sku,variant_label FROM items WHERE tenant_id=? AND template_id IS NOT NULL ORDER BY sku",
                        t))
                .extracting(r -> r.get("sku") + " " + r.get("variant_label"))
                .containsExactly("V-L Large", "V-S Small");

        // History, keyset paged.
        var first = json(query(admin, "/api/admin/import-jobs?limit=1").andExpect(status().isOk()));
        assertThat(list(first, "items")).extracting(j -> j.get("id")).containsExactly(variants.get("id"));
        var second = json(query(admin, "/api/admin/import-jobs?limit=1&before=" + first.get("next")));
        assertThat(list(second, "items")).extracting(j -> j.get("id")).containsExactly(id);
        assertThat(second.get("next")).isEqualTo("");
    }

    @Test
    void aChunkStopsTakingRowsWhenItsTimeIsUpAndTheRestFollowInLaterChunks() throws Exception {
        category("Cakes");
        jobs.chunkTime(Duration.ZERO);
        var started = start(file("slow.csv", products(5, 1, "Cakes")));
        String id = started.get("id").toString();
        drain(id);
        // One row a chunk, whoever ran it (this thread or the scheduled worker), and nothing left out or repeated.
        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("imported_rows", 5);
        assertThat(row("SELECT chunks FROM import_jobs WHERE id=?", id)).containsEntry("chunks", 5);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(5);
        consistent(id);
    }

    @Test
    void aCrashMidChunkRollsBackTheChunkAndRetriesNeverDuplicate() throws Exception {
        category("Cakes");
        var started = start(file("crash.csv", products(300, 1, "Cakes")));
        String id = started.get("id").toString();
        String number = started.get("number").toString();
        // A crash in the middle of the second chunk (rows 102-201) rolls back that whole chunk: no items, lots or
        // journals of it. (The scheduled worker may run the first chunk; it would crash in the second one too.)
        jobs.beforeRow((job, line) -> {
            if (job.equals(id) && line >= 160) throw new IllegalStateException("simulated crash");
        });
        try {
            processChunk(t, id);
        } catch (IllegalStateException alreadyAtTheSecondChunk) {
            // the first chunk was run by the scheduled worker
        }
        assertThatThrownBy(() -> processChunk(t, id)).hasMessage("simulated crash");
        assertThat(job(id)).containsEntry("imported_rows", 100);
        assertThat(row("SELECT status FROM import_job_rows WHERE job_id=? AND line=150", id))
                .containsEntry("status", "PENDING");
        consistent(id);

        // The V86 worker: the failing attempt is recorded and the next attempt completes the import.
        var once = new AtomicBoolean(true);
        jobs.beforeRow((job, line) -> {
            if (job.equals(id) && line == 260 && once.getAndSet(false)) throw new IllegalStateException("crash once");
        });
        work(id);
        assertThat(count(
                        "SELECT COUNT(*) FROM background_job_runs r JOIN background_jobs b ON b.id=r.job_id WHERE b.tenant_id=? AND r.outcome='FAILED'",
                        t))
                .isGreaterThanOrEqualTo(1);
        consistent(id);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(300);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND source_id=?", t, number))
                .isEqualTo(300);
        assertThat(ledger(number)).isEqualByComparingTo(openingValue(300, 1));

        // Running more chunks after completion changes nothing; imported rows can never be processed again.
        processChunk(t, id);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(300);
        assertThatThrownBy(() ->
                        update("UPDATE import_job_rows SET status='PENDING',result=NULL WHERE job_id=? AND line=2", id))
                .hasMessageContaining("An imported row cannot be changed or processed again");
    }

    @Test
    void failedRowsAreKeptExportedAndRetriedAlone() throws Exception {
        category("Cakes");
        String seasonal = category("Seasonal");
        String file = """
                sku,name,category,barcode,standard_cost,selling_price,opening_quantity,warehouse_code
                01,Bread,Cakes,,10,20,5,FG
                02,Bun,Cakes,,=1,20,,
                03,Party hat,Party,,10,20,,
                04,Easter egg,Seasonal,,10,20,2,FG
                05,Xmas cake,Seasonal,,-bad,20,,
                06,Gift box,Cakes,0555,10,20,3,FG
                """;
        // Rows 3, 4 and 6 have validation errors: refused unless accepted.
        command(admin, "/api/admin/import-jobs/products", file("party.csv", file))
                .andExpect(status().isConflict());
        var started = start(accepting("party.csv", file));
        String id = started.get("id").toString();
        assertThat(started).containsEntry("failed_rows", 3);
        // Rows 5 and 7 validated, but fail while importing: the category is deactivated, and the barcode is taken
        // after validation (the item of row 7 is created, then rolled back to the row's savepoint).
        update("UPDATE item_categories SET active=false WHERE id=?", seasonal);
        String taken = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost) VALUES(?,?,'X-1','Other','FINISHED_GOOD','pcs',1)",
                taken,
                t);
        update("INSERT INTO item_barcodes(id,tenant_id,item_id,barcode) VALUES(?,?,?,'0555')", id(), t, taken);
        drain(id);
        var done = job(id);
        assertThat(done)
                .containsEntry("status", "COMPLETED_WITH_ERRORS")
                .containsEntry("imported_rows", 1)
                .containsEntry("failed_rows", 5);
        assertThat(list(done, "errors"))
                .extracting(e -> e.get("row") + " " + e.get("column") + " " + e.get("message"))
                .containsExactly(
                        "3 standard_cost Enter a number, e.g. 1250.50",
                        "4 category No category named Party; add it under Item master → Categories first",
                        "5 category Category Seasonal is inactive",
                        "6 standard_cost Enter a number, e.g. 1250.50",
                        "7 null Barcode 0555 is already assigned to SKU X-1");
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku='06'", t))
                .isZero();
        consistent(id, 1);

        String csv = mvc.perform(
                        get("/api/admin/import-jobs/" + id + "/failed-rows").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string(
                                "Content-Disposition",
                                "attachment; filename=\""
                                        + done.get("number").toString().toLowerCase() + "-failed-rows.csv\""))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        var lines = csv.replace("﻿", "").split("\r\n");
        assertThat(lines[0])
                .isEqualTo(
                        "\"source_row\",\"sku\",\"name\",\"category\",\"barcode\",\"standard_cost\",\"selling_price\",\"opening_quantity\",\"warehouse_code\",\"import_error\"");
        assertThat(lines).hasSize(6);
        // A formula-like cell is neutralized; the code keeps its leading zero.
        assertThat(lines[1]).startsWith("\"3\",\"02\",\"Bun\",\"Cakes\",\"\",\"'=1\"");
        assertThat(csv).contains("\"Category Seasonal is inactive\"");

        // Fix the cause outside the file and retry: only the failed rows run again.
        category("Party");
        update("UPDATE item_categories SET active=true WHERE id=?", seasonal);
        String key = "retry-" + id.substring(0, 8);
        var retried = json(command(admin, "/api/admin/import-jobs/" + id + "/retry", Map.of(), key)
                .andExpect(status().isOk()));
        assertThat(retried).containsEntry("status", "QUEUED").containsEntry("retries", 1);
        // Replaying the same retry returns the stored result and queues nothing new.
        assertThat(json(command(admin, "/api/admin/import-jobs/" + id + "/retry", Map.of(), key))
                        .get("id"))
                .isEqualTo(id);
        drain(id);
        var again = job(id);
        // Rows 4 and 5 now import; rows 3 and 6 still have bad numbers and row 7 a taken barcode. Row 2 ran once.
        assertThat(again)
                .containsEntry("status", "COMPLETED_WITH_ERRORS")
                .containsEntry("imported_rows", 3)
                .containsEntry("failed_rows", 3);
        assertThat(count("SELECT attempts FROM import_job_rows WHERE job_id=? AND line=2", id))
                .isEqualTo(1);
        assertThat(count("SELECT attempts FROM import_job_rows WHERE job_id=? AND line=5", id))
                .isEqualTo(2);
        consistent(id, 1);
    }

    @Test
    void cancelStopsPendingRowsKeepsImportedOnesAndRetryResumes() throws Exception {
        category("Cakes");
        var started = start(file("cancel.csv", products(300, 3, "Cakes")));
        String id = started.get("id").toString();
        processChunk(t, id);
        var cancelled = json(command(admin, "/api/admin/import-jobs/" + id + "/cancel", Map.of())
                .andExpect(status().isOk()));
        int imported = ((Number) cancelled.get("imported_rows")).intValue();
        assertThat(imported).isGreaterThanOrEqualTo(100);
        assertThat(cancelled)
                .containsEntry("status", "CANCELLED")
                .containsEntry("cancelled_rows", 300 - imported)
                .containsEntry("cancelled_by", "ADMIN");
        processChunk(t, id);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", t)).isEqualTo(imported);
        consistent(id);
        command(admin, "/api/admin/import-jobs/" + id + "/cancel", Map.of()).andExpect(status().isConflict());
        String csv = mvc.perform(
                        get("/api/admin/import-jobs/" + id + "/failed-rows").with(as(admin)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv.split("\r\n")).hasSize(1 + 300 - imported);
        assertThat(csv).contains("Not imported: the import was cancelled");

        json(command(admin, "/api/admin/import-jobs/" + id + "/retry", Map.of()).andExpect(status().isOk()));
        drain(id);
        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("imported_rows", 300);
        consistent(id);
        command(admin, "/api/admin/import-jobs/" + id + "/retry", Map.of()).andExpect(status().isConflict());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('IMPORT_JOB_CANCELLED','IMPORT_JOB_RETRIED')",
                        t))
                .isEqualTo(2);
    }

    @Test
    void startIsIdempotentAndTheSameFileStartsOnce() throws Exception {
        category("Cakes");
        var f = file("once.csv", products(3, 0, "Cakes"));
        var first = json(command(admin, "/api/admin/import-jobs/products", f, "start-key-0001")
                .andExpect(status().isOk()));
        var replay = json(command(admin, "/api/admin/import-jobs/products", f, "start-key-0001")
                .andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(first.get("id"));
        var again = json(command(admin, "/api/admin/import-jobs/products", f, "start-key-0002")
                .andExpect(status().isOk()));
        assertThat(again).containsEntry("id", first.get("id")).containsEntry("duplicate", true);
        command(admin, "/api/admin/import-jobs/products", file("other.csv", products(4, 0, "Cakes")), "start-key-0001")
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM import_jobs WHERE tenant_id=?", t))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM background_jobs WHERE tenant_id=?", t))
                .isEqualTo(1);
        // The validation of the same file says it was already started.
        assertThat(validate(f).get("alreadyImported")).isNotNull();
    }

    @Test
    void permissionsAndTenantIsolation() throws Exception {
        category("Cakes");
        var started = start(file("mine.csv", products(2, 0, "Cakes")));
        String id = started.get("id").toString();
        var f = file("x.csv", "sku,name\n1,A\n");
        for (var actor : List.of(planner, warehouse)) {
            command(actor, "/api/admin/imports/products/inspect", f).andExpect(status().isForbidden());
            command(actor, "/api/admin/import-jobs/products/validate", f).andExpect(status().isForbidden());
            command(actor, "/api/admin/import-jobs/products", f).andExpect(status().isForbidden());
            query(actor, "/api/admin/import-jobs").andExpect(status().isForbidden());
            query(actor, "/api/admin/import-jobs/" + id).andExpect(status().isForbidden());
            query(actor, "/api/admin/import-jobs/" + id + "/failed-rows").andExpect(status().isForbidden());
            command(actor, "/api/admin/import-jobs/" + id + "/cancel", Map.of()).andExpect(status().isForbidden());
            command(actor, "/api/admin/import-jobs/" + id + "/retry", Map.of()).andExpect(status().isForbidden());
            query(actor, "/api/admin/imports/products/template?format=xlsx").andExpect(status().isForbidden());
        }
        var other = createTenant("Other");
        var otherAdmin = createUser(other.id(), "ADMIN");
        query(otherAdmin, "/api/admin/import-jobs/" + id).andExpect(status().isNotFound());
        query(otherAdmin, "/api/admin/import-jobs/" + id + "/failed-rows").andExpect(status().isNotFound());
        command(otherAdmin, "/api/admin/import-jobs/" + id + "/cancel", Map.of())
                .andExpect(status().isNotFound());
        command(otherAdmin, "/api/admin/import-jobs/" + id + "/retry", Map.of()).andExpect(status().isNotFound());
        assertThat(list(json(query(otherAdmin, "/api/admin/import-jobs")), "items"))
                .isEmpty();
        // A chunk for the wrong workspace does nothing.
        processChunk(other.id(), id);
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", other.id()))
                .isZero();
        // The other workspace can import the same file for itself.
        update("INSERT INTO item_categories(id,tenant_id,name) VALUES(?,?,'Cakes')", id(), other.id());
        command(otherAdmin, "/api/admin/import-jobs/products", file("mine.csv", products(2, 0, "Cakes")))
                .andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM import_jobs WHERE tenant_id=?", other.id()))
                .isEqualTo(1);

        // An administrator who loses the role before the chunks run imports nothing; the rows fail with the reason.
        // (The hook keeps the scheduled worker from running the new job before the role changes.)
        var hold = new AtomicBoolean(true);
        jobs.beforeRow((job, line) -> {
            if (hold.get() && !job.equals(id)) throw new IllegalStateException("not yet");
        });
        var former = createUser(t, "ADMIN");
        var demoted = json(command(
                        former,
                        "/api/admin/import-jobs/products",
                        file("late.csv", "sku,name\nL-1,A\nL-2,B\nL-3,C\nL-4,D\nL-5,E\n"))
                .andExpect(status().isOk()));
        String late = demoted.get("id").toString();
        update("UPDATE users SET role='PLANNER' WHERE id=?", former.id());
        hold.set(false);
        drain(late);
        assertThat(row("SELECT status,failed_rows,imported_rows FROM import_jobs WHERE id=?", late))
                .containsEntry("status", "COMPLETED_WITH_ERRORS")
                .containsEntry("failed_rows", 5)
                .containsEntry("imported_rows", 0);
        assertThat(count(
                        "SELECT COUNT(*) FROM import_job_rows WHERE job_id=? AND error_message LIKE 'The administrator who requested%'",
                        late))
                .isEqualTo(5);
    }

    @Test
    void validatesAndImportsRetailTypesFieldsAndStockRules() throws Exception {
        String supplier = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Candles Ltd','SUPPLIER')", supplier, t);
        update(
                "INSERT INTO item_templates(id,tenant_id,code,name,type,uom,attributes) VALUES(?,?,'FILES','Files','DIGITAL','pcs',?::jsonb)",
                id(),
                t,
                "[{\"name\":\"Tier\",\"values\":[\"Standard\",\"Premium\"]}]");
        String csv = """
                sku,name,type,variant_family,variant_values,opening_quantity,warehouse_code,reorder_level,reorder_quantity,brand,primary_supplier_id,supplier_sku,storage_condition,reorder_point,sold_at_pos,purchasable
                TRADE,Candles,TRADING_GOOD,,,3,FG,1,2,Maker,%s,00129,CHILLED,2,FALSE,TRUE
                DIGITAL,Download,,FILES,Tier=Standard,,,,,Digital brand,,,AMBIENT,,TRUE,FALSE
                SERVICE,Gift wrap,SERVICE,,,5,FG,1,2,,,,,0,,
                INVALID,Download with stock,,FILES,Tier=Premium,1,FG,,,,,,,,,
                KIT,Gifts,KIT,,,,,,,,unavailable,009,,,YES,TRUE
                """.formatted(supplier);
        var preview = validate(file("retail.csv", csv));
        assertThat(preview).containsEntry("validRows", 2).containsEntry("errorRows", 3);
        assertThat(list(preview, "errors"))
                .extracting(e -> e.get("row") + " " + e.get("column"))
                .containsExactlyInAnyOrder(
                        "4 reorder_level",
                        "4 reorder_quantity",
                        "4 reorder_point",
                        "4 opening_quantity",
                        "5 opening_quantity",
                        "6 primary_supplier_id",
                        "6 sold_at_pos",
                        "6 purchasable");

        String id = start(accepting("retail.csv", csv)).get("id").toString();
        work(id);
        assertThat(job(id)).containsEntry("status", "COMPLETED_WITH_ERRORS").containsEntry("imported_rows", 2);
        assertThat(row("SELECT * FROM items WHERE tenant_id=? AND sku='TRADE'", t))
                .containsEntry("type", "TRADING_GOOD")
                .containsEntry("brand", "Maker")
                .containsEntry("primary_supplier_id", supplier)
                .containsEntry("supplier_sku", "00129")
                .containsEntry("storage_condition", "CHILLED")
                .containsEntry("sold_at_pos", false)
                .containsEntry("purchasable", true);
        assertThat(decimal("SELECT reorder_point FROM items WHERE tenant_id=? AND sku='TRADE'", t))
                .isEqualByComparingTo("2");
        // V111: the imported primary supplier is the item's preferred supplier link.
        assertThat(row(
                        "SELECT s.supplier_id,s.preferred,s.supplier_item_code FROM item_suppliers s JOIN items i ON i.id=s.item_id WHERE i.tenant_id=? AND i.sku='TRADE'",
                        t))
                .containsEntry("supplier_id", supplier)
                .containsEntry("preferred", true)
                .containsEntry("supplier_item_code", "00129");
        assertThat(row("SELECT type,brand,sold_at_pos FROM items WHERE tenant_id=? AND sku='DIGITAL'", t))
                .containsEntry("type", "DIGITAL")
                .containsEntry("brand", "Digital brand")
                .containsEntry("sold_at_pos", true);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=?", t)).isEqualTo(1);
    }

    @Test
    void activeAdminRetriesAnImportCreatedByADeactivatedAdmin() throws Exception {
        jobs.chunkSize(1);
        var creator = createUser(t, "ADMIN");
        var started = json(command(
                        creator,
                        "/api/admin/import-jobs/products",
                        file("retry.csv", "sku,name\nRETRY-1,Cake\nRETRY-2,Candles\n"))
                .andExpect(status().isOk()));
        String id = started.get("id").toString();
        update("UPDATE users SET active=false,deactivated_at=now() WHERE tenant_id=? AND id=?", t, creator.id());
        work(id);
        assertThat(job(id)).containsEntry("status", "COMPLETED_WITH_ERRORS").containsEntry("failed_rows", 2);

        command(admin, "/api/admin/import-jobs/" + id + "/retry", Map.of()).andExpect(status().isOk());
        work(id);

        assertThat(job(id)).containsEntry("status", "COMPLETED").containsEntry("imported_rows", 2);
        assertThat(row("SELECT created_by FROM import_jobs WHERE tenant_id=? AND id=?", t, id))
                .containsEntry("created_by", creator.id());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND entity_id=? AND action='IMPORT_JOB_STARTED' AND actor_id=?",
                        t,
                        id,
                        creator.id()))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND entity_id=? AND action IN ('IMPORT_JOB_RETRIED','IMPORT_JOB_FINISHED') AND actor_id=?",
                        t,
                        id,
                        admin.id()))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='ITEM_CREATED' AND actor_id=?",
                        t,
                        admin.id()))
                .isEqualTo(2);
    }
}
