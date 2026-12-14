-- 归属：config（sys_config）。全局 review 第二轮 M1：已提交渠道的退款一直处理中超过这么多天，登记“处理中过久”退款异常待办并计指标。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('payment.refund.pending-alert-days', '7', 'INT', '已提交渠道的退款处理中超过这么多天登记退款异常待办“处理中过久”（不低于 1）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
