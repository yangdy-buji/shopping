-- 归属：growth。群选由卖家设置配送方式（cn-#169）：逗号分隔 EXPRESS（快递）、PICKUP（到店自提），以后加即时配送只加取值。已有的按两种都开放。
ALTER TABLE grw_group_sale
  ADD COLUMN delivery_modes VARCHAR(64) NOT NULL DEFAULT 'EXPRESS,PICKUP' COMMENT '卖家开放的配送方式，逗号分隔：EXPRESS / PICKUP';
