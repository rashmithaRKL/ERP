package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.PosReceivables;
import lk.dexlanka.erp.sales.CreditControl;
import lk.dexlanka.erp.serials.SerialHooks;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.tax.TaxService;
import lk.dexlanka.erp.waste.Markdowns;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Checkout (V84): quotes, parked carts, cart void events, completion and reprints; V103 (MB-10e) the print status of
 * each sale's original receipt, which a printer failure changes without ever touching the posted sale.
 *
 * <p>Completion is one transaction under the {@code Idempotency-Key} the browser created for the pending sale (a retry
 * after a lost response returns the stored receipt). Lock order: the tenant ({@link Store#once}), the register row
 * (its gap-free receipt counter), the session, the customer (credit), the stock balances of each item in (item, FEFO,
 * FIFO) order, the customer's advance receipts (oldest first) and the new invoice. The cart is priced again on the
 * server; a total different from what the cashier saw is refused (409 PRICES_CHANGED). Overrides the cart needs are
 * consumed; on-account payments respect the credit limit and dunning hold; store credit consumes the customer's
 * advances; stock is issued from RELEASED lots of the register's warehouse; one entry posts the tenders, revenue, tax
 * and cost of goods sold; the tax register gets the coded lines.
 */
@Service
public class PosSaleService {
    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;
    private final PosLedger ledger;
    private final PosOverrideService overrides;
    private final CreditControl credit;
    private final TaxService taxes;
    private final PosQuery query;
    private final PosPickupService pickups;
    private final SerialHooks serials;

    PosSaleService(
            Store s,
            PosAccess access,
            PosPricing pricing,
            PosLedger ledger,
            PosOverrideService overrides,
            CreditControl credit,
            TaxService taxes,
            PosQuery query,
            PosPickupService pickups,
            SerialHooks serials) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
        this.ledger = ledger;
        this.overrides = overrides;
        this.credit = credit;
        this.taxes = taxes;
        this.query = query;
        this.pickups = pickups;
        this.serials = serials;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static BigDecimal cents(BigDecimal v) {
        return PosOverrideService.cents(v);
    }

    // ------------------------------------------------------------------ quote

    /** Prices a cart on a register for today's business date (or the open session's), without changing anything. */
    @Transactional(readOnly = true)
    public Map<String, Object> quote(Actor a, String registerId, PosCommands.Cart c) {
        return quote(a, registerId, c, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> quote(Actor a, String registerId, PosCommands.Cart c, String pickupId) {
        return quote(a, registerId, c, pickupId, null);
    }

    /** {@code pickupLines} (V115): the part of a reservation collected now; null quotes everything that remains. */
    @Transactional(readOnly = true)
    public Map<String, Object> quote(
            Actor a, String registerId, PosCommands.Cart c, String pickupId, List<PosCommands.PickupLine> pickupLines) {
        return quote(a, registerId, c, pickupId, pickupLines, true);
    }

    /**
     * {@code markdowns} false (V128): the quote of a pickup booking, priced without today's markdowns as the booking
     * itself is.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> quote(
            Actor a,
            String registerId,
            PosCommands.Cart c,
            String pickupId,
            List<PosCommands.PickupLine> pickupLines,
            boolean markdowns) {
        a.allow(PosAccess.TILL);
        require(pickupLines == null || !blank(pickupId), "Choose the pickup to collect");
        var register = access.sellingRegister(a, registerId, false);
        var open = s.list(
                "SELECT business_date FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                a.tenant(),
                registerId);
        LocalDate date = open.isEmpty()
                ? Store.today()
                : LocalDate.parse(String.valueOf(open.getFirst().get("business_date")));
        var pickup = blank(pickupId) ? null : pickups.forCheckout(a, register, pickupId, false, pickupLines, null);
        var priced = pickup == null
                ? pricing.price(a, register, date, c, null, markdowns ? Markdowns.at(date) : null)
                : pricing.price(a, register, date, pickup.cart());
        var out = new LinkedHashMap<String, Object>(priced.toMap());
        if (priced.customer() != null) {
            String customer = str(priced.customer(), "id");
            out.put("store_credit", PosReceivables.advances(s, a, customer, date));
        }
        if (pickup != null) {
            require(
                    priced.overrides().isEmpty(),
                    "The saved order now requires approval. Cancel and rebook to change it");
            BigDecimal appliedAdvance = pickup.advance().min(priced.total());
            out.put("pickup_number", pickup.number());
            out.put("pickup_advance", appliedAdvance);
            out.put("balance_due", priced.total().subtract(appliedAdvance));
            out.put("pickup_version", pickup.version());
            out.put("pickup_final", pickup.finalCollection());
            out.put("pickup_lines", pickup.selection());
            out.put("pickup_remaining", pickup.remaining());
            out.put("pickup_advance_remaining", pickup.advance().subtract(appliedAdvance));
        }
        out.put("business_date", date.toString());
        return out;
    }

    // ------------------------------------------------------------------ completion

    record TenderPlan(Map<String, Object> method, PosCommands.Tender tender, BigDecimal amount, BigDecimal tendered) {}

    @Transactional
    public Map<String, Object> complete(Actor a, PosCommands.Complete c, String key) {
        a.allow(PosAccess.TILL);
        // Keep the existing session-based checkout key. Its owner can recover a payment after close or midnight
        // if they still have register access. Only a new sale needs an open shift today.
        s.lock(a);
        var originalSession = access.session(a, c.sessionId(), false);
        require(
                a.id().equals(originalSession.get("cashier_id")),
                "Session " + originalSession.get("number") + " belongs to another cashier; open your own session");
        return s.once(a, key, "pos-sale:" + c.sessionId(), c, () -> {
            var session = access.openSession(a, c.sessionId());
            var register = access.register(a, str(session, "register_id"), false);
            require(
                    !blank(c.pickupId()) || c.pickupLines() == null && c.expectedVersion() == null,
                    "Choose the pickup to collect");
            var pickup = blank(c.pickupId())
                    ? null
                    : pickups.forCheckout(a, register, c.pickupId(), true, c.pickupLines(), c.expectedVersion());
            if (pickup != null)
                require(blank(c.parkedId()) && blank(c.exchangeReturnId()), "Collect the pickup as its own sale");
            return sell(
                    a,
                    new Checkout(
                            session,
                            register,
                            pickup,
                            pickup == null ? c.cart() : pickup.cart(),
                            c.tenders(),
                            c.expectedTotal(),
                            c.parkedId(),
                            c.exchangeReturnId(),
                            null,
                            null,
                            null));
        });
    }

    /** V116: a lot the courier took, issued as it is (base units of the item) when the delivery is confirmed. */
    record DeliveredLot(String lotId, String itemId, BigDecimal quantity) {}

    /**
     * What one completion sells. {@code cod} (V116) is the system cash-on-delivery method: the balance after the
     * pickup advance becomes its tender. {@code delivered} (V116) maps each cart line to the courier's lots, issued
     * instead of FEFO stock.
     */
    private record Checkout(
            Map<String, Object> session,
            Map<String, Object> register,
            PosPickupService.Pickup pickup,
            PosCommands.Cart cart,
            List<PosCommands.Tender> tenders,
            BigDecimal expectedTotal,
            String parkedId,
            String exchangeReturnId,
            Map<String, Object> cod,
            Map<Integer, List<DeliveredLot>> delivered,
            Offline offline) {}

    /**
     * V123: an offline sale being imported ({@code PosOfflineSync}): its number of the register's offline series, the
     * device's time (raw, and clamped into the shift for {@code completed_at}), the cashier who rang it up, the list
     * price the till's offline pack used for each line, whether its shift was counted before it arrived (its cash then
     * settles the over the count recorded), and the conflicts found, which posting adds to.
     */
    record Offline(
            long offlineNo,
            String number,
            java.time.OffsetDateTime soldAt,
            java.time.OffsetDateTime completedAt,
            String cashierId,
            List<BigDecimal> packPrices,
            boolean afterClose,
            List<Map<String, Object>> conflicts) {
        void flag(String code, String detail) {
            conflicts.add(conflict(code, detail));
        }
    }

    static Map<String, Object> conflict(String code, String detail) {
        var m = new LinkedHashMap<String, Object>();
        m.put("code", code);
        m.put("detail", detail);
        return m;
    }

    /**
     * V123: posts an offline sale into {@code session} (locked by the caller after the tenant and register) exactly as
     * {@link #complete} posts an online one, with the differences {@link Offline} describes: the price the till charged
     * when the price book changed since its pack, no supervisor approvals (flagged instead), cash and card only, the
     * stock that is free (the rest flagged as still due), and the offline number. Not transactional itself: the caller
     * runs it in a nested transaction and holds the sale for review when it fails.
     */
    Map<String, Object> sellOffline(
            Actor a,
            Map<String, Object> session,
            Map<String, Object> register,
            PosCommands.Cart cart,
            List<PosCommands.Tender> tenders,
            BigDecimal expectedTotal,
            Offline offline) {
        require(
                cart.overrideIds() == null || cart.overrideIds().isEmpty(),
                "An offline sale carries no supervisor approvals");
        require(offline.packPrices().size() == cart.lines().size(), "Each offline line needs the price it was sold at");
        require(cart.customerId() == null, "An offline sale is a walk-in sale: name the customer online");
        return sell(
                a,
                new Checkout(session, register, null, cart, tenders, expectedTotal, null, null, null, null, offline));
    }

    /**
     * V116: sells a delivered cash-on-delivery pickup in {@code session} (the open shift of the pickup's register, locked
     * by the caller under the tenant lock): the advance as store credit, the rest as a {@code cod} tender, and exactly
     * the courier's lots. Answers the receipt like {@link #complete}.
     */
    Map<String, Object> sellDelivery(
            Actor a,
            Map<String, Object> session,
            Map<String, Object> register,
            PosPickupService.Pickup pickup,
            BigDecimal expectedTotal,
            Map<String, Object> cod,
            Map<Integer, List<DeliveredLot>> delivered) {
        return sell(
                a,
                new Checkout(
                        session,
                        register,
                        pickup,
                        pickup.cart(),
                        List.of(),
                        expectedTotal,
                        null,
                        null,
                        cod,
                        delivered,
                        null));
    }

    private Map<String, Object> sell(Actor a, Checkout k) {
        var session = k.session();
        String sessionId = str(session, "id");
        String registerId = str(session, "register_id");
        var register = k.register();
        LocalDate date = LocalDate.parse(String.valueOf(session.get("business_date")));
        var pickup = k.pickup();
        var cart = k.cart();
        var off = k.offline();
        var priced = off == null
                ? pricing.price(a, register, date, cart, null, pickup == null ? Markdowns.at(date) : null)
                : offlinePrice(a, register, date, k, off);
        if (pickup != null)
            require(
                    priced.overrides().isEmpty(),
                    "The saved order now requires approval. Cancel and rebook to change it");
        // V104: a made-to-order item is sold only by collecting its pickup (cake) order.
        for (var l : priced.lines())
            require(
                    pickup != null || !ItemTypes.madeToOrder(l.itemType()),
                    "Book SKU " + l.sku() + " as a cake order: made-to-order items are sold through pickup orders");
        BigDecimal total = priced.total();
        require(total.signum() > 0, "A sale needs a total above zero");
        if (cents(k.expectedTotal()).compareTo(total) != 0) {
            var problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.CONFLICT,
                    "Prices changed: the total is now " + PosSessionService.rs(total) + ", not "
                            + PosSessionService.rs(k.expectedTotal())
                            + ". Check the cart and take the payment again.");
            problem.setProperty("code", "PRICES_CHANGED");
            problem.setProperty("total", total);
            throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
        var customer = priced.customer();

        // Tenders: card, bank, account and store credit first; cash covers the rest and gives change.
        var plans = new ArrayList<TenderPlan>();
        BigDecimal appliedAdvance =
                pickup == null ? BigDecimal.ZERO : pickup.advance().min(total);
        BigDecimal nonCash = appliedAdvance;
        if (appliedAdvance.signum() > 0) {
            var method = pickups.advanceMethod(a);
            plans.add(new TenderPlan(
                    method,
                    new PosCommands.Tender(str(method, "id"), appliedAdvance, pickup.number(), null, null),
                    appliedAdvance,
                    appliedAdvance));
        }
        BigDecimal cashTendered = null;
        Map<String, Object> cashMethod = null;
        PosCommands.Tender cashTender = null;
        for (var t : k.tenders()) {
            var m = s.one("SELECT * FROM pos_payment_methods WHERE tenant_id=? AND id=?", a.tenant(), t.methodId());
            String type = str(m, "type");
            if (off == null) {
                require(Boolean.TRUE.equals(m.get("active")), m.get("name") + " is not an active payment method");
                // V127: a register with a tender list takes only those methods.
                require(
                        s.list("""
                                SELECT 1 FROM pos_register_methods WHERE tenant_id=? AND register_id=?
                                HAVING COUNT(*)>0 AND COUNT(*) FILTER (WHERE method_id=?)=0""", a.tenant(), registerId, t.methodId()).isEmpty(),
                        m.get("name") + " is not taken at this register");
            } else {
                require(
                        type.equals("CASH") || type.equals("CARD"),
                        m.get("name") + " is not taken offline: an offline sale is paid in cash or by card");
                if (!Boolean.TRUE.equals(m.get("active")))
                    off.flag("METHOD_INACTIVE", m.get("name") + " was switched off after the sale was taken");
                // A shift counted before the sale arrived kept its cash as an over: the sale's cash settles it.
                if (type.equals("CASH") && off.afterClose()) {
                    m = new HashMap<>(m);
                    m.put("account", PosLedger.OVER_SHORT);
                }
            }
            require(!type.equals("COD"), "Cash on delivery is taken by confirming the delivery");
            BigDecimal amount = cents(t.amount());
            if (Boolean.TRUE.equals(m.get("reference_required")))
                require(!blank(t.reference()), m.get("name") + " needs a reference");
            if (type.equals("ON_ACCOUNT") || type.equals("STORE_CREDIT"))
                require(customer != null, m.get("name") + " needs a named customer");
            if (type.equals("CASH")) {
                require(cashTendered == null, "Take cash as one payment line");
                cashTendered = amount;
                cashMethod = m;
                cashTender = t;
            } else {
                nonCash = nonCash.add(amount);
                plans.add(new TenderPlan(m, t, amount, amount));
            }
        }
        if (k.cod() != null && total.compareTo(nonCash) > 0) {
            BigDecimal cod = total.subtract(nonCash);
            plans.add(new TenderPlan(
                    k.cod(), new PosCommands.Tender(str(k.cod(), "id"), cod, pickup.number(), null, null), cod, cod));
            nonCash = nonCash.add(cod);
        }
        require(
                nonCash.compareTo(total) <= 0,
                "Card, bank, account and store-credit payments (" + PosSessionService.rs(nonCash)
                        + ") cannot be more than the total (" + PosSessionService.rs(total) + ")");
        BigDecimal due = total.subtract(nonCash);
        BigDecimal change = BigDecimal.ZERO;
        if (cashTendered != null) {
            require(due.signum() > 0, "No cash is due: the other payments cover the total");
            require(
                    cashTendered.compareTo(due) >= 0,
                    "The cash given (" + PosSessionService.rs(cashTendered) + ") is less than the "
                            + PosSessionService.rs(due) + " due");
            change = cashTendered.subtract(due);
            plans.add(new TenderPlan(cashMethod, cashTender, due, cashTendered));
        } else require(due.signum() == 0, "The payments are " + PosSessionService.rs(due) + " short of the total");

        // The receipt number: the next of the locked register's gap-free counter; an offline sale keeps its own.
        Long no = off != null
                ? null
                : s.db().queryForObject(
                                "UPDATE pos_registers SET last_receipt_no=last_receipt_no+1 WHERE tenant_id=? AND id=? RETURNING last_receipt_no",
                                Long.class,
                                a.tenant(),
                                registerId);
        String number = off != null ? off.number() : register.get("receipt_prefix") + "-" + String.format("%06d", no);
        // An offline sale's approvals were flagged when it was priced.
        if (off == null) overrides.consume(a, registerId, sessionId, cart.overrideIds(), priced.overrides(), number);

        BigDecimal onAccount = BigDecimal.ZERO;
        BigDecimal storeCredit = BigDecimal.ZERO;
        for (var p : plans) {
            if (str(p.method(), "type").equals("ON_ACCOUNT")) onAccount = onAccount.add(p.amount());
            if (str(p.method(), "type").equals("STORE_CREDIT")) storeCredit = storeCredit.add(p.amount());
        }
        String customerId = customer == null ? null : str(customer, "id");
        if (onAccount.signum() > 0) credit.requireTillCredit(a, customerId, onAccount);
        BigDecimal generalCredit = storeCredit.subtract(appliedAdvance);
        if (generalCredit.signum() > 0) {
            BigDecimal available = PosReceivables.advances(s, a, customerId, date);
            require(
                    available.compareTo(generalCredit) >= 0,
                    customer.get("name") + " has " + PosSessionService.rs(available) + " of store credit, not "
                            + PosSessionService.rs(generalCredit));
        }

        // Stock: what the item lines take (stocked items themselves, kits their components; services, non-stock,
        // digital and made-to-order items nothing), in (item, line) order, FEFO/FIFO within the item.
        if (pickup != null) pickups.releaseFor(a, pickup, priced);
        var issues = new HashMap<Integer, List<PosLedger.Issue>>();
        var costs = new HashMap<Integer, BigDecimal>();
        var inventory = new HashMap<Integer, Map<String, BigDecimal>>();
        for (var d : ledger.demands(a, priced.lines())) {
            // V112 (MB-6b): a serial-tracked line issues the lots of its scanned units (null: FEFO as before).
            var line = cart.lines().get(d.lineNo() - 1);
            var unitLots = d.itemId().equals(line.itemId())
                    ? serials.saleLots(
                            a,
                            d.lineNo(),
                            d.itemId(),
                            str(register, "warehouse_id"),
                            d.quantity(),
                            line.serials(),
                            date)
                    : null;
            var lineIssues = k.delivered() != null
                    ? issueDelivered(a, d, k.delivered().getOrDefault(d.lineNo(), List.of()), number)
                    : unitLots != null
                            ? ledger.issueFrom(
                                    a, d.itemId(), d.label(), str(register, "warehouse_id"), unitLots, date, number)
                            : off != null
                                    ? offlineIssue(a, d, str(register, "warehouse_id"), date, number, off)
                                    : ledger.issue(
                                            a,
                                            d.itemId(),
                                            d.label(),
                                            str(register, "warehouse_id"),
                                            d.quantity(),
                                            date,
                                            number);
            issues.computeIfAbsent(d.lineNo(), n -> new ArrayList<>()).addAll(lineIssues);
            BigDecimal cost = BigDecimal.ZERO;
            for (var i : lineIssues) cost = cost.add(i.cost());
            costs.merge(d.lineNo(), cost, BigDecimal::add);
            inventory
                    .computeIfAbsent(d.lineNo(), n -> new LinkedHashMap<>())
                    .merge(PosLedger.inventoryAccount(d.itemType()), cost, BigDecimal::add);
        }
        costs.replaceAll((line, cost) -> Store.money(cost));

        // One entry: tenders / revenue and output tax; cost of goods sold / inventory.
        var taxAccounts = new HashMap<Integer, String>();
        for (var lt : priced.taxResult().lines()) taxAccounts.put(lt.lineNo(), lt.accountCode());
        var p = PosLedger.postings();
        for (var plan : plans) PosLedger.add(p, str(plan.method(), "account"), plan.amount());
        BigDecimal costTotal = BigDecimal.ZERO;
        for (var l : priced.lines()) {
            PosLedger.add(p, l.incomeAccount(), l.net().negate());
            if (l.tax().signum() != 0)
                PosLedger.add(p, taxAccounts.get(l.lineNo()), l.tax().negate());
            BigDecimal cost = costs.getOrDefault(l.lineNo(), BigDecimal.ZERO);
            if (cost.signum() > 0) {
                // A kit credits each component's inventory account (V104); any other line its own.
                PosLedger.add(p, PosLedger.COGS, cost);
                for (var e : inventory.get(l.lineNo()).entrySet())
                    PosLedger.add(p, e.getKey(), Store.money(e.getValue()).negate());
            }
            costTotal = costTotal.add(cost);
        }
        String entry = ledger.post(
                a,
                number,
                "Point-of-sale receipt " + number + (customer == null ? "" : " · " + customer.get("name")),
                date,
                p);

        String saleId = id();
        String invoiceId = null;
        BigDecimal invoiced = onAccount.add(storeCredit);
        if (invoiced.signum() > 0) {
            invoiceId = PosReceivables.invoice(s, a, customerId, number, date, entry, shares(priced, invoiced));
            if (appliedAdvance.signum() > 0)
                PosReceivables.applyPickupAdvance(
                        s, a, pickup.advanceReceiptId(), customerId, invoiceId, appliedAdvance, date, entry);
            if (generalCredit.signum() > 0)
                PosReceivables.applyAdvances(s, a, customerId, invoiceId, generalCredit, date, entry);
        }

        String parked = null;
        if (!blank(k.parkedId())) {
            var pk = s.one("SELECT * FROM pos_parked_sales WHERE tenant_id=? AND id=?", a.tenant(), k.parkedId());
            require(
                    str(pk, "status").equals("RESUMED") && registerId.equals(pk.get("register_id")),
                    "That parked sale was not resumed on this register");
            parked = k.parkedId();
        }
        String exchange = null;
        if (!blank(k.exchangeReturnId())) {
            var r = s.one("SELECT * FROM pos_returns WHERE tenant_id=? AND id=?", a.tenant(), k.exchangeReturnId());
            require(sessionId.equals(r.get("session_id")), "An exchange sale follows a return of the same session");
            exchange = k.exchangeReturnId();
        }
        // receipt_status starts PENDING (V103 column default): the till prints and confirms the receipt afterwards.
        s.db().update(
                        """
                            INSERT INTO pos_sales(id,tenant_id,register_id,session_id,receipt_no,number,business_date,customer_id,
                                customer_name,prices_include_tax,line_count,subtotal,discount_total,net_amount,tax_amount,
                                total_amount,tendered_amount,change_amount,cost_amount,entry_id,invoice_id,parked_id,
                                exchange_return_id,cashier_id,offline_no,offline_sold_at,settled_after_close,completed_at)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,COALESCE(?::timestamptz,now()))""",
                        saleId,
                        a.tenant(),
                        registerId,
                        sessionId,
                        no,
                        number,
                        date,
                        customerId,
                        customer == null ? "Walk-in customer" : str(customer, "name"),
                        priced.pricesIncludeTax(),
                        priced.lines().size(),
                        priced.subtotal(),
                        priced.discountTotal(),
                        priced.net(),
                        priced.tax(),
                        total,
                        total.add(change),
                        change,
                        costTotal,
                        entry,
                        invoiceId,
                        parked,
                        exchange,
                        off == null ? a.id() : off.cashierId(),
                        off == null ? null : off.offlineNo(),
                        off == null ? null : off.soldAt(),
                        off != null && off.afterClose(),
                        off == null ? null : off.completedAt());
        // V123: the till printed an offline receipt when the sale was taken.
        if (off != null) {
            s.db().update("UPDATE pos_sales SET print_attempts=1 WHERE tenant_id=? AND id=?", a.tenant(), saleId);
            s.db().update(
                            "UPDATE pos_sales SET receipt_status='PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE tenant_id=? AND id=?",
                            off.cashierId(),
                            a.tenant(),
                            saleId);
        }
        for (var l : priced.lines()) {
            String lineId = id();
            s.db().update(
                            """
                                INSERT INTO pos_sale_lines(id,tenant_id,sale_id,line_no,kind,item_id,charge_code,description,unit,
                                    factor,quantity,base_quantity,list_price,unit_price,price_entry_id,line_discount,
                                    sale_discount,amount,net_amount,tax_amount,gross_amount,tax_code_id,income_account,
                                    cost_amount)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            lineId,
                            a.tenant(),
                            saleId,
                            l.lineNo(),
                            l.kind(),
                            l.itemId(),
                            l.chargeCode(),
                            l.description(),
                            l.unit(),
                            l.factor(),
                            l.quantity(),
                            l.baseQuantity(),
                            l.listPrice(),
                            l.unitPrice(),
                            l.priceEntryId(),
                            l.lineDiscount(),
                            l.saleDiscount(),
                            l.amount(),
                            l.net(),
                            l.tax(),
                            l.gross(),
                            l.taxCodeId(),
                            l.incomeAccount(),
                            costs.getOrDefault(l.lineNo(), BigDecimal.ZERO));
            for (var i : issues.getOrDefault(l.lineNo(), List.of()))
                s.db().update(
                                "INSERT INTO pos_sale_line_lots(id,tenant_id,sale_line_id,lot_id,quantity,cost_amount) VALUES(?,?,?,?,?,?)",
                                id(),
                                a.tenant(),
                                lineId,
                                i.lotId(),
                                i.quantity(),
                                Store.money(i.cost()));
        }
        pricing.recordMarkdowns(a, saleId, priced);
        int tenderNo = 0;
        for (var plan : plans) {
            tenderNo++;
            var t = plan.tender();
            s.db().update(
                            """
                                INSERT INTO pos_sale_tenders(id,tenant_id,sale_id,line_no,method_id,type,account,amount,tendered,
                                    reference,card_last4,approval_code,card_brand,terminal_id)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id(),
                            a.tenant(),
                            saleId,
                            tenderNo,
                            plan.method().get("id"),
                            plan.method().get("type"),
                            plan.method().get("account"),
                            plan.amount(),
                            plan.tendered(),
                            blank(t.reference()) ? null : t.reference().strip(),
                            t.cardLast4(),
                            t.approvalCode(),
                            "CARD".equals(plan.method().get("type")) ? t.cardBrand() : null,
                            "CARD".equals(plan.method().get("type")) ? t.terminalId() : null);
        }
        var coded = priced.taxResult().lines().stream()
                .filter(lt -> lt.taxCodeId() != null)
                .toList();
        if (!coded.isEmpty()) {
            var r = priced.taxResult();
            taxes.record(
                    a,
                    new TaxService.Source(
                            "POS_SALE",
                            saleId,
                            number,
                            date,
                            new TaxService.Result(
                                    r.currency(),
                                    r.scale(),
                                    r.date(),
                                    r.direction(),
                                    r.partnerId(),
                                    r.pricesIncludeTax(),
                                    r.rounding(),
                                    coded,
                                    r.codes(),
                                    r.net(),
                                    r.tax(),
                                    r.gross(),
                                    r.warnings())));
        }
        // V112 (MB-6b): serial-tracked lines sell their scanned serials exactly once (409 rolls the sale back).
        serials.posSaleCompleted(
                a, saleId, cart.lines().stream().map(PosCommands.Line::serials).toList());
        s.audit(
                a,
                "POS_SALE_COMPLETED",
                number,
                PosSessionService.rs(total) + " · " + priced.lines().size() + " line"
                        + (priced.lines().size() == 1 ? "" : "s") + " · "
                        + String.join(
                                ", ",
                                plans.stream()
                                        .map(x -> x.method().get("name") + " " + PosSessionService.rs(x.amount()))
                                        .toList())
                        + (change.signum() > 0 ? " · change " + PosSessionService.rs(change) : "")
                        + (customer == null ? "" : " · " + customer.get("name"))
                        + (off == null ? "" : " · taken offline"),
                "POS_SALE",
                saleId);
        if (pickup != null) pickups.collected(a, pickup, saleId, appliedAdvance);
        // The on-account invoice's tax is recorded under the receipt, so capture it once the receipt is written.
        if (invoiceId != null) DocumentSnapshots.capture(s, a, DocumentSnapshots.CUSTOMER_INVOICE, invoiceId);
        DocumentSnapshots.capture(s, a, DocumentSnapshots.POS_SALE, saleId);
        var receipt = query.receipt(a, saleId, false);
        if (pickup != null) receipt.put("pickup", pickups.afterCollection(a, pickup));
        return receipt;
    }

    /**
     * V123: prices an offline sale on its shift's business date. When today's price book gives another total than the
     * till charged (the price changed while it was offline), the lines are priced at the pack's prices instead and the
     * change is flagged; a total that still differs (a tax change) refuses the sale, which the caller then holds.
     */
    private PosPricing.Priced offlinePrice(
            Actor a, Map<String, Object> register, LocalDate date, Checkout k, Offline off) {
        var flags = new ArrayList<Map<String, Object>>();
        java.util.function.BiConsumer<String, String> flagged = (code, detail) -> {
            if (flags.stream().noneMatch(f -> detail.equals(f.get("detail")))) flags.add(conflict(code, detail));
        };
        var cart = k.cart();
        var at = date.atTime(off.soldAt().atZoneSameInstant(Store.BUSINESS_ZONE).toLocalTime());
        var priced = pricing.price(a, register, date, cart, flagged, at);
        // What the till let through without a supervisor (a keyed price, a discount above the register's limit).
        var approvals = new ArrayList<Map<String, Object>>();
        for (var r : priced.overrides())
            approvals.add(conflict("APPROVAL_SKIPPED", "Taken offline without a supervisor: " + r.reason()));
        if (cents(k.expectedTotal()).compareTo(priced.total()) != 0) {
            var lines = new ArrayList<PosCommands.Line>();
            for (int i = 0; i < cart.lines().size(); i++) {
                var l = cart.lines().get(i);
                BigDecimal pack = off.packPrices().get(i);
                lines.add(
                        l.unitPrice() != null || pack == null
                                ? l
                                : new PosCommands.Line(
                                        l.itemId(),
                                        l.chargeCode(),
                                        l.unit(),
                                        l.quantity(),
                                        pack,
                                        l.discountPct(),
                                        l.discountAmount(),
                                        l.serials()));
            }
            BigDecimal today = priced.total();
            flags.clear();
            priced = pricing.price(
                    a,
                    register,
                    date,
                    new PosCommands.Cart(
                            cart.customerId(),
                            lines,
                            cart.saleDiscountPct(),
                            cart.saleDiscountAmount(),
                            cart.overrideIds()),
                    flagged,
                    at);
            off.flag(
                    "PRICE_CHANGED",
                    "Sold offline for " + PosSessionService.rs(cents(k.expectedTotal())) + " at the till's prices;"
                            + " the price book now gives " + PosSessionService.rs(today));
        }
        off.conflicts().addAll(flags);
        off.conflicts().addAll(approvals);
        return priced;
    }

    /**
     * V123: an offline line's stock, issued as far as it is free; the rest is flagged as still due (the goods have
     * left the shop) for the manager to issue once stock is received or counted.
     */
    private List<PosLedger.Issue> offlineIssue(
            Actor a, PosLedger.Demand d, String warehouseId, LocalDate date, String number, Offline off) {
        var issued = ledger.issueAvailable(a, d.itemId(), warehouseId, d.quantity(), date, number, "POS_SALE");
        BigDecimal taken = BigDecimal.ZERO;
        for (var i : issued) taken = taken.add(i.quantity());
        BigDecimal due = d.quantity().subtract(taken);
        if (due.signum() > 0) {
            var c = conflict(
                    "STOCK_SHORT",
                    "SKU " + d.label() + ": " + due.stripTrailingZeros().toPlainString()
                            + " sold offline without free stock at this register");
            c.put("line_no", d.lineNo());
            c.put("item_id", d.itemId());
            c.put("sku", d.label());
            c.put("warehouse_id", warehouseId);
            c.put("quantity", due);
            c.put("issued", false);
            off.conflicts().add(c);
        }
        return issued;
    }

    /**
     * V116: issues a delivered line's stock from the courier's lots of that item, which must add up to what the line
     * takes. Goods already with the customer are issued even if a lot has expired or been put on hold since dispatch.
     */
    private List<PosLedger.Issue> issueDelivered(Actor a, PosLedger.Demand d, List<DeliveredLot> lots, String number) {
        var out = new ArrayList<PosLedger.Issue>();
        BigDecimal left = d.quantity();
        for (var lot : lots) {
            if (!lot.itemId().equals(d.itemId()) || left.signum() <= 0) continue;
            BigDecimal take = left.min(lot.quantity());
            BigDecimal value = s.ledger(a, lot.lotId(), take.negate(), number, "POS_SALE");
            out.add(new PosLedger.Issue(
                    lot.lotId(),
                    str(
                            s.one(
                                    "SELECT number FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND id=?",
                                    a.tenant(),
                                    lot.lotId()),
                            "number"),
                    take,
                    value.negate()));
            left = left.subtract(take);
        }
        require(left.signum() == 0, "The courier's goods of " + d.label() + " do not match the order");
        return out;
    }

    /**
     * The invoiced share of a sale (on account + store credit) as one CHARGE line per applied tax code: the gross
     * spread over the codes' gross amounts, the tax in the same proportion.
     */
    static List<PosReceivables.Share> shares(PosPricing.Priced priced, BigDecimal invoiced) {
        var gross = new LinkedHashMap<String, BigDecimal>();
        var tax = new LinkedHashMap<String, BigDecimal>();
        for (var l : priced.lines()) {
            String code = l.taxCodeId() == null ? "" : l.taxCodeId();
            gross.merge(code, l.gross(), BigDecimal::add);
            tax.merge(code, l.tax(), BigDecimal::add);
        }
        var codes = new ArrayList<>(gross.keySet());
        var split = PosPricing.spread(invoiced, codes.stream().map(gross::get).toList());
        var out = new ArrayList<PosReceivables.Share>();
        for (int i = 0; i < codes.size(); i++) {
            BigDecimal g = split.get(i);
            if (g.signum() == 0) continue;
            BigDecimal codeGross = gross.get(codes.get(i));
            BigDecimal t = codeGross.signum() == 0
                    ? BigDecimal.ZERO
                    : PosPricing.round2(
                            tax.get(codes.get(i)).multiply(g).divide(codeGross, 12, java.math.RoundingMode.HALF_UP));
            out.add(new PosReceivables.Share(codes.get(i).isEmpty() ? null : codes.get(i), g.subtract(t), t));
        }
        return out;
    }

    // ------------------------------------------------------------------ parked carts

    @Transactional
    public Map<String, Object> park(Actor a, PosCommands.Park c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-park:" + c.sessionId(), c, () -> {
            var session = access.openSession(a, c.sessionId());
            var register = access.register(a, str(session, "register_id"), false);
            var priced =
                    pricing.price(a, register, LocalDate.parse(String.valueOf(session.get("business_date"))), c.cart());
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_parked_sales(id,tenant_id,register_id,session_id,note,cart,line_count,total_amount,parked_by)
                            VALUES(?,?,?,?,?,?::jsonb,?,?,?)""",
                            id,
                            a.tenant(),
                            session.get("register_id"),
                            c.sessionId(),
                            c.note() == null ? "" : c.note().strip(),
                            s.encode(c.cart()),
                            c.cart().lines().size(),
                            priced.total(),
                            a.id());
            s.audit(
                    a,
                    "POS_SALE_PARKED",
                    str(session, "number"),
                    PosSessionService.rs(priced.total()) + " · "
                            + c.cart().lines().size() + " lines"
                            + (blank(c.note()) ? "" : " · " + c.note().strip()),
                    "POS_PARKED_SALE",
                    id);
            return Map.of("id", id, "total_amount", priced.total());
        });
    }

    /** Resumes a parked cart into the actor's open session on the same register; returns the cart to price again. */
    @Transactional
    public Map<String, Object> resume(Actor a, String id, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-resume:" + id, Map.of("id", id), () -> {
            var pk = s.one("SELECT * FROM pos_parked_sales WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            access.sellingRegister(a, str(pk, "register_id"), false);
            require(str(pk, "status").equals("PARKED"), "This parked sale was already resumed or cancelled");
            var open = s.list(
                    "SELECT number,business_date::text AS business_date FROM pos_sessions WHERE tenant_id=? AND register_id=? AND cashier_id=? AND status='OPEN'",
                    a.tenant(),
                    pk.get("register_id"),
                    a.id());
            require(!open.isEmpty(), "Open your session on this register to resume the sale");
            PosAccess.requireToday(open.getFirst());
            s.db().update(
                            "UPDATE pos_parked_sales SET status='RESUMED',closed_by=?,closed_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "POS_SALE_RESUMED",
                    str(pk, "note").isEmpty() ? id : str(pk, "note"),
                    "Parked sale resumed",
                    "POS_PARKED_SALE",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("note", pk.get("note"));
            out.put("cart", s.decode(String.valueOf(pk.get("cart"))));
            return out;
        });
    }

    /**
     * Cancels a parked cart. V99: logged as a CART void of the parked total in the actor's open session on the
     * register; at or above the register's void approval amount it consumes a VOID_LINE approval (subject {@code
     * <sessionId>:PARKED:<parkedId>}, the parked total) or answers 409 OVERRIDE_REQUIRED.
     */
    @Transactional
    public Map<String, Object> cancelParked(Actor a, String id, PosCommands.CancelParked c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-park-cancel:" + id, c, () -> {
            var probe = s.one("SELECT register_id FROM pos_parked_sales WHERE tenant_id=? AND id=?", a.tenant(), id);
            access.sellingRegister(a, str(probe, "register_id"), false);
            var open = s.list(
                    "SELECT id FROM pos_sessions WHERE tenant_id=? AND register_id=? AND cashier_id=? AND status='OPEN'",
                    a.tenant(),
                    probe.get("register_id"),
                    a.id());
            require(!open.isEmpty(), "Open your session on this register to cancel the parked sale");
            // The completion lock order: the register, the session, then the parked sale.
            var session = access.openSession(a, str(open.getFirst(), "id"));
            var register = access.register(a, str(session, "register_id"), false);
            var pk = s.one("SELECT * FROM pos_parked_sales WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            require(str(pk, "status").equals("PARKED"), "This parked sale was already resumed or cancelled");
            BigDecimal total = cents(dec(pk.get("total_amount")));
            String sessionId = str(session, "id");
            String override = null;
            BigDecimal threshold = threshold(register);
            if (threshold != null && total.compareTo(threshold) >= 0)
                override = overrides
                        .consume(
                                a,
                                str(register, "id"),
                                sessionId,
                                blank(c.overrideId()) ? List.of() : List.of(c.overrideId()),
                                List.of(new PosOverrideService.Requirement(
                                        "VOID_LINE",
                                        sessionId + ":PARKED:" + id,
                                        total,
                                        "cancelling a parked sale of " + PosSessionService.rs(total)
                                                + " reaches the register limit of " + PosSessionService.rs(threshold))),
                                str(session, "number"))
                        .getFirst();
            s.db().update(
                            "UPDATE pos_parked_sales SET status='CANCELLED',closed_by=?,closed_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            id);
            String note = str(pk, "note");
            String voidId = id();
            s.db().update(
                            """
                            INSERT INTO pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,
                                                        override_id,created_by)
                            VALUES(?,?,?,?,'CART',?,0,?,?,?,?)""",
                            voidId,
                            a.tenant(),
                            session.get("register_id"),
                            sessionId,
                            note.isEmpty() ? "Parked sale" : "Parked sale: " + note,
                            total,
                            c.reason().strip(),
                            override,
                            a.id());
            s.audit(
                    a,
                    "POS_PARKED_CANCELLED",
                    note.isEmpty() ? id : note,
                    PosSessionService.rs(total) + " · " + c.reason().strip() + (override == null ? "" : " · approved"),
                    "POS_PARKED_SALE",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("status", "CANCELLED");
            out.put("void_id", voidId);
            out.put("override_id", override);
            return out;
        });
    }

    // ------------------------------------------------------------------ void events and reprints

    private static BigDecimal threshold(Map<String, Object> register) {
        return register.get("void_approval_amount") == null ? null : dec(register.get("void_approval_amount"));
    }

    /**
     * Logs a removed line, a reduced quantity (V99) or an abandoned cart. V99: when the register's {@code
     * void_approval_amount} is set and the running total reaches it, the void consumes a VOID_LINE approval for its
     * own amount or answers 409 OVERRIDE_REQUIRED. With a {@code cartId} the running total is every earlier void of the
     * same line in the session plus this one (CART: everything voided from the cart), and the approval's subject is
     * {@code <sessionId>:<cartId>:<lineKey>}; without one (older clients) it is this void alone, subject {@code
     * <sessionId>:VOID}. The total is read under the register and session row locks {@code openSession} takes.
     */
    @Transactional
    public Map<String, Object> voidEvent(Actor a, PosCommands.VoidEvent c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-void-event:" + c.sessionId(), c, () -> {
            var session = access.openSession(a, c.sessionId());
            var register = access.register(a, str(session, "register_id"), false);
            BigDecimal amount = cents(c.amount());
            boolean wholeCart = c.kind().equals("CART");
            String cartId = blank(c.cartId()) ? null : c.cartId();
            String lineKey = cartId == null ? null : wholeCart ? "*" : c.lineKey();
            String override = null;
            BigDecimal threshold = threshold(register);
            if (threshold != null) {
                BigDecimal total = amount;
                if (cartId != null) {
                    BigDecimal earlier = wholeCart
                            ? s.db().queryForObject(
                                            "SELECT COALESCE(SUM(amount),0) FROM pos_void_events WHERE tenant_id=? AND session_id=? AND cart_id=?",
                                            BigDecimal.class,
                                            a.tenant(),
                                            c.sessionId(),
                                            cartId)
                            : s.db().queryForObject(
                                            "SELECT COALESCE(SUM(amount),0) FROM pos_void_events WHERE tenant_id=? AND session_id=? AND cart_id=? AND line_key=?",
                                            BigDecimal.class,
                                            a.tenant(),
                                            c.sessionId(),
                                            cartId,
                                            lineKey);
                    total = total.add(cents(earlier));
                }
                if (total.compareTo(threshold) >= 0)
                    override = overrides
                            .consume(
                                    a,
                                    str(register, "id"),
                                    c.sessionId(),
                                    blank(c.overrideId()) ? List.of() : List.of(c.overrideId()),
                                    List.of(new PosOverrideService.Requirement(
                                            "VOID_LINE",
                                            cartId == null
                                                    ? c.sessionId() + ":VOID"
                                                    : c.sessionId() + ":" + cartId + ":" + lineKey,
                                            amount,
                                            (total.compareTo(amount) == 0
                                                            ? "a void of " + PosSessionService.rs(amount) + " reaches"
                                                            : "voids of " + PosSessionService.rs(total)
                                                                    + (wholeCart ? " from this sale" : " on this line")
                                                                    + " reach")
                                                    + " the register limit of " + PosSessionService.rs(threshold))),
                                    str(session, "number"))
                            .getFirst();
            }
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,
                                                        override_id,cart_id,line_key,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            session.get("register_id"),
                            c.sessionId(),
                            c.kind(),
                            c.description().strip(),
                            c.quantity() == null ? BigDecimal.ZERO : c.quantity(),
                            amount,
                            c.reason().strip(),
                            override,
                            cartId,
                            lineKey,
                            a.id());
            s.audit(
                    a,
                    "POS_VOID_RECORDED",
                    str(session, "number"),
                    switch (c.kind()) {
                                case "LINE" -> "Line voided: ";
                                case "QUANTITY" ->
                                    "Quantity reduced by "
                                            + c.quantity().stripTrailingZeros().toPlainString() + ": ";
                                default -> "Cart cancelled: ";
                            }
                            + c.description().strip() + " · " + PosSessionService.rs(amount) + " · "
                            + c.reason().strip() + (override == null ? "" : " · approved"),
                    "POS_SESSION",
                    c.sessionId());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("override_id", override);
            return out;
        });
    }

    /** Reprints a receipt (printed "COPY"); counted on the receipt and audited. */
    @Transactional
    public Map<String, Object> reprint(Actor a, String saleId, PosCommands.Reprint c, String key) {
        var sale = printableSale(a, saleId);
        return s.once(a, key, "pos-reprint:" + saleId, c, () -> {
            s.db().update(
                            "UPDATE pos_sales SET print_count=print_count+1 WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            saleId);
            s.audit(
                    a,
                    "POS_RECEIPT_REPRINTED",
                    str(sale, "number"),
                    "Copy printed"
                            + (c == null || blank(c.reason())
                                    ? ""
                                    : " · " + c.reason().strip()),
                    "POS_SALE",
                    saleId);
            return query.receipt(a, saleId, true);
        });
    }

    // ------------------------------------------------------------------ receipt recovery (V103, MB-10e)

    /** Store.once also answers cached receipts. Check current access under its tenant lock before any replay. */
    private Map<String, Object> printableSale(Actor a, String saleId) {
        a.allow(PosAccess.TILL);
        s.lock(a);
        return query.sale(a, saleId);
    }

    /** The problem code of a print-status command on an original that is already printed or closed (or untracked). */
    static final String RECEIPT_RESOLVED = "RECEIPT_RESOLVED";

    private static ErrorResponseException resolved(String detail, Object status) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, detail);
        problem.setProperty("code", RECEIPT_RESOLVED);
        problem.setProperty("receipt_status", status);
        return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
    }

    /**
     * The print status of a sale's original receipt, never the sale: no stock, tender, journal, receipt number or sale
     * status changes here, and the completion is never sent again. {@code PRINT} counts one more attempt and answers the
     * printable receipt with {@code print_attempt} (from the second attempt it prints REPRINT); {@code PRINTED} confirms
     * it came out; {@code NO_RECEIPT} closes it without one. Only while the original is PENDING and the sale's session
     * is open, an earlier-day one included (printing posts nothing, so the V101 midnight cut-over does not stop it).
     * Retries and a receipt closed after a print attempt are audited; a first print and a receipt the customer did not
     * want are recorded on the sale only. Afterwards a receipt prints as a "COPY" ({@link #reprint}).
     */
    @Transactional
    public Map<String, Object> receiptPrint(Actor a, String saleId, PosCommands.ReceiptPrint c, String key) {
        printableSale(a, saleId);
        return s.once(a, key, "pos-receipt-print:" + saleId + ":" + a.id(), c, () -> {
            var sale = s.one("SELECT * FROM pos_sales WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), saleId);
            String number = str(sale, "number");
            Object status = sale.get("receipt_status");
            if (str(sale, "status").equals("VOIDED"))
                throw resolved(
                        "Receipt " + number + " was voided. Print a copy from Receipts if the customer needs one.",
                        status);
            if (status == null)
                throw resolved(
                        "Receipt " + number + " was posted before receipt printing was tracked. Print a copy instead.",
                        null);
            if (!status.equals("PENDING"))
                throw resolved(
                        "Receipt " + number
                                + (status.equals("PRINTED")
                                        ? " was already printed."
                                        : " was already closed without printing.")
                                + " Print a copy instead.",
                        status);
            var session = s.one(
                    "SELECT number,status FROM pos_sessions WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    sale.get("session_id"));
            require(
                    str(session, "status").equals("OPEN"),
                    "Session " + session.get("number") + " is counted. Print a copy of receipt " + number
                            + " from Receipts instead");
            int attempts = ((Number) sale.get("print_attempts")).intValue();
            switch (c.action()) {
                case "PRINT" -> {
                    attempts++;
                    s.db().update(
                                    "UPDATE pos_sales SET print_attempts=? WHERE tenant_id=? AND id=?",
                                    attempts,
                                    a.tenant(),
                                    saleId);
                    if (attempts > 1)
                        s.audit(
                                a,
                                "POS_RECEIPT_PRINT_RETRIED",
                                number,
                                "Original receipt sent to the printer again (attempt " + attempts
                                        + ", printed REPRINT)",
                                "POS_SALE",
                                saleId);
                }
                case "PRINTED" -> {
                    require(attempts >= 1, "Print receipt " + number + " before confirming it");
                    s.db().update(
                                    "UPDATE pos_sales SET receipt_status='PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE tenant_id=? AND id=?",
                                    a.id(),
                                    a.tenant(),
                                    saleId);
                }
                case "NO_RECEIPT" -> {
                    s.db().update(
                                    "UPDATE pos_sales SET receipt_status='NOT_PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE tenant_id=? AND id=?",
                                    a.id(),
                                    a.tenant(),
                                    saleId);
                    if (attempts > 0)
                        s.audit(
                                a,
                                "POS_RECEIPT_NOT_PRINTED",
                                number,
                                "Closed without a receipt after " + attempts + " print attempt"
                                        + (attempts == 1 ? "" : "s")
                                        + (blank(c.reason())
                                                ? ""
                                                : " · " + c.reason().strip()),
                                "POS_SALE",
                                saleId);
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown receipt action");
            }
            var out = query.receipt(a, saleId, false);
            if (c.action().equals("PRINT")) out.put("print_attempt", attempts);
            return out;
        });
    }
}
