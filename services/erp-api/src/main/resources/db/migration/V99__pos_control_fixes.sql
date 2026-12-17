-- MB-10a (V99): POS control fixes. Register settings for line-void and no-sale approvals, approvals for voids, no-sale
-- drawer openings and cash refunds above the cash a receipt kept, quantity reductions logged as voids, and supervisor
-- PIN failures kept in the database (with their security events) instead of in one API process's memory, counted per
-- approver and requester.

-- ------------------------------------------------------------------ register settings
-- void_approval_amount: once the voids of a cart line (or of a whole cart) in a session reach this amount, each further
-- void needs a VOID_LINE approval; NULL = never. no_sale_requires_approval: a no-sale drawer opening needs a NO_SALE approval (on by default,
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
-- Void approvals are bound to "<session>:<cart>:<line>" (two UUID-sized parts and a key of up to 64 characters).
ALTER TABLE pos_overrides DROP CONSTRAINT pos_overrides_subject_check;
ALTER TABLE pos_overrides ADD CONSTRAINT pos_overrides_subject_check CHECK (length(subject) BETWEEN 1 AND 200);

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
-- cart_id: the till's id for one cart (new after checkout or a cancelled cart); line_key: the cart line ('*' for a
-- whole-cart void). The void threshold applies to the running total of a line (or of the whole cart) in a session, so
-- splitting a void does not avoid the approval. Both NULL for clients that do not send them (per-void check).
ALTER TABLE pos_void_events
    ADD COLUMN cart_id text CONSTRAINT pos_void_events_cart_id_check CHECK (cart_id ~ '^[A-Za-z0-9:_*-]{1,64}$'),
    ADD COLUMN line_key text CONSTRAINT pos_void_events_line_key_check CHECK (line_key ~ '^[A-Za-z0-9:_*-]{1,64}$');
CREATE INDEX pos_void_events_cart ON pos_void_events(tenant_id, session_id, cart_id, line_key) WHERE cart_id IS NOT NULL;

-- ------------------------------------------------------------------ returns
-- The REFUND_TENDER_CHANGE approval of a cash refund above the cash the receipt kept (cash tenders after change, less
-- the cash already refunded against it).
ALTER TABLE pos_returns ADD COLUMN tender_override_id text;
ALTER TABLE pos_returns ADD CONSTRAINT pos_returns_tender_override_fk
    FOREIGN KEY (tenant_id, tender_override_id) REFERENCES pos_overrides(tenant_id, id);

-- ------------------------------------------------------------------ supervisor PIN failures
-- Wrong supervisor PINs per approver and requester (sliding window, operational state like sign_in_attempts: rows
-- older than the window are deleted). A requester is limited per approver, and every approver also has an overall
-- ceiling across requesters, so one till user cannot lock a manager out for everyone. Shared by every API process and
-- kept across restarts. Never the PIN itself.
CREATE TABLE pos_pin_attempts (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    approver_id text NOT NULL,
    register_id text,
    requested_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, approver_id) REFERENCES users(tenant_id, id),
    FOREIGN KEY (tenant_id, register_id) REFERENCES pos_registers(tenant_id, id),
    FOREIGN KEY (tenant_id, requested_by) REFERENCES users(tenant_id, id)
);
CREATE INDEX pos_pin_attempts_approver ON pos_pin_attempts(tenant_id, approver_id, requested_by, created_at);

-- ------------------------------------------------------------------ security events
ALTER TABLE security_events DROP CONSTRAINT security_events_event_check;
ALTER TABLE security_events ADD CONSTRAINT security_events_event_check
    CHECK (event IN ('SIGN_IN_SUCCEEDED', 'SIGN_IN_FAILED', 'MFA_FAILED', 'ACCOUNT_LOCKED', 'SIGN_IN_BLOCKED',
                     'ACTIVATION_ISSUED', 'ACTIVATION_SUCCEEDED', 'ACTIVATION_FAILED', 'ACTIVATION_BLOCKED',
                     'POS_PIN_FAILED', 'POS_PIN_LOCKED'));
