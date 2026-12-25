package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lk.dexlanka.erp.payables.PayablesQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.StatementQuery;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-27f daily reconciliation (FINANCE and ADMIN, read-only): for one date of the workspace, every subledger beside the
 * general ledger. Monetary lines compare source and ledger totals. Count lines compare records checked with the
 * records that match or have distinct references. Any non-zero difference flags a line.
 *
 * <ul>
 *   <li><b>Point of sale</b>, per register (with its warehouse and site): the day's sales and returns (revenue, output
 *       tax, each tender, cost of goods from the stock ledger) against their own journal entries dated that day;
 *       floats and drawer cash movements against the till account; each shift closed that day (the drawer the
 *       documents leave against the till cash its close cleared; the count variance against cash over/short); the
 *       till account's balance against the cash still held in shifts not closed by the end of the day; (V116) cash
 *       on delivery still due from customers and held by couriers against COD_RECEIVABLE and COURIER_CUSTODY; and
 *       (V118) the bank-transfer clearing account against the transfers still awaiting verification ({@link
 *       PosTransferReconciliation}).
 *   <li><b>Bank and cash</b>, per account: customer receipts and refunds, supplier payments (net of withholding tax)
 *       and refunds, their reversals, POS floats, banking, drawer movements and card or bank tenders, against the
 *       account's system postings of the day. Manual journals are excluded. A separate count checks for repeated
 *       outgoing cheques or supplier transfers still active on the report date.
 *   <li><b>Receivables and payables</b> (balances at the end of the day): customer open items against
 *       ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES, supplier open items against ACCOUNTS_PAYABLE and open supplier
 *       advances against SUPPLIER_ADVANCES ({@link SubledgerBalances}, the period-close formulas).
 *   <li><b>Stock</b>: the stock ledger's value against RAW_INVENTORY plus FG_INVENTORY, at the end of the day and for
 *       the day's movements. Today's report also compares quantity and value with the live balance of each lot.
 *   <li><b>Tax</b>, per tax account: the tax register ({@code tax_lines}) of the day against the account's system
 *       postings of the day; manual journals (remittances, adjustments) are listed beside.
 * </ul>
 *
 * Every query is scoped to the actor's workspace and to one date; reference lists are capped at {@value
 * #MAX_REFERENCES} with the full count beside them.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DailyReconciliationQuery {
    static final int MAX_REFERENCES = 20;
    static final String JOURNAL_ENTRY = "JOURNAL_ENTRY";

    static final String POS = "POS";
    static final String BANK_CASH = "BANK_CASH";
    static final String CONTROL = "CONTROL";
    static final String STOCK = "STOCK";
    static final String SERIALS = "SERIALS";
    static final String TAX = "TAX";

    private static final Map<String, String> SECTIONS = new LinkedHashMap<>();

    static {
        SECTIONS.put(POS, "Point of sale");
        SECTIONS.put(BANK_CASH, "Bank and cash");
        SECTIONS.put(CONTROL, "Receivables and payables");
        SECTIONS.put(STOCK, "Stock");
        SECTIONS.put(SERIALS, "Serials and warranty");
        SECTIONS.put(TAX, "Tax");
    }

    private static final List<String> INVENTORY = ControlReconciliation.INVENTORY;
    /** The longest run of days {@link #days} reports at once. */
    static final int MAX_DAYS = 31;

    private static final String TILL = "POS_CASH";
    // The internal bucket must be distinct from every real GL code (including a custom account named CUSTOMER).
    private static final String CUSTOMER = "@CUSTOMER";

    /**
     * The cash a shift's documents leave in its drawer (shift {@code x}): opening float + cash taken after change + cash
     * in − cash out − cash refunds. The same formula as the till's expected cash ({@code pos.PosLedger#drawer}); V123
     * leaves out an offline sale posted after its shift was counted (its cash settled the over the count recorded).
     */
    private static final String DRAWER = """
            x.opening_float
                 + COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
                             WHERE p.tenant_id=x.tenant_id AND p.session_id=x.id AND t.type='CASH' AND NOT p.settled_after_close),0)
                 + COALESCE((SELECT SUM(m.amount) FROM pos_cash_movements m WHERE m.tenant_id=x.tenant_id AND m.session_id=x.id AND m.kind='IN'),0)
                 - COALESCE((SELECT SUM(m.amount) FROM pos_cash_movements m WHERE m.tenant_id=x.tenant_id AND m.session_id=x.id AND m.kind='OUT'),0)
                 - COALESCE((SELECT SUM(f.amount) FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                             WHERE r.tenant_id=x.tenant_id AND r.session_id=x.id AND f.type='CASH'),0)""";

    /** True for an entry {@code e} that posts against opening equity: an opening balance, which no document owns. */
    private static final String OPENING = """
            EXISTS (SELECT 1 FROM journal_lines o WHERE o.tenant_id=e.tenant_id AND in_company(o.company_id) AND o.entry_id=e.id
                    AND o.account='OPENING_EQUITY')""";

    /** A register's sales and returns of the day (shifts of register {@code :r} with business date {@code :d}). */
    private static final String POS_DOCUMENTS = """
            SELECT 'POS_SALE' AS type,x.number,x.entry_id,x.net_amount AS net,x.tax_amount AS tax,x.total_amount AS total,
                   x.id AS document_id
            FROM pos_sales x JOIN pos_sessions ss ON ss.tenant_id=x.tenant_id AND ss.id=x.session_id
            WHERE ss.tenant_id=:t AND ss.register_id=:r AND ss.business_date=:d
            UNION ALL
            SELECT 'POS_RETURN',x.number,x.entry_id,-x.net_amount,-x.tax_amount,-x.total_amount,x.id
            FROM pos_returns x JOIN pos_sessions ss ON ss.tenant_id=x.tenant_id AND ss.id=x.session_id
            WHERE ss.tenant_id=:t AND ss.register_id=:r AND ss.business_date=:d""";

    private final NamedParameterJdbcTemplate named;
    private final StatementQuery customerAgeing;
    private final PayablesQuery supplierAgeing;

    DailyReconciliationQuery(Store s, StatementQuery customerAgeing, PayablesQuery supplierAgeing) {
        this.named = new NamedParameterJdbcTemplate(s.db());
        this.customerAgeing = customerAgeing;
        this.supplierAgeing = supplierAgeing;
    }

    /** One reconciliation line; the difference is source − ledger and any non-zero difference flags it. */
    static final class Line {
        final String section;
        final String code;
        final String title;
        final String basis;
        Map<String, Object> scope;
        boolean count;
        final List<String> accounts = new ArrayList<>();
        BigDecimal source = BigDecimal.ZERO;
        BigDecimal ledger = BigDecimal.ZERO;
        String detail = "";
        final List<Map<String, Object>> components = new ArrayList<>();
        final List<Map<String, Object>> references = new ArrayList<>();
        long referenceCount;
        Map<String, Object> link;

        Line(String section, String code, String title, String basis) {
            this.section = section;
            this.code = code;
            this.title = title;
            this.basis = basis;
        }

        BigDecimal difference() {
            return source.subtract(ledger);
        }

        boolean flagged() {
            return difference().signum() != 0;
        }

        Line link(String path, String label) {
            this.link = Map.of("path", path, "label", label);
            return this;
        }

        /** A drill-down key: the record's type, number, journal entry, date and id ({@code document_id}). */
        void reference(String type, Object documentId, Object number, Object entryId, Object date) {
            referenceCount++;
            if (references.size() >= MAX_REFERENCES) return;
            var r = new LinkedHashMap<String, Object>();
            r.put("type", type);
            r.put("number", number);
            r.put("entry_id", entryId);
            r.put("date", date == null ? null : date.toString());
            r.put("document_id", documentId);
            references.add(r);
        }

        /** A journal entry as a drill-down key (manual journals, reversals, entries no document owns). */
        void entry(Object entryId, Object reference, Object date) {
            reference(JOURNAL_ENTRY, entryId, reference, entryId, date);
        }

        Line component(String label, BigDecimal amount) {
            var c = new LinkedHashMap<String, Object>();
            c.put("label", label);
            c.put("amount", amount);
            components.add(c);
            return this;
        }

        Map<String, Object> toMap(String currency) {
            var out = new LinkedHashMap<String, Object>();
            out.put("section", section);
            out.put("code", code);
            out.put("title", title);
            out.put("basis", basis);
            out.put("unit", count ? "COUNT" : currency);
            out.put("scope", scope);
            out.put("accounts", accounts);
            out.put("source", source);
            out.put("ledger", ledger);
            out.put("difference", difference());
            out.put("flagged", flagged());
            out.put("detail", detail);
            out.put("components", components);
            out.put("references", references);
            out.put("reference_count", referenceCount);
            out.put("link", link);
            return out;
        }
    }

    // ------------------------------------------------------------------ endpoint

    /** The report of {@code date} (yyyy-MM-dd; today when blank). 400 for an invalid or future date. */
    public Map<String, Object> daily(Actor a, String date) {
        a.allow(FINANCE);
        LocalDate today = Store.today();
        return report(a, day(date, today, today, "date"), today);
    }

    /**
     * The summary of every day from {@code from} to {@code to} (default: the 14 days up to today), oldest first. 400 for
     * an invalid or future date, {@code from} after {@code to}, or more than {@value #MAX_DAYS} days.
     */
    public Map<String, Object> days(Actor a, String from, String to) {
        a.allow(FINANCE);
        LocalDate today = Store.today();
        LocalDate last = day(to, today, today, "to date");
        LocalDate first = day(from, last.minusDays(13), today, "from date");
        if (first.isAfter(last))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The from date must be on or before the to date");
        if (first.plusDays(MAX_DAYS - 1).isBefore(last))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose at most " + MAX_DAYS + " days at a time");
        var days = new ArrayList<Map<String, Object>>();
        for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) days.add(summary(a, d, today));
        var out = new LinkedHashMap<String, Object>();
        out.put("from", first.toString());
        out.put("to", last.toString());
        out.put("today", today.toString());
        out.put("days", days);
        return out;
    }

    /** One day's result without its lines: {@code {date, lines, flagged, balanced, flagged_sections}}. */
    public Map<String, Object> summary(Actor a, LocalDate d, LocalDate today) {
        var lines = lines(a, d, today);
        var flaggedSections = new ArrayList<String>();
        for (String code : SECTIONS.keySet())
            if (lines.stream().anyMatch(l -> l.section.equals(code) && l.flagged())) flaggedSections.add(code);
        long flagged = lines.stream().filter(Line::flagged).count();
        var out = new LinkedHashMap<String, Object>();
        out.put("date", d.toString());
        out.put("lines", (long) lines.size());
        out.put("flagged", flagged);
        out.put("balanced", flagged == 0);
        out.put("flagged_sections", flaggedSections);
        return out;
    }

    private static LocalDate day(String value, LocalDate fallback, LocalDate today, String what) {
        LocalDate d = value == null || value.isBlank() ? fallback : AccountingRules.date(value.strip(), what);
        if (d.getYear() < 1 || d.getYear() > 9999)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd " + what);
        if (d.isAfter(today))
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Choose a " + what + " up to today (" + today + ")");
        return d;
    }

    private Map<String, Object> report(Actor a, LocalDate d, LocalDate today) {
        var lines = lines(a, d, today);
        var workspace = named.queryForMap(
                "SELECT id,name,currency FROM tenants WHERE id=:t", SubledgerBalances.params(a.tenant(), d));
        var sections = new ArrayList<Map<String, Object>>();
        long flagged = 0;
        for (var e : SECTIONS.entrySet()) {
            var items = lines.stream()
                    .filter(l -> l.section.equals(e.getKey()))
                    .map(l -> l.toMap(str(workspace, "currency")))
                    .toList();
            long sectionFlagged = items.stream()
                    .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                    .count();
            flagged += sectionFlagged;
            var section = new LinkedHashMap<String, Object>();
            section.put("code", e.getKey());
            section.put("title", e.getValue());
            section.put("flagged", sectionFlagged);
            section.put("lines", items);
            sections.add(section);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("date", d.toString());
        out.put("today", today.toString());
        out.put(
                "workspace",
                Map.of(
                        "id",
                        workspace.get("id"),
                        "name",
                        workspace.get("name"),
                        "currency",
                        workspace.get("currency")));
        var summary = new LinkedHashMap<String, Object>();
        summary.put("lines", (long) lines.size());
        summary.put("flagged", flagged);
        summary.put("balanced", flagged == 0);
        out.put("summary", summary);
        // Only the current stock and serial balances exist. Provider settlement imports belong to MB-27d.
        String live = d.equals(today) ? "LIVE" : "NO_HISTORICAL_SNAPSHOT";
        var coverage = new LinkedHashMap<String, Object>();
        coverage.put("stock_balances", live);
        coverage.put("serial_units", live);
        coverage.put("provider_settlements", "UNAVAILABLE");
        out.put("coverage", coverage);
        out.put("sections", sections);
        return out;
    }

    /** Every line of the day, in section order. */
    private List<Line> lines(Actor a, LocalDate d, LocalDate today) {
        String tenant = a.tenant();
        var p = SubledgerBalances.params(tenant, d).addValue("d", d);
        var ledger = SubledgerBalances.ledger(named, tenant, d);
        var day = ControlReconciliation.dayPostings(named, p);
        var lines = new ArrayList<Line>();
        lines.addAll(pos(p));
        var transfers = PosTransferReconciliation.pending(named, p);
        if (transfers != null) lines.add(transfers);
        lines.addAll(PaymentReconciliation.cardSettlements(named, p));
        var online = PaymentReconciliation.onlineClearing(named, p);
        if (online != null) lines.add(online);
        lines.addAll(bankAndCash(p));
        lines.add(DailyReconciliationChecks.outgoing(named, p));
        lines.addAll(ControlReconciliation.controls(named, customerAgeing, supplierAgeing, a, p, ledger, day));
        lines.addAll(ControlReconciliation.stock(named, p, ledger, day));
        if (d.equals(today)) {
            lines.add(DailyReconciliationChecks.lots(named, p));
            lines.addAll(DailyReconciliationChecks.serials(named, p));
        }
        lines.addAll(tax(p));
        lines.addAll(taxBalances(p));
        return lines;
    }

    // ------------------------------------------------------------------ point of sale

    private List<Line> pos(MapSqlParameterSource p) {
        var lines = new ArrayList<Line>();
        for (var r : named.queryForList("""
                SELECT r.id,r.code,r.name,w.name AS warehouse,f.name AS site
                FROM pos_registers r
                JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                LEFT JOIN factories f ON f.tenant_id=w.tenant_id AND f.id=w.factory_id
                WHERE r.tenant_id=:t AND r.id IN (
                    SELECT x.register_id FROM pos_sessions x WHERE x.tenant_id=:t
                      AND (x.business_date=:d
                           OR (x.status='CLOSED' AND COALESCE(x.close_posting_date,x.business_date)=:d)))
                ORDER BY r.code""", p)) lines.addAll(register(p, r));
        var till = till(p);
        if (till != null) lines.add(till);
        lines.addAll(DailyReconciliationChecks.cod(named, p));
        return lines;
    }

    private static Map<String, Object> registerScope(Map<String, Object> r) {
        var scope = new LinkedHashMap<String, Object>();
        scope.put("type", "REGISTER");
        scope.put("id", r.get("id"));
        scope.put("code", r.get("code"));
        scope.put("name", r.get("name"));
        scope.put("warehouse", r.get("warehouse"));
        scope.put("site", r.get("site"));
        return scope;
    }

    private Line posLine(String code, String title, Map<String, Object> register) {
        var line = new Line(POS, code, title, "DAY");
        line.scope = registerScope(register);
        line.link("/pos?tab=sessions", "Open till sessions");
        return line;
    }

    private List<Line> register(MapSqlParameterSource base, Map<String, Object> register) {
        var p = new MapSqlParameterSource(base.getValues()).addValue("r", register.get("id"));
        var lines = new ArrayList<Line>();
        var docs = named.queryForList(POS_DOCUMENTS + " ORDER BY 2", p);
        if (!docs.isEmpty()) {
            // Signed (debit − credit) per account in the documents' own entries, dated the business date.
            var byAccount = new HashMap<String, BigDecimal>();
            var income = new HashSet<String>();
            for (var r : named.queryForList("WITH docs AS (" + POS_DOCUMENTS + """
                    )
                    SELECT l.account,g.type,COALESCE(SUM(l.debit-l.credit),0) AS amount
                    FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                    LEFT JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                    WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND e.id IN (SELECT entry_id FROM docs)
                    GROUP BY l.account,g.type""", p)) {
                byAccount.merge(str(r, "account"), dec(r.get("amount")), BigDecimal::add);
                if ("INCOME".equals(r.get("type"))) income.add(str(r, "account"));
            }
            var taxAccounts = new TreeSet<>(named.queryForList("""
                    SELECT output_account_code FROM tax_codes WHERE tenant_id=:t
                    UNION SELECT account_code FROM tax_lines
                    WHERE tenant_id=:t AND in_company(tax_lines.company_id) AND posting_date=:d AND direction='OUTPUT' AND source_type IN ('POS_SALE','POS_RETURN')""", p, String.class));
            taxAccounts.removeAll(income);

            var revenue = posLine("POS_REVENUE", "Sales less returns: revenue (net of tax)", register);
            var tax = posLine("POS_OUTPUT_TAX", "Sales less returns: output tax", register);
            var cost = posLine("POS_COST", "Goods sold less restocked: stock ledger value", register);
            var takings = posLine("POS_TAKINGS", "Receipt totals less returns: tenders posted", register);
            for (var d : docs) {
                revenue.source = revenue.source.add(dec(d.get("net")));
                tax.source = tax.source.add(dec(d.get("tax")));
                takings.source = takings.source.add(dec(d.get("total")));
                for (var l : List.of(revenue, tax, takings, cost))
                    l.reference(
                            str(d, "type"),
                            d.get("document_id"),
                            d.get("number"),
                            d.get("entry_id"),
                            base.getValue("d"));
            }
            for (String account : new TreeSet<>(income)) {
                revenue.accounts.add(account);
                revenue.ledger = revenue.ledger.subtract(byAccount.getOrDefault(account, BigDecimal.ZERO));
            }
            for (String account : taxAccounts) {
                if (!byAccount.containsKey(account)) continue;
                tax.accounts.add(account);
                tax.ledger = tax.ledger.subtract(byAccount.get(account));
            }
            revenue.detail = docs.size() + " receipt" + (docs.size() == 1 ? "" : "s")
                    + " and returns; revenue is credited to the income accounts of their entries";
            tax.detail = "Output tax of the receipts less returns, against the tax accounts credited by their entries";
            lines.add(revenue);
            lines.add(tax);

            // Tenders per settlement account; on account and store credit together (an on-account refund can move
            // between receivables and customer advances inside one entry).
            var tenders = new TreeMap<String, Line>();
            for (var t : named.queryForList("""
                    SELECT CASE WHEN t.type IN ('ON_ACCOUNT','STORE_CREDIT') THEN '@CUSTOMER' ELSE t.account END AS bucket,
                           'POS_SALE' AS type,x.number,x.entry_id,SUM(t.amount) AS amount,x.id AS document_id
                    FROM pos_sale_tenders t JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                    JOIN pos_sessions ss ON ss.tenant_id=x.tenant_id AND ss.id=x.session_id
                    WHERE ss.tenant_id=:t AND ss.register_id=:r AND ss.business_date=:d
                    GROUP BY 1,3,4,6
                    UNION ALL
                    SELECT CASE WHEN f.type IN ('ON_ACCOUNT','STORE_CREDIT') THEN '@CUSTOMER' ELSE f.account END,
                           'POS_RETURN',x.number,x.entry_id,-SUM(f.amount),x.id
                    FROM pos_refunds f JOIN pos_returns x ON x.tenant_id=f.tenant_id AND x.id=f.return_id
                    JOIN pos_sessions ss ON ss.tenant_id=x.tenant_id AND ss.id=x.session_id
                    WHERE ss.tenant_id=:t AND ss.register_id=:r AND ss.business_date=:d
                    GROUP BY 1,3,4,6
                    ORDER BY 1,3""", p)) {
                String bucket = str(t, "bucket");
                var line = tenders.computeIfAbsent(bucket, b -> {
                    var l = posLine(
                            "POS_TENDER",
                            b.equals(CUSTOMER)
                                    ? "Tenders less refunds: on account and store credit"
                                    : "Tenders less refunds: " + b,
                            register);
                    if (b.equals(CUSTOMER)) l.accounts.addAll(List.of("ACCOUNTS_RECEIVABLE", "CUSTOMER_ADVANCES"));
                    else l.accounts.add(b);
                    return l;
                });
                line.source = line.source.add(dec(t.get("amount")));
                line.reference(
                        str(t, "type"), t.get("document_id"), t.get("number"), t.get("entry_id"), base.getValue("d"));
            }
            var tenderAccounts = new TreeSet<String>(List.of("ACCOUNTS_RECEIVABLE", "CUSTOMER_ADVANCES"));
            for (var line : tenders.values()) {
                for (String account : line.accounts)
                    line.ledger = line.ledger.add(byAccount.getOrDefault(account, BigDecimal.ZERO));
                tenderAccounts.addAll(line.accounts);
                line.detail = "Payments taken less refunds given, against the " + String.join(" and ", line.accounts)
                        + " postings of the receipts' entries";
            }
            // Takings: what the receipts say was paid, against everything their entries post to tender accounts.
            for (String account : tenderAccounts) {
                BigDecimal posted = byAccount.getOrDefault(account, BigDecimal.ZERO);
                if (posted.signum() == 0 && !tenders.containsKey(account)) continue;
                takings.accounts.add(account);
                takings.ledger = takings.ledger.add(posted);
            }
            takings.detail = "Receipt totals less return totals, against the cash, card, bank, receivable and store"
                    + " credit postings of their entries";
            lines.add(takings);
            lines.addAll(tenders.values());

            cost.source = dec(named.queryForObject("WITH docs AS (" + POS_DOCUMENTS + """
                    )
                    SELECT COALESCE(SUM(-l.value_delta),0) FROM docs
                    JOIN stock_ledger l ON l.tenant_id=:t AND in_company(l.company_id) AND l.reference=docs.number
                     AND l.reason=CASE WHEN docs.type='POS_SALE' THEN 'POS_SALE' ELSE 'POS_RETURN' END""", p, BigDecimal.class));
            cost.accounts.addAll(INVENTORY);
            for (String account : INVENTORY)
                cost.ledger = cost.ledger.subtract(byAccount.getOrDefault(account, BigDecimal.ZERO));
            cost.detail = "Stock-ledger value issued by the receipts less goods restocked by returns, against the"
                    + " inventory credited by their entries";
            lines.add(cost);
        }

        var movements = named.queryForList("""
                SELECT 'POS_FLOAT' AS type,x.number,x.open_entry_id AS entry_id,x.opening_float AS amount,x.id AS document_id
                FROM pos_sessions x WHERE x.tenant_id=:t AND x.register_id=:r AND x.business_date=:d AND x.opening_float>0
                UNION ALL
                SELECT 'POS_CASH_' || m.kind,m.number,m.entry_id,CASE WHEN m.kind='IN' THEN m.amount ELSE -m.amount END,m.id
                FROM pos_cash_movements m JOIN pos_sessions x ON x.tenant_id=m.tenant_id AND x.id=m.session_id
                WHERE x.tenant_id=:t AND x.register_id=:r AND x.business_date=:d AND m.kind<>'NO_SALE'
                ORDER BY 2""", p);
        if (!movements.isEmpty()) {
            var line = posLine("POS_CASH_MOVEMENTS", "Opening floats and drawer cash in and out", register);
            line.accounts.add(TILL);
            for (var m : movements) {
                line.source = line.source.add(dec(m.get("amount")));
                line.reference(
                        str(m, "type"), m.get("document_id"), m.get("number"), m.get("entry_id"), base.getValue("d"));
            }
            line.ledger = dec(named.queryForObject("""
                    SELECT COALESCE(SUM(l.debit-l.credit),0)
                    FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                    WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND l.account='POS_CASH' AND e.id IN (
                        SELECT x.open_entry_id FROM pos_sessions x
                        WHERE x.tenant_id=:t AND x.register_id=:r AND x.business_date=:d
                        UNION SELECT m.entry_id FROM pos_cash_movements m
                        JOIN pos_sessions x ON x.tenant_id=m.tenant_id AND x.id=m.session_id
                        WHERE x.tenant_id=:t AND x.register_id=:r AND x.business_date=:d)""", p, BigDecimal.class));
            line.detail = "Floats put in the drawer and cash paid in less cash paid out, against the till account";
            lines.add(line);
        }

        for (var x : named.queryForList(
                "SELECT x.id,x.number,x.business_date,x.expected_cash,x.counted_cash,x.close_entry_id,x.cash_destination,"
                        + DRAWER + " AS drawer,"
                        + """
                        (SELECT COALESCE(SUM(l.credit-l.debit),0) FROM journal_entries e
                         JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                         WHERE e.tenant_id=x.tenant_id AND in_company(e.company_id) AND e.id=x.close_entry_id AND e.posting_date=:d
                           AND l.account='POS_CASH') AS cleared,
                        (SELECT COALESCE(SUM(l.credit-l.debit),0) FROM journal_entries e
                         JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                         WHERE e.tenant_id=x.tenant_id AND in_company(e.company_id) AND e.id=x.close_entry_id AND e.posting_date=:d
                           AND l.account='CASH_OVER_SHORT') AS over_short
                        FROM pos_sessions x
                        WHERE x.tenant_id=:t AND x.register_id=:r AND x.status='CLOSED'
                          AND COALESCE(x.close_posting_date,x.business_date)=:d
                        ORDER BY x.number""",
                p)) {
            BigDecimal expected = dec(x.get("expected_cash"));
            BigDecimal counted = dec(x.get("counted_cash"));
            var cleared =
                    posLine("POS_SHIFT_CLOSE", "Shift " + x.get("number") + " close: till cash cleared", register);
            cleared.accounts.add(TILL);
            cleared.source = dec(x.get("drawer"));
            cleared.ledger = dec(x.get("cleared"));
            cleared.detail = "Cash the shift's documents leave in the drawer (business date " + x.get("business_date")
                    + "), against the till cash its close credited. Expected " + readable(expected)
                    + ", counted " + readable(counted) + " to " + x.get("cash_destination");
            cleared.reference("POS_SESSION", x.get("id"), x.get("number"), x.get("close_entry_id"), base.getValue("d"));
            lines.add(cleared);
            var variance = posLine(
                    "POS_SHIFT_VARIANCE",
                    "Shift " + x.get("number") + " close: count variance (counted − expected)",
                    register);
            variance.accounts.add("CASH_OVER_SHORT");
            variance.source = counted.subtract(expected);
            variance.ledger = dec(x.get("over_short"));
            variance.detail = "Counted " + readable(counted) + " against expected " + readable(expected)
                    + ". Cash over/short receives a credit for an overage and a debit for a shortage";
            variance.reference(
                    "POS_SESSION", x.get("id"), x.get("number"), x.get("close_entry_id"), base.getValue("d"));
            lines.add(variance);
            lines.addAll(counts(p, x, register));
        }
        return lines;
    }

    /**
     * Cash-up of the card and bank methods of a closed shift {@code x}: the shift's tenders less refunds of each counted
     * method against the count entered at the close (the terminal batch or bank total). Not posted to the ledger.
     */
    private List<Line> counts(MapSqlParameterSource base, Map<String, Object> x, Map<String, Object> register) {
        var p = new MapSqlParameterSource(base.getValues()).addValue("s", x.get("id"));
        var out = new ArrayList<Line>();
        for (var c : named.queryForList("""
                SELECT c.method_id,m.name,c.method_type,c.counted,c.expected,
                       COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t
                                 JOIN pos_sales ps ON ps.tenant_id=t.tenant_id AND ps.id=t.sale_id
                                 WHERE ps.tenant_id=:t AND ps.session_id=:s AND t.method_id=c.method_id),0)
                     - COALESCE((SELECT SUM(f.amount) FROM pos_refunds f
                                 JOIN pos_returns pr ON pr.tenant_id=f.tenant_id AND pr.id=f.return_id
                                 WHERE pr.tenant_id=:t AND pr.session_id=:s AND f.method_id=c.method_id),0) AS taken
                FROM pos_session_counts c
                JOIN pos_payment_methods m ON m.tenant_id=c.tenant_id AND m.id=c.method_id
                WHERE c.tenant_id=:t AND c.session_id=:s AND c.method_type<>'CASH'
                ORDER BY m.name,c.method_id""", p)) {
            var line = posLine(
                    "POS_SHIFT_COUNT",
                    "Shift " + x.get("number") + " cash-up: " + c.get("name") + " tenders against the count",
                    register);
            line.source = dec(c.get("taken"));
            line.ledger = dec(c.get("counted"));
            line.detail = c.get("name") + " tenders less refunds of the shift, against the "
                    + ("CARD".equals(c.get("method_type")) ? "terminal batch" : "bank")
                    + " total counted at the close (not posted; settlement is reconciled with the bank)";
            line.reference("POS_SESSION", x.get("id"), x.get("number"), x.get("close_entry_id"), base.getValue("d"));
            out.add(line);
        }
        return out;
    }

    /**
     * The till account at the end of the day against the cash held in shifts not closed by then (open, awaiting
     * review, or closed on a later posting date). Null when the workspace has never used POS and the account is empty.
     */
    private Line till(MapSqlParameterSource p) {
        var held = named.queryForList(
                "SELECT x.id,x.number,x.status,x.business_date," + DRAWER + " AS drawer FROM pos_sessions x"
                        + " WHERE x.tenant_id=:t AND x.business_date<=:d AND NOT (x.status='CLOSED'"
                        + " AND COALESCE(x.close_posting_date,x.business_date)<=:d) ORDER BY x.business_date,x.number",
                p);
        BigDecimal balance = dec(named.queryForObject("""
                SELECT COALESCE(SUM(l.debit-l.credit),0)
                FROM journal_lines l JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                WHERE l.tenant_id=:t AND in_company(l.company_id) AND l.account='POS_CASH' AND e.posting_date<=:d""", p, BigDecimal.class));
        boolean used = !named.queryForList(
                        "SELECT 1 FROM pos_sessions WHERE tenant_id=:t AND business_date<=:d LIMIT 1", p)
                .isEmpty();
        if (!used && balance.signum() == 0) return null;
        var line = new Line(POS, "POS_TILL_BALANCE", "Till cash account at the end of the day", "BALANCE");
        line.scope = workspace();
        line.accounts.add(TILL);
        for (var x : held) {
            line.source = line.source.add(dec(x.get("drawer")));
            line.reference("POS_SESSION", x.get("id"), x.get("number"), null, x.get("business_date"));
        }
        line.ledger = balance;
        line.detail = held.isEmpty()
                ? "Every shift is closed; the till account should be empty"
                : held.size() + " shift" + (held.size() == 1 ? "" : "s")
                        + " still hold cash (open, awaiting review or closed later)";
        line.link("/pos?tab=sessions", "Open till sessions");
        return line;
    }

    // ------------------------------------------------------------------ bank and cash

    /**
     * The day's cash movements per settlement account, each signed as the account moves (+ debit, − credit), with its
     * document and entry: receipts and payments of receivables and payables (POS-owned receipts settle to the till or
     * to sales returns and are left out with them), POS floats, banking, drawer movements and card or bank tenders.
     */
    private static final String CASH_DOCUMENTS = """
            SELECT r.settlement_account AS account,'CUSTOMER_RECEIPT' AS type,r.number,r.entry_id,r.amount,r.id AS document_id
            FROM customer_receipts r WHERE r.tenant_id=:t AND in_company(r.company_id) AND r.receipt_date=:d
            UNION ALL
            SELECT r.settlement_account,'CUSTOMER_RECEIPT_REVERSAL',r.number,r.reversal_entry_id,-r.amount,r.id
            FROM customer_receipts r WHERE r.tenant_id=:t AND in_company(r.company_id) AND r.status='REVERSED' AND r.reversed_on=:d
            UNION ALL
            SELECT f.settlement_account,'CUSTOMER_REFUND',f.number,f.entry_id,-f.amount,f.id
            FROM customer_refunds f WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.refund_date=:d
            UNION ALL
            SELECT f.settlement_account,'CUSTOMER_REFUND_REVERSAL',f.number,f.reversal_entry_id,f.amount,f.id
            FROM customer_refunds f WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.status='REVERSED' AND f.reversed_on=:d
            UNION ALL
            SELECT p.settlement_account,'SUPPLIER_PAYMENT',p.number,p.entry_id,-(p.amount-COALESCE(w.tax,0)),p.id
            FROM supplier_payments p LEFT JOIN wht_certificates w ON w.tenant_id=p.tenant_id AND in_company(w.company_id) AND w.payment_id=p.id
            WHERE p.tenant_id=:t AND in_company(p.company_id) AND p.status IN ('POSTED','REVERSED') AND p.payment_date=:d
            UNION ALL
            SELECT p.settlement_account,'SUPPLIER_PAYMENT_REVERSAL',p.number,p.reversal_entry_id,p.amount-COALESCE(w.tax,0),p.id
            FROM supplier_payments p LEFT JOIN wht_certificates w ON w.tenant_id=p.tenant_id AND in_company(w.company_id) AND w.payment_id=p.id
            WHERE p.tenant_id=:t AND in_company(p.company_id) AND p.status='REVERSED' AND p.reversal_date=:d
            UNION ALL
            SELECT f.settlement_account,'SUPPLIER_REFUND',f.number,f.entry_id,f.amount,f.id
            FROM supplier_refunds f WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.refund_date=:d
            UNION ALL
            SELECT f.settlement_account,'SUPPLIER_REFUND_REVERSAL',f.number,f.reversal_entry_id,-f.amount,f.id
            FROM supplier_refunds f WHERE f.tenant_id=:t AND in_company(f.company_id) AND f.status='REVERSED' AND f.reversal_date=:d
            UNION ALL
            SELECT x.float_source,'POS_FLOAT',x.number,x.open_entry_id,-x.opening_float,x.id
            FROM pos_sessions x WHERE x.tenant_id=:t AND x.business_date=:d AND x.opening_float>0
            UNION ALL
            SELECT x.cash_destination,'POS_BANKING',x.number,x.close_entry_id,x.counted_cash,x.id
            FROM pos_sessions x WHERE x.tenant_id=:t AND x.status='CLOSED'
              AND COALESCE(x.close_posting_date,x.business_date)=:d AND x.counted_cash>0
            UNION ALL
            SELECT m.account,'POS_CASH_' || m.kind,m.number,m.entry_id,CASE WHEN m.kind='IN' THEN -m.amount ELSE m.amount END,m.id
            FROM pos_cash_movements m JOIN pos_sessions x ON x.tenant_id=m.tenant_id AND x.id=m.session_id
            WHERE x.tenant_id=:t AND x.business_date=:d AND m.kind<>'NO_SALE'
            UNION ALL
            SELECT t.account,'POS_SALE',p.number,p.entry_id,t.amount,p.id
            FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
            JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id
            WHERE x.tenant_id=:t AND x.business_date=:d AND t.type IN ('CARD','BANK')
            UNION ALL
            SELECT f.account,'POS_RETURN',r.number,r.entry_id,-f.amount,r.id
            FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
            JOIN pos_sessions x ON x.tenant_id=r.tenant_id AND x.id=r.session_id
            WHERE x.tenant_id=:t AND x.business_date=:d AND f.type IN ('CARD','BANK')""" + PosTransferReconciliation.DOCUMENTS;

    private List<Line> bankAndCash(MapSqlParameterSource p) {
        var accounts = new TreeMap<String, Line>();
        var names = new HashMap<String, Map<String, Object>>();
        // Bank and cash accounts: BANK, CASH, registered bank accounts and card/bank tender accounts, plus every asset
        // account a document of the day settles to (never the till, receivables or another control account).
        for (var r : named.queryForList("""
                SELECT g.code,g.name,g.type,
                       (SELECT b.bank_name || ' ····' || b.account_last4 FROM bank_accounts b
                        WHERE b.tenant_id=g.tenant_id AND b.gl_account_id=g.id LIMIT 1) AS bank,
                       (g.code IN ('BANK','CASH','CARD_CLEARING')
                        OR EXISTS (SELECT 1 FROM bank_accounts b WHERE b.tenant_id=g.tenant_id AND b.gl_account_id=g.id)
                        OR EXISTS (SELECT 1 FROM pos_payment_methods m
                                   WHERE m.tenant_id=g.tenant_id AND m.account=g.code AND m.type IN ('CARD','BANK'))) AS cash
                FROM gl_accounts g WHERE g.tenant_id=:t AND g.type='ASSET'
                  AND g.code NOT IN ('POS_CASH','ACCOUNTS_RECEIVABLE','RAW_INVENTORY','FG_INVENTORY','WIP','REWORK_WIP',
                                     'SUPPLIER_ADVANCES','INPUT_TAX','COD_RECEIVABLE','COURIER_CUSTODY')""", p)) names.put(str(r, "code"), r);
        var documentEntries = new HashMap<String, Set<String>>();
        for (var m : named.queryForList(CASH_DOCUMENTS + " ORDER BY 1,2,3", p)) {
            String account = str(m, "account");
            if (!names.containsKey(account)) continue;
            if (m.get("entry_id") != null)
                documentEntries.computeIfAbsent(account, a -> new HashSet<>()).add(str(m, "entry_id"));
            var line = accounts.computeIfAbsent(account, a -> cashLine(a, names.get(a)));
            line.source = line.source.add(dec(m.get("amount")));
            line.reference(str(m, "type"), m.get("document_id"), m.get("number"), m.get("entry_id"), p.getValue("d"));
        }
        // The accounts' postings of the day: system postings are reconciled, manual journals listed beside.
        var cashAccounts = names.values().stream()
                .filter(r -> Boolean.TRUE.equals(r.get("cash")))
                .map(r -> str(r, "code"))
                .toList();
        var watched = new TreeSet<String>(accounts.keySet());
        watched.addAll(cashAccounts);
        if (watched.isEmpty()) return List.of();
        var manual = new HashMap<String, BigDecimal>();
        var manualCount = new HashMap<String, Long>();
        // Opening balances (any entry against OPENING_EQUITY) have no document either and are left out like journals.
        for (var r : named.queryForList(
                """
                SELECT l.account,e.source='SYSTEM' AND NOT %s AS system,
                       COALESCE(SUM(l.debit-l.credit),0) AS amount,COUNT(DISTINCT e.id) AS entries
                FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND l.account IN (:accounts)
                GROUP BY 1,2""".formatted(OPENING), new MapSqlParameterSource(p.getValues()).addValue("accounts", watched))) {
            String account = str(r, "account");
            if (Boolean.TRUE.equals(r.get("system"))) {
                var line = accounts.computeIfAbsent(account, a -> cashLine(a, names.get(a)));
                line.ledger = line.ledger.add(dec(r.get("amount")));
            } else {
                manual.merge(account, dec(r.get("amount")), BigDecimal::add);
                manualCount.merge(account, ((Number) r.get("entries")).longValue(), Long::sum);
            }
        }
        if (accounts.isEmpty()) return List.of();
        // System entries of the day on these accounts that no document of the day owns (the drill-down of a break).
        for (var e : named.queryForList(
                """
                SELECT DISTINCT l.account,e.id,e.reference
                FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND e.source='SYSTEM' AND l.account IN (:accounts)
                  AND NOT %s
                ORDER BY 1,3""".formatted(OPENING),
                new MapSqlParameterSource(p.getValues()).addValue("accounts", accounts.keySet()))) {
            String account = str(e, "account");
            if (documentEntries.getOrDefault(account, Set.of()).contains(str(e, "id"))) continue;
            var line = accounts.get(account);
            if (line != null)
                line.reference("UNMATCHED_ENTRY", e.get("id"), e.get("reference"), e.get("id"), p.getValue("d"));
        }
        var out = new ArrayList<Line>();
        for (var line : accounts.values()) {
            String account = line.accounts.getFirst();
            BigDecimal other = manual.getOrDefault(account, BigDecimal.ZERO);
            long others = manualCount.getOrDefault(account, 0L);
            line.detail = "Receipts, payments, refunds and POS cash of the day, against the account's system postings"
                    + (others == 0
                            ? ""
                            : "; " + others + " manual journal" + (others == 1 ? "" : "s")
                                    + " or opening balance" + (others == 1 ? "" : "s") + " moved it by "
                                    + readable(other) + " (excluded)");
            out.add(line);
        }
        return out;
    }

    private static Line cashLine(String account, Map<String, Object> names) {
        var line = new Line(BANK_CASH, "CASH_ACCOUNT", "Receipts and payments: " + account, "DAY");
        var scope = new LinkedHashMap<String, Object>();
        scope.put("type", "ACCOUNT");
        scope.put("code", account);
        scope.put("name", names == null ? account : names.get("name"));
        scope.put("bank", names == null ? null : names.get("bank"));
        line.scope = scope;
        line.accounts.add(account);
        line.link("/accounting?tab=cash-book", "Open the cash book");
        return line;
    }

    // ------------------------------------------------------------------ receivables, payables and stock

    static Map<String, Object> workspace() {
        return Map.of("type", "WORKSPACE");
    }

    // ------------------------------------------------------------------ tax

    private List<Line> tax(MapSqlParameterSource p) {
        var lines = new TreeMap<String, Line>();
        var types = new HashMap<String, String>();
        for (var r : named.queryForList(
                "SELECT code,type FROM gl_accounts WHERE tenant_id=:t AND code IN ("
                        + "SELECT output_account_code FROM tax_codes WHERE tenant_id=:t"
                        + " UNION SELECT input_account_code FROM tax_codes WHERE tenant_id=:t"
                        + " UNION SELECT account_code FROM tax_lines WHERE tenant_id=:t AND in_company(tax_lines.company_id) AND posting_date=:d)",
                p)) types.put(str(r, "code"), str(r, "type"));
        if (types.isEmpty()) return List.of();
        // The register in credit terms (output and withheld tax credit their account, input tax debits it).
        for (var r : named.queryForList("""
                SELECT account_code,source_type,source_id,source_number,
                       COALESCE(SUM(CASE WHEN direction='INPUT' THEN -tax ELSE tax END),0) AS credit
                FROM tax_lines WHERE tenant_id=:t AND in_company(tax_lines.company_id) AND posting_date=:d
                GROUP BY 1,2,3,4 ORDER BY 1,4""", p)) {
            String account = str(r, "account_code");
            var line = lines.computeIfAbsent(account, a -> taxLine(a, types.get(a)));
            line.source = line.source.add(dec(r.get("credit")));
            line.reference(str(r, "source_type"), r.get("source_id"), r.get("source_number"), null, p.getValue("d"));
        }
        var manual = new HashMap<String, BigDecimal>();
        var manualCount = new HashMap<String, Long>();
        for (var r : named.queryForList(
                """
                SELECT l.account,e.source='SYSTEM' AS system,COALESCE(SUM(l.credit-l.debit),0) AS credit,
                       COUNT(DISTINCT e.id) AS entries
                FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND l.account IN (:accounts)
                GROUP BY 1,2""", new MapSqlParameterSource(p.getValues()).addValue("accounts", types.keySet()))) {
            String account = str(r, "account");
            if (Boolean.TRUE.equals(r.get("system"))) {
                var line = lines.computeIfAbsent(account, a -> taxLine(a, types.get(a)));
                line.ledger = line.ledger.add(dec(r.get("credit")));
            } else {
                manual.merge(account, dec(r.get("credit")), BigDecimal::add);
                manualCount.merge(account, ((Number) r.get("entries")).longValue(), Long::sum);
            }
        }
        if (!lines.isEmpty()) {
            // Supplier invoice journals use the supplier's reference, while tax lines keep the internal number.
            // Match only on the same tenant, account and date to avoid hiding an entry on a different tax account.
            for (var e : named.queryForList(
                    """
                    SELECT DISTINCT l.account,e.id,e.reference
                    FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                    WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date=:d AND e.source='SYSTEM' AND l.account IN (:accounts)
                      AND NOT EXISTS (
                          SELECT 1 FROM tax_lines t
                          LEFT JOIN supplier_invoices i ON t.source_type='SUPPLIER_INVOICE'
                            AND i.tenant_id=t.tenant_id AND in_company(i.company_id) AND i.id=t.source_id
                          WHERE t.tenant_id=e.tenant_id AND in_company(t.company_id) AND t.posting_date=e.posting_date
                            AND t.account_code=l.account AND COALESCE(i.supplier_reference,t.source_number)=e.reference)
                    ORDER BY 1,3""", new MapSqlParameterSource(p.getValues()).addValue("accounts", lines.keySet()))) {
                lines.get(str(e, "account"))
                        .reference("UNMATCHED_ENTRY", e.get("id"), e.get("reference"), e.get("id"), p.getValue("d"));
            }
        }
        var out = new ArrayList<Line>();
        for (var line : lines.values()) {
            String account = line.accounts.getFirst();
            boolean debit = "ASSET".equals(types.get(account));
            if (debit) {
                line.source = line.source.negate();
                line.ledger = line.ledger.negate();
            }
            long others = manualCount.getOrDefault(account, 0L);
            BigDecimal other = manual.getOrDefault(account, BigDecimal.ZERO);
            line.detail = (debit ? "Input tax recoverable (debit)" : "Tax payable (credit)")
                    + " recorded in the tax register, against the account's system postings"
                    + (others == 0
                            ? ""
                            : "; " + others + " manual journal" + (others == 1 ? "" : "s") + " moved it by "
                                    + readable(debit ? other.negate() : other) + " (excluded)");
            out.add(line);
        }
        return out;
    }

    /**
     * Each tax account at the end of the day: the tax register to date against the account's system postings to date.
     * Manual journals (remittances, adjustments) are left out and named in the detail with the account's full balance.
     */
    private List<Line> taxBalances(MapSqlParameterSource p) {
        var types = new HashMap<String, String>();
        for (var r : named.queryForList(
                "SELECT code,type FROM gl_accounts WHERE tenant_id=:t AND code IN ("
                        + "SELECT output_account_code FROM tax_codes WHERE tenant_id=:t"
                        + " UNION SELECT input_account_code FROM tax_codes WHERE tenant_id=:t"
                        + " UNION SELECT DISTINCT account_code FROM tax_lines WHERE tenant_id=:t AND in_company(tax_lines.company_id) AND posting_date<=:d)",
                p)) types.put(str(r, "code"), str(r, "type"));
        if (types.isEmpty()) return List.of();
        var register = new HashMap<String, BigDecimal>();
        for (var r : named.queryForList("""
                SELECT account_code,COALESCE(SUM(CASE WHEN direction='INPUT' THEN -tax ELSE tax END),0) AS credit
                FROM tax_lines WHERE tenant_id=:t AND in_company(tax_lines.company_id) AND posting_date<=:d GROUP BY 1""", p)) register.put(str(r, "account_code"), dec(r.get("credit")));
        var system = new HashMap<String, BigDecimal>();
        var manual = new HashMap<String, BigDecimal>();
        var manualCount = new HashMap<String, Long>();
        for (var r : named.queryForList(
                """
                SELECT l.account,e.source='SYSTEM' AS system,COALESCE(SUM(l.credit-l.debit),0) AS credit,
                       COUNT(DISTINCT e.id) AS entries
                FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date<=:d AND l.account IN (:accounts)
                GROUP BY 1,2""", new MapSqlParameterSource(p.getValues()).addValue("accounts", types.keySet()))) {
            String account = str(r, "account");
            if (Boolean.TRUE.equals(r.get("system"))) system.merge(account, dec(r.get("credit")), BigDecimal::add);
            else {
                manual.merge(account, dec(r.get("credit")), BigDecimal::add);
                manualCount.merge(account, ((Number) r.get("entries")).longValue(), Long::sum);
            }
        }
        var out = new ArrayList<Line>();
        for (String account : new TreeSet<>(types.keySet())) {
            BigDecimal source = register.getOrDefault(account, BigDecimal.ZERO);
            BigDecimal ledger = system.getOrDefault(account, BigDecimal.ZERO);
            BigDecimal other = manual.getOrDefault(account, BigDecimal.ZERO);
            if (source.signum() == 0 && ledger.signum() == 0 && other.signum() == 0) continue;
            boolean debit = "ASSET".equals(types.get(account));
            var line = new Line(TAX, "TAX_ACCOUNT_BALANCE", "Tax register to date: " + account, "BALANCE");
            var scope = new LinkedHashMap<String, Object>();
            scope.put("type", "ACCOUNT");
            scope.put("code", account);
            scope.put("account_type", types.get(account));
            line.scope = scope;
            line.accounts.add(account);
            line.source = debit ? source.negate() : source;
            line.ledger = debit ? ledger.negate() : ledger;
            long others = manualCount.getOrDefault(account, 0L);
            BigDecimal balance = debit ? ledger.add(other).negate() : ledger.add(other);
            line.detail = (debit ? "Input tax recoverable (debit)" : "Tax payable (credit)")
                    + " in the tax register to date, against the account's system postings to date"
                    + (others == 0
                            ? ""
                            : "; " + others + " manual journal" + (others == 1 ? "" : "s") + " moved it by "
                                    + readable(debit ? other.negate() : other) + " (excluded)")
                    + ". Account balance " + readable(balance);
            line.link("/accounting?tab=taxes", "Open taxes");
            if (line.flagged()) {
                for (var e :
                        named.queryForList("""
                        SELECT DISTINCT e.id,e.reference,e.posting_date
                        FROM journal_entries e JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                        WHERE e.tenant_id=:t AND in_company(e.company_id) AND e.posting_date<=:d AND e.source='SYSTEM' AND l.account=:account
                          AND NOT EXISTS (
                              SELECT 1 FROM tax_lines t
                              LEFT JOIN supplier_invoices i ON t.source_type='SUPPLIER_INVOICE'
                                AND i.tenant_id=t.tenant_id AND in_company(i.company_id) AND i.id=t.source_id
                              WHERE t.tenant_id=e.tenant_id AND in_company(t.company_id) AND t.posting_date=e.posting_date
                                AND t.account_code=l.account AND COALESCE(i.supplier_reference,t.source_number)=e.reference)
                        ORDER BY e.posting_date DESC,e.reference""", new MapSqlParameterSource(p.getValues()).addValue("account", account)))
                    line.reference(
                            "UNMATCHED_ENTRY", e.get("id"), e.get("reference"), e.get("id"), e.get("posting_date"));
            }
            out.add(line);
        }
        return out;
    }

    private static Line taxLine(String account, String type) {
        var line = new Line(TAX, "TAX_ACCOUNT", "Tax register: " + account, "DAY");
        var scope = new LinkedHashMap<String, Object>();
        scope.put("type", "ACCOUNT");
        scope.put("code", account);
        scope.put("account_type", type);
        line.scope = scope;
        line.accounts.add(account);
        line.link("/accounting?tab=taxes", "Open taxes");
        return line;
    }

    // ------------------------------------------------------------------ CSV

    /** Preserve every significant decimal in the ledger. A flagged 0.000001 must remain visible in exports. */
    static String amount(BigDecimal value) {
        BigDecimal exact = value.stripTrailingZeros();
        return exact.setScale(Math.max(2, exact.scale())).toPlainString();
    }

    // Detail text is read by people: two decimals with thousands separators (exports keep amount()'s precision).
    static String readable(BigDecimal value) {
        return String.format(java.util.Locale.ROOT, "%,.2f", value.setScale(2, java.math.RoundingMode.HALF_UP));
    }

    private static String quantity(Map<String, Object> line, String field) {
        BigDecimal value = dec(line.get(field));
        return "COUNT".equals(line.get("unit")) ? value.toPlainString() : amount(value);
    }

    /** A report of {@link #daily} as CSV: one row per line with its totals, difference, flag, references and detail. */
    static String csv(Map<String, Object> report) {
        @SuppressWarnings("unchecked")
        var workspace = (Map<String, Object>) report.get("workspace");
        @SuppressWarnings("unchecked")
        var summary = (Map<String, Object>) report.get("summary");
        var out = new StringBuilder("\uFEFF");
        out.append(StatementsQuery.cell("Daily reconciliation"))
                .append(',')
                .append(StatementsQuery.cell(workspace.get("name")))
                .append("\r\n");
        out.append("Date,").append(StatementsQuery.cell(report.get("date"))).append("\r\n");
        out.append("Currency,")
                .append(StatementsQuery.cell(workspace.get("currency")))
                .append("\r\n");
        @SuppressWarnings("unchecked")
        var coverage = (Map<String, Object>) report.get("coverage");
        out.append("Stock balances,")
                .append(StatementsQuery.cell(coverage.get("stock_balances")))
                .append("\r\n");
        out.append("Provider settlements,")
                .append(StatementsQuery.cell(coverage.get("provider_settlements")))
                .append("\r\n");
        out.append("Lines,")
                .append(summary.get("lines"))
                .append(",Flagged,")
                .append(summary.get("flagged"))
                .append("\r\n\r\n");
        out.append(
                "Section,Line,Basis,Scope,Accounts,Unit,Source total,Comparison total,Difference,Flagged,References,Detail\r\n");
        @SuppressWarnings("unchecked")
        var sections = (List<Map<String, Object>>) report.get("sections");
        for (var section : sections) {
            @SuppressWarnings("unchecked")
            var lines = (List<Map<String, Object>>) section.get("lines");
            for (var l : lines) {
                @SuppressWarnings("unchecked")
                var scope = (Map<String, Object>) l.get("scope");
                @SuppressWarnings("unchecked")
                var accounts = (List<String>) l.get("accounts");
                @SuppressWarnings("unchecked")
                var refs = (List<Map<String, Object>>) l.get("references");
                long count = ((Number) l.get("reference_count")).longValue();
                String references = String.join(
                                "; ", refs.stream().map(r -> str(r, "number")).toList())
                        + (count > refs.size() ? "; … " + (count - refs.size()) + " more" : "");
                out.append(String.join(
                                ",",
                                StatementsQuery.cell(section.get("title")),
                                StatementsQuery.cell(l.get("title")),
                                StatementsQuery.cell(l.get("basis")),
                                StatementsQuery.cell(scopeLabel(scope)),
                                StatementsQuery.cell(String.join(" ", accounts)),
                                StatementsQuery.cell(l.get("unit")),
                                quantity(l, "source"),
                                quantity(l, "ledger"),
                                quantity(l, "difference"),
                                Boolean.TRUE.equals(l.get("flagged")) ? "YES" : "NO",
                                StatementsQuery.cell(references),
                                StatementsQuery.cell(l.get("detail"))))
                        .append("\r\n");
            }
        }
        return out.toString();
    }

    static String scopeLabel(Map<String, Object> scope) {
        if (scope == null) return "";
        return switch (str(scope, "type")) {
            case "REGISTER" ->
                "Register " + scope.get("code")
                        + (scope.get("site") == null ? "" : " · " + scope.get("site"))
                        + (scope.get("warehouse") == null ? "" : " · " + scope.get("warehouse"));
            case "ACCOUNT" -> str(scope, "code") + (scope.get("bank") == null ? "" : " · " + scope.get("bank"));
            default -> "Workspace";
        };
    }

    /** Lines that are flagged (for tests and the export's audit detail). */
    static List<Line> flagged(List<Line> lines) {
        return lines.stream().filter(Line::flagged).toList();
    }

    /** The set of section codes, in report order. */
    static Set<String> sections() {
        return SECTIONS.keySet();
    }
}
