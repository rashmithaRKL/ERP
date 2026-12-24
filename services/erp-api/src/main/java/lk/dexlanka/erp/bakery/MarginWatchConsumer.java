package lk.dexlanka.erp.bakery;

import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.outbox.OutboxConsumer;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import lk.dexlanka.erp.outbox.OutboxEvent;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V125: recomputes recipe margins after the commands that move an ingredient's cost or a product's price (goods
 * receipts and matched supplier invoices, posted or approved stock adjustments, committed imports such as opening
 * stock, approved standard costs, item master edits, price-book changes). Delivered through the EP-4a outbox (one durable job per event, in the event's workspace
 * and the worker's transaction); a workspace without recipes returns at once. The margin watch dedupes, so a repeated
 * or late delivery changes nothing.
 */
@Component
class MarginWatchConsumer extends OutboxConsumer {
    static final String KEY = "BAKERY_MARGIN_WATCH";
    static final Set<String> EVENTS = Set.of(
            "GOODS_RECEIVED",
            "INVOICE_MATCHED",
            "ADJUSTMENT_POSTED",
            "ADJUSTMENT_APPROVED",
            "IMPORT_COMMITTED",
            "STANDARD_COST_APPROVED",
            "ITEM_UPDATED",
            "ITEM_RETAIL_UPDATED",
            "POS_PRICE_SAVED",
            "POS_PRICE_ENDED");
    private static final Map<String, String> CAUSES = Map.of(
            "GOODS_RECEIVED", "Goods received",
            "INVOICE_MATCHED", "Supplier invoice matched",
            "ADJUSTMENT_POSTED", "Stock adjustment posted",
            "ADJUSTMENT_APPROVED", "Stock adjustment approved",
            "IMPORT_COMMITTED", "Import committed",
            "STANDARD_COST_APPROVED", "Standard cost approved",
            "ITEM_UPDATED", "Item updated",
            "ITEM_RETAIL_UPDATED", "Item price updated",
            "POS_PRICE_SAVED", "Price book changed",
            "POS_PRICE_ENDED", "Price book entry ended");

    private final Store s;
    private final MarginWatch watch;

    MarginWatchConsumer(OutboxDeliveryService deliveries, Store s, MarginWatch watch) {
        super(deliveries, KEY, EVENTS);
        this.s = s;
        this.watch = watch;
    }

    @Override
    protected void receive(OutboxEvent event) {
        if (s.list("SELECT 1 FROM bake_recipes WHERE tenant_id=? AND active LIMIT 1", event.tenantId())
                .isEmpty()) return;
        Actor system = system(event.tenantId());
        s.lock(system);
        String cause = CAUSES.getOrDefault(event.type(), event.type())
                + (event.reference() == null || event.reference().isBlank() ? "" : " " + event.reference());
        watch.recompute(system, cause);
    }

    /** The margin watch acts as the workspace itself (no person): audit rows name it, no user id. */
    static Actor system(String tenant) {
        return new Actor(null, tenant, null, "Margin watch", "ADMIN");
    }
}
