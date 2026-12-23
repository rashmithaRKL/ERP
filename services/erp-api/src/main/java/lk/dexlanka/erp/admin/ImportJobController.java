package lk.dexlanka.erp.admin;

import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V105 import intake (ADMIN): the inspect and mapping step for every import type, and the background import jobs of
 * large product files ({@code /api/admin/import-jobs}).
 */
@RestController
@RequestMapping("/api/admin")
class ImportJobController {
    private final ImportJobService jobs;

    ImportJobController(ImportJobService jobs) {
        this.jobs = jobs;
    }

    /** Sheets, source headers with samples and suggested columns; nothing is stored. */
    @PostMapping("/imports/{kind}/inspect")
    Map<String, Object> inspect(
            Authentication a, @PathVariable String kind, @Valid @RequestBody AdminCommands.ImportUpload c) {
        return jobs.inspect(Actor.of(a), kind(kind), c);
    }

    @GetMapping("/import-jobs")
    Map<String, Object> history(
            Authentication a,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String before) {
        return jobs.history(Actor.of(a), limit, before);
    }

    /** Dry run of a background import: every row checked, nothing posted. */
    @PostMapping("/import-jobs/{kind}/validate")
    Map<String, Object> validate(
            Authentication a, @PathVariable String kind, @Valid @RequestBody AdminCommands.ImportUpload c) {
        return jobs.validate(Actor.of(a), kind(kind), c);
    }

    @PostMapping("/import-jobs/{kind}")
    Map<String, Object> start(
            Authentication a,
            @PathVariable String kind,
            @Valid @RequestBody AdminCommands.ImportUpload c,
            @RequestHeader("Idempotency-Key") String k) {
        return jobs.start(Actor.of(a), kind(kind), c, k);
    }

    @GetMapping("/import-jobs/{id}")
    Map<String, Object> get(Authentication a, @PathVariable String id) {
        return jobs.get(Actor.of(a), id);
    }

    @PostMapping("/import-jobs/{id}/cancel")
    Map<String, Object> cancel(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return jobs.cancel(Actor.of(a), id, k);
    }

    @PostMapping("/import-jobs/{id}/retry")
    Map<String, Object> retry(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return jobs.retry(Actor.of(a), id, k);
    }

    /** The failed and cancelled rows as CSV with an {@code import_error} column. */
    @GetMapping("/import-jobs/{id}/failed-rows")
    ResponseEntity<String> failedRows(Authentication a, @PathVariable String id) {
        var actor = Actor.of(a);
        String csv = jobs.failedRows(actor, id);
        String name = jobs.number(actor, id).toLowerCase(Locale.ROOT) + "-failed-rows.csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body("﻿" + csv);
    }

    /** {@code opening-stock} → {@code OPENING_STOCK}. */
    private static String kind(String slug) {
        return slug.toUpperCase(Locale.ROOT).replace('-', '_');
    }
}
