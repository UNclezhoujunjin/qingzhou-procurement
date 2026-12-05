-- Freeze historical receipts that predate fulfillment event tracking. A later
-- receipt or return can change purchase_order.received_at, so never reuse that
-- mutable date to retrospectively reassign monthly statement amounts.
CREATE TABLE finance_legacy_receipt_snapshot (
 order_line_id VARCHAR(36) PRIMARY KEY REFERENCES order_line(id),
 quantity INTEGER NOT NULL,
 receipt_date DATE
);
INSERT INTO finance_legacy_receipt_snapshot(order_line_id,quantity,receipt_date)
SELECT l.id,l.received_quantity-l.returned_quantity-COALESCE(t.quantity,0),
 CASE WHEN NOT EXISTS (SELECT 1 FROM fulfillment_event e WHERE e.order_id=o.id)
      THEN CAST(o.received_at AS DATE) ELSE NULL END
FROM order_line l JOIN purchase_order o ON o.id=l.order_id
LEFT JOIN (
 SELECT m.order_line_id,SUM(m.quantity) AS quantity
 FROM stock_movement m JOIN fulfillment_event e ON e.id=m.event_id
 WHERE m.order_line_id IS NOT NULL AND e.kind IN ('RECEIPT','PURCHASE_RETURN') GROUP BY m.order_line_id
) t ON t.order_line_id=l.id
WHERE l.received_quantity-l.returned_quantity<>COALESCE(t.quantity,0);
