-- Safe to rerun on a previously initialized campus_trade database.
DROP PROCEDURE IF EXISTS campus_apply_issue_fixes;
DELIMITER //
CREATE PROCEDURE campus_apply_issue_fixes()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_user' AND column_name='session_epoch') THEN
    ALTER TABLE t_user ADD COLUMN session_epoch BIGINT NOT NULL DEFAULT 0;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_item' AND column_name='accessories') THEN
    ALTER TABLE t_item ADD COLUMN accessories TINYINT NOT NULL DEFAULT 2, ADD COLUMN in_warranty BOOLEAN NOT NULL DEFAULT FALSE,
      ADD COLUMN reject_reason VARCHAR(200);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_order' AND column_name='request_id') THEN
    ALTER TABLE t_order ADD COLUMN request_id VARCHAR(64), ADD COLUMN cancel_requested_by BIGINT UNSIGNED,
      ADD UNIQUE KEY uk_buyer_request(buyer_id,request_id), ADD INDEX idx_order_timeout(status,created_at);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_price_feedback' AND column_name='in_interval') THEN
    ALTER TABLE t_price_feedback MODIFY deviation DECIMAL(16,4), ADD COLUMN in_interval BOOLEAN, ADD COLUMN model_version VARCHAR(32);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_user_auth' AND column_name='pending_user_id') THEN
    UPDATE t_user_auth a JOIN t_user u ON u.id=a.user_id SET a.status=2,a.reject_reason='历史待审申请已结束'
       WHERE a.status=0 AND u.auth_status<>1;
    UPDATE t_user_auth a JOIN (SELECT user_id, MAX(id) keep_id FROM t_user_auth WHERE status=0 GROUP BY user_id) newest
      ON a.user_id=newest.user_id AND a.id<>newest.keep_id
      SET a.status=2,a.reject_reason='由更新的认证申请替代' WHERE a.status=0;
    ALTER TABLE t_user_auth ADD COLUMN pending_user_id BIGINT UNSIGNED GENERATED ALWAYS AS (IF(status=0,user_id,NULL)) STORED,
      ADD UNIQUE KEY uk_pending_user(pending_user_id);
  END IF;
END//
DELIMITER ;
CALL campus_apply_issue_fixes();
DROP PROCEDURE campus_apply_issue_fixes;

INSERT IGNORE INTO t_category(id,parent_id,name,level,sort_no) VALUES (5,0,CONVERT(0xE5AEB6E585B7 USING utf8mb4),1,5);
CREATE TABLE IF NOT EXISTS t_model_version(version VARCHAR(32) PRIMARY KEY,sample_size INT NOT NULL,metrics JSON NOT NULL,
    first_seen DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE IF NOT EXISTS t_conversation(
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,item_id BIGINT UNSIGNED NOT NULL,buyer_id BIGINT UNSIGNED NOT NULL,
    seller_id BIGINT UNSIGNED NOT NULL,updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_item_buyer(item_id,buyer_id),INDEX idx_seller(seller_id,updated_at));
CREATE TABLE IF NOT EXISTS t_message(
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,conversation_id BIGINT UNSIGNED NOT NULL,sender_id BIGINT UNSIGNED NOT NULL,
    content VARCHAR(500) NOT NULL,is_read BOOLEAN NOT NULL DEFAULT FALSE,created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_conversation(conversation_id,id));
