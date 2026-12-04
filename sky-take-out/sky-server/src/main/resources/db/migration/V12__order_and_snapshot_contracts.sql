-- Fail before snapshot changes if historical order numbers are duplicated.
ALTER TABLE orders ADD CONSTRAINT uk_orders_number UNIQUE (number);
ALTER TABLE shopping_cart MODIFY COLUMN name VARCHAR(100) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin NULL DEFAULT NULL COMMENT '商品名称';
ALTER TABLE order_detail MODIFY COLUMN name VARCHAR(100) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin NULL DEFAULT NULL COMMENT '名字';
