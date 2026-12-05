CREATE TABLE agent_procurement_task (
 id VARCHAR(36) PRIMARY KEY,
 user_id BIGINT NOT NULL REFERENCES app_user(id),
 auth_epoch INTEGER NOT NULL,
 scope_key VARCHAR(40) NOT NULL,
 version INTEGER NOT NULL DEFAULT 0,
 state VARCHAR(24) NOT NULL CHECK(state IN ('PLANNED','COMPARED','SUBMITTED','CANCELLED')),
 budget DECIMAL(14,2) NOT NULL,
 days INTEGER NOT NULL CHECK(days IN (7,15,30)),
 product_filter VARCHAR(80) NOT NULL,
 plan_json TEXT NOT NULL,
 quotes_json TEXT NOT NULL,
 request_id VARCHAR(36) REFERENCES purchase_request(id),
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_agent_task_owner ON agent_procurement_task(user_id,auth_epoch,scope_key,updated_at);
