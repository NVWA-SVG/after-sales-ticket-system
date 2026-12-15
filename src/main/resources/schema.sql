CREATE TABLE IF NOT EXISTS mock_course_order (
    order_id VARCHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    course_title VARCHAR(255) NOT NULL,
    grade_level VARCHAR(64) NOT NULL,
    paid_amount DECIMAL(10,2) NOT NULL,
    order_status VARCHAR(32) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS mock_delivery_record (
    delivery_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id VARCHAR(64) NOT NULL,
    netdisk_url VARCHAR(255) NOT NULL,
    extract_code VARCHAR(32) NOT NULL,
    download_count INT NOT NULL DEFAULT 0,
    max_downloads INT NOT NULL DEFAULT 3,
    delivery_status VARCHAR(32) NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS after_sales_policy (
    policy_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    policy_code VARCHAR(64) NOT NULL UNIQUE,
    category VARCHAR(32) NOT NULL,
    title VARCHAR(128) NOT NULL,
    keywords VARCHAR(255) NOT NULL,
    content TEXT NOT NULL,
    max_auto_amount DECIMAL(10,2) NOT NULL DEFAULT 0.00
);

CREATE TABLE IF NOT EXISTS after_sales_ticket (
    ticket_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    order_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    intent_type VARCHAR(32) NOT NULL,
    last_reply TEXT,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_ticket_order_id ON after_sales_ticket(order_id);
CREATE INDEX IF NOT EXISTS idx_ticket_user_id ON after_sales_ticket(user_id);

CREATE TABLE IF NOT EXISTS agent_checkpoint (
    checkpoint_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NOT NULL,
    thread_id VARCHAR(64) NOT NULL,
    messages_json LONGTEXT NOT NULL,
    context_layers_json LONGTEXT,
    prefix_hash VARCHAR(64),
    state_version INT NOT NULL DEFAULT 0,
    compaction_epoch INT NOT NULL DEFAULT 0,
    cached_prefix_ratio DECIMAL(5,4) NOT NULL DEFAULT 0.0000,
    total_prompt_bytes INT NOT NULL DEFAULT 0,
    cached_prompt_bytes INT NOT NULL DEFAULT 0,
    pending_tool_call_id VARCHAR(64),
    pending_tool_name VARCHAR(64),
    pending_tool_args_json TEXT,
    status VARCHAR(16) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_checkpoint_ticket_id ON agent_checkpoint(ticket_id);

CREATE TABLE IF NOT EXISTS approval_task (
    approval_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT NOT NULL,
    checkpoint_id BIGINT NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    proposed_params_json TEXT NOT NULL,
    final_params_json TEXT,
    evidence_summary TEXT NOT NULL,
    status VARCHAR(16) NOT NULL,
    approver_id BIGINT,
    reject_reason VARCHAR(255),
    expire_time DATETIME NOT NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_approval_ticket_id ON approval_task(ticket_id);
CREATE INDEX IF NOT EXISTS idx_approval_expire_time ON approval_task(expire_time);

CREATE TABLE IF NOT EXISTS execution_ledger (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    idempotency_key VARCHAR(128) NOT NULL UNIQUE,
    ticket_id BIGINT NOT NULL,
    approval_id BIGINT NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    amount DECIMAL(10,2) NOT NULL DEFAULT 0.00,
    exec_status VARCHAR(16) NOT NULL,
    external_tx_no VARCHAR(128),
    retry_count INT NOT NULL DEFAULT 0,
    last_error VARCHAR(255),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_ledger_ticket_id ON execution_ledger(ticket_id);
CREATE INDEX IF NOT EXISTS idx_ledger_approval_id ON execution_ledger(approval_id);

CREATE TABLE IF NOT EXISTS audit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    ticket_id BIGINT,
    approval_id BIGINT,
    event_type VARCHAR(64) NOT NULL,
    detail TEXT NOT NULL,
    latency_ms BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_audit_ticket_id ON audit_log(ticket_id);
