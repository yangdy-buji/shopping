-- 归属：settlement。凭证业务身份（平台 SPI 计划 A6，设计变更 platform-spi #45–#59；SPI 规范“业务身份规范 · 全链路传递”）。
-- 记账时取触发凭证的事件里的 bizCode（子单级事件），事件没有时按事件里的订单号经交易 OrderBizCodeQueryApi 查；
-- 与订单无关的凭证（库存价值变动、期初估值、提现等）留空串。
-- 账本只追加不修改，biz_code 是例外：只允许从空串补写一次（回填任务 settlement.biz-code-backfill），之后不变；金额与分录不动。
-- 本表没有能按规则推算身份的列（seller_id、履约类型），存量由回填任务按 biz_no（订单号）批量查交易接口补写。
ALTER TABLE ledger_journal
  ADD COLUMN biz_code VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务身份编码（如 self.vsmall.2c）；与订单无关的凭证为空串' AFTER biz_no,
  ADD KEY idx_biz_code_occurred (biz_code, occurred_at);
