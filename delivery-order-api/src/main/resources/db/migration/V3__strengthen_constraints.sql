ALTER TABLE delivery_orders
    ADD CONSTRAINT chk_delivery_type CHECK (delivery_type IN ('STANDARD', 'NEXT_DAY', 'SAME_DAY'));
ALTER TABLE delivery_orders
    ADD CONSTRAINT chk_price_non_negative CHECK (price_amount >= 0);
ALTER TABLE delivery_orders
    ADD CONSTRAINT chk_price_currency CHECK (price_currency = 'EUR');

ALTER TABLE idempotency_records
    ADD CONSTRAINT chk_idempotency_rejection CHECK (
        (state = 'REJECTED' AND rejection_code IS NOT NULL AND rejection_message IS NOT NULL
            AND length(trim(rejection_code)) > 0 AND length(trim(rejection_message)) > 0)
        OR (state <> 'REJECTED' AND rejection_code IS NULL AND rejection_message IS NULL)
    );
