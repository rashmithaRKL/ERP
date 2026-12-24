package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V80 demo data (fictional), through the real commands as the accountant persona, from the bank postings the earlier
 * seeds made (customer receipts, supplier payments and refunds): {@code BANK} is registered as an account at the
 * fictional <i>Lanka Commerce Bank (demo)</i>; a statement for the earlier part of the period is imported, every line
 * matched through the suggestions and the reconciliation finalised ten days ago; the current statement (with a Rs. 350
 * SMS-alert service charge, Rs. 1,245.60 interest and the latest payment not yet presented) is imported with its mapping
 * saved, and one suggestion confirmed — so the demo shows open suggestions, an unrecorded charge and interest, and an
 * unpresented payment. Idempotent: skipped once any {@code demo-v50-} key exists or without the accountant persona; one
 * transaction.
 */
@Component
@Order(DemoSeed.ORDER + 500)
@SeedsWorkspace(DemoPersonas.TENANT)
public class BankingDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BankingDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ENGLISH);
    static final String BANK_NAME = "Lanka Commerce Bank (demo)";

    private final Store s;
    private final BankAccountService accounts;
    private final StatementImportService imports;
    private final MatchingService matching;
    private final ReconciliationService reconciliations;
    private final BankingQuery query;
    private final TransactionTemplate tx;
    private final boolean demo;

    BankingDemoSeed(
            Store s,
            BankAccountService accounts,
            StatementImportService imports,
            MatchingService matching,
            ReconciliationService reconciliations,
            BankingQuery query,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.accounts = accounts;
        this.imports = imports;
        this.matching = matching;
        this.reconciliations = reconciliations;
        this.query = query;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Bank reconciliation demo data (V80) was not added: {}", e.getMessage());
        }
    }

    /** Seeds the demo tenant once (public for the demo seed test, which runs it inside a rolled-back transaction). */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v50-%' LIMIT 1", T)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", T, DemoPersonas.FINANCE.id())
                .isEmpty()) return;
        if (!s.list(
                        "SELECT 1 FROM bank_accounts b JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id WHERE b.tenant_id=? AND g.code='BANK'",
                        T)
                .isEmpty()) return;
        Actor finance = DemoPersonas.FINANCE;
        LocalDate today = Store.today();
        var bank = s.one("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", T);
        var first = s.list("""
                SELECT MIN(e.posting_date)::text AS d FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.account='BANK'""", T);
        // Forty days back, or the day before the first bank posting when that is earlier.
        LocalDate opening = today.minusDays(40);
        if (first.getFirst().get("d") != null) {
            LocalDate before =
                    LocalDate.parse(first.getFirst().get("d").toString()).minusDays(1);
            if (before.isBefore(opening)) opening = before;
        }
        BigDecimal openingBalance =
                dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                        JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.account='BANK' AND e.posting_date<=?""", BigDecimal.class, T, opening)).setScale(2, RoundingMode.HALF_UP);
        String accountId = str(
                accounts.register(
                        finance,
                        new BankingCommands.Account(
                                str(bank, "id"), BANK_NAME, "0081 2245 4821", opening.toString(), openingBalance),
                        "demo-v50-account"),
                "id");
        var account = BankingRules.account(s, finance, accountId, false);

        // 1. The earlier statement: every bank posting up to ten days ago, matched and reconciled.
        LocalDate earlier = today.minusDays(10);
        if (!earlier.isAfter(opening)) earlier = opening.plusDays(1);
        var ledger = s.list(
                BankingRules.LEDGER
                        + " WHERE l.tenant_id=? AND l.account='BANK' AND e.posting_date>? ORDER BY e.posting_date,e.created_at,l.id",
                T,
                opening);
        BigDecimal balance = openingBalance;
        var earlierRows = header();
        var currentRows = header();
        var current = new ArrayList<Map<String, Object>>();
        for (var l : ledger) {
            LocalDate d = LocalDate.parse(str(l, "posting_date"));
            if (d.isAfter(earlier)) current.add(l);
            else {
                balance = balance.add(dec(l.get("amount")));
                earlierRows.add(row(d, l, balance, true));
            }
        }
        if (earlier.isBefore(today)) {
            if (earlierRows.size() > 1) {
                imports.importStatement(
                        finance,
                        accountId,
                        new BankingCommands.Import(
                                "lcb-statement-earlier-demo.csv",
                                mapping(),
                                earlierRows,
                                openingBalance,
                                balance,
                                false),
                        "demo-v50-import-earlier");
                confirmSuggestions(finance, accountId, Integer.MAX_VALUE, "demo-v50-match-earlier");
            }
            String rec = str(
                    reconciliations.create(
                            finance,
                            accountId,
                            new BankingCommands.Reconciliation(earlier.toString(), balance),
                            "demo-v50-rec-earlier"),
                    "id");
            reconciliations.finalise(finance, rec, "demo-v50-rec-earlier-finalise");
        }

        // 2. The current statement: the later postings except the latest payment (not yet presented), cleared a day
        // later than booked every second line, plus a service charge and interest the books do not have yet.
        Map<String, Object> unpresented = null;
        for (var l : current) if (dec(l.get("amount")).signum() < 0) unpresented = l;
        var lines = new ArrayList<Object[]>();
        int n = 0;
        for (var l : current) {
            if (l == unpresented) continue;
            LocalDate d = LocalDate.parse(str(l, "posting_date"));
            boolean late = n++ % 2 == 1;
            LocalDate cleared = late && d.isBefore(today) ? d.plusDays(1) : d;
            lines.add(new Object[] {cleared, l, !late});
        }
        LocalDate chargeDate = today.minusDays(2).isAfter(earlier) ? today.minusDays(2) : today;
        LocalDate interestDate = today.minusDays(1).isAfter(earlier) ? today.minusDays(1) : today;
        lines.add(
                new Object[] {chargeDate, "SERVICE CHARGE SMS ALERTS", "SC-" + chargeDate.getMonthValue(), "-350.00"});
        lines.add(new Object[] {
            interestDate, "INTEREST CREDIT SAVINGS LINK", "INT-" + interestDate.getMonthValue(), "1245.60"
        });
        lines.sort((x, y) -> ((LocalDate) x[0]).compareTo((LocalDate) y[0]));
        BigDecimal running = balance;
        for (var x : lines) {
            LocalDate d = (LocalDate) x[0];
            if (x[1] instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                var l = (Map<String, Object>) m;
                running = running.add(dec(l.get("amount")));
                currentRows.add(row(d, l, running, (Boolean) x[2]));
            } else {
                BigDecimal amt = new BigDecimal((String) x[3]);
                running = running.add(amt);
                currentRows.add(List.of(
                        d.format(DMY),
                        (String) x[1],
                        (String) x[2],
                        amt.signum() < 0 ? money(amt.negate()) : "",
                        amt.signum() > 0 ? money(amt) : "",
                        money(running)));
            }
        }
        imports.importStatement(
                finance,
                accountId,
                new BankingCommands.Import(
                        "lcb-statement-current-demo.csv", mapping(), currentRows, balance, running, true),
                "demo-v50-import-current");
        // Partly matched: one suggestion confirmed, the rest left for the accountant.
        confirmSuggestions(finance, accountId, 1, "demo-v50-match-current");
        log.info(
                "Bank reconciliation demo data (V80) added for {} ({} ledger lines after {})",
                BankingRules.label(account),
                ledger.size(),
                opening);
    }

    private void confirmSuggestions(Actor finance, String accountId, int most, String key) {
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>)
                query.suggestions(finance, accountId, 5).get("items");
        var groups = new ArrayList<BankingCommands.Group>();
        for (var sug : items) {
            if (groups.size() >= most) break;
            groups.add(new BankingCommands.Group(
                    List.of(str(sug, "statementLineId")),
                    List.of(str(sug, "ledgerLineId")),
                    "SUGGESTED",
                    str(sug, "explanation"),
                    ((Number) sug.get("score")).intValue()));
        }
        if (!groups.isEmpty()) matching.match(finance, accountId, new BankingCommands.Match(groups), key);
    }

    private static List<List<String>> header() {
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Txn date", "Narration", "Cheque/Ref", "Withdrawals", "Deposits", "Balance"));
        return rows;
    }

    private static BankingCommands.Mapping mapping() {
        return new BankingCommands.Mapping(1, "dd/MM/yyyy", 0, 1, 2, "DEBIT_CREDIT", null, 3, 4, 5, ".");
    }

    /** A bank's line for a ledger posting; with {@code reference} the document's own reference or number shows. */
    private static List<String> row(LocalDate date, Map<String, Object> l, BigDecimal balance, boolean reference) {
        BigDecimal amount = dec(l.get("amount"));
        String party = l.get("party") == null ? "" : str(l, "party").toUpperCase(Locale.ROOT);
        String ref = l.get("document_reference") != null
                        && !str(l, "document_reference").isBlank()
                ? str(l, "document_reference")
                : l.get("document") != null ? str(l, "document") : str(l, "reference");
        String text = (amount.signum() > 0 ? "CEFT CREDIT " : "CHQ/TRANSFER ") + party;
        return List.of(
                date.format(DMY),
                text.strip(),
                reference ? ref : "",
                amount.signum() < 0 ? money(amount.negate()) : "",
                amount.signum() > 0 ? money(amount) : "",
                money(balance));
    }

    private static String money(BigDecimal value) {
        return String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }
}
