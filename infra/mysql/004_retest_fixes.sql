SET NAMES utf8mb4;

UPDATE t_meet_place SET name='图书馆正门'
WHERE id=1 AND HEX(name)='C3A5E280BAC2BEC3A4C2B9C2A6C3A9C2A6E280A0C3A6C2ADC2A3C3A9E28094C2A8';
UPDATE t_meet_place SET name='学生中心大厅'
WHERE id=2 AND HEX(name)='C3A5C2ADC2A6C3A7E2809DC5B8C3A4C2B8C2ADC3A5C2BFC692C3A5C2A4C2A7C3A5C5BDE280A6';
UPDATE t_meet_place SET name='体育馆入口'
WHERE id=3 AND HEX(name)='C3A4C2BDE2809CC3A8E2809AC2B2C3A9C2A6E280A0C3A5E280A6C2A5C3A5C28FC2A3';
UPDATE t_meet_place SET campus='东校区'
WHERE id IN (1,2) AND HEX(campus)='C3A4C2B8C593C3A6C2A0C2A1C3A5C592C2BA';
UPDATE t_meet_place SET campus='南校区'
WHERE id=3 AND HEX(campus)='C3A5C28DE28094C3A6C2A0C2A1C3A5C592C2BA';

DROP PROCEDURE IF EXISTS campus_apply_retest_fixes;
DELIMITER //
CREATE PROCEDURE campus_apply_retest_fixes()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_order' AND column_name='finished_at') THEN
    ALTER TABLE t_order ADD COLUMN finished_at DATETIME NULL, ADD INDEX idx_order_finished(status,finished_at);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_review' AND column_name='is_default') THEN
    ALTER TABLE t_review ADD COLUMN is_default BOOLEAN NOT NULL DEFAULT FALSE;
  END IF;
END//
DELIMITER ;
CALL campus_apply_retest_fixes();
DROP PROCEDURE campus_apply_retest_fixes;

UPDATE t_order o SET o.finished_at=COALESCE(
  (SELECT MIN(l.created_at) FROM t_order_log l WHERE l.order_id=o.id AND l.to_status=30),
  o.updated_at
),o.updated_at=o.updated_at
WHERE o.status=30 AND o.finished_at IS NULL;

CREATE TABLE IF NOT EXISTS t_item_photo(
  id CHAR(36) PRIMARY KEY,
  owner_id BIGINT UNSIGNED NOT NULL,
  photo MEDIUMBLOB NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_item_photo_created(created_at)
) ENGINE=InnoDB;
