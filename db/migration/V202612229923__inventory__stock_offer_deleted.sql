-- 归属：inventory（stock）。商品删除后（OfferChanged DELETED）库存列表与待办不再显示该商品的库存行（变更 iteration-5 #1054）。
-- 行与流水保留，在途订单的出库、回补照常按 offer_id 处理。
ALTER TABLE stock
  ADD COLUMN offer_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '商品已删除：后台列表与预警不显示';
