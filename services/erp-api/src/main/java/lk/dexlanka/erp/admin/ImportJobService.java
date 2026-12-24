package lk.dexlanka.erp.admin;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.web.server.ResponseStatusException;

/**
 * V105 background imports (Bakery POS Phase 2 product intake, ADMIN only): large files such as a 10,000-product
 * catalogue are validated without posting ({@link #validate}), then started as an import job ({@link #start}) that keeps
 * every data row in {@code import_job_rows} and processes them in chunks on the V86 job queue ({@link
 * ImportJobHandler}).
 *
 * <p>Each chunk runs in the background job's transaction: it locks the workspace (like every command) and the import
 * job, runs the next {@link #chunkSize} PENDING rows (fewer once {@link #chunkTime} has passed, so that sales never
 * wait long behind it) each in a savepoint through the import type's domain commands,
 * posts the chunk's opening-stock journals, updates the counters and enqueues the next chunk — all or nothing. A crash
 * or a failed attempt therefore repeats a whole chunk and never half of it; each row's commands also use idempotency
 * keys derived from the job and row, and an IMPORTED row can never be processed again (database trigger). Rows that fail
 * are kept with their error: {@link #failedRows} exports them, {@link #retry} queues only them again, and {@link
 * #cancel} stops the remaining rows (rows already imported stay).
 */
@Service
public class ImportJobService {
    private static final Logger log = LoggerFactory.getLogger(ImportJobService.class);

    public static final int MAX_ROWS = 20_000;
    static final String JOB_KIND = "ADMIN_IMPORT_CHUNK";
    static final int MAX_ATTEMPTS = 5;
    static final int DEFAULT_CHUNK = 100;
    /**
     * MB-27e: a chunk takes no further row once it has held the workspace lock this long. 100 rows held it for seconds,
     * and every other command of the workspace waits behind it ({@code docs/operations/LOCK_BENCHMARK.md}).
     */
    static final Duration DEFAULT_CHUNK_TIME = Duration.ofMillis(500);

    static final int MAX_LISTED_ERRORS = 100;

    /** Rows per chunk (one background job and transaction). */
    private volatile int chunkSize = DEFAULT_CHUNK;

    /** How long a chunk keeps taking rows. */
    private volatile Duration chunkTime = DEFAULT_CHUNK_TIME;

    /** Test hook called before each row with (import job id, row number); throwing simulates a crash. */
    private volatile BiConsumer<String, Integer> beforeRow;

    private final Store s;
    private final ImportService imports;
    private final ProductImport products;
    private final BackgroundJobQueue queue;
    private final ObjectMapper json;

    ImportJobService(
            Store s, ImportService imports, ProductImport products, BackgroundJobQueue queue, ObjectMapper json) {
        this.s = s;
        this.imports = imports;
        this.products = products;
        this.queue = queue;
        this.json = json;
    }

    /** Tests: rows per chunk (methods, not fields, so the call reaches the bean behind its transaction proxy). */
    void chunkSize(int rows) {
        chunkSize = rows;
    }

    /** Tests and the lock benchmark: how long a chunk keeps taking rows. */
    void chunkTime(Duration time) {
        chunkTime = time;
    }

    /** Tests: a hook before each row; throwing from it simulates a crash in the middle of a chunk. */
    void beforeRow(BiConsumer<String, Integer> hook) {
        beforeRow = hook;
    }

    /** Idempotency payload of a start: the file is identified by its content hash. */
    private record StartPayload(
            String kind, String fileName, String format, String contentHash, boolean acceptErrors) {}

    // ------------------------------------------------------------------ inspect (every import type)

