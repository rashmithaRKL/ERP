-- V71 IRD filing profile: the company's Taxpayer Identification Number (nine digits, as used in IRD schedule file
-- names), the VAT filing frequency, the SSCL activity that sets the liable share of turnover, and the IRD VAT schedule
-- downloads in the export log. Merge after V68-V70 (Flyway outOfOrder=false).
ALTER TABLE tax_settings
  ADD COLUMN company_tin text CHECK (company_tin IS NULL OR company_tin ~ '^[0-9]{9}$'),
  ADD COLUMN vat_filing text NOT NULL DEFAULT 'MONTHLY' CHECK (vat_filing IN ('MONTHLY', 'QUARTERLY')),
  ADD COLUMN sscl_activity text NOT NULL DEFAULT 'MANUFACTURE'
    CHECK (sscl_activity IN ('MANUFACTURE', 'IMPORT', 'SERVICE', 'WHOLESALE_RETAIL', 'DISTRIBUTOR'));

ALTER TABLE tax_schedule_exports DROP CONSTRAINT tax_schedule_exports_schedule_check;
ALTER TABLE tax_schedule_exports ADD CONSTRAINT tax_schedule_exports_schedule_check
  CHECK (schedule IN ('VAT_OUTPUT', 'VAT_INPUT', 'WHT', 'LEVY', 'WHT_CERTIFICATE',
                      'IRD_VAT_SCHEDULE01', 'IRD_VAT_SCHEDULE02', 'IRD_VAT_SCHEDULE04'));
