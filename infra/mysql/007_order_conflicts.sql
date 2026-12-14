SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS t_order_conflict (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT UNSIGNED NULL,
    item_id BIGINT UNSIGNED NOT NULL,
    action VARCHAR(20) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    order_status SMALLINT NULL,
    requested_status INT NOT NULL,
    item_status SMALLINT NULL,
    detail VARCHAR(160) NOT NULL,
    trace_id CHAR(36) NULL,
    occurred_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_conflict_time (occurred_at, id),
    INDEX idx_conflict_item (item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
