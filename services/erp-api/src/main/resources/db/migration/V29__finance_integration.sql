-- Enforce same-tenant chart references for new or changed mappings. A V25–V28 tax code
-- could reference a missing account, so allow those mappings to be repaired explicitly
-- without rewriting account choices or immutable tax lines during upgrade.
ALTER TABLE tax_codes
    ADD CONSTRAINT tax_codes_output_account_fk
        FOREIGN KEY (tenant_id, output_account_code) REFERENCES gl_accounts(tenant_id, code) NOT VALID,
    ADD CONSTRAINT tax_codes_input_account_fk
        FOREIGN KEY (tenant_id, input_account_code) REFERENCES gl_accounts(tenant_id, code) NOT VALID;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM tax_codes t
        WHERE NOT EXISTS (
            SELECT 1 FROM gl_accounts g WHERE g.tenant_id = t.tenant_id AND g.code = t.output_account_code
        )
    ) THEN
        ALTER TABLE tax_codes VALIDATE CONSTRAINT tax_codes_output_account_fk;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM tax_codes t
        WHERE NOT EXISTS (
            SELECT 1 FROM gl_accounts g WHERE g.tenant_id = t.tenant_id AND g.code = t.input_account_code
        )
    ) THEN
        ALTER TABLE tax_codes VALIDATE CONSTRAINT tax_codes_input_account_fk;
    END IF;
END $$;
