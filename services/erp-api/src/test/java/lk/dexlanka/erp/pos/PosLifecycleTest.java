package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.sourcing.SourcingCommands;
import org.junit.jupiter.api.Test;

/**
 * V111 at the till: a BLOCKED item, or a kit with a BLOCKED component, is refused when the cart is quoted, sold,
 * parked or booked as a pickup (so no deposit is taken), and a pickup booked before the block is not collected.
 */
class PosLifecycleTest extends PosTestSupport {
    private static final String PICKUPS = "/api/pos/pickups";

    void lifecycle(String item, String status) throws Exception {
        ok(
                admin,
                "/api/items/" + item + "/lifecycle",
                new SourcingCommands.Lifecycle(status, status.equals("ACTIVE") ? null : "Supplier recall", null));
    }

    PosCommands.BookPickup reservation(PosCommands.Cart cart, String total) {
        return new PosCommands.BookPickup(
                session,
                "RESERVATION",
                Store.today().plusDays(1) + "T14:00",
                "Collect tomorrow",
                bd("0"),
                bd(total),
                cart);
    }

    String customer() {
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Till Customer','CUSTOMER')", customer, t.id());
        return customer;
    }

    @Test
    void aBlockedItemIsNotQuotedSoldParkedBookedOrCollected() throws Exception {
        lot(bottle, "20", "12", null);
        String customer = customer();
        var booked = ok(cashier, PICKUPS, reservation(cart(customer, line(bottle, "3")), "90"));
        var cart = cart(null, line(bottle, "2"));
        BigDecimal total = quote(cashier, cart);
        lifecycle(bottle, "BLOCKED");
        String refusal = "SKU FG-B is blocked; it cannot be sold";

        post(cashier, "/api/pos/registers/" + register + "/quote", cart)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        post(cashier, "/api/pos/sales", new PosCommands.Complete(session, cart, List.of(cash("60")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        post(cashier, "/api/pos/parked", new PosCommands.Park(session, "Back soon", cart))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        post(cashier, PICKUPS, reservation(cart(customer, line(bottle, "1")), "30"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        // The pickup booked before the block is not collected either; it stays open for a cancellation.
        var collect =
                new PosCommands.Complete(session, cart, List.of(cash("90")), bd("90"), null, null, str(booked, "id"));
        post(cashier, "/api/pos/sales", collect)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_parked_sales WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_pickup_orders WHERE tenant_id=?", t.id()))
                .isEqualTo(1);

        // Phase-out and discontinued goods still sell.
        lifecycle(bottle, "ACTIVE");
        ok(
                admin,
                "/api/items/" + bottle + "/lifecycle",
                new SourcingCommands.Lifecycle("DISCONTINUED", "Range ended", null));
        assertThat(sale(sell(cart, x -> List.of(cash("60")))).get("number")).isEqualTo("FC-000001");
    }

    @Test
    void aKitWithABlockedComponentIsNotSold() throws Exception {
        String card = item("TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "5");
        String hamper = item("KT-HAM", "Celebration hamper", "KIT", "pcs", "0");
        ok(
                admin,
                "/api/items/" + hamper + "/kit",
                new ItemCommands.Kit(List.of(
                        new ItemCommands.KitComponent(bottle, bd("2")), new ItemCommands.KitComponent(card, bd("1")))));
        price(hamper, "pcs", "100.00");
        lot(bottle, "10", "12", null);
        lot(card, "10", "5", null);
        var cart = cart(null, line(hamper, "1"));
        BigDecimal total = quote(cashier, cart);
        lifecycle(card, "BLOCKED");
        String refusal = "SKU TG-CARD in kit KT-HAM is blocked; the kit cannot be sold";

        post(cashier, "/api/pos/registers/" + register + "/quote", cart)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        post(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("100")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString(refusal)));
        // The database refuses the line too, whatever path writes it.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> update(
                        "INSERT INTO pos_sale_lines(id,tenant_id,sale_id,line_no,kind,item_id,description,unit,factor) VALUES(?,?,'none',1,'ITEM',?,'Hamper','pcs',1)",
                        id(),
                        t.id(),
                        hamper))
                .hasMessageContaining(refusal);
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isZero();

        lifecycle(card, "ACTIVE");
        assertThat(sale(sell(cart, x -> List.of(cash("100")))).get("number")).isEqualTo("FC-000001");
    }
}
