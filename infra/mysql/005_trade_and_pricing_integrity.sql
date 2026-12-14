SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS campus_trade_integrity;
DELIMITER //
CREATE PROCEDURE campus_trade_integrity()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='t_order' AND index_name='uk_active_item') THEN
    IF EXISTS (SELECT 1 FROM t_order WHERE status IN(10,20) GROUP BY item_id HAVING COUNT(*)>1) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Resolve duplicate active orders before migration 005';
    END IF;
    ALTER TABLE t_order ADD COLUMN active_item_id BIGINT UNSIGNED
      GENERATED ALWAYS AS (IF(status IN(10,20),item_id,NULL)) STORED, ADD UNIQUE KEY uk_active_item(active_item_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_order' AND column_name='price_quote_id') THEN
    ALTER TABLE t_order ADD COLUMN price_quote_id BIGINT UNSIGNED;
    UPDATE t_order o SET o.price_quote_id=(
      SELECT q.id FROM t_price_quote q WHERE q.item_id=o.item_id AND q.created_at<=o.created_at
      ORDER BY q.created_at DESC,q.id DESC LIMIT 1
    ),o.updated_at=o.updated_at;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_order_log' AND column_name='event_type') THEN
    ALTER TABLE t_order_log ADD COLUMN event_type VARCHAR(24) NOT NULL DEFAULT 'transition';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='t_price_quote' AND column_name='result_json') THEN
    ALTER TABLE t_price_quote ADD COLUMN result_json JSON, ADD COLUMN feature_version VARCHAR(32),
      MODIFY p10 DECIMAL(14,2) NOT NULL, MODIFY p50 DECIMAL(14,2) NOT NULL, MODIFY p90 DECIMAL(14,2) NOT NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='t_price_feedback' AND index_name='uk_feedback_order') THEN
    IF EXISTS (SELECT 1 FROM t_price_feedback GROUP BY order_id HAVING COUNT(*)>1) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Resolve duplicate pricing feedback before migration 005';
    END IF;
    ALTER TABLE t_price_feedback ADD UNIQUE KEY uk_feedback_order(order_id),
      ADD COLUMN feedback_state VARCHAR(20) NOT NULL DEFAULT 'valid',
      ADD COLUMN quote_source VARCHAR(32),
      MODIFY quote_price DECIMAL(14,2),
      ADD INDEX idx_feedback_date(created_at,category_id);
    UPDATE t_price_feedback f LEFT JOIN t_price_quote q ON q.id=f.quote_id
    SET f.quote_source=q.source, f.feedback_state=CASE
      WHEN f.deal_price<=0 THEN 'anomalous'
      WHEN q.id IS NULL OR q.p50<=0 THEN 'missing_quote'
      WHEN f.deal_price<q.p50/3 OR f.deal_price>3*q.p50 THEN 'anomalous'
      ELSE 'valid' END;
  END IF;
END//
DELIMITER ;
CALL campus_trade_integrity();
DROP PROCEDURE campus_trade_integrity;

CREATE TABLE IF NOT EXISTS t_order_request(
  buyer_id BIGINT UNSIGNED NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  PRIMARY KEY(buyer_id,request_id)
) ENGINE=InnoDB;

INSERT INTO t_price_feedback(quote_id,order_id,quote_price,deal_price,deviation,category_id,in_interval,model_version,quote_source,feedback_state,created_at)
SELECT q.id,o.id,q.p50,o.deal_price,(o.deal_price-q.p50)/NULLIF(q.p50,0),i.category_id,
       CASE WHEN q.id IS NOT NULL THEN o.deal_price BETWEEN q.p10 AND q.p90 END,q.model_version,q.source,
       CASE WHEN o.deal_price<=0 THEN 'anomalous'
            WHEN q.id IS NULL OR q.p50<=0 THEN 'missing_quote'
            WHEN o.deal_price<q.p50/3 OR o.deal_price>3*q.p50 THEN 'anomalous' ELSE 'valid' END,
       COALESCE(o.finished_at,o.updated_at,CURRENT_TIMESTAMP)
FROM t_order o JOIN t_item i ON i.id=o.item_id
LEFT JOIN t_price_quote q ON q.id=o.price_quote_id AND q.item_id=i.id
LEFT JOIN t_price_feedback f ON f.order_id=o.id
WHERE o.status=30 AND f.id IS NULL
ON DUPLICATE KEY UPDATE t_price_feedback.id=t_price_feedback.id;

CREATE TABLE IF NOT EXISTS t_price_quality_daily(
  report_day DATE NOT NULL,
  category_id BIGINT UNSIGNED NOT NULL,
  quote_source VARCHAR(32) NOT NULL,
  model_version VARCHAR(32) NOT NULL,
  total_count INT NOT NULL,
  valid_count INT NOT NULL,
  missing_count INT NOT NULL,
  anomaly_count INT NOT NULL,
  mae DOUBLE,
  mape DOUBLE,
  picp DOUBLE,
  avg_width DOUBLE,
  avg_relative_width DOUBLE,
  PRIMARY KEY(report_day,category_id,quote_source,model_version)
) ENGINE=InnoDB;
