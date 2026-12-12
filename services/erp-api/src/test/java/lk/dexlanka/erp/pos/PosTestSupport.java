package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.tax.TaxAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * A V84 till fixture through the real HTTP commands: a tenant with the Sri Lanka VAT template, a sales manager (with a
 * supervisor PIN), a cashier and an accountant; register FC on the finished-goods warehouse; bottles (pcs, and a box of
 * 50), caps and resin (kg, decimal quantities) priced VAT-inclusive at 18 %; a delivery charge with an open price; and
 * the cashier's open session with a Rs. 5,000 float.
 */
abstract class PosTestSupport extends IntegrationTestBase {
    static final String PIN = "482916";

    @Autowired
    TaxAdminService taxAdmin;

    TestTenant t;
    Actor admin;
    Actor manager;
    Actor cashier;
    Actor finance;
    String vat;
    String bottle;
    String cap;
    String resin;
    String register;
    String session;
    final Map<String, String> methods = new HashMap<>();

    @BeforeEach
    void till() throws Exception {
        t = createTenant("POS fixture");
        admin = createUser(t.id(), "ADMIN");
        manager = createUser(t.id(), "SALES");
        cashier = createUser(t.id(), "CASHIER");
        finance = createUser(t.id(), "FINANCE");
        taxAdmin.applyTemplate(admin, "LK", id());
        vat = str(row("SELECT id FROM tax_codes WHERE tenant_id=? AND code='VAT-STD'", t.id()), "id");
        bottle = item("FG-B", "500ml bottle", "FINISHED_GOOD", "pcs", "12");
        cap = item("FG-C", "28mm cap", "FINISHED_GOOD", "pcs", "2");
        resin = item("RM-R", "HDPE resin", "RAW_MATERIAL", "kg", "300");
        update(
                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor) VALUES(?,?,?,'box',50)",
                id(),
                t.id(),
                bottle);
        register = str(ok(manager, "/api/pos/registers", registerCommand("FC", "FC", true)), "id");
        ok(
                manager,
                "/api/pos/registers/" + register + "/cashiers",
                new PosCommands.Cashiers(List.of(cashier.id(), manager.id())));
        for (var m : rows("SELECT id,code FROM pos_payment_methods WHERE tenant_id=?", t.id()))
            methods.put(str(m, "code"), str(m, "id"));
        price(bottle, "pcs", "30.00");
        price(bottle, "box", "1400.00");
        price(cap, "pcs", "5.00");
        price(resin, "kg", "120.00");
        ok(
                manager,
                "/api/pos/prices",
                new PosCommands.PriceEntry(
                        "CHARGE",
                        null,
                        null,
                        "DELIVERY",
                        "Delivery charge",
                        null,
                        bd("500.00"),
                        true,
                        bd("250.00"),
                        bd("2500.00"),
                        vat,
                        "SALES_REVENUE",
                        LocalDate.now().minusDays(10).toString(),
                        null));
        ok(manager, "/api/pos/pin", new PosCommands.Pin(PIN));
        session = open(cashier, register);
    }

    PosCommands.Register registerCommand(String code, String prefix, boolean secondPerson) {
        return new PosCommands.Register(
                code,
                "Front counter " + code,
                t.finishedWarehouse(),
                prefix,
                "80",
                "Header",
                "Footer",
                true,
                bd("10"),
                secondPerson,
                bd("500"),
                bd("10000"),
                true);
    }

    String item(String sku, String name, String type, String uom, String cost) {
        String item = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,?,?,?,?,0)",
                item,
                t.id(),
                sku,
                name,
                type,
                uom,
                bd(cost));
        return item;
    }

    void price(String item, String unit, String price) throws Exception {
        ok(
                manager,
                "/api/pos/prices",
                new PosCommands.PriceEntry(
                        "ITEM",
                        item,
                        unit,
                        null,
                        null,
                        null,
                        bd(price),
                        false,
                        null,
                        null,
                        vat,
                        null,
                        LocalDate.now().minusDays(10).toString(),
                        null));
    }

    /** A released lot in the finished-goods warehouse (Dr inventory / Cr opening equity); {@code expiry} may be null. */
    String lot(String item, String quantity, String unitCost, LocalDate expiry) {
        String lot = id();
        String type = str(row("SELECT type FROM items WHERE tenant_id=? AND id=?", t.id(), item), "type");
        update(
                "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost,expiry_date) VALUES(?,?,?,?,?,'RELEASED','OPENING','TEST',?,?)",
                lot,
                t.id(),
                "LOT-" + lot.substring(0, 8),
                item,
                t.finishedWarehouse(),
                bd(unitCost),
                expiry);
        BigDecimal value = s.ledger(admin, lot, bd(quantity), "OPENING", "TEST_OPENING");
        s.journal(
                admin,
                "OPENING",
                "Test opening",
                type.equals("FINISHED_GOOD") ? "FG_INVENTORY" : "RAW_INVENTORY",
                "OPENING_EQUITY",
                value);
        return lot;
    }

    BigDecimal onHand(String lot) {
        return decimal(
                "SELECT COALESCE(SUM(quantity),0) FROM stock_balances WHERE tenant_id=? AND lot_id=?", t.id(), lot);
    }

    String open(Actor a, String registerId) throws Exception {
        return str(ok(a, "/api/pos/sessions", new PosCommands.OpenSession(registerId, bd("5000.00"), null)), "id");
    }

    // ------------------------------------------------------------------ carts and sales

    static PosCommands.Line line(String item, String quantity) {
        return new PosCommands.Line(item, null, null, bd(quantity), null, null, null);
    }

    static PosCommands.Line line(String item, String unit, String quantity) {
        return new PosCommands.Line(item, null, unit, bd(quantity), null, null, null);
    }

    static PosCommands.Cart cart(String customer, PosCommands.Line... lines) {
        return new PosCommands.Cart(customer, List.of(lines), null, null, null);
    }

    PosCommands.Tender cash(String amount) {
        return new PosCommands.Tender(methods.get("CASH"), bd(amount), null, null, null);
    }

    PosCommands.Tender card(BigDecimal amount) {
        return new PosCommands.Tender(methods.get("CARD"), amount, "TID 1", "4242", "AB12");
    }

    PosCommands.Tender method(String code, BigDecimal amount) {
        return new PosCommands.Tender(methods.get(code), amount, "REF-1", null, null);
    }

    BigDecimal quote(Actor a, PosCommands.Cart cart) throws Exception {
        return dec(ok(a, "/api/pos/registers/" + register + "/quote", cart).get("total_amount"));
    }

    /** Quotes the cart and completes it with the tenders made for the quoted total; returns the receipt. */
    Map<String, Object> sell(
            Actor a, String sessionId, PosCommands.Cart cart, Function<BigDecimal, List<PosCommands.Tender>> tenders)
            throws Exception {
        BigDecimal total = quote(a, cart);
        return ok(
                a,
                "/api/pos/sales",
                new PosCommands.Complete(sessionId, cart, tenders.apply(total), total, null, null));
    }

    Map<String, Object> sell(PosCommands.Cart cart, Function<BigDecimal, List<PosCommands.Tender>> tenders)
            throws Exception {
        return sell(cashier, session, cart, tenders);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> sale(Map<String, Object> receipt) {
        return (Map<String, Object>) receipt.get("sale");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    /** A supervisor approval by the manager for the cashier's action. */
    String grant(String action, String subject, BigDecimal amount) throws Exception {
        return str(
                ok(
                        cashier,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(register, action, subject, amount, manager.id(), PIN)),
                "id");
    }

    // ------------------------------------------------------------------ HTTP and ledger

    Map<String, Object> ok(Actor a, String path, Object body) throws Exception {
        return json(command(a, path, body).andExpect(status().isOk()));
    }

    ResultActions post(Actor a, String path, Object body) throws Exception {
        return command(a, path, body);
    }

    Map<String, Object> get(Actor a, String path) throws Exception {
        return json(query(a, path).andExpect(status().isOk()));
    }

    /** The balance (debit - credit) of one account in this tenant. */
    BigDecimal balance(String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?",
                t.id(),
                account);
    }

    /** Every journal of the tenant balances, and so does the trial balance. */
    void trialBalanceBalances() {
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id=? GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x",
                        t.id()))
                .isZero();
    }

    /** The output tax of a VAT-inclusive gross amount at 18 %, to the cent. */
    static BigDecimal vatOf(BigDecimal gross) {
        return Store.money(gross.multiply(bd("18")).divide(bd("118"), 2, java.math.RoundingMode.HALF_UP))
                .setScale(2, java.math.RoundingMode.HALF_UP);
    }

    static List<PosCommands.Tender> tenders(PosCommands.Tender... t) {
        return new ArrayList<>(List.of(t));
    }
}