    /**
     * Reads the file without importing: the workbook's sheets, the source headers with sample values and the suggested
     * column for each ({@link ImportMapping}), and the import type's columns. Nothing is stored.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> inspect(Actor a, String kind, AdminCommands.ImportUpload f) {
        a.allow();
        var k = imports.kindOf(a, kind);
        int maxRows = k.background() ? MAX_ROWS : ImportService.MAX_ROWS;
        var source =
                ImportSource.decode(f.fileName(), f.content(), f.format(), f.sheet(), null, maxRows, k.codeColumns());
        var columns = new ArrayList<>(k.required());
        columns.addAll(k.optional());
        var suggestions = ImportMapping.suggest(source.sourceHeaders(), columns);
        var headers = new ArrayList<Map<String, Object>>();
        for (String h : source.sourceHeaders()) {
            String key = CsvFile.column(h);
            var samples = new ArrayList<String>();
            for (var row : source.table().rows()) {
                String v = row.get(key);
                if (!v.isEmpty() && samples.size() < 3) samples.add(v);
                if (samples.size() == 3) break;
            }
            var header = new LinkedHashMap<String, Object>();
            header.put("source", h);
            header.put("key", key);
            header.put("suggested", suggestions.get(h));
            header.put("samples", samples);
            headers.add(header);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("kind", k.kind());
        result.put("fileName", f.fileName());
        result.put("format", source.format());
        result.put("sheets", source.sheets());
        result.put("sheet", source.sheet());
        result.put("rows", source.table().rows().size());
        result.put("headers", headers);
        result.put("columns", columns(k));
        result.put("background", k.background());
        result.put(
                "limits",
                Map.of(
                        "maxRows",
                        maxRows,
                        "maxChars",
                        k.background() ? AdminCommands.MAX_UPLOAD_CHARS : AdminCommands.MAX_FILE_CHARS));
        return result;
    }

    private static Map<String, Object> columns(ImportKind k) {
        return Map.of(
                "required",
                k.required(),
                "optional",
                k.optional(),
                "code",
                List.copyOf(new java.util.TreeSet<>(k.codeColumns())));
    }

    // ------------------------------------------------------------------ validate and start

    /** Checks every row of a background import without posting anything (no workspace lock). */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> validate(Actor a, String kind, AdminCommands.ImportUpload f) {
        a.allow();
        var k = backgroundKind(a, kind);
        var result = new LinkedHashMap<String, Object>();
        result.put("kind", k.kind());
        result.put("fileName", f.fileName());
        result.put("columns", columns(k));
        result.put("limits", Map.of("maxRows", MAX_ROWS, "maxChars", AdminCommands.MAX_UPLOAD_CHARS));
        try {
            var source = decode(k, f);
            var check = products.check(a, source.table(), source.warnings(), source.warningCount());
            result.put("format", source.format());
            result.put("sheet", source.sheet());
            result.put("contentHash", source.hash());
            result.put("alreadyImported", existing(a, k.kind(), source.hash()));
            result.put("rows", check.rows());
            result.put("validRows", check.validRows());
            result.put("errorRows", check.rowErrors().size());
            result.put("valid", check.rowErrors().isEmpty());
            result.put("errors", check.errors());
            result.put("errorCount", check.errorCount());
            result.put("warnings", check.warnings());
            result.put("warningCount", check.warningCount());
            result.put("preview", check.preview());
            result.put("summary", check.summary());
        } catch (ResponseStatusException e) {
            result.put("contentHash", null);
            result.put("alreadyImported", null);
            result.put("rows", 0);
            result.put("validRows", 0);
            result.put("errorRows", 0);
            result.put("valid", false);
            result.put(
                    "errors",
                    List.of(ImportSource.warning(null, null, Objects.toString(e.getReason(), "Invalid file"))));
            result.put("errorCount", 1);
            result.put("warnings", List.of());
            result.put("warningCount", 0);
            result.put("preview", List.of());
            result.put("summary", Map.of());
        }
        return result;
    }

