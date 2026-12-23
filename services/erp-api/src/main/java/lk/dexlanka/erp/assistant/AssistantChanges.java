package lk.dexlanka.erp.assistant;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Which help entry answers a change request ("delete all sales orders", "cancel PO-…", "remove a user"). The record the
 * request names decides the topic, never the verb, which would send every "remove …" to the till's line voids.
 */
final class AssistantChanges {
    private enum Action {
        REMOVE,
        CREATE,
        APPROVE,
        PAY,
        RECEIVE,
        SHIP,
        TRANSFER,
        OTHER
    }

    private record Topic(Pattern object, String other, String remove, String create) {
        static Topic of(String object, String other, String remove, String create) {
            return new Topic(Pattern.compile("\\b(?:" + object + ")\\b"), other, remove, create);
        }

        static Topic of(String object, String entry) {
            return of(object, entry, entry, entry);
        }
    }

    private static final Topic SALES_ORDER = Topic.of(
            "(?:sales|customer) orders?|so-[a-z0-9-]*\\d[a-z0-9-]*",
            "sales-procurement.create-sales-order",
            "sales-procurement.cancel-close-sales-order",
            "sales-procurement.create-sales-order");
    private static final Topic PURCHASE_ORDER = Topic.of(
            "purchase orders?|po-[a-z0-9-]*\\d[a-z0-9-]*|po",
            "sales-procurement.create-purchase-order",
            "sales-procurement.cancel-close-purchase-order",
            "sales-procurement.create-purchase-order");
    private static final Topic SUPPLIER_INVOICE = Topic.of(
            "(?:supplier|vendor) (?:invoices?|bills?)",
            "finance.supplier-invoice",
            "finance.supplier-debit-note",
            "finance.supplier-invoice");
    private static final Topic CUSTOMER_INVOICE = Topic.of(
            "(?:customer |sales |tax )?invoices?|inv-[a-z0-9-]*\\d[a-z0-9-]*",
            "finance.customer-invoice",
            "finance.cancel-customer-invoice",
            "finance.customer-invoice");

    /** Most specific wording first: at the same position the longer match wins anyway. */
    private static final List<Topic> TOPICS = List.of(
            SALES_ORDER,
            PURCHASE_ORDER,
            SUPPLIER_INVOICE,
            CUSTOMER_INVOICE,
            Topic.of("credit notes?|cn-[a-z0-9-]*\\d", "finance.customer-credit-note"),
            Topic.of("payment runs?", "finance.payment-run"),
            Topic.of("(?:supplier|vendor) payments?", "finance.supplier-payment"),
            Topic.of("(?:customer )?(?:payments?|receipts from customers?)", "finance.customer-receipt"),
            Topic.of("goods receipts?|grns?", "sales-procurement.goods-receipt"),
            Topic.of("passwords?", "base.reset-password"),
            Topic.of(
                    "users?|user accounts?|staff|team members?|logins?",
                    "base.change-role",
                    "base.deactivate-user",
                    "base.add-user"),
            Topic.of("customers?|clients?|buyers?", "base.add-customer"),
            Topic.of("suppliers?|vendors?", "base.add-supplier"),
            Topic.of("items?|products?|materials?|skus?", "base.edit-item", "base.edit-item", "base.create-item"),
            Topic.of(
                    "manufacturing orders?|production orders?|mo-[a-z0-9]+|mos?",
                    "manufacturing.close-or-cancel-order",
                    "manufacturing.close-or-cancel-order",
                    "manufacturing.create-order"),
            Topic.of(
                    "(?:maintenance )?work orders?",
                    "maintenance.work-order-statuses",
                    "maintenance.work-order-statuses",
                    "maintenance.request-work-order"),
            Topic.of(
                    "journals?(?: entr(?:y|ies))?",
                    "finance.reverse-journal",
                    "finance.reverse-journal",
                    "finance.manual-journal"),
            Topic.of("(?:accounting )?periods?", "finance.close-period"),
            Topic.of(
                    "warehouses?|godowns?",
                    "warehouse.edit-warehouse",
                    "warehouse.edit-warehouse",
                    "warehouse.add-warehouse"),
            Topic.of("(?:stock )?transfers?", "warehouse.transfer-stock"),
            Topic.of("lines? (?:from|on) the (?:cart|bill|till)|carts?|cart lines?", "pos.line-voids"),
            Topic.of("receipts?|sales?|bills?|r-\\d+", "pos.post-void"),
            Topic.of("stock|lots?|inventory|quantity", "inventory.stock-adjustment"),
            Topic.of("audit (?:trail|logs?)|history", "base.audit-trail"),
            Topic.of("employees?", "workforce.employees"),
            Topic.of("leave(?: requests?)?", "workforce.leave"),
            Topic.of("timesheets?|attendance", "workforce.timesheets"));

    private AssistantChanges() {}

    /**
     * The help entry id for a change request: {@code verb} and {@code rest} of a normalized question. Empty when the
     * request names no record Ask ERP has a topic for.
     */
    static Optional<String> entry(String verb, String rest) {
        Topic topic = null;
        int start = Integer.MAX_VALUE, length = 0;
        for (var candidate : TOPICS) {
            var m = candidate.object().matcher(rest);
            if (!m.find()) continue;
            int size = m.end() - m.start();
            if (m.start() < start || (m.start() == start && size > length)) {
                topic = candidate;
                start = m.start();
                length = size;
            }
        }
        if (topic == null) return Optional.empty();
        return Optional.of(choose(topic, action(verb)));
    }

    private static String choose(Topic topic, Action action) {
        if (topic == SALES_ORDER && action == Action.SHIP) return "sales-procurement.dispatch-sales-order";
        if (topic == PURCHASE_ORDER && action == Action.APPROVE) return "sales-procurement.approve-purchase-order";
        if (topic == PURCHASE_ORDER && action == Action.RECEIVE) return "sales-procurement.goods-receipt";
        if (topic == SUPPLIER_INVOICE && action == Action.PAY) return "finance.supplier-payment";
        if (action == Action.PAY && "base.add-supplier".equals(topic.other())) return "finance.supplier-payment";
        if (action == Action.TRANSFER && "inventory.stock-adjustment".equals(topic.other()))
            return "warehouse.transfer-stock";
        if (action == Action.APPROVE && "manufacturing.close-or-cancel-order".equals(topic.other()))
            return "manufacturing.approve-order";
        return switch (action) {
            case REMOVE -> topic.remove();
            case CREATE -> topic.create();
            default -> topic.other();
        };
    }

    private static Action action(String verb) {
        return switch (verb) {
            case "delete",
                    "remove",
                    "erase",
                    "wipe",
                    "purge",
                    "drop",
                    "void",
                    "cancel",
                    "close",
                    "discard",
                    "deactivate",
                    "disable",
                    "write off" -> Action.REMOVE;
            case "create", "add", "make", "enter", "book", "record" -> Action.CREATE;
            case "approve" -> Action.APPROVE;
            case "pay" -> Action.PAY;
            case "receive" -> Action.RECEIVE;
            case "ship", "dispatch", "issue" -> Action.SHIP;
            case "transfer" -> Action.TRANSFER;
            default -> Action.OTHER;
        };
    }
}
