-- 归属：fulfillment。中国站 C0-5（设计 23 页 §5.5，变更 cn-#6、cn-#24）：发货单的省 / 区县 / 区划代码明文列（筛选与列表展示，同
-- receiver_city）。receiver_state CHAR(2) 不放宽：美国站继续用它，中国站写空串、省份写 receiver_province。只加列。

ALTER TABLE delivery_order
  ADD COLUMN receiver_province    VARCHAR(64) NOT NULL DEFAULT '' COMMENT '省级名称（中国地址），美国站为空' AFTER receiver_city,
  ADD COLUMN receiver_district    VARCHAR(64) NOT NULL DEFAULT '' COMMENT '区 / 县（中国地址），美国站为空' AFTER receiver_province,
  ADD COLUMN receiver_region_code CHAR(6)     NULL COMMENT '行政区划代码（中国地址），美国站为空' AFTER receiver_district;
