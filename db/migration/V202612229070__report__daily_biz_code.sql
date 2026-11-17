-- 归属：report（平台 SPI 计划 A7，变更 platform-spi #64）。经营汇总增加业务身份维度，供管理后台工作台按业务身份筛选。
--   report_daily_seller_category：加 biz_code 并进主键（日 × 商家 × 类目 × 业务身份）。来源 OrderPaid.bizCode（子单身份）与
--     AftersaleRefunded.bizCode（原子单身份）。旧版本代码插入不带该列，落默认空串，ON DUPLICATE KEY 仍正确（前向兼容）。
--   report_daily_buyer：biz_code 进唯一键（日 × 商家 × 业务身份 × 买家）；买家数改为按本表 COUNT(DISTINCT 日, 买家) 读取，
--     不筛选时与原口径（每日去重后按日相加）一致，筛选时只计在该身份（含子身份）下付款的买家。
--   存量：两表已有行没有可推算的身份（汇总行跨订单），保持空串；筛选只统计本版本上线后的数据，不筛选时全部计入。
ALTER TABLE report_daily_seller_category
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（平台 SPI A7）' AFTER category_id,
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (biz_date, seller_id, category_id, biz_code);

ALTER TABLE report_daily_buyer
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（平台 SPI A7）' AFTER seller_id,
  DROP PRIMARY KEY,
  ADD PRIMARY KEY (biz_date, seller_id, biz_code, user_id);
