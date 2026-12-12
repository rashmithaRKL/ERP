package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * V84 supervisor overrides: the PIN is bcrypt-hashed and never stored, logged or echoed; wrong PINs lock the approver
 * out; an approval is bound to its register, requester, action, subject and amount, expires and is used once; a
 * register that requires a second person refuses self-approval.
 */
class PosOverrideTest extends PosTestSupport {

    @Test
    void thePinIsHashedAndNeverStoredInTheClear() throws Exception {
        String hash = str(
                row("SELECT pin_hash FROM pos_manager_pins WHERE tenant_id=? AND user_id=?", t.id(), manager.id()),
                "pin_hash");
        assertThat(hash).startsWith("$2").doesNotContain(PIN);
        assertThat(passwords.matches(PIN, hash)).isTrue();
        grant("CASH_OUT", "CASH_OUT", bd("15000"));
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND response::text LIKE ?",
                        t.id(),
                        "%" + PIN + "%"))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND (detail LIKE ? OR reference LIKE ?)",
                        t.id(),
                        "%" + PIN + "%",
                        "%" + PIN + "%"))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action IN ('POS_PIN_SET','POS_OVERRIDE_GRANTED')",
                        t.id()))
                .isEqualTo(2);
        assertThat(new PosCommands.Pin(PIN).toString()).doesNotContain(PIN);
        assertThat(new PosCommands.OverrideRequest(register, "DISCOUNT", "SALE", bd("1"), manager.id(), PIN).toString())
                .doesNotContain(PIN);

        // Only managers set a PIN; trivial PINs are refused.
        command(cashier, "/api/pos/pin", new PosCommands.Pin("482917")).andExpect(status().isForbidden());
        command(manager, "/api/pos/pin", new PosCommands.Pin("111111")).andExpect(status().isConflict());
        command(manager, "/api/pos/pin", new PosCommands.Pin("123456")).andExpect(status().isConflict());
        command(manager, "/api/pos/pin", new PosCommands.Pin("12345")).andExpect(status().isBadRequest());
    }

    @Test
    void wrongPinsLockTheApproverOut() throws Exception {
        var wrong =
                new PosCommands.OverrideRequest(register, "CASH_OUT", "CASH_OUT", bd("15000"), manager.id(), "902713");
        for (int i = 0; i < 5; i++)
            command(cashier, "/api/pos/overrides", wrong).andExpect(status().isForbidden());
        // Locked: even the right PIN is refused for now.
        command(
                        cashier,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                register, "CASH_OUT", "CASH_OUT", bd("15000"), manager.id(), PIN))
                .andExpect(status().isTooManyRequests());
        assertThat(count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=?", t.id()))
                .isZero();
    }

    @Test
    void anApprovalIsBoundUsedOnceAndExpires() throws Exception {
        lot(bottle, "100", "12", null);
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("IN", bd("20000"), null, "Bank change", null));
        // Bound to the amount: an approval for 12,000 does not cover 13,000.
        String approval = grant("CASH_OUT", "CASH_OUT", bd("12000"));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("OUT", bd("13000"), "BANK", "To the bank", approval))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        // Bound to the requester: another cashier cannot use it.
        var other = createUser(t.id(), "CASHIER");
        ok(
                manager,
                "/api/pos/registers/" + register + "/cashiers",
                new PosCommands.Cashiers(List.of(cashier.id(), manager.id(), other.id())));
        String second = registerFor(other);
        String otherSession = open(other, second);
        ok(
                other,
                "/api/pos/sessions/" + otherSession + "/cash",
                new PosCommands.CashMovement("IN", bd("20000"), null, "Bank change", null));
        command(
                        other,
                        "/api/pos/sessions/" + otherSession + "/cash",
                        new PosCommands.CashMovement("OUT", bd("12000"), "BANK", "To the bank", approval))
                .andExpect(status().isConflict());
        // Used once.
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("OUT", bd("12000"), "BANK", "To the bank", approval));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("OUT", bd("12000"), "BANK", "Again", approval))
                .andExpect(status().isConflict());
        assertThatThrownBy(
                        () -> update("UPDATE pos_overrides SET amount=1 WHERE tenant_id=? AND id=?", t.id(), approval))
                .hasMessageContaining("already used");

        // Expired approvals are not accepted.
        String expired = id();
        update("""
                INSERT INTO pos_overrides(id,tenant_id,register_id,action,subject,amount,requested_by,approved_by,granted_at,expires_at)
                VALUES(?,?,?,'CASH_OUT','CASH_OUT',11000,?,?,now()-interval '30 minutes',now()-interval '15 minutes')""", expired, t.id(), register, cashier.id(), manager.id());
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("OUT", bd("11000"), "BANK", "Late", expired))
                .andExpect(status().isConflict());
    }

    @Test
    void aSecondPersonIsRequiredUnlessTheRegisterAllowsSelfApproval() throws Exception {
        String own = open(manager, registerFor(manager));
        command(
                        manager,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                register, "CASH_OUT", "CASH_OUT", bd("15000"), manager.id(), PIN))
                .andExpect(status().isConflict());
        var approvers = get(manager, "/api/pos/approvers?registerId=" + register);
        assertThat(list(approvers, "items")).extracting(x -> x.get("id")).doesNotContain(manager.id());
        assertThat(list(get(cashier, "/api/pos/approvers?registerId=" + register), "items"))
                .extracting(x -> x.get("id"))
                .contains(manager.id());

        String solo = str(ok(manager, "/api/pos/registers", registerCommand("SOLO", "SO", false)), "id");
        ok(manager, "/api/pos/registers/" + solo + "/cashiers", new PosCommands.Cashiers(List.of(manager.id())));
        ok(
                manager,
                "/api/pos/overrides",
                new PosCommands.OverrideRequest(solo, "CASH_OUT", "CASH_OUT", bd("15000"), manager.id(), PIN));
        assertThat(own).isNotBlank();
    }

    /** A second register (prefix R2) with the actor assigned. */
    private String registerFor(lk.dexlanka.erp.platform.Actor actor) throws Exception {
        String id = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", true)), "id");
        ok(manager, "/api/pos/registers/" + id + "/cashiers", new PosCommands.Cashiers(List.of(actor.id())));
        return id;
    }
}
