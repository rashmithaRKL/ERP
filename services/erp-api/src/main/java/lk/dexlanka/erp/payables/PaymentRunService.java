package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.payables.PayablesRules.FINANCE;
import static lk.dexlanka.erp.payables.PayablesRules.rupees;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Payment runs {@code PR-…} (V27; FINANCE and ADMIN): the reviewed proposal ({@code PayablesQuery#proposal}: open
 * invoices due by a date, per supplier, optionally one supplier and an amount range) becomes one DRAFT payment per
 * supplier in one command, each paying exactly its allocations (no advance). Every payment is then submitted and
 * approved like any other. The run itself is an immutable record of what was created.
 */
@Service
public class PaymentRunService {
    private final Store s;
    private final PayablesRules rules;
    private final SupplierPaymentService payments;

    PaymentRunService(Store s, PayablesRules rules, SupplierPaymentService payments) {
        this.s = s;
        this.rules = rules;
        this.payments = payments;
    }

    @Transactional
    public Map<String, Object> create(Actor a, PayablesCommands.Run c, String key) {
        a.allow(FINANCE);
        LocalDate dueBy = PayablesRules.date(c.dueBy(), "due-by date");
        LocalDate paymentDate = PayablesRules.date(c.paymentDate(), "payment date");
        return s.once(a, key, "payment-run", c, () -> {
            require(
                    c.minAmount() == null
                            || c.maxAmount() == null
                            || c.minAmount().compareTo(c.maxAmount()) <= 0,
                    "The minimum amount cannot be above the maximum amount");
            String supplierFilter = PayablesRules.blankToNull(c.supplierId());
            if (supplierFilter != null) rules.supplier(a, supplierFilter);
            String account = payments.settlement(a, c.settlementAccount());
            var suppliers = new HashSet<String>();
            BigDecimal total = BigDecimal.ZERO;
            for (var p : c.payments()) {
                require(suppliers.add(p.supplierId()), "Each supplier appears once in a payment run");
                require(
                        supplierFilter == null || supplierFilter.equals(p.supplierId()),
                        "This payment run is for one supplier only");
                for (var l : p.allocations()) {
                    var invoice = rules.invoice(a, l.invoiceId());
                    require(
                            !PayablesRules.toDate(invoice.get("due_date")).isAfter(dueBy),
                            "Invoice " + invoice.get("number") + " is due on " + invoice.get("due_date")
                                    + ", after the run's due-by date " + dueBy);
                    total = total.add(l.amount());
                }
            }
            require(total.signum() > 0, "Choose at least one invoice to pay");
            String id = Store.id();
            String number = rules.number(a, "payment_runs", "PR");
            s.db().update(
                            """
                            INSERT INTO payment_runs(id,tenant_id,number,due_by,payment_date,method,settlement_account,supplier_id,
                                min_amount,max_amount,notes,payment_count,total,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            dueBy,
                            paymentDate,
                            c.method(),
                            account,
                            supplierFilter,
                            c.minAmount(),
                            c.maxAmount(),
                            PayablesRules.text(c.notes()),
                            c.payments().size(),
                            money(total),
                            a.id());
            var created = new ArrayList<Map<String, Object>>();
            for (var p : c.payments()) {
                BigDecimal amount = p.allocations().stream()
                        .map(PayablesCommands.Allocation::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                String paymentId = payments.insertDraft(
                        a,
                        p.supplierId(),
                        paymentDate,
                        amount,
                        c.method(),
                        account,
                        p.reference() == null || p.reference().isBlank() ? number : p.reference(),
                        "Payment run " + number,
                        p.allocations(),
                        id);
                var row = s.one(
                        "SELECT p.number,s.name AS supplier FROM supplier_payments p JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                        a.tenant(),
                        paymentId);
                var out = new LinkedHashMap<String, Object>();
                out.put("id", paymentId);
                out.put("number", row.get("number"));
                out.put("supplier", row.get("supplier"));
                out.put("amount", money(amount));
                created.add(out);
            }
            s.audit(
                    a,
                    "PAYMENT_RUN_CREATED",
                    number,
                    "Invoices due by " + dueBy + " · " + created.size()
                            + (created.size() == 1 ? " draft payment" : " draft payments") + " totalling "
                            + rupees(total) + " on " + paymentDate + " from " + account + " · "
                            + String.join(
                                    ", ",
                                    created.stream()
                                            .map(r -> str(r, "number") + " " + r.get("supplier"))
                                            .toList()));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("total", money(total));
            out.put("payments", created);
            return out;
        });
    }
}
