package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;

/**
 * MB-27c: receivables numbers ({@code INV}, {@code CN}, {@code RCT}, {@code RFD}, {@code WO}) are drawn again when the
 * random candidate is already used in the workspace, a bounded number of times, instead of failing the command on the
 * {@code UNIQUE (tenant_id, number)} key. Gap-free numbering is MB-11b.
 */
class DocumentNumberTest extends ReceivablesFixture {
    @Test
    void aTakenCandidateIsDrawnAgainAndAnotherWorkspaceDoesNotCount() {
        String invoice = draft(finance, customer, today, charge("Setup", "1", "100", null));
        String taken = str(invoice(invoice), "number");
        var candidates = new ArrayDeque<>(List.of(taken, taken, "INV-2026-FRESH1"));
        var drawn = new AtomicInteger();

        assertThat(number(finance, "customer_invoices", () -> {
                    drawn.incrementAndGet();
                    return candidates.poll();
                }))
                .isEqualTo("INV-2026-FRESH1");
        assertThat(drawn).hasValue(3);

        var elsewhere = createTenant("Other workspace");
        var foreign = createUser(elsewhere.id(), "FINANCE");
        assertThat(number(foreign, "customer_invoices", () -> taken)).isEqualTo(taken);
    }

    /** A static rule runs in the calling command's context; here the actor's workspace (MB-1c). */
    String number(Actor actor, String table, Supplier<String> candidates) {
        return TenantContext.call(actor.tenant(), () -> ReceivablesRules.number(s, actor, table, candidates));
    }

    String number(Actor actor, String prefix, String table) {
        return TenantContext.call(actor.tenant(), () -> ReceivablesRules.number(s, actor, prefix, table));
    }

    @Test
    void theRetryIsBounded() {
        String invoice = draft(finance, customer, today, charge("Setup", "1", "100", null));
        String taken = str(invoice(invoice), "number");
        var drawn = new AtomicInteger();
        assertThatThrownBy(() -> number(finance, "customer_invoices", () -> {
                    drawn.incrementAndGet();
                    return taken;
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("customer_invoices");
        assertThat(drawn).hasValue(ReceivablesRules.NUMBER_ATTEMPTS);
    }

    @Test
    void invoicesCreditNotesAndReceiptsGetTheirPrefixes() {
        String invoice = posted(customer, today, charge("Setup", "1", "100", null));
        assertThat(str(invoice(invoice), "number")).matches("INV-\\d{4}-[0-9A-F]{6}");
        assertThat(str(receive(customer, today, "50", null), "number")).matches("RCT-\\d{4}-[0-9A-F]{6}");
        assertThat(number(finance, "CN", "customer_credit_notes")).matches("CN-\\d{4}-[0-9A-F]{6}");
    }
}
