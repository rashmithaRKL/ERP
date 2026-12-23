package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** MB-27f. A post-void leaves both the sale and its compensating return in the report. */
class PosDailyReconciliationTest extends PosTestSupport {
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
    }

    private List<Map<String, Object>> reconciled() throws Exception {
        var report = get(finance, "/api/accounting/reconciliation/daily");
        var lines = list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
        assertThat(lines).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
        return lines;
    }

    private static Map<String, Object> check(List<Map<String, Object>> lines, String code) {
        return lines.stream()
                .filter(l -> code.equals(l.get("code")))
                .findFirst()
                .orElseThrow();
    }
}
