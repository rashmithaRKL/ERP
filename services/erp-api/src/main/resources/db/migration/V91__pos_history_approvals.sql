ALTER TABLE pos_overrides DROP CONSTRAINT pos_overrides_action_check;

ALTER TABLE pos_overrides ADD CONSTRAINT pos_overrides_action_check
    CHECK (action IN ('DISCOUNT', 'PRICE_OVERRIDE', 'VOID_SALE', 'RETURN_NO_RECEIPT',
                      'RETURN_WITH_RECEIPT', 'CANCEL_PICKUP', 'CASH_OUT', 'NO_SALE'));
