-- V135 (B6a): the language a register prints its customer receipts in. EN (the default, as before V135), SI
-- (Sinhala), TA (Tamil) or EN_SI (English and Sinhala on one receipt). Receipts print through the browser and the
-- operating system's printer driver, so Sinhala and Tamil are rendered by the system's fonts; nothing sends raw
-- ESC/POS code pages. The till's interface language is chosen per device and is not stored here.
ALTER TABLE pos_registers
  ADD COLUMN receipt_language text NOT NULL DEFAULT 'EN' CHECK (receipt_language IN ('EN', 'SI', 'TA', 'EN_SI'));
