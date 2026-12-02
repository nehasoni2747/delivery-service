CREATE TABLE idempotency_records (
    idempotency_key VARCHAR(100) PRIMARY KEY,
    request_fingerprint VARCHAR(64) NOT NULL,
    state VARCHAR(32) NOT NULL,
    claim_token UUID,
    lease_expires_at TIMESTAMP WITH TIME ZONE,
    order_id UUID UNIQUE,
    rejection_code VARCHAR(64),
    rejection_message VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT chk_idempotency_state CHECK (state IN ('IN_PROGRESS', 'COMPLETED', 'REJECTED', 'RETRYABLE_FAILURE')),
    CONSTRAINT fk_idempotency_order FOREIGN KEY (order_id) REFERENCES delivery_orders(id),
    CONSTRAINT chk_idempotency_claim CHECK (
        (state = 'IN_PROGRESS' AND claim_token IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (state <> 'IN_PROGRESS' AND claim_token IS NULL AND lease_expires_at IS NULL)
    ),
    CONSTRAINT chk_idempotency_order CHECK (
        (state = 'COMPLETED' AND order_id IS NOT NULL)
        OR (state <> 'COMPLETED' AND order_id IS NULL)
    )
);

INSERT INTO idempotency_records (
    idempotency_key, request_fingerprint, state, order_id, rejection_code, rejection_message, created_at, updated_at
)
SELECT idempotency_key, request_fingerprint,
    CASE status
        WHEN 'CONFIRMED' THEN 'COMPLETED'
        WHEN 'REJECTED' THEN 'REJECTED'
        WHEN 'PRICING_PENDING' THEN 'RETRYABLE_FAILURE'
        WHEN 'PRICING_UNAVAILABLE' THEN 'RETRYABLE_FAILURE'
        ELSE status
    END,
    CASE WHEN status = 'CONFIRMED' THEN id ELSE NULL END,
    CASE WHEN status = 'REJECTED' THEN rejection_code ELSE NULL END,
    CASE WHEN status = 'REJECTED' THEN rejection_message ELSE NULL END,
    created_at, created_at
FROM delivery_orders;

DELETE FROM delivery_orders WHERE status <> 'CONFIRMED';

ALTER TABLE delivery_orders DROP COLUMN idempotency_key;
ALTER TABLE delivery_orders DROP COLUMN request_fingerprint;
ALTER TABLE delivery_orders DROP COLUMN status;
ALTER TABLE delivery_orders DROP COLUMN rejection_code;
ALTER TABLE delivery_orders DROP COLUMN rejection_message;
ALTER TABLE delivery_orders ALTER COLUMN price_amount SET NOT NULL;
ALTER TABLE delivery_orders ALTER COLUMN price_currency SET NOT NULL;

CREATE INDEX idx_idempotency_state_lease ON idempotency_records (state, lease_expires_at);
CREATE INDEX idx_idempotency_created_at ON idempotency_records (created_at);
