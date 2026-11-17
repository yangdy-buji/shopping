-- 归属：cs。工单业务身份（平台 SPI 计划 A6，设计变更 platform-spi #45–#59；SPI 规范“业务身份规范 · 全链路传递”）。
-- 建单或关联订单时按 order_no（没有时 parent_order_no）取订单身份：已查到订单详情时用其 bizCode，否则经交易 OrderBizCodeQueryApi 查；
-- 与订单无关的工单（举报、侵权通知、售前咨询等）留空串。
-- seller_id 默认 0、表上没有履约类型，不能按规则推算，存量由回填任务 cs.biz-code-backfill 批量查交易接口补写（只写空串行）。
ALTER TABLE cs_case
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（如 self.vsmall.2c）；与订单无关的工单为空串' AFTER seller_id,
  ADD KEY idx_biz_created (biz_code, created_at);
