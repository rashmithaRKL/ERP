package lk.dexlanka.erp.dunning;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The dunning engine (V47): levels, the proposal per customer as of a date, and letter rendering. Shared by the
 * commands, the read model and the {@code dunning} state key; it only reads (receivables tables through SQL).
 *
 * <p><b>Proposal.</b> Candidates are posted invoices with an open amount ({@code POSTED}/{@code PARTLY_PAID}, open
 * amount &gt; 0, the invoice's current open amount) that are overdue as of the date by at least the first level's days.
 * An invoice <em>reaches</em> the highest level whose days it has reached; it was <em>sent</em> the highest level of
 * its letter lines (0 = never). Customers with an active dunning block and invoices with an open dispute are left
 * out. A customer is proposed the highest level L for which at least one invoice reaches L without having been sent L
 * yet, and the open amount of the invoices reaching L is at least L's minimum amount. The letter lists every
 * candidate invoice of the customer; each line records the level the invoice reaches with it (the lower of L and the
 * level the invoice reached, never below what it was sent before).
 */
final class DunningRules {
    /** Issue runs, edit levels, blocks, disputes and holds (ADMIN passes every {@code Actor.allow} check as well). */
    static final String FINANCE = "FINANCE";
    /** Reads letters, run history and credit holds (as on the Receivables page). */
    static final String SALES = "SALES";

    /** Placeholders a subject or body may use. */
    static final List<String> PLACEHOLDERS =
            List.of("customer", "company", "invoices", "total", "date", "level", "oldest_due", "days_overdue");

    private static final Pattern TOKEN = Pattern.compile("\\{\\{\\s*([A-Za-z_]+)\\s*\\}\\}");
    private static final DateTimeFormatter LETTER_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private DunningRules() {}

    /** One active level. */
    record Level(
            String id,
            int no,
            String name,
            int days,
            BigDecimal minAmount,
            String subject,
            String body,
            boolean placeHold) {
        Map<String, Object> row() {
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("level_no", no);
            out.put("name", name);
            out.put("days_overdue", days);
            out.put("min_amount", minAmount);
            out.put("subject", subject);
            out.put("body", body);
            out.put("place_hold", placeHold);
            return out;
        }
    }

    /** A candidate invoice with what the engine decided for it. */
    record Line(Map<String, Object> invoice, int daysOverdue, int sent, int reached, int newLevel) {
        BigDecimal open() {
            return dec(invoice.get("open_amount"));
        }

        Map<String, Object> row() {
            var out = new LinkedHashMap<String, Object>();
            out.put("invoice_id", invoice.get("id"));
            out.put("number", invoice.get("number"));
            out.put("invoice_date", String.valueOf(invoice.get("invoice_date")));
            out.put("due_date", String.valueOf(invoice.get("due_date")));
            out.put("customer_reference", invoice.get("customer_reference"));
            out.put("days_overdue", daysOverdue);
            out.put("open_amount", invoice.get("open_amount"));
            out.put("sent_level_no", sent);
            out.put("reached_level_no", reached);
            out.put("new_level_no", newLevel);
            return out;
        }
    }

    /** A customer due for a letter at {@code level}. */
    record Proposal(Map<String, Object> customer, Level level, List<Line> lines, BigDecimal total, boolean onHold) {
        String customerId() {
            return str(customer, "customer_id");
        }

        String customerName() {
            return str(customer, "customer");
        }

        int previousLevel() {
            return lines.stream().mapToInt(Line::sent).max().orElse(0);
        }

        Map<String, Object> row() {
            var out = new LinkedHashMap<String, Object>();
            out.put("customer_id", customerId());
            out.put("customer", customerName());
            out.put("email", customer.get("email"));
            out.put("level_id", level.id());
            out.put("level_no", level.no());
            out.put("level_name", level.name());
            out.put("place_hold", level.placeHold());
            out.put("on_hold", onHold);
            out.put("previous_level_no", previousLevel());
            out.put("invoice_count", lines.size());
            out.put("total", total);
            out.put("oldest_due_date", String.valueOf(lines.getFirst().invoice().get("due_date")));
            out.put(
                    "max_days_overdue",
                    lines.stream().mapToInt(Line::daysOverdue).max().orElse(0));
            out.put("invoices", lines.stream().map(Line::row).toList());
            return out;
        }
    }

    /** The outcome of an evaluation as of a date. */
    record Result(
            LocalDate asOf,
            List<Level> levels,
            List<Proposal> proposals,
            List<Map<String, Object>> heldBack,
            List<Map<String, Object>> disputed) {
        BigDecimal total() {
            return proposals.stream().map(Proposal::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /** The tenant's active levels in order. */
    static List<Level> levels(Store s, String tenant) {
        return s.list("SELECT * FROM dunning_levels WHERE tenant_id=? AND active ORDER BY level_no", tenant).stream()
                .map(r -> new Level(
                        str(r, "id"),
                        ((Number) r.get("level_no")).intValue(),
                        str(r, "name"),
                        ((Number) r.get("days_overdue")).intValue(),
                        dec(r.get("min_amount")),
                        str(r, "subject"),
                        str(r, "body"),
                        Boolean.TRUE.equals(r.get("place_hold"))))
                .toList();
    }

    /** Evaluates every customer of {@code tenant} as of {@code asOf} (see the class comment). */
    static Result evaluate(Store s, String tenant, LocalDate asOf) {
        var levels = levels(s, tenant);
        var proposals = new ArrayList<Proposal>();
        var heldBack = new ArrayList<Map<String, Object>>();
        var disputed = new ArrayList<Map<String, Object>>();
        if (levels.isEmpty()) return new Result(asOf, levels, proposals, heldBack, disputed);
        var rows = s.list("""
                SELECT i.id,i.number,i.customer_id,p.name AS customer,p.email,p.billing_address,
                       i.invoice_date,i.due_date,i.customer_reference,i.open_amount,
                       (CAST(? AS date)-i.due_date) AS days_overdue,
                       COALESCE((SELECT MAX(l.level_no) FROM dunning_letter_lines l
                                 WHERE l.tenant_id=i.tenant_id AND in_company(l.company_id) AND l.invoice_id=i.id),0) AS sent_level,
                       d.id AS dispute_id,d.note AS dispute_note,
                       b.id AS block_id,b.reason AS block_reason,b.until_date AS block_until,
                       EXISTS (SELECT 1 FROM dunning_holds h WHERE h.tenant_id=i.tenant_id AND in_company(h.company_id) AND h.customer_id=i.customer_id
                                 AND h.lifted_at IS NULL) AS on_hold
                FROM customer_invoices i
                JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
                LEFT JOIN dunning_disputes d ON d.tenant_id=i.tenant_id AND in_company(d.company_id) AND d.invoice_id=i.id AND d.resolved_at IS NULL
                LEFT JOIN LATERAL (SELECT x.id,x.reason,x.until_date FROM dunning_blocks x
                                   WHERE x.tenant_id=i.tenant_id AND in_company(x.company_id) AND x.customer_id=i.customer_id AND x.ended_at IS NULL
                                     AND x.until_date>=?
                                   ORDER BY x.until_date DESC,x.id LIMIT 1) b ON true
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0
                  AND i.invoice_date<=? AND (CAST(? AS date)-i.due_date)>=?
                ORDER BY p.name,p.id,i.due_date,i.number""", asOf, asOf, tenant, asOf, asOf, levels.getFirst().days());
        var byCustomer = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var r : rows)
            byCustomer
                    .computeIfAbsent(str(r, "customer_id"), k -> new ArrayList<>())
                    .add(r);
        for (var invoices : byCustomer.values()) {
            var first = invoices.getFirst();
            var customer = new LinkedHashMap<String, Object>();
            customer.put("customer_id", first.get("customer_id"));
            customer.put("customer", first.get("customer"));
            customer.put("email", first.get("email"));
            customer.put("billing_address", first.get("billing_address"));
            var eligible = new ArrayList<Line>();
            for (var inv : invoices) {
                int days = ((Number) inv.get("days_overdue")).intValue();
                int reached = reached(levels, days);
                int sent = ((Number) inv.get("sent_level")).intValue();
                if (inv.get("dispute_id") != null) {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("dispute_id", inv.get("dispute_id"));
                    row.put("invoice_id", inv.get("id"));
                    row.put("number", inv.get("number"));
                    row.put("customer_id", inv.get("customer_id"));
                    row.put("customer", inv.get("customer"));
                    row.put("due_date", String.valueOf(inv.get("due_date")));
                    row.put("days_overdue", days);
                    row.put("open_amount", inv.get("open_amount"));
                    row.put("note", inv.get("dispute_note"));
                    disputed.add(row);
                } else eligible.add(new Line(inv, days, sent, reached, sent));
            }
            if (eligible.isEmpty()) continue;
            BigDecimal amount = eligible.stream().map(Line::open).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (first.get("block_id") != null) {
                heldBack.add(held(
                        customer,
                        "BLOCKED",
                        "Dunning blocked until " + first.get("block_until") + ": " + first.get("block_reason"),
                        amount,
                        null));
                continue;
            }
            Level proposed = null;
            Level belowMinimum = null;
            for (int k = levels.size() - 1; k >= 0 && proposed == null; k--) {
                var level = levels.get(k);
                int no = level.no();
                boolean unsent = eligible.stream().anyMatch(l -> l.reached() >= no && l.sent() < no);
                if (!unsent) continue;
                BigDecimal reaching = eligible.stream()
                        .filter(l -> l.reached() >= no)
                        .map(Line::open)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (reaching.compareTo(level.minAmount()) >= 0) proposed = level;
                else if (belowMinimum == null) belowMinimum = level;
            }
            if (proposed == null) {
                heldBack.add(
                        belowMinimum != null
                                ? held(
                                        customer,
                                        "BELOW_MINIMUM",
                                        "The overdue amount is below the minimum for " + belowMinimum.name(),
                                        amount,
                                        belowMinimum.no())
                                : held(
                                        customer,
                                        "UP_TO_DATE",
                                        "Every level reached has been sent",
                                        amount,
                                        eligible.stream()
                                                .mapToInt(Line::sent)
                                                .max()
                                                .orElse(0)));
                continue;
            }
            int letterLevel = proposed.no();
            var lines = eligible.stream()
                    .map(l -> new Line(
                            l.invoice(),
                            l.daysOverdue(),
                            l.sent(),
                            l.reached(),
                            Math.max(l.sent(), Math.min(letterLevel, l.reached()))))
                    .toList();
            proposals.add(new Proposal(customer, proposed, lines, amount, Boolean.TRUE.equals(first.get("on_hold"))));
        }
        return new Result(asOf, levels, proposals, heldBack, disputed);
    }

    /** The highest level number whose days {@code days} reaches (0 = none). */
    static int reached(List<Level> levels, int days) {
        int out = 0;
        for (var l : levels) if (days >= l.days()) out = l.no();
        return out;
    }

    private static Map<String, Object> held(
            Map<String, Object> customer, String reason, String detail, BigDecimal amount, Integer level) {
        var out = new LinkedHashMap<String, Object>();
        out.put("customer_id", customer.get("customer_id"));
        out.put("customer", customer.get("customer"));
        out.put("reason", reason);
        out.put("detail", detail);
        out.put("amount", amount);
        out.put("level_no", level);
        return out;
    }

    // ------------------------------------------------------------------ letters

    /** The placeholders of {@code template} that are not in {@link #PLACEHOLDERS}, in order of appearance. */
    static List<String> unknownPlaceholders(String template) {
        var unknown = new LinkedHashSet<String>();
        Matcher m = TOKEN.matcher(template);
        while (m.find()) {
            String name = m.group(1).toLowerCase(Locale.ROOT);
            if (!PLACEHOLDERS.contains(name)) unknown.add(m.group(1));
        }
        return List.copyOf(unknown);
    }

    /**
     * Fills the placeholders of {@code template} in one pass: values are inserted verbatim and never scanned again, so
     * text supplied by customers (a name or reference containing {@code {{total}}}) cannot inject placeholders.
     * Unknown placeholders stay as they are.
     */
    static String render(String template, Map<String, String> values) {
        Matcher m = TOKEN.matcher(template);
        var out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1).toLowerCase(Locale.ROOT));
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? m.group() : value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** The placeholder values of one letter. */
    static Map<String, String> values(Proposal p, LocalDate asOf, String company, String currency) {
        var lines = new StringBuilder();
        int maxDays = 0;
        for (var l : p.lines()) {
            var inv = l.invoice();
            if (!lines.isEmpty()) lines.append('\n');
            lines.append("- ")
                    .append(str(inv, "number"))
                    .append(" of ")
                    .append(longDate(inv.get("invoice_date")))
                    .append(", due ")
                    .append(longDate(inv.get("due_date")))
                    .append(", ")
                    .append(l.daysOverdue())
                    .append(l.daysOverdue() == 1 ? " day" : " days")
                    .append(" overdue: ")
                    .append(money(l.open(), currency));
            String reference = str(inv, "customer_reference");
            if (!reference.isBlank())
                lines.append(" (your reference ").append(reference).append(')');
            maxDays = Math.max(maxDays, l.daysOverdue());
        }
        var values = new LinkedHashMap<String, String>();
        values.put("customer", p.customerName());
        values.put("company", company);
        values.put("invoices", lines.toString());
        values.put("total", money(p.total(), currency));
        values.put("date", asOf.format(LETTER_DATE));
        values.put("level", p.level().name());
        values.put("oldest_due", longDate(p.lines().getFirst().invoice().get("due_date")));
        values.put("days_overdue", String.valueOf(maxDays));
        return values;
    }

    /** {@code Rs. 1,234.50} for LKR, otherwise {@code USD 1,234.50}. */
    static String money(BigDecimal value, String currency) {
        String amount = String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
        return (currency == null || currency.isBlank() || currency.equals("LKR") ? "Rs." : currency) + " " + amount;
    }

    static String longDate(Object date) {
        return LocalDate.parse(String.valueOf(date).substring(0, 10)).format(LETTER_DATE);
    }

    /** A yyyy-MM-dd date (400 otherwise). */
    static LocalDate date(String value, String what) {
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd " + what);
        }
    }

    /** An optional as-of date: today's business date when blank; never in the future (409). */
    static LocalDate asOf(String value) {
        LocalDate date = value == null || value.isBlank() ? Store.today() : date(value, "as-of date");
        Store.require(!date.isAfter(Store.today()), "A dunning run cannot be dated in the future");
        return date;
    }
}
