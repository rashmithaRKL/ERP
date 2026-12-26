package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code /api/pos/**} (V84): the till (CASHIER, SALES, ADMIN), sessions, receipts and returns (a cashier: their own),
 * setup (SALES, ADMIN) and reports (SALES, FINANCE, ADMIN). Writes need an {@code Idempotency-Key}; the quote is a
 * read-only POST (it carries a cart).
 */
@RestController
@RequestMapping("/api/pos")
class PosController {
    private final PosQuery query;
    private final PosSetupService setup;
    private final PosSessionService sessions;
    private final PosSaleService sales;
    private final PosReturnService returns;
    private final PosOverrideService overrides;

    PosController(
            PosQuery query,
            PosSetupService setup,
            PosSessionService sessions,
            PosSaleService sales,
            PosReturnService returns,
            PosOverrideService overrides) {
        this.query = query;
        this.setup = setup;
        this.sessions = sessions;
        this.sales = sales;
        this.returns = returns;
        this.overrides = overrides;
    }

    private static ResponseEntity<String> csv(String body, String prefix) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + prefix + "-" + Store.today() + ".csv\"")
                .body(body);
    }

    // ------------------------------------------------------------------ till reads

    @GetMapping("/till")
    Map<String, Object> till(Authentication a, @RequestParam(required = false) String registerId) {
        return query.till(Actor.of(a), registerId);
    }

    @GetMapping("/catalog")
    Map<String, Object> catalog(
            Authentication a,
            @RequestParam String registerId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "30") int limit) {
        return query.catalog(Actor.of(a), registerId, q, limit);
    }

    @GetMapping("/scan")
    Map<String, Object> scan(Authentication a, @RequestParam String registerId, @RequestParam String code) {
        return query.scan(Actor.of(a), registerId, code);
    }

    @GetMapping("/customers")
    Map<String, Object> customers(
            Authentication a, @RequestParam(required = false) String q, @RequestParam(defaultValue = "20") int limit) {
        return query.customers(Actor.of(a), q, limit);
    }

    @GetMapping("/approvers")
    Map<String, Object> approvers(Authentication a, @RequestParam String registerId) {
        return overrides.approvers(Actor.of(a), registerId);
    }

    @GetMapping("/lookup")
    Map<String, Object> lookup(Authentication a, @RequestParam String number) {
        return query.lookup(Actor.of(a), number);
    }

    // ------------------------------------------------------------------ checkout

    @PostMapping("/registers/{id}/quote")
    Map<String, Object> quote(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.Cart c,
            @RequestParam(required = false) String pickupId,
            @RequestParam(required = false) String pickupLines,
            @RequestParam(defaultValue = "true") boolean markdowns) {
        return sales.quote(Actor.of(a), id, c, pickupId, pickupLines(pickupLines), markdowns);
    }

    /** V115: {@code <lineId>:<quantity>,…} (a partial pickup collection); null when absent. 400 when malformed. */
    static List<PosCommands.PickupLine> pickupLines(String value) {
        if (value == null) return null;
        var out = new ArrayList<PosCommands.PickupLine>();
        for (String part : value.split(",", -1)) {
            var m = PICKUP_LINE.matcher(part.strip());
            if (!m.matches() || out.size() >= 200)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Send pickupLines as <line>:<quantity>, separated by commas");
            var quantity = new BigDecimal(m.group(2));
            if (quantity.signum() <= 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Collect a quantity above zero");
            out.add(new PosCommands.PickupLine(Integer.valueOf(m.group(1)), quantity));
        }
        return out;
    }

    private static final Pattern PICKUP_LINE = Pattern.compile("([1-9][0-9]{0,2}):([0-9]{1,12}(?:\\.[0-9]{1,6})?)");

    @PostMapping("/sales")
    Map<String, Object> complete(
            Authentication a, @Valid @RequestBody PosCommands.Complete c, @RequestHeader("Idempotency-Key") String k) {
        return sales.complete(Actor.of(a), c, k);
    }

    @PostMapping("/sales/{id}/void")
    Map<String, Object> postVoid(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.PostVoid c,
            @RequestHeader("Idempotency-Key") String k) {
        return returns.postVoid(Actor.of(a), id, c, k);
    }

    @PostMapping("/sales/{id}/reprint")
    Map<String, Object> reprint(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.Reprint c,
            @RequestHeader("Idempotency-Key") String k) {
        return sales.reprint(Actor.of(a), id, c, k);
    }

    /** V103 (MB-10e): the print status of the sale's original receipt (PRINT, PRINTED or NO_RECEIPT). */
    @PostMapping("/sales/{id}/print")
    Map<String, Object> receiptPrint(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.ReceiptPrint c,
            @RequestHeader("Idempotency-Key") String k) {
        return sales.receiptPrint(Actor.of(a), id, c, k);
    }

    @PostMapping("/parked")
    Map<String, Object> park(
            Authentication a, @Valid @RequestBody PosCommands.Park c, @RequestHeader("Idempotency-Key") String k) {
        return sales.park(Actor.of(a), c, k);
    }

    @PostMapping("/parked/{id}/resume")
    Map<String, Object> resume(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return sales.resume(Actor.of(a), id, k);
    }

    @PostMapping("/parked/{id}/cancel")
    Map<String, Object> cancelParked(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.CancelParked c,
            @RequestHeader("Idempotency-Key") String k) {
        return sales.cancelParked(Actor.of(a), id, c, k);
    }

    @PostMapping("/voids")
    Map<String, Object> voidEvent(
            Authentication a, @Valid @RequestBody PosCommands.VoidEvent c, @RequestHeader("Idempotency-Key") String k) {
        return sales.voidEvent(Actor.of(a), c, k);
    }

    @PostMapping("/overrides")
    Map<String, Object> override(
            Authentication a,
            @Valid @RequestBody PosCommands.OverrideRequest c,
            @RequestHeader("Idempotency-Key") String k) {
        return overrides.grant(Actor.of(a), c, k);
    }

    /** ADMIN only (V99): clears an approver's wrong supervisor PINs, lifting a lockout before its window ends. */
    @PostMapping("/approvers/{id}/unlock")
    Map<String, Object> unlockApprover(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return overrides.unlock(Actor.of(a), id, k);
    }

    @PostMapping("/pin")
    Map<String, Object> pin(
            Authentication a, @Valid @RequestBody PosCommands.Pin c, @RequestHeader("Idempotency-Key") String k) {
        return overrides.setPin(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ returns

    @PostMapping("/returns")
    Map<String, Object> createReturn(
            Authentication a, @Valid @RequestBody PosCommands.Return c, @RequestHeader("Idempotency-Key") String k) {
        return returns.create(Actor.of(a), c, k);
    }

    @PostMapping("/returns/quote")
    Map<String, Object> returnQuote(Authentication a, @Valid @RequestBody PosCommands.ReturnQuote c) {
        return returns.quote(Actor.of(a), c);
    }

    @GetMapping("/returns")
    Map<String, Object> returnsList(
            Authentication a,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.returns(Actor.of(a), registerId, q, limit, before);
    }

    @GetMapping("/returns/{id}")
    Map<String, Object> returnDetail(Authentication a, @PathVariable String id) {
        return query.returnDetail(Actor.of(a), id);
    }

    // ------------------------------------------------------------------ sessions

    @PostMapping("/sessions")
    Map<String, Object> open(
            Authentication a,
            @Valid @RequestBody PosCommands.OpenSession c,
            @RequestHeader("Idempotency-Key") String k) {
        return sessions.open(Actor.of(a), c, k);
    }

    @PostMapping("/sessions/{id}/cash")
    Map<String, Object> cash(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.CashMovement c,
            @RequestHeader("Idempotency-Key") String k) {
        return sessions.cash(Actor.of(a), id, c, k);
    }

    @PostMapping("/sessions/{id}/close")
    Map<String, Object> close(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.CloseSession c,
            @RequestHeader("Idempotency-Key") String k) {
        return sessions.close(Actor.of(a), id, c, k);
    }

    @PostMapping("/sessions/{id}/recover")
    Map<String, Object> recover(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.CloseSession c,
            @RequestHeader("Idempotency-Key") String key) {
        return sessions.recover(Actor.of(a), id, c, key);
    }

    @PostMapping("/sessions/{id}/review")
    Map<String, Object> review(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.ReviewSession c,
            @RequestHeader("Idempotency-Key") String k) {
        return sessions.review(Actor.of(a), id, c, k);
    }

    @GetMapping("/sessions")
    Map<String, Object> sessionList(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String registerId,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.sessions(Actor.of(a), status, registerId, limit, before);
    }

    @GetMapping("/sessions/{id}")
    Map<String, Object> sessionReport(Authentication a, @PathVariable String id) {
        return sessions.report(Actor.of(a), id);
    }

    @GetMapping("/sessions/{id}/activity")
    Map<String, Object> sessionActivity(Authentication a, @PathVariable String id) {
        return query.sessionActivity(Actor.of(a), id);
    }

    // ------------------------------------------------------------------ receipts

    @GetMapping("/sales")
    Map<String, Object> salesList(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before) {
        return query.sales(Actor.of(a), status, registerId, q, from, to, limit, before);
    }

    @GetMapping("/sales/{id}")
    Map<String, Object> sale(Authentication a, @PathVariable String id) {
        return query.saleDetail(Actor.of(a), id);
    }

    @GetMapping("/export/sales")
    ResponseEntity<String> salesCsv(
            Authentication a,
            @RequestParam(defaultValue = "all") String status,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return csv(query.salesCsv(Actor.of(a), status, registerId, q, from, to), "pos-receipts");
    }

    // ------------------------------------------------------------------ setup

    @GetMapping("/registers")
    Map<String, Object> registers(Authentication a) {
        return query.registers(Actor.of(a));
    }

    @PostMapping("/registers")
    Map<String, Object> createRegister(
            Authentication a, @Valid @RequestBody PosCommands.Register c, @RequestHeader("Idempotency-Key") String k) {
        return setup.createRegister(Actor.of(a), c, k);
    }

    @PostMapping("/registers/{id}")
    Map<String, Object> updateRegister(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.Register c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.updateRegister(Actor.of(a), id, c, k);
    }

    @PostMapping("/registers/{id}/cashiers")
    Map<String, Object> cashiers(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.Cashiers c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.cashiers(Actor.of(a), id, c, k);
    }

    @GetMapping("/payment-methods")
    Map<String, Object> methods(Authentication a) {
        return query.methods(Actor.of(a));
    }

    @PostMapping("/payment-methods")
    Map<String, Object> createMethod(
            Authentication a,
            @Valid @RequestBody PosCommands.PaymentMethod c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.createMethod(Actor.of(a), c, k);
    }

    @PostMapping("/payment-methods/{id}")
    Map<String, Object> updateMethod(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.PaymentMethod c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.updateMethod(Actor.of(a), id, c, k);
    }

    @GetMapping("/prices")
    Map<String, Object> prices(
            Authentication a,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String registerId,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.prices(Actor.of(a), q, registerId, limit, before);
    }

    @PostMapping("/prices")
    Map<String, Object> createPrice(
            Authentication a,
            @Valid @RequestBody PosCommands.PriceEntry c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.createPrice(Actor.of(a), c, k);
    }

    @PostMapping("/prices/{id}/end")
    Map<String, Object> endPrice(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.EndPrice c,
            @RequestHeader("Idempotency-Key") String k) {
        return setup.endPrice(Actor.of(a), id, c, k);
    }

    @GetMapping("/quick-keys")
    Map<String, Object> quickKeys(Authentication a, @RequestParam(required = false) String registerId) {
        return query.quickKeys(Actor.of(a), registerId);
    }

    @PostMapping("/quick-keys")
    Map<String, Object> createQuickKey(
            Authentication a, @Valid @RequestBody PosCommands.QuickKey c, @RequestHeader("Idempotency-Key") String k) {
        return setup.createQuickKey(Actor.of(a), c, k);
    }

    @PostMapping("/quick-keys/{id}/delete")
    Map<String, Object> deleteQuickKey(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return setup.deleteQuickKey(Actor.of(a), id, k);
    }

    // ------------------------------------------------------------------ reports

    @GetMapping("/reports/summary")
    Map<String, Object> report(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String branchId) {
        return query.report(Actor.of(a), from, to, registerId, branchId);
    }

    @GetMapping("/export/report")
    ResponseEntity<String> reportCsv(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String registerId) {
        return csv(query.reportCsv(Actor.of(a), from, to, registerId), "pos-sales-report");
    }
}
