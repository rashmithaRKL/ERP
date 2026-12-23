ALTER TABLE pos_payment_methods ADD COLUMN bank_verification_required boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT pos_payment_bank_verification CHECK (NOT bank_verification_required OR type='BANK');

CREATE TABLE pos_bank_transfer_verifications (
    id text PRIMARY KEY,
    tenant_id text NOT NULL REFERENCES tenants(id),
    session_id text NOT NULL,
    register_id text NOT NULL,
    warehouse_id text NOT NULL,
    method_id text NOT NULL,
    bank_account_id text NOT NULL,
    amount numeric(14,2) NOT NULL CHECK (amount>0),
    reference text NOT NULL CHECK (length(btrim(reference)) BETWEEN 1 AND 80),
    requested_by text NOT NULL,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','VERIFIED','REJECTED','CANCELLED')),
    statement_line_id text,
    reviewed_by text,
    reviewed_at timestamptz,
    decision_reason text NOT NULL DEFAULT '' CHECK (length(decision_reason)<=400),
    tender_id text,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id,id),
    UNIQUE (tenant_id,tender_id),
    FOREIGN KEY (tenant_id,session_id) REFERENCES pos_sessions(tenant_id,id),
    FOREIGN KEY (tenant_id,register_id) REFERENCES pos_registers(tenant_id,id),
    FOREIGN KEY (tenant_id,warehouse_id) REFERENCES warehouses(tenant_id,id),
    FOREIGN KEY (tenant_id,method_id) REFERENCES pos_payment_methods(tenant_id,id),
    FOREIGN KEY (tenant_id,bank_account_id) REFERENCES bank_accounts(tenant_id,id),
    FOREIGN KEY (tenant_id,statement_line_id) REFERENCES bank_statement_lines(tenant_id,id),
    FOREIGN KEY (tenant_id,requested_by) REFERENCES users(tenant_id,id),
    FOREIGN KEY (tenant_id,reviewed_by) REFERENCES users(tenant_id,id),
    FOREIGN KEY (tenant_id,tender_id) REFERENCES pos_sale_tenders(tenant_id,id),
    CHECK (reviewed_by IS NULL OR reviewed_by<>requested_by),
    CHECK (status<>'VERIFIED' OR (statement_line_id IS NOT NULL AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (tender_id IS NULL OR status='VERIFIED')
);

CREATE UNIQUE INDEX pos_bank_transfer_statement_claim ON pos_bank_transfer_verifications(tenant_id,statement_line_id)
    WHERE status='VERIFIED';
CREATE INDEX pos_bank_transfer_queue ON pos_bank_transfer_verifications(tenant_id,status,created_at DESC,id DESC);
CREATE INDEX pos_bank_transfer_session ON pos_bank_transfer_verifications(tenant_id,session_id,created_at DESC,id DESC);

-- Statement review itself never posts a journal. A reserved credit stays free until the till uses it,
-- and a consumed credit can be matched to that sale's bank posting without creating a new journal.
CREATE FUNCTION guard_pos_bank_statement_claim() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.journal_id IS DISTINCT FROM OLD.journal_id OR
       (NEW.match_id IS NOT NULL AND NEW.match_id IS DISTINCT FROM OLD.match_id) THEN
        IF EXISTS (
            SELECT 1 FROM pos_bank_transfer_verifications p
            WHERE p.tenant_id=OLD.tenant_id AND p.statement_line_id=OLD.id AND p.status='VERIFIED'
              AND (NEW.journal_id IS DISTINCT FROM OLD.journal_id OR p.tender_id IS NULL)
        ) THEN
            RAISE EXCEPTION 'This bank credit is reserved by a POS transfer; match its sale posting after checkout'
                USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER pos_bank_statement_claim BEFORE UPDATE OF journal_id,match_id ON bank_statement_lines
    FOR EACH ROW EXECUTE FUNCTION guard_pos_bank_statement_claim();

CREATE FUNCTION keep_pos_bank_transfer_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' OR OLD.tender_id IS NOT NULL THEN
        RAISE EXCEPTION 'POS bank payment history is permanent';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER pos_bank_transfer_history BEFORE UPDATE OR DELETE ON pos_bank_transfer_verifications
    FOR EACH ROW EXECUTE FUNCTION keep_pos_bank_transfer_history();
CREATE TRIGGER pos_bank_transfer_truncate_guard BEFORE TRUNCATE ON pos_bank_transfer_verifications
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_money_table_truncate();