    /**
     * Starts a background import. 409 when rows have errors unless {@code acceptErrors} (those rows are then kept as
     * failed rows), or when no row can be imported. The same file (content hash) is started once per workspace: a repeat
     * returns the existing job with {@code duplicate: true}.
     */
    @Transactional
    public Map<String, Object> start(Actor a, String kind, AdminCommands.ImportUpload f, String key) {
        a.allow();
        var k = backgroundKind(a, kind);
        var source = decode(k, f);
        boolean accept = Boolean.TRUE.equals(f.acceptErrors());
        var payload = new StartPayload(k.kind(), f.fileName().strip(), source.format(), source.hash(), accept);
        return s.once(a, key, "import-job:" + k.kind(), payload, () -> {
            var existing = existing(a, k.kind(), source.hash());
            if (existing != null) {
                var replay = new LinkedHashMap<>(existing);
                replay.put("duplicate", true);
                return replay;
            }
            var check = products.check(a, source.table(), source.warnings(), source.warningCount());
            require(
                    check.validRows() > 0,
                    "No row can be imported: every row has an error. Fix the file and validate it again.");
            int errorRows = check.rowErrors().size();
            require(
                    errorRows == 0 || accept,
                    errorRows + (errorRows == 1 ? " row has" : " rows have")
                            + " errors. Fix them, or confirm that these rows are skipped and kept as failed rows to retry later.");
            String id = id();
            String number = number(a);
            s.db().update(
                            """
                            INSERT INTO import_jobs(id,tenant_id,number,kind,file_name,file_format,content_hash,columns,total_rows,
                                failed_rows,created_by)
                            VALUES(?,?,?,?,?,?,?,?::jsonb,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            k.kind(),
                            f.fileName().strip(),
                            source.format(),
                            source.hash(),
                            s.encode(source.table().headers()),
                            check.rows(),
                            errorRows,
                            a.id());
            var batch = new ArrayList<Object[]>(source.table().rows().size());
            for (var row : source.table().rows()) {
                var problems = check.rowErrors().get(row.line());
                String message = null;
                String column = null;
                if (problems != null) {
                    column = problems.getFirst().column;
                    message = String.join(
                            "; ", problems.stream().map(Throwable::getMessage).toList());
                    if (message.length() > 1000) message = message.substring(0, 997) + "...";
                }
                batch.add(new Object[] {
                    a.tenant(),
                    id,
                    row.line(),
                    row.get("sku").toLowerCase(java.util.Locale.ROOT),
                    s.encode(row.values()),
                    problems == null ? "PENDING" : "FAILED",
                    column,
                    message
                });
            }
            s.db().batchUpdate(
                            "INSERT INTO import_job_rows(tenant_id,job_id,line,row_key,cells,status,error_column,error_message) VALUES(?,?,?,?,?::jsonb,?,?,?)",
                            batch);
            enqueue(a, id, 0);
            s.audit(
                    a,
                    "IMPORT_JOB_STARTED",
                    number,
                    ImportService.label(k.kind()) + " · " + check.rows() + (check.rows() == 1 ? " row" : " rows")
                            + " from " + f.fileName().strip()
                            + (errorRows > 0 ? " · " + errorRows + " with errors kept as failed rows" : ""),
                    "IMPORT_JOB",
                    id);
            var view = job(a, id);
            view.put("duplicate", false);
            return view;
        });
    }

    // ------------------------------------------------------------------ cancel and retry

    /** Stops a queued or running import: its pending rows become CANCELLED; rows already imported stay. */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "cancel-import-job:" + id, Map.of(), () -> {
            var job = s.one("SELECT * FROM import_jobs WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            String status = str(job, "status");
            require(
                    status.equals("QUEUED") || status.equals("RUNNING"),
                    "Only a queued or running import can be cancelled; this one is " + label(status));
            int cancelled = s.db().update(
                            "UPDATE import_job_rows SET status='CANCELLED',updated_at=now() WHERE tenant_id=? AND job_id=? AND status='PENDING'",
                            a.tenant(),
                            id);
            s.db().update("""
                            UPDATE import_jobs SET status='CANCELLED',cancelled_rows=cancelled_rows+?,cancelled_by=?,cancelled_at=now(),
                                finished_at=now(),updated_at=now() WHERE tenant_id=? AND id=?""", cancelled, a.id(), a.tenant(), id);
            s.audit(
                    a,
                    "IMPORT_JOB_CANCELLED",
                    str(job, "number"),
                    cancelled + (cancelled == 1 ? " row" : " rows") + " not imported; " + job.get("imported_rows")
                            + " already imported stay",
                    "IMPORT_JOB",
                    id);
            return job(a, id);
        });
    }

    /**
     * Queues the failed and cancelled rows of a finished import again (rows already imported are never touched), or
     * restarts the chunks of a stalled import whose background job gave up.
     */
    @Transactional
    public Map<String, Object> retry(Actor a, String id, String key) {
        a.allow();
        return s.once(a, key, "retry-import-job:" + id, Map.of(), () -> {
            var job = s.one("""
                    SELECT j.*,b.status AS worker_status FROM import_jobs j
                    LEFT JOIN background_jobs b ON b.id=j.background_job_id
                    WHERE j.tenant_id=? AND j.id=? FOR UPDATE OF j""", a.tenant(), id);
            String status = str(job, "status");
            boolean stalled = stalled(job);
            require(
                    status.equals("COMPLETED_WITH_ERRORS") || status.equals("CANCELLED") || stalled,
                    "Only an import with failed or cancelled rows, or a stalled import, can be retried; this one is "
                            + label(status));
            int reset = s.db().update("""
                            UPDATE import_job_rows SET status='PENDING',error_column=NULL,error_message=NULL,updated_at=now()
                            WHERE tenant_id=? AND job_id=? AND status IN ('FAILED','CANCELLED')""", a.tenant(), id);
            require(reset > 0 || stalled, "This import has no failed or cancelled rows to retry");
            s.db().update("""
                            UPDATE import_jobs SET status='QUEUED',failed_rows=0,cancelled_rows=0,finished_at=NULL,cancelled_at=NULL,
                                cancelled_by=NULL,retries=retries+1,updated_at=now() WHERE tenant_id=? AND id=?""", a.tenant(), id);
            enqueue(a, id, ((Number) job.get("chunks")).intValue());
            s.audit(
                    a,
                    "IMPORT_JOB_RETRIED",
                    str(job, "number"),
                    stalled && reset == 0
                            ? "Stalled import restarted"
                            : reset + (reset == 1 ? " row" : " rows") + " queued again",
                    "IMPORT_JOB",
                    id);
            return job(a, id);
        });
    }

    // ------------------------------------------------------------------ chunk processing (background job)

    /**
     * Processes the next chunk of an import job in the caller's (the background job's) transaction. Does nothing for an
     * unknown, finished or cancelled job. Unexpected failures propagate so that the whole chunk rolls back and the job
     * queue retries it.
     */
    @Transactional
    public void processChunk(String tenant, String jobId) {
        var found = s.list("SELECT 1 FROM import_jobs WHERE tenant_id=? AND id=?", tenant, jobId);
        if (found.isEmpty()) return;
        // Lock order of every import command: workspace, then the import job.
        s.one("SELECT id FROM tenants WHERE id=? FOR UPDATE", tenant);
        long locked = System.nanoTime();
        var job = s.one("""
                SELECT j.*,COALESCE(b.payload->>'actorId',j.created_by) AS worker_actor_id,
                       COALESCE(b.payload->>'companyId',j.tenant_id) AS worker_company_id
                FROM import_jobs j LEFT JOIN background_jobs b ON b.tenant_id=j.tenant_id AND b.id=j.background_job_id
                WHERE j.tenant_id=? AND j.id=? FOR UPDATE OF j""", tenant, jobId);
        String status = str(job, "status");
        if (!status.equals("QUEUED") && !status.equals("RUNNING")) return;
        // MB-28a: the chunk runs in the company the import was started in, with the role held there.
        var requester = s.one("""
                SELECT u.id,u.email,u.name,u.active,u.deactivated_at,m.role AS member_role,c.active AS company_active
                FROM users u
                LEFT JOIN company_memberships m ON m.tenant_id=u.tenant_id AND m.user_id=u.id AND m.company_id=?
                LEFT JOIN companies c ON c.tenant_id=m.tenant_id AND c.id=m.company_id
                WHERE u.tenant_id=? AND u.id=?""", str(job, "worker_company_id"), tenant, str(job, "worker_actor_id"));
        var actor = new Actor(
                str(requester, "id"),
                tenant,
                (String) requester.get("email"),
                str(requester, "name"),
                String.valueOf(requester.get("member_role")),
                str(job, "worker_company_id"));
        boolean allowed = Boolean.TRUE.equals(requester.get("active"))
                && requester.get("deactivated_at") == null
                && Boolean.TRUE.equals(requester.get("company_active"))
                && "ADMIN".equals(requester.get("member_role"));
        if (allowed) s.lock(actor);
        if (!allowed) {
            int failed = s.db().update(
                            """
                            UPDATE import_job_rows SET status='FAILED',error_message=?,attempts=attempts+1,updated_at=now()
                            WHERE tenant_id=? AND job_id=? AND status='PENDING'""",
                            "The administrator who requested this run is no longer an active administrator. Another"
                                    + " administrator can retry the import.",
                            tenant,
                            jobId);
            s.db().update(
                            "UPDATE import_jobs SET failed_rows=failed_rows+?,updated_at=now() WHERE tenant_id=? AND id=?",
                            failed,
                            tenant,
                            jobId);
            complete(actor, jobId);
            return;
        }
        var chunk = s.list("""
                SELECT line,cells::text AS cells FROM import_job_rows WHERE tenant_id=? AND job_id=? AND status='PENDING'
                ORDER BY line LIMIT ? FOR UPDATE""", tenant, jobId, Math.max(1, chunkSize));
        if (chunk.isEmpty()) {
            complete(actor, jobId);
            return;
        }
        var kind = products;
        var context = new ImportKind.Context(
                actor, jobId, str(job, "number"), str(job, "file_name"), str(job, "content_hash"));
        kind.begin(context);
        var tx = TransactionAspectSupport.currentTransactionStatus();
        var hook = beforeRow;
        int imported = 0;
        int failed = 0;
        for (var row : chunk) {
            // MB-27e: at least one row a chunk; the rows not taken stay PENDING for the next one.
            if (imported + failed > 0 && System.nanoTime() - locked >= chunkTime.toNanos()) break;
            int line = ((Number) row.get("line")).intValue();
            var values = cells(str(row, "cells"));
            var accounts = new TreeMap<>(context.accounts);
            BigDecimal total = context.totalValue;
            Object savepoint = tx.createSavepoint();
            String column = null;
            String message;
            try {
                if (hook != null) hook.accept(jobId, line);
                var result = kind.row(context, new CsvFile.Row(line, values));
                tx.releaseSavepoint(savepoint);
                s.db().update("""
                                UPDATE import_job_rows SET status='IMPORTED',result=?::jsonb,attempts=attempts+1,updated_at=now()
                                WHERE tenant_id=? AND job_id=? AND line=?""", s.encode(result), tenant, jobId, line);
                imported++;
                continue;
            } catch (ImportKind.RowError e) {
                column = e.column;
                message = e.getMessage();
            } catch (ResponseStatusException e) {
                message = Objects.toString(e.getReason(), "Rejected");
            } catch (AccessDeniedException e) {
                message = e.getMessage();
            } catch (DataAccessException e) {
                message = ImportService.databaseMessage(e);
            } catch (IllegalArgumentException e) {
                message = "This row could not be imported: " + e.getMessage();
            }
            tx.rollbackToSavepoint(savepoint);
            context.accounts.clear();
            context.accounts.putAll(accounts);
            context.totalValue = total;
            s.db().update(
                            """
                            UPDATE import_job_rows SET status='FAILED',error_column=?,error_message=?,attempts=attempts+1,updated_at=now()
                            WHERE tenant_id=? AND job_id=? AND line=?""",
                            column,
                            message == null || message.isBlank() ? "Rejected" : message,
                            tenant,
                            jobId,
                            line);
            failed++;
        }
        kind.finish(context);
        s.db().update("""
                        UPDATE import_jobs SET status='RUNNING',imported_rows=imported_rows+?,failed_rows=failed_rows+?,
                            opening_value=opening_value+?,updated_at=now() WHERE tenant_id=? AND id=?""", imported, failed, context.totalValue, tenant, jobId);
        boolean more = !s.list(
                        "SELECT 1 FROM import_job_rows WHERE tenant_id=? AND job_id=? AND status='PENDING' LIMIT 1",
                        tenant,
                        jobId)
                .isEmpty();
        if (more) enqueue(actor, jobId, ((Number) job.get("chunks")).intValue());
        else complete(actor, jobId);
    }

    private void complete(Actor actor, String jobId) {
        String tenant = actor.tenant();
        var counts = s.one("""
                SELECT count(*) FILTER (WHERE status='IMPORTED') AS imported,count(*) FILTER (WHERE status='FAILED') AS failed,
                       count(*) FILTER (WHERE status='CANCELLED') AS cancelled
                FROM import_job_rows WHERE tenant_id=? AND job_id=?""", tenant, jobId);
        long failed = ((Number) counts.get("failed")).longValue();
        s.db().update(
                        """
                        UPDATE import_jobs SET status=?,imported_rows=?,failed_rows=?,cancelled_rows=?,finished_at=now(),updated_at=now()
                        WHERE tenant_id=? AND id=?""",
                        failed > 0 ? "COMPLETED_WITH_ERRORS" : "COMPLETED",
                        ((Number) counts.get("imported")).intValue(),
                        (int) failed,
                        ((Number) counts.get("cancelled")).intValue(),
                        tenant,
                        jobId);
        var job = s.one(
                "SELECT number,kind,file_name,opening_value FROM import_jobs WHERE tenant_id=? AND id=?",
                tenant,
                jobId);
        BigDecimal value = Store.dec(job.get("opening_value"));
        s.audit(
                actor,
                "IMPORT_JOB_FINISHED",
                str(job, "number"),
                ImportService.label(str(job, "kind")) + " · " + counts.get("imported") + " imported, " + failed
                        + " failed from " + str(job, "file_name")
                        + (value.signum() > 0
                                ? " · Rs. " + ApprovalPolicyService.rupees(value) + " opening stock"
                                : ""),
                "IMPORT_JOB",
                jobId);
    }

    private void enqueue(Actor actor, String jobId, int sequence) {
        var payload = json.createObjectNode()
                .put("importJobId", jobId)
                .put("actorId", actor.id())
                .put("companyId", Store.company(actor));
        var background = queue.enqueue(
                actor.tenant(), JOB_KIND, "import-" + jobId + "-" + sequence, payload, Instant.now(), MAX_ATTEMPTS);
        s.db().update(
                        "UPDATE import_jobs SET chunks=?,background_job_id=?,updated_at=now() WHERE tenant_id=? AND id=?",
                        sequence + 1,
                        background,
                        actor.tenant(),
                        jobId);
        log.debug("Import job {} chunk {} queued", jobId, sequence);
    }

    // ------------------------------------------------------------------ reads

    private static final String JOB_COLUMNS = """
            SELECT j.id,j.number,j.kind,j.file_name,j.file_format,j.status,j.total_rows,j.imported_rows,j.failed_rows,
                   j.cancelled_rows,j.opening_value,j.retries,j.chunks,j.columns::text AS columns_json,j.created_at,
                   j.updated_at,j.finished_at,j.cancelled_at,u.name AS created_by,c.name AS cancelled_by,
                   b.status AS worker_status,b.attempts AS worker_attempts
            FROM import_jobs j JOIN users u ON u.id=j.created_by
            LEFT JOIN users c ON c.id=j.cancelled_by
            LEFT JOIN background_jobs b ON b.id=j.background_job_id""";

    /** Keyset-paged import jobs, newest first. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> history(Actor a, int limit, String before) {
        a.allow();
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String cursor = Queries.blankToNull(before);
        var rows = s.list(JOB_COLUMNS + """
                 WHERE j.tenant_id=?
                  AND (?::text IS NULL OR (j.created_at,j.id) <
                       (SELECT x.created_at,x.id FROM import_jobs x WHERE x.tenant_id=j.tenant_id AND x.id=?))
                ORDER BY j.created_at DESC,j.id DESC
                LIMIT ?""", a.tenant(), cursor, cursor, limit + 1);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) items.add(view(row));
        return Queries.page(items, limit);
    }

    /** One import job with its progress and its first failed rows. 404 for another workspace's job. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> get(Actor a, String id) {
        a.allow();
        var view = job(a, id);
        view.put("errors", s.list("""
                        SELECT line AS row,cells->>'sku' AS sku,error_column AS column,error_message AS message
                        FROM import_job_rows WHERE tenant_id=? AND job_id=? AND status='FAILED' ORDER BY line LIMIT ?""", a.tenant(), id, MAX_LISTED_ERRORS));
        return view;
    }

    /**
     * The rows that were not imported (failed or cancelled) as CSV: {@code source_row}, the file's columns and {@code
     * import_error}. The extra columns are ignored when the corrected file is imported again.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String failedRows(Actor a, String id) {
        a.allow();
        var job = s.one(
                "SELECT number,columns::text AS columns_json FROM import_jobs WHERE tenant_id=? AND id=?",
                a.tenant(),
                id);
        List<String> columns = list(str(job, "columns_json"));
        columns = columns.stream()
                .filter(c -> !ImportMapping.EXPORT_COLUMNS.contains(c))
                .toList();
        var out = new StringBuilder();
        var header = new ArrayList<String>();
        header.add("source_row");
        header.addAll(columns);
        header.add("import_error");
        out.append(String.join(",", header.stream().map(ImportJobService::cell).toList()))
                .append("\r\n");
        for (var row : s.list("""
                SELECT line,cells::text AS cells,status,error_message FROM import_job_rows
                WHERE tenant_id=? AND job_id=? AND status IN ('FAILED','CANCELLED') ORDER BY line""", a.tenant(), id)) {
            var values = cells(str(row, "cells"));
            var line = new ArrayList<String>();
            line.add(String.valueOf(row.get("line")));
            for (String c : columns) line.add(values.getOrDefault(c, ""));
            line.add(
                    "CANCELLED".equals(row.get("status"))
                            ? "Not imported: the import was cancelled"
                            : Objects.toString(row.get("error_message"), ""));
            out.append(String.join(
                            ",", line.stream().map(ImportJobService::cell).toList()))
                    .append("\r\n");
        }
        return out.toString();
    }

    /** The job number (for the export file name). */
    @Transactional(readOnly = true)
    public String number(Actor a, String id) {
        a.allow();
        return str(s.one("SELECT number FROM import_jobs WHERE tenant_id=? AND id=?", a.tenant(), id), "number");
    }

    private Map<String, Object> job(Actor a, String id) {
        return view(s.one(JOB_COLUMNS + " WHERE j.tenant_id=? AND j.id=?", a.tenant(), id));
    }

    private Map<String, Object> view(Map<String, Object> row) {
        var out = new LinkedHashMap<String, Object>();
        for (var e : row.entrySet())
            if (!e.getKey().equals("columns_json") && !e.getKey().equals("chunks")) out.put(e.getKey(), e.getValue());
        out.put("columns", list(str(row, "columns_json")));
        int total = ((Number) row.get("total_rows")).intValue();
        int imported = ((Number) row.get("imported_rows")).intValue();
        int failed = ((Number) row.get("failed_rows")).intValue();
        int cancelled = ((Number) row.get("cancelled_rows")).intValue();
        int processed = imported + failed + cancelled;
        out.put("processed_rows", processed);
        out.put("pending_rows", total - processed);
        out.put("progress", total == 0 ? 100 : (int) Math.floor(processed * 100.0 / total));
        out.put("stalled", stalled(row));
        return out;
    }

    /** A queued or running import whose background job gave up after its attempts (retry restarts it). */
    private static boolean stalled(Map<String, Object> row) {
        String status = str(row, "status");
        return (status.equals("QUEUED") || status.equals("RUNNING")) && "DEAD".equals(row.get("worker_status"));
    }

    private Map<String, Object> existing(Actor a, String kind, String hash) {
        var rows =
                s.list(JOB_COLUMNS + " WHERE j.tenant_id=? AND j.kind=? AND j.content_hash=?", a.tenant(), kind, hash);
        if (rows.isEmpty()) return null;
        return view(rows.getFirst());
    }

    private ProductImport backgroundKind(Actor a, String kind) {
        var k = imports.kindOf(a, kind);
        if (!k.kind().equals(ProductImport.KIND))
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, ImportService.label(k.kind()) + " are imported with validate and commit");
        return products;
    }

    private static ImportSource.Decoded decode(ImportKind k, AdminCommands.ImportUpload f) {
        return ImportSource.decode(
                f.fileName(), f.content(), f.format(), f.sheet(), f.mapping(), MAX_ROWS, k.codeColumns());
    }

    private String number(Actor a) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = s.number(a, "IMP");
            if (s.list(
                            "SELECT 1 FROM import_batches WHERE tenant_id=? AND number=? UNION ALL SELECT 1 FROM import_jobs WHERE tenant_id=? AND number=?",
                            a.tenant(),
                            candidate,
                            a.tenant(),
                            candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique import number");
    }

    private Map<String, String> cells(String text) {
        try {
            return json.readValue(text, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Stored import row could not be read", e);
        }
    }

    private List<String> list(String text) {
        try {
            return json.readValue(text, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Stored import columns could not be read", e);
        }
    }

    private static String label(String status) {
        return status.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    /**
     * One CSV cell, quoted. A value a spreadsheet would run as a formula ({@code =}, {@code +}, {@code @}, or {@code -}
     * not followed by a digit) is prefixed with an apostrophe; negative numbers stay as they are.
     */
    static String cell(String value) {
        String raw = value == null ? "" : value;
        if (!raw.isEmpty()) {
            char first = raw.charAt(0);
            boolean formula = "=+@\t\r".indexOf(first) >= 0
                    || (first == '-'
                            && (raw.length() == 1 || !(Character.isDigit(raw.charAt(1)) || raw.charAt(1) == '.')));
            if (formula) raw = "'" + raw;
        }
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }
}
