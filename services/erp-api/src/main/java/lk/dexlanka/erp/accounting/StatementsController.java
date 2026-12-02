package lk.dexlanka.erp.accounting;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /api/accounting/statements/**} (V28, FINANCE and ADMIN): profit and loss, balance sheet and cash book, each with
 * a CSV export whose download is audited ({@code FINANCIAL_STATEMENT_EXPORTED}).
 */
@RestController
@RequestMapping("/api/accounting/statements")
class StatementsController {
    private final StatementsQuery query;

    StatementsController(StatementsQuery query) {
        this.query = query;
    }

    @GetMapping("/profit-and-loss")
    Map<String, Object> profitAndLoss(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "none") String compare,
            @RequestParam(required = false) String compareFrom,
            @RequestParam(required = false) String compareTo,
            @RequestParam(defaultValue = "false") boolean zero) {
        return query.profitAndLoss(Actor.of(a), from, to, compare, compareFrom, compareTo, zero);
    }

    @GetMapping("/profit-and-loss/export")
    ResponseEntity<String> exportProfitAndLoss(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "none") String compare,
            @RequestParam(required = false) String compareFrom,
            @RequestParam(required = false) String compareTo,
            @RequestParam(defaultValue = "false") boolean zero) {
        var actor = Actor.of(a);
        var statement = query.profitAndLoss(actor, from, to, compare, compareFrom, compareTo, zero);
        String body = query.profitAndLossCsv(actor, from, to, compare, compareFrom, compareTo, zero);
        query.recordExport(
                actor,
                "Profit and loss",
                "From " + statement.get("from") + " to " + statement.get("to") + comparison(statement));
        return csv(body, "profit-and-loss-" + statement.get("from") + "-to-" + statement.get("to") + ".csv");
    }

    @GetMapping("/balance-sheet")
    Map<String, Object> balanceSheet(
            Authentication a,
            @RequestParam(required = false) String asOf,
            @RequestParam(required = false) String compareAsOf,
            @RequestParam(defaultValue = "false") boolean zero) {
        return query.balanceSheet(Actor.of(a), asOf, compareAsOf, zero);
    }

    @GetMapping("/balance-sheet/export")
    ResponseEntity<String> exportBalanceSheet(
            Authentication a,
            @RequestParam(required = false) String asOf,
            @RequestParam(required = false) String compareAsOf,
            @RequestParam(defaultValue = "false") boolean zero) {
        var actor = Actor.of(a);
        String body = query.balanceSheetCsv(actor, asOf, compareAsOf, zero);
        String date = asOf == null || asOf.isBlank() ? Store.today().toString() : asOf.strip();
        query.recordExport(
                actor,
                "Balance sheet",
                "As of " + date
                        + (compareAsOf == null || compareAsOf.isBlank()
                                ? ""
                                : ", compared with " + compareAsOf.strip()));
        return csv(body, "balance-sheet-" + date + ".csv");
    }

    @GetMapping("/cash-accounts")
    Map<String, Object> cashAccounts(Authentication a) {
        return query.cashAccounts(Actor.of(a));
    }

    @GetMapping("/cash-book")
    Map<String, Object> cashBook(
            Authentication a,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.cashBook(Actor.of(a), account, from, to, limit, before);
    }

    @GetMapping("/cash-book/export")
    ResponseEntity<String> exportCashBook(
            Authentication a,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        var actor = Actor.of(a);
        var first = query.cashBook(actor, account, from, to, 1, null);
        String body = query.cashBookCsv(actor, account, from, to);
        @SuppressWarnings("unchecked")
        var acc = (Map<String, Object>) first.get("account");
        query.recordExport(
                actor, "Cash book " + acc.get("code"), "From " + first.get("from") + " to " + first.get("to"));
        return csv(body, "cash-book-" + acc.get("code") + "-" + first.get("from") + "-to-" + first.get("to") + ".csv");
    }

    private static String comparison(Map<String, Object> statement) {
        @SuppressWarnings("unchecked")
        var c = (Map<String, Object>) statement.get("comparison");
        return c == null ? "" : ", compared with " + c.get("from") + " to " + c.get("to");
    }

    private static ResponseEntity<String> csv(String body, String name) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + name.replaceAll("[^A-Za-z0-9._-]", "_") + "\"")
                .body(body);
    }
}
