package lk.dexlanka.erp.waste;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpHeaders;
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
 * V128 waste and expiry control ({@code /api/waste/**}, the Inventory module): leftovers, waste records, markdown
 * rules and hints, expiring stock, settings and the waste report. Writes need an {@code Idempotency-Key}.
 */
@RestController
@RequestMapping("/api/waste")
class WasteController {
    private final WasteQuery query;
    private final WasteService waste;

    WasteController(WasteQuery query, WasteService waste) {
        this.query = query;
        this.waste = waste;
    }

    @GetMapping("/leftovers")
    Map<String, Object> leftovers(
            Authentication a,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String warehouseId) {
        return query.leftovers(Actor.of(a), date, warehouseId);
    }

    @PostMapping("/leftovers")
    Map<String, Object> recordLeftovers(
            Authentication a,
            @Valid @RequestBody WasteCommands.Leftovers body,
            @RequestHeader("Idempotency-Key") String key) {
        return waste.leftovers(Actor.of(a), body, key);
    }

    @GetMapping("/records")
    Map<String, Object> records(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String warehouseId) {
        return query.records(Actor.of(a), from, to, warehouseId);
    }

    @GetMapping("/records/{id}")
    Map<String, Object> record(Authentication a, @PathVariable String id) {
        return query.record(Actor.of(a), id);
    }

    @PostMapping("/history")
    Map<String, Object> history(
            Authentication a,
            @Valid @RequestBody WasteCommands.History body,
            @RequestHeader("Idempotency-Key") String key) {
        return waste.history(Actor.of(a), body, key);
    }

    @GetMapping("/markdowns")
    Map<String, Object> rules(Authentication a) {
        return query.rules(Actor.of(a));
    }

    @PostMapping("/markdowns")
    Map<String, Object> createRule(
            Authentication a,
            @Valid @RequestBody WasteCommands.Rule body,
            @RequestHeader("Idempotency-Key") String key) {
        return waste.createRule(Actor.of(a), body, key);
    }

    @PostMapping("/markdowns/{id}")
    Map<String, Object> updateRule(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WasteCommands.Rule body,
            @RequestHeader("Idempotency-Key") String key) {
        return waste.updateRule(Actor.of(a), id, body, key);
    }

    @GetMapping("/suggestions")
    Map<String, Object> suggestions(Authentication a, @RequestParam(required = false) String warehouseId) {
        return query.suggestions(Actor.of(a), warehouseId);
    }

    @GetMapping("/expiry")
    Map<String, Object> expiry(Authentication a, @RequestParam(required = false) String warehouseId) {
        return query.expiry(Actor.of(a), warehouseId);
    }

    @PostMapping("/expiry/scan")
    Map<String, Object> scan(Authentication a, @RequestHeader("Idempotency-Key") String key) {
        return waste.scan(Actor.of(a), key);
    }

    @GetMapping("/settings")
    Map<String, Object> settings(Authentication a) {
        return query.settings(Actor.of(a));
    }

    @PostMapping("/settings")
    Map<String, Object> saveSettings(
            Authentication a,
            @Valid @RequestBody WasteCommands.Settings body,
            @RequestHeader("Idempotency-Key") String key) {
        return waste.saveSettings(Actor.of(a), body, key);
    }

    @GetMapping("/report")
    Map<String, Object> report(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String group,
            @RequestParam(required = false) String warehouseId) {
        return query.report(Actor.of(a), from, to, group, warehouseId);
    }

    /** The waste lines of the report's period as CSV. */
    @GetMapping("/report/export")
    void export(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String warehouseId,
            HttpServletResponse res)
            throws IOException {
        var actor = Actor.of(a);
        String end = WasteQuery.date(to, Store.today()).toString();
        res.setContentType("text/csv;charset=UTF-8");
        res.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"waste-report-to-" + end + ".csv\"");
        query.reportCsv(actor, from, to, warehouseId, res.getWriter());
    }
}
