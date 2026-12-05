CREATE TABLE finance_reconciliation (
 order_id VARCHAR(36) PRIMARY KEY REFERENCES purchase_order(id),
 order_version INTEGER NOT NULL,
 net_amount DECIMAL(18,2) NOT NULL CHECK(net_amount>=0),
 note VARCHAR(300) NOT NULL,
 actor_id BIGINT NOT NULL REFERENCES app_user(id),
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE finance_invoice (
 id VARCHAR(36) PRIMARY KEY,
 order_id VARCHAR(36) NOT NULL REFERENCES purchase_order(id),
 supplier_id BIGINT NOT NULL REFERENCES supplier(id),
 invoice_number VARCHAR(80) NOT NULL,
 amount DECIMAL(18,2) NOT NULL CHECK(amount>0),
 invoice_date DATE NOT NULL,
 actor_id BIGINT NOT NULL REFERENCES app_user(id),
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(supplier_id,invoice_number)
);
CREATE TABLE finance_payment (
 id VARCHAR(36) PRIMARY KEY,
 order_id VARCHAR(36) NOT NULL REFERENCES purchase_order(id),
 reference VARCHAR(80) NOT NULL UNIQUE,
 amount DECIMAL(18,2) NOT NULL CHECK(amount>0),
 payment_date DATE NOT NULL,
 actor_id BIGINT NOT NULL REFERENCES app_user(id),
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_finance_invoice_order ON finance_invoice(order_id);
CREATE INDEX idx_finance_payment_order ON finance_payment(order_id);
