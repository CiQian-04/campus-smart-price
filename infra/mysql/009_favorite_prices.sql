SET NAMES utf8mb4;
DROP PROCEDURE IF EXISTS campus_favorite_prices;
DELIMITER //
CREATE PROCEDURE campus_favorite_prices()
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
                 AND table_name='t_saved_item' AND column_name='saved_price') THEN
    ALTER TABLE t_saved_item
      ADD COLUMN saved_price DECIMAL(10,2) NULL,
      ADD COLUMN last_price DECIMAL(10,2) NULL,
      ADD INDEX idx_item_favorite(item_id,favorite);
  END IF;
END//
DELIMITER ;
CALL campus_favorite_prices();
DROP PROCEDURE campus_favorite_prices;

-- Existing bookmarks have no reliable original price. Only populate the last public price.
UPDATE t_saved_item s JOIN t_item i ON i.id=s.item_id SET s.last_price=i.price
WHERE s.favorite=1 AND s.last_price IS NULL AND i.status IN (1,2);
