-- 存量商品不依赖历史首发实例。在途的首发、包装质控和调价流程通过业务接口创建。
INSERT INTO wb_product
    (id, code, name, status, lifecycle_definition_id, launch_draft_json, profile_json, listed_at, delisted_at,
     create_request_key, create_request_hash, created_by)
VALUES
    (1, 'UAT-PCL-SALE', '多规格在售商品', 'LISTED', 1, '{}', '{}', CURRENT_TIMESTAMP, NULL, 'sale', 'sale', 101),
    (2, 'UAT-PCL-PRICE', '待调价商品', 'LISTED', 1, '{}', '{}', CURRENT_TIMESTAMP, NULL, 'price', 'price', 101),
    (3, 'UAT-PCL-DELIST', '待下架商品', 'LISTED', 1, '{}', '{}', CURRENT_TIMESTAMP, NULL, 'delist', 'delist', 101),
    (4, 'UAT-PCL-CLOSED', '已下架商品', 'DELISTED', 1, '{}', '{}', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'closed', 'closed', 101);

INSERT INTO wb_product_sku (product_id, code, specification, unit, status) VALUES
    (1, 'SALE-STD', '标准装', '件', 'ACTIVE'),
    (1, 'SALE-LARGE', '大包装', '箱', 'ACTIVE'),
    (2, 'PRICE-STD', '标准装', '件', 'ACTIVE'),
    (3, 'DELIST-STD', '标准装', '件', 'ACTIVE');

INSERT INTO wb_product_price (sku_id, price_type, currency, amount, valid_from)
SELECT id, 'RETAIL', 'CNY', CASE code WHEN 'PRICE-STD' THEN 69 WHEN 'SALE-LARGE' THEN 180 ELSE 90 END, CURRENT_TIMESTAMP
FROM wb_product_sku WHERE product_id IN (1, 2, 3);
