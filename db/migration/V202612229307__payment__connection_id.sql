-- 归属：payment。平台 SPI 计划 M5（设计变更 platform-spi #852）：单据记下收款连接（业务身份配置的收款账号，如 stripe-vsmall）。
-- 路由以 channel-payment 的 payment_connection_binding 为准（按渠道对象找回连接，M5-1 方案 B）；这里是副本，供查询、报表与 staging 观察
-- 「退款单的连接与原交易一致」。读取时空串按该提供方的默认连接处理。只加列（前向兼容）。
ALTER TABLE pay_transaction
  ADD COLUMN connection_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '收款连接 id（渠道调用选中的连接）' AFTER provider;
ALTER TABLE refund_order
  ADD COLUMN connection_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '退款连接 id，取原交易的连接（退款回到原连接）' AFTER provider;
ALTER TABLE pay_dispute
  ADD COLUMN connection_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '拒付所属连接 id，取原交易' AFTER provider;
ALTER TABLE pay_customer
  ADD COLUMN connection_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '渠道 Customer 所属连接 id（换连接后已保存的卡不可用，M5-7）' AFTER provider;
ALTER TABLE saved_payment_method
  ADD COLUMN connection_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '已保存支付方式所属连接 id' AFTER provider;

-- 存量：一期每个提供方只有一个连接，按提供方回填默认连接
UPDATE pay_transaction SET connection_id = CASE provider WHEN 'stripe' THEN 'stripe-vsmall' WHEN 'paypal' THEN 'paypal-vsmall' ELSE '' END WHERE connection_id = '';
UPDATE refund_order SET connection_id = CASE provider WHEN 'stripe' THEN 'stripe-vsmall' WHEN 'paypal' THEN 'paypal-vsmall' ELSE '' END WHERE connection_id = '';
UPDATE pay_dispute SET connection_id = CASE provider WHEN 'stripe' THEN 'stripe-vsmall' WHEN 'paypal' THEN 'paypal-vsmall' ELSE '' END WHERE connection_id = '';
UPDATE pay_customer SET connection_id = CASE provider WHEN 'stripe' THEN 'stripe-vsmall' WHEN 'paypal' THEN 'paypal-vsmall' ELSE '' END WHERE connection_id = '';
UPDATE saved_payment_method SET connection_id = CASE provider WHEN 'stripe' THEN 'stripe-vsmall' WHEN 'paypal' THEN 'paypal-vsmall' ELSE '' END WHERE connection_id = '';
