-- MB-10a (V99): POS control fixes. Register settings for line-void and no-sale approvals, approvals for voids, no-sale
-- drawer openings and cash refunds above the cash a receipt kept, quantity reductions logged as voids, and supervisor
-- PIN failures kept in the database (with their security events) instead of in one API process's memory.

-- ------------------------------------------------------------------ register settings
-- void_approval_amount: a void (line, quantity reduction or whole cart) of this amount or more needs a VOID_LINE
-- approval; NULL = never. no_sale_requires_approval: a no-sale drawer opening needs a NO_SALE approval (on by default,
-- also for existing registers).
ALTER TABLE pos_registers
    ADD COLUMN void_approval_amount numeric(14,2)
        CONSTRAINT pos_registers_void_approval_amount_check CHECK (void_approval_amount IS NULL OR void_approval_amount >= 0),
    ADD COLUMN no_sale_requires_approval boolean NOT NULL DEFAULT true;

-- ------------------------------------------------------------------ approvals
ALTER TABLE pos_overrides DROP CONSTRAINT pos_overrides_action_check;
ALTER TABLE pos_overrides ADD CONSTRAINT pos_overrides_action_check
    CHECK (action IN ('DISCOUNT', 'PRICE_OVERRIDE', 'VOID_SALE', 'RETURN_NO_RECEIPT', 'RETURN_WITH_RECEIPT',
                      'CANCEL_PICKUP', 'CASH_OUT', 'NO_SALE', 'VOID_LINE', 'REFUND_TENDER_CHANGE'));

-- ------------------------------------------------------------------ voids
-- QUANTITY: a quantity reduction on a cart line (quantity = the units removed). override_id: the VOID_LINE approval of
-- a void at or above the register's void_approval_amount.
ALTER TABLE pos_void_events DROP CONSTRAINT pos_void_events_kind_check;
ALTER TABLE pos_void_events ADD CONSTRAINT pos_void_events_kind_check CHECK (kind IN ('LINE', 'QUANTITY', 'CART'));
ALTER TABLE pos_void_events ADD CONSTRAINT pos_void_events_quantity_reduction_check
    CHECK (kind <> 'QUANTITY' OR quantity > 0);
ALTER TABLE pos_void_events ADD COLUMN override_id text;
ALTER TABLE pos_void_events ADD CONSTRAINT pos_void_events_override_fk
    FOREIGN KEY (tenant_id, override_id) REFERENCES pos_overrides(tenant_id, id);

-- ------------------------------------------------------------------ returns
-- The REFUND_TENDER_CHANGE approval of a cash refund above the cash the receipt kept (cash tenders after change, less
-- the cash already refunded against it).
ALTER TABLE pos_returns ADD COLUMN tender_override_id text;
ALTER TABLE pos_returns ADD CONSTRAINT pos_returns_tender_override_fk
    FOREIGN KEY (tenant_id, tender_override_id) REFERENCES pos_overrides(tenant_id, id);

-- ------------------------------------------------------------------ supervisor PIN failures
-- Wrong supervisor PINs per approver (sliding window, operational state like sign_in_attempts: rows older than the
-- window are deleted). Shared by every API process and kept across restarts. Never the PIN itself.
CREATE TABLE pos_pin_attempts (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    approver_id text NOT NULL,
    register_id text,
    requested_by text,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, approver_id) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
    FOREIGN KEY (tenant_id, requested_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_pin_attempts_approver ON pos_pin_attempts(tenant_id, approver_id, created_at);

-- ------------------------------------------------------------------ security events
ALTER TABLE security_events DROP CONSTRAINT security_events_event_check;
ALTER TABLE security_events ADD CONSTRAINT security_events_event_check
    CHECK (event IN ('SIGN_IN_SUCCEEDED', 'SIGN_IN_FAILED', 'MFA_FAILED', 'ACCOUNT_LOCKED', 'SIGN_IN_BLOCKED',
                     'ACTIVATION_ISSUED', 'ACTIVATION_SUCCEEDED', 'ACTIVATION_FAILED', 'ACTIVATION_BLOCKED',
                     'POS_PIN_FAILED', 'POS_PIN_LOCKED'));
