-- 归属：config（sys_config）。零元单（变更 iteration-5 #781）：应付为 0 的订单不走支付渠道、内部记“无需支付”后直接进入待发货；
-- 每账号每业务日（America/Los_Angeles）最多下几单零元单（应付为 0 且未在待支付时关闭的父单），超限提交时拦截不落单。≤ 0 = 不限。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('trade.zero-pay.daily-limit', '3', 'INT', '零元单（应付为 0，如补偿券全额抵扣且免运费）每账号每业务日上限（洛杉矶时间）；超限提交时拦截不落单；0 = 不限', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
