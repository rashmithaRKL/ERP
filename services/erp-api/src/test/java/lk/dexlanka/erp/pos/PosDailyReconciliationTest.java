package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.serials.SerialCommands;
import org.junit.jupiter.api.Test;

/**
 * MB-27f. A post-void leaves both the sale and its compensating return in the report; the cash-up compares each
 * non-cash count with the shift's tenders; the serial checks follow units, open sales and warranties.
 */
class PosDailyReconciliationTest extends PosTestSupport {
    private static final String DAILY = "/api/accounting/reconciliation/daily";

    @Test
    void splitTenderVoidAndCardSaleReconcileBeforeAndAfterClosingTheSession() throws Exception {
        lot(bottle, "100", "12", null);
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Store customer','CUSTOMER')",
                customer,
                t.id());
        var receipt = sale(sell(
                cart(customer, line(bottle, "10")), total -> List.of(method("ON_ACCOUNT", bd("200")), cash("100"))));
        var before = reconciled();
        assertThat(dec(check(before, "AR_CONTROL").get("source"))).isEqualByComparingTo("200");
        assertThat(dec(check(before, "POS_TILL_BALANCE").get("source"))).isEqualByComparingTo("5100");

        String approval = grant("VOID_SALE", str(receipt, "number"), bd("300.00"));
        ok(
                cashier,
                "/api/pos/sales/" + receipt.get("id") + "/void",
                new PosCommands.PostVoid(session, "Wrong customer", approval));
        sell(cart(null, line(bottle, "2")), total -> List.of(card(total)));
        var after = reconciled();
        assertThat(dec(check(after, "AR_CONTROL").get("source"))).isZero();
        assertThat(dec(check(after, "POS_COST").get("source"))).isEqualByComparingTo("24");
        assertThat(list(check(after, "POS_REVENUE"), "references")).hasSize(3);
        assertThat(dec(check(after, "POS_TAKINGS").get("source"))).isEqualByComparingTo("60");
        assertThat(list(check(after, "POS_TAKINGS"), "references"))
                .extracting(r -> r.get("type"), r -> r.get("document_id") != null)
                .contains(org.assertj.core.groups.Tuple.tuple("POS_SALE", true))
                .contains(org.assertj.core.groups.Tuple.tuple("POS_RETURN", true));
        assertThat(after).anySatisfy(l -> {
            assertThat(l.get("code")).isEqualTo("CASH_ACCOUNT");
            assertThat(l.get("accounts")).isEqualTo(List.of("CARD_CLEARING"));
            assertThat(dec(l.get("source"))).isEqualByComparingTo("60");
        });

        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(
                                new PosCommands.Count(methods.get("CASH"), bd("5000"), null),
                                new PosCommands.Count(methods.get("CARD"), bd("60"), null)),
                        null,
                        null));
        var closed = reconciled();
        assertThat(dec(check(closed, "POS_TILL_BALANCE").get("source"))).isZero();
        assertThat(dec(check(closed, "POS_SHIFT_CLOSE").get("ledger"))).isEqualByComparingTo("5000");
        var card = check(closed, "POS_SHIFT_COUNT");
        assertThat(dec(card.get("source"))).isEqualByComparingTo("60");
        assertThat(dec(card.get("ledger"))).isEqualByComparingTo("60");
    }

    @Test
    void aCardBatchShortOfTheShiftsCardTendersIsTheOnlyDifferenceAfterTheClose() throws Exception {
        lot(bottle, "100", "12", null);
        sell(cart(null, line(bottle, "2")), total -> List.of(card(total)));
        assertThat(reconciled()).noneSatisfy(l -> assertThat(l.get("code")).isEqualTo("POS_SHIFT_COUNT"));

        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(
                                new PosCommands.Count(methods.get("CASH"), bd("5000"), null),
                                new PosCommands.Count(methods.get("CARD"), bd("50"), null)),
                        null,
                        null));
        var lines = lines(get(finance, DAILY));
        assertThat(lines)
                .filteredOn(l -> Boolean.TRUE.equals(l.get("flagged")))
                .extracting(l -> l.get("code"))
                .containsExactly("POS_SHIFT_COUNT");
        var count = check(lines, "POS_SHIFT_COUNT");
        assertThat(dec(count.get("source"))).isEqualByComparingTo("60");
        assertThat(dec(count.get("ledger"))).isEqualByComparingTo("50");
        assertThat(dec(count.get("difference"))).isEqualByComparingTo("10");
        assertThat(list(count, "references"))
                .singleElement()
                .satisfies(
                        r -> assertThat(r).containsEntry("type", "POS_SESSION").containsEntry("document_id", session));
    }

    @Test
    void serialUnitsOpenSalesAndWarrantiesAgreeUntilTheirRecordsDrift() throws Exception {
        String phone = item("PH-1", "Phone", "TRADING_GOOD", "pcs", "50000");
        price(phone, "pcs", "65000.00");
        ok(admin, "/api/serials/items/" + phone + "/settings", new SerialCommands.Settings(true, "IMEI", 12, "SELLER"));
        String lot = lot(phone, "3", "50000", null);
        ok(
                admin,
                "/api/serials/registrations",
                new SerialCommands.Registration(lot, List.of("358472110000147", "358472110000220", "358472110000303")));
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Kandy Mobile Hub','CUSTOMER')",
                customer,
                t.id());
        sell(
                cart(
                        customer,
                        new PosCommands.Line(phone, null, null, bd("1"), null, null, null, List.of("358472110000147"))),
                total -> List.of(card(total)));

        var clean = reconciled();
        assertThat(dec(check(clean, "SERIAL_LOT_UNITS").get("source"))).isEqualByComparingTo("1");
        assertThat(dec(check(clean, "SERIAL_SALES").get("source"))).isEqualByComparingTo("1");
        assertThat(dec(check(clean, "WARRANTY_REGISTRATIONS").get("source"))).isEqualByComparingTo("1");

        // Drift: the open sale ends without a return, and the lot's balance drops below the units still in it.
        String unit =
                str(row("SELECT id FROM serial_units WHERE tenant_id=? AND serial_no='358472110000147'", t.id()), "id");
        update(
                "UPDATE serial_sales SET ended_at=now(),ended_by=?,end_reason='VOIDED' WHERE tenant_id=? AND unit_id=?",
                admin.id(),
                t.id(),
                unit);
        update("UPDATE stock_balances SET quantity=quantity-1 WHERE tenant_id=? AND lot_id=?", t.id(), lot);
        var lines = lines(get(finance, DAILY));
        assertThat(lines)
                .filteredOn(l -> Boolean.TRUE.equals(l.get("flagged")))
                .extracting(l -> l.get("code"))
                .containsExactlyInAnyOrder(
                        "STOCK_LOT_BALANCES", "SERIAL_LOT_UNITS", "SERIAL_SALES", "WARRANTY_REGISTRATIONS");
        assertThat(list(check(lines, "SERIAL_LOT_UNITS"), "references"))
                .singleElement()
                .satisfies(r -> assertThat(r).containsEntry("type", "LOT").containsEntry("document_id", lot));
        assertThat(list(check(lines, "SERIAL_SALES"), "references"))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .containsEntry("type", "SERIAL_UNIT")
                        .containsEntry("number", "358472110000147")
                        .containsEntry("document_id", unit));
        String warranty =
                str(row("SELECT id FROM warranty_registrations WHERE tenant_id=? AND unit_id=?", t.id(), unit), "id");
        assertThat(list(check(lines, "WARRANTY_REGISTRATIONS"), "references"))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .containsEntry("type", "WARRANTY_REGISTRATION")
                        .containsEntry("document_id", warranty));
    }

    private List<Map<String, Object>> reconciled() throws Exception {
        var lines = lines(get(finance, DAILY));
        assertThat(lines).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
        return lines;
    }

    private static List<Map<String, Object>> lines(Map<String, Object> report) {
        return list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
    }

    private static Map<String, Object> check(List<Map<String, Object>> lines, String code) {
        return lines.stream()
                .filter(l -> code.equals(l.get("code")))
                .findFirst()
                .orElseThrow();
    }
}
