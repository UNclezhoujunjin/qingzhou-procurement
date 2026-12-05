CREATE TABLE finance_payment_request (
 id VARCHAR(36) PRIMARY KEY,
 order_id VARCHAR(36) NOT NULL REFERENCES purchase_order(id),
 amount DECIMAL(18,2) NOT NULL CHECK(amount>0),
 reason VARCHAR(300) NOT NULL,
 applicant_id BIGINT NOT NULL REFERENCES app_user(id),
 reviewer_id BIGINT NOT NULL REFERENCES app_user(id),
 order_version INTEGER NOT NULL,
 adjustment_count INTEGER NOT NULL,
 version INTEGER NOT NULL DEFAULT 0,
 state VARCHAR(24) NOT NULL CHECK(state IN ('PENDING','APPROVED','REJECTED','CONFIRMED','CANCELLED')),
 review_note VARCHAR(300),
 reviewed_at TIMESTAMP,
 confirmed_by BIGINT REFERENCES app_user(id),
 payment_id VARCHAR(36) UNIQUE REFERENCES finance_payment(id),
 cancel_note VARCHAR(300),
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CHECK(applicant_id<>reviewer_id),
 CHECK((state='CONFIRMED' AND payment_id IS NOT NULL AND confirmed_by IS NOT NULL) OR (state<>'CONFIRMED' AND payment_id IS NULL))
);
CREATE INDEX idx_finance_payment_request_order ON finance_payment_request(order_id,state);
CREATE INDEX idx_finance_payment_request_reviewer ON finance_payment_request(reviewer_id,state);
