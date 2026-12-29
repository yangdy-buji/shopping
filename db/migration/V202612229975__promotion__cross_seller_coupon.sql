-- 平台券跨商家（变更 iteration-5 #1067）：平台出资的商品券可以用在所有商家的商品上。缺省 0 = 只用在券所属卖家（自营）的商品上，已有的券不变
ALTER TABLE coupon_template
  ADD COLUMN cross_seller TINYINT NOT NULL DEFAULT 0 COMMENT '1 = 全站可用（须平台出资、不含运费券）' AFTER bearer;
