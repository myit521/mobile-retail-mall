CREATE TABLE product_sku (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 product_id BIGINT NOT NULL,
 label VARCHAR(100) NOT NULL,
 price DECIMAL(10,2) NOT NULL,
 stock INT NOT NULL DEFAULT 0,
 enabled TINYINT NOT NULL DEFAULT 1,
 is_default TINYINT NOT NULL DEFAULT 0,
 default_product_id BIGINT GENERATED ALWAYS AS
   (CASE WHEN is_default = 1 THEN product_id ELSE NULL END) STORED,
 UNIQUE KEY uk_sku_product_label(product_id,label),
 UNIQUE KEY uk_sku_default(default_product_id),
 CONSTRAINT ck_sku_stock CHECK(stock >= 0)
) COLLATE=utf8mb3_bin;
UPDATE product SET stock=0 WHERE stock IS NULL;
INSERT INTO product_sku(product_id,label,price,stock,enabled,is_default)
 SELECT id,'默认规格',price,COALESCE(stock,0),CASE WHEN price>0 THEN 1 ELSE 0 END,1 FROM product;
ALTER TABLE shopping_cart ADD COLUMN sku_id BIGINT NULL;
ALTER TABLE order_detail ADD COLUMN sku_id BIGINT NULL;
ALTER TABLE stock_log ADD COLUMN sku_id BIGINT NULL, ADD COLUMN sku_label VARCHAR(100) NULL;
ALTER TABLE stock_alert ADD COLUMN sku_id BIGINT NULL;
ALTER TABLE stock_check_record ADD COLUMN sku_id BIGINT NULL;
UPDATE shopping_cart c JOIN product_sku s ON s.product_id=c.product_id AND s.is_default=1 SET c.sku_id=s.id;
UPDATE stock_log l JOIN product_sku s ON s.product_id=l.product_id AND s.is_default=1 SET l.sku_id=s.id;
UPDATE stock_alert a JOIN product_sku s ON s.product_id=a.product_id AND s.is_default=1 SET a.sku_id=s.id;
UPDATE stock_check_record r JOIN product_sku s ON s.product_id=r.product_id AND s.is_default=1 SET r.sku_id=s.id;
ALTER TABLE stock_check_record DROP INDEX uk_stock_check_plan_product,
 ADD UNIQUE KEY uk_stock_check_plan_sku(plan_id,sku_id);
CREATE INDEX idx_cart_user_sku ON shopping_cart(user_id,sku_id);
CREATE INDEX idx_order_detail_sku ON order_detail(sku_id);
CREATE INDEX idx_stock_log_sku ON stock_log(sku_id);
CREATE INDEX idx_stock_alert_sku ON stock_alert(sku_id);
