CREATE TABLE agent_conversation (
 id VARCHAR(36) PRIMARY KEY,
 user_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 auth_epoch INTEGER NOT NULL,
 title VARCHAR(120) NOT NULL,
 payload TEXT NOT NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX agent_conversation_owner ON agent_conversation(user_id,auth_epoch,updated_at);
