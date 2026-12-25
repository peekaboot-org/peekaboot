ALTER TABLE customer_order ADD COLUMN payment_reference VARCHAR(40);

CREATE TABLE cart_line (
    id BIGSERIAL PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES person (id),
    sku VARCHAR(64) NOT NULL,
    quantity INT NOT NULL
);
