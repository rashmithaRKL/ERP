package lk.dexlanka.erp.dunning;

import static lk.dexlanka.erp.dunning.DunningRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Dunning commands (V47, FINANCE/ADMIN): the levels list, issuing a run, dunning blocks, invoice disputes and lifting a
 * credit hold. Every command follows the write-command pattern (role, tenant lock and idempotency, rules, writes, audit
 * in one transaction). Nothing is posted to the ledger: dunning charges no interest or fees.
 */
@Service
public class DunningService {
    private final Store s;

    DunningService(Store s) {
        this.s = s;
    }

    // ------------------------------------------------------------------ levels

    /**
     * Replaces the ordered list of levels. Level numbers follow the list; overdue days must increase strictly; names are
     * unique; subjects and bodies may only use the known placeholders. Kept levels (by id) keep their letter history;
     * levels left out are deactivated.
     */
    @Transactional
    public Map<String, Object> saveLevels(Actor a, DunningCommands.Levels c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-levels", c, () -> {
            var names = new HashSet<String>();
            var ids = new HashSet<String>();
            int previousDays = 0;
            for (int i = 0; i < c.levels().size(); i++) {
                var l = c.levels().get(i);
                String label = "Level " + (i + 1);
                require(
                        names.add(l.name().strip().toLowerCase(java.util.Locale.ROOT)),
                        label + " repeats the name " + l.name().strip());
                require(
                        l.daysOverdue() > previousDays,
                        label + " must start more days overdue than the level before it (" + previousDays + ")");
                previousDays = l.daysOverdue();
                for (var part : List.of(l.subject(), l.body())) {
                    var unknown = DunningRules.unknownPlaceholders(part);
                    require(
                            unknown.isEmpty(),
                            label + " uses the unknown placeholder {{" + (unknown.isEmpty() ? "" : unknown.getFirst())
                                    + "}}; use " + placeholders());
                }
                if (l.id() != null && !l.id().isBlank()) {
                    require(ids.add(l.id()), label + " repeats an existing level");
                    s.one("SELECT id FROM dunning_levels WHERE tenant_id=? AND id=?", a.tenant(), l.id());
                }
            }
            s.db().update(
                            "UPDATE dunning_levels SET active=false,updated_by=?,updated_at=now() WHERE tenant_id=? AND active",
                            a.id(),
                            a.tenant());
            var saved = new ArrayList<String>();
            for (int i = 0; i < c.levels().size(); i++) {
                var l = c.levels().get(i);
                String id = l.id() == null || l.id().isBlank() ? id() : l.id();
                Object[] values = {
                    i + 1,
                    l.name().strip(),
                    l.daysOverdue(),
                    l.minAmount(),
                    l.subject().strip(),
                    l.body().strip(),
                    l.placeHold(),
                    a.id()
                };
                if (l.id() == null || l.id().isBlank())
                    s.db().update(
                                    "INSERT INTO dunning_levels(level_no,name,days_overdue,min_amount,subject,body,place_hold,updated_by,id,tenant_id) VALUES(?,?,?,?,?,?,?,?,?,?)",
                                    concat(values, id, a.tenant()));
                else
                    s.db().update(
                                    "UPDATE dunning_levels SET level_no=?,name=?,days_overdue=?,min_amount=?,subject=?,body=?,place_hold=?,updated_by=?,active=true,updated_at=now() WHERE id=? AND tenant_id=?",
                                    concat(values, id, a.tenant()));
                saved.add(id);
            }
            s.audit(
                    a,
                    "DUNNING_LEVELS_UPDATED",
                    "Dunning levels",
                    c.levels().stream()
                            .map(l -> l.name().strip() + " at " + l.daysOverdue() + " days"
                                    + (l.placeHold() ? " (credit hold)" : ""))
                            .collect(Collectors.joining(" · ")));
            return Map.of("levels", saved);
        });
    }

    private static String placeholders() {
        return DunningRules.PLACEHOLDERS.stream().map(p -> "{{" + p + "}}").collect(Collectors.joining(", "));
    }

    private static Object[] concat(Object[] values, Object... more) {
        var out = new Object[values.length + more.length];
        System.arraycopy(values, 0, out, 0, values.length);
        System.arraycopy(more, 0, out, values.length, more.length);
        return out;
    }

    // ------------------------------------------------------------------ runs

    /**
     * Issues a run as of {@code asOf} to the listed customers: recomputes the proposal (every listed customer must still
     * be due), records one letter per customer with its invoices, open amounts and rendered text, advances each
     * invoice's level through the letter lines and places a credit hold where the level asks for one.
     */
    @Transactional
    public Map<String, Object> issue(Actor a, DunningCommands.Issue c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-issue", c, () -> {
            LocalDate asOf = DunningRules.asOf(c.asOf());
            var wanted = new ArrayList<String>();
            for (String customer : c.customerIds()) {
                require(!wanted.contains(customer.strip()), "A customer is listed twice");
                wanted.add(customer.strip());
            }
            var result = DunningRules.evaluate(s, a.tenant(), asOf);
            Map<String, DunningRules.Proposal> due = result.proposals().stream()
                    .collect(Collectors.toMap(
                            DunningRules.Proposal::customerId, Function.identity(), (x, y) -> x, LinkedHashMap::new));
            var chosen = new ArrayList<DunningRules.Proposal>();
            for (String customer : wanted) {
                var p = due.get(customer);
                if (p == null) {
                    var partner = s.one(
                            "SELECT name FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'",
                            a.tenant(),
                            customer);
                    require(
                            false,
                            partner.get("name") + " is not due for a dunning letter as of " + asOf
                                    + "; refresh the preview");
                }
                chosen.add(p);
            }
            chosen.sort((x, y) -> x.customerName().compareToIgnoreCase(y.customerName()));
            var tenant = s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant());
            String company = str(tenant, "name");
            String currency = str(tenant, "currency");
            String run = id();
            String number = s.number(a, "DR");
            BigDecimal total =
                    chosen.stream().map(DunningRules.Proposal::total).reduce(BigDecimal.ZERO, BigDecimal::add);
            int holds = (int) chosen.stream()
                    .filter(p -> p.level().placeHold() && !p.onHold())
                    .count();
            s.db().update(
                            "INSERT INTO dunning_runs(id,tenant_id,number,as_of,letter_count,total_amount,holds_placed,notes,created_by) VALUES(?,?,?,?,?,?,?,?,?)",
                            run,
                            a.tenant(),
                            number,
                            asOf,
                            chosen.size(),
                            total,
                            holds,
                            c.notes() == null ? "" : c.notes().strip(),
                            a.id());
            var letters = new ArrayList<Map<String, Object>>();
            for (var p : chosen) {
                var values = DunningRules.values(p, asOf, company, currency);
                boolean hold = p.level().placeHold() && !p.onHold();
                String letter = id();
                s.db().update(
                                """
                                INSERT INTO dunning_letters(id,tenant_id,run_id,customer_id,level_id,level_no,level_name,customer_name,
                                    billing_address,subject,body,invoice_count,total_amount,hold_placed)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                                letter,
                                a.tenant(),
                                run,
                                p.customerId(),
                                p.level().id(),
                                p.level().no(),
                                p.level().name(),
                                p.customerName(),
                                p.customer().get("billing_address"),
                                DunningRules.render(p.level().subject(), values),
                                DunningRules.render(p.level().body(), values),
                                p.lines().size(),
                                p.total(),
                                hold);
                for (var l : p.lines()) {
                    var inv = l.invoice();
                    s.db().update(
                                    """
                                    INSERT INTO dunning_letter_lines(id,tenant_id,letter_id,invoice_id,invoice_number,invoice_date,due_date,
                                        customer_reference,days_overdue,open_amount,level_no)
                                    VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                                    id(),
                                    a.tenant(),
                                    letter,
                                    inv.get("id"),
                                    inv.get("number"),
                                    inv.get("invoice_date"),
                                    inv.get("due_date"),
                                    inv.get("customer_reference"),
                                    l.daysOverdue(),
                                    l.open(),
                                    l.newLevel());
                }
                if (hold) {
                    s.db().update(
                                    "INSERT INTO dunning_holds(id,tenant_id,customer_id,letter_id,level_no,level_name,placed_by) VALUES(?,?,?,?,?,?,?)",
                                    id(),
                                    a.tenant(),
                                    p.customerId(),
                                    letter,
                                    p.level().no(),
                                    p.level().name(),
                                    a.id());
                    s.audit(
                            a,
                            "DUNNING_HOLD_PLACED",
                            number,
                            "Credit hold on " + p.customerName() + " by "
                                    + p.level().name());
                }
                var row = new LinkedHashMap<String, Object>();
                row.put("id", letter);
                row.put("customer_id", p.customerId());
                row.put("customer", p.customerName());
                row.put("level_no", p.level().no());
                row.put("level_name", p.level().name());
                row.put("total", p.total());
                row.put("hold_placed", hold);
                letters.add(row);
            }
            s.audit(
                    a,
                    "DUNNING_RUN_ISSUED",
                    number,
                    chosen.size() + (chosen.size() == 1 ? " letter" : " letters") + " as of " + asOf + ", total "
                            + DunningRules.money(total, currency)
                            + (holds > 0 ? " · " + holds + (holds == 1 ? " credit hold" : " credit holds") : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", run);
            out.put("number", number);
            out.put("as_of", asOf.toString());
            out.put("letter_count", chosen.size());
            out.put("total_amount", total);
            out.put("holds_placed", holds);
            out.put("letters", letters);
            return out;
        });
    }

    // ------------------------------------------------------------------ blocks

    /** Keeps a customer out of dunning runs until a date (today or later); one active block per customer. */
    @Transactional
    public Map<String, Object> block(Actor a, DunningCommands.Block c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-block", c, () -> {
            var customer = customer(a, c.customerId());
            LocalDate until = DunningRules.date(c.untilDate(), "until date");
            require(!until.isBefore(Store.today()), "A dunning block must last until today or later");
            require(
                    s.list(
                                    "SELECT 1 FROM dunning_blocks WHERE tenant_id=? AND in_company(dunning_blocks.company_id) AND customer_id=? AND ended_at IS NULL AND until_date>=?",
                                    a.tenant(),
                                    c.customerId(),
                                    Store.today())
                            .isEmpty(),
                    customer.get("name") + " already has an active dunning block; end it first");
            String id = id();
            s.db().update(
                            "INSERT INTO dunning_blocks(id,tenant_id,customer_id,reason,until_date,created_by) VALUES(?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.customerId(),
                            c.reason().strip(),
                            until,
                            a.id());
            s.audit(
                    a,
                    "DUNNING_BLOCK_ADDED",
                    str(customer, "name"),
                    "Dunning blocked until " + until + ": " + c.reason().strip());
            return Map.of("id", id, "customer_id", c.customerId(), "until_date", until.toString());
        });
    }

    /** Ends an active block early (the customer is included in the next run again). */
    @Transactional
    public Map<String, Object> endBlock(Actor a, String id, DunningCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-block-end:" + id, c, () -> {
            var b = s.one("""
                    SELECT b.*,p.name AS customer FROM dunning_blocks b
                    JOIN partners p ON p.tenant_id=b.tenant_id AND p.id=b.customer_id
                    WHERE b.tenant_id=? AND in_company(b.company_id) AND b.id=? FOR UPDATE OF b""", a.tenant(), id);
            require(b.get("ended_at") == null, "This dunning block has already ended");
            s.db().update(
                            "UPDATE dunning_blocks SET ended_at=now(),ended_by=?,end_reason=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.reason().strip(),
                            a.tenant(),
                            id);
            s.audit(a, "DUNNING_BLOCK_ENDED", str(b, "customer"), c.reason().strip());
            return Map.of("id", id, "status", "ENDED");
        });
    }

    // ------------------------------------------------------------------ disputes

    /** Marks a posted invoice as disputed; it stays out of dunning runs until resolved. */
    @Transactional
    public Map<String, Object> dispute(Actor a, DunningCommands.Dispute c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-dispute", c, () -> {
            var inv = s.one("""
                    SELECT i.id,i.number,i.customer_id,i.posted_at,p.name AS customer FROM customer_invoices i
                    JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
                    WHERE i.tenant_id=? AND in_company(i.company_id) AND i.id=?""", a.tenant(), c.invoiceId());
            require(inv.get("posted_at") != null, "Only posted invoices can be disputed");
            require(
                    s.list(
                                    "SELECT 1 FROM dunning_disputes WHERE tenant_id=? AND in_company(dunning_disputes.company_id) AND invoice_id=? AND resolved_at IS NULL",
                                    a.tenant(),
                                    c.invoiceId())
                            .isEmpty(),
                    "Invoice " + inv.get("number") + " is already in dispute");
            String id = id();
            s.db().update(
                            "INSERT INTO dunning_disputes(id,tenant_id,invoice_id,customer_id,note,opened_by) VALUES(?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            c.invoiceId(),
                            inv.get("customer_id"),
                            c.note().strip(),
                            a.id());
            s.audit(
                    a,
                    "DUNNING_DISPUTE_OPENED",
                    str(inv, "number"),
                    inv.get("customer") + ": " + c.note().strip());
            return Map.of("id", id, "invoice_id", c.invoiceId(), "status", "OPEN");
        });
    }

    /** Resolves an open dispute; the invoice is evaluated again by the next run. */
    @Transactional
    public Map<String, Object> resolveDispute(Actor a, String id, DunningCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-dispute-resolve:" + id, c, () -> {
            var d = s.one("""
                    SELECT d.*,i.number FROM dunning_disputes d
                    JOIN customer_invoices i ON i.tenant_id=d.tenant_id AND in_company(i.company_id) AND i.id=d.invoice_id
                    WHERE d.tenant_id=? AND in_company(d.company_id) AND d.id=? FOR UPDATE OF d""", a.tenant(), id);
            require(d.get("resolved_at") == null, "This dispute is already resolved");
            s.db().update(
                            "UPDATE dunning_disputes SET resolved_at=now(),resolved_by=?,resolution=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.reason().strip(),
                            a.tenant(),
                            id);
            s.audit(a, "DUNNING_DISPUTE_RESOLVED", str(d, "number"), c.reason().strip());
            return Map.of("id", id, "status", "RESOLVED");
        });
    }

    // ------------------------------------------------------------------ holds

    /** Lifts an active credit hold with a reason. */
    @Transactional
    public Map<String, Object> liftHold(Actor a, String id, DunningCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "dunning-hold-lift:" + id, c, () -> {
            var h = s.one("""
                    SELECT h.*,p.name AS customer FROM dunning_holds h
                    JOIN partners p ON p.tenant_id=h.tenant_id AND p.id=h.customer_id
                    WHERE h.tenant_id=? AND in_company(h.company_id) AND h.id=? FOR UPDATE OF h""", a.tenant(), id);
            require(h.get("lifted_at") == null, "This credit hold has already been lifted");
            s.db().update(
                            "UPDATE dunning_holds SET lifted_at=now(),lifted_by=?,lift_reason=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.reason().strip(),
                            a.tenant(),
                            id);
            s.audit(a, "DUNNING_HOLD_LIFTED", str(h, "customer"), c.reason().strip());
            return Map.of("id", id, "customer_id", str(h, "customer_id"), "status", "LIFTED");
        });
    }

    private Map<String, Object> customer(Actor a, String id) {
        return s.one("SELECT id,name FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'", a.tenant(), id);
    }
}
