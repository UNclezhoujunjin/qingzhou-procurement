ALTER TABLE finance_reconciliation ADD COLUMN due_date DATE;
ALTER TABLE finance_reconciliation ADD COLUMN adjustment_count INTEGER NOT NULL DEFAULT 0;
CREATE TABLE finance_adjustment (
 id VARCHAR(36) PRIMARY KEY,
 order_id VARCHAR(36) NOT NULL REFERENCES purchase_order(id),
 kind VARCHAR(24) NOT NULL CHECK(kind IN ('REFUND','INVOICE_CREDIT','PAYMENT_REVERSAL')),
 invoice_id VARCHAR(36) REFERENCES finance_invoice(id),
 payment_id VARCHAR(36) REFERENCES finance_payment(id),
 reference VARCHAR(80) NOT NULL UNIQUE,
 amount DECIMAL(18,2) NOT NULL CHECK(amount>0),
 adjustment_date DATE NOT NULL,
 reason VARCHAR(300) NOT NULL,
 actor_id BIGINT NOT NULL REFERENCES app_user(id),
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CHECK((kind='INVOICE_CREDIT' AND invoice_id IS NOT NULL AND payment_id IS NULL)
    OR (kind IN ('REFUND','PAYMENT_REVERSAL') AND payment_id IS NOT NULL AND invoice_id IS NULL))
);
CREATE INDEX idx_finance_adjustment_order ON finance_adjustment(order_id);
CREATE INDEX idx_finance_adjustment_invoice ON finance_adjustment(invoice_id);
CREATE INDEX idx_finance_adjustment_payment ON finance_adjustment(payment_id);
