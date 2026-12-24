-- 归属：product（offer、product、product_family）。后台删除商品（变更 iteration-5 #1054）。
-- 逻辑删除：deleted_id = 0 为未删除，删除时写成自己的 id。历史订单、售后、评价仍按 id 引用这些行，所以不物理删除；
-- 唯一键带上 deleted_id，删除后货号、条码、规格可以重新使用。已有行缺省 0，旧版本应用照常读写（前向兼容）。
ALTER TABLE offer
  ADD COLUMN deleted_id BIGINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除，删除后等于 id',
  DROP INDEX uk_seller_sku,
  ADD UNIQUE KEY uk_seller_sku (seller_id, seller_sku, deleted_id),
  DROP INDEX uk_seller_product_cond,
  ADD UNIQUE KEY uk_seller_product_cond (seller_id, product_id, item_condition, deleted_id);

ALTER TABLE product
  ADD COLUMN deleted_id BIGINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除，删除后等于 id',
  DROP INDEX uk_gtin,
  ADD UNIQUE KEY uk_gtin (gtin, deleted_id),
  DROP INDEX uk_family_variant,
  ADD UNIQUE KEY uk_family_variant (family_id, variant_key, deleted_id);

ALTER TABLE product_family
  ADD COLUMN deleted_id BIGINT NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 未删除，删除后等于 id';
