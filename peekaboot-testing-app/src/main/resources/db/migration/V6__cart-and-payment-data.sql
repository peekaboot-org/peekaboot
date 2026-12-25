INSERT INTO cart_line (customer_id, sku, quantity) VALUES
    (1, 'WIDGET-1', 2),
    (1, 'WIDGET-2', 1);

-- PK-1003 stays without a payment.
UPDATE customer_order SET payment_reference = 'PAY-' || reference
WHERE reference IN ('PK-1001', 'PK-1002', 'PK-1004', 'PK-1005', 'PK-1006', 'PK-1007', 'PK-1008');
