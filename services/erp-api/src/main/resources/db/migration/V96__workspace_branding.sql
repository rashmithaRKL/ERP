ALTER TABLE tenants
    ADD COLUMN brand_color text CHECK (brand_color ~ '^#[0-9a-f]{6}$'),
    ADD COLUMN brand_logo text CHECK (length(brand_logo) <= 262170);
