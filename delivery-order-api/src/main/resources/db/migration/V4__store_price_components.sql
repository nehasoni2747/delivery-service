CREATE TABLE delivery_order_price_components (
    order_id UUID NOT NULL REFERENCES delivery_orders(id) ON DELETE CASCADE,
    component_order INTEGER NOT NULL,
    component_type VARCHAR(64) NOT NULL,
    amount NUMERIC(10, 2) NOT NULL CHECK (amount >= 0),
    PRIMARY KEY (order_id, component_order)
);
