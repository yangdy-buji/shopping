-- 归属：config（sys_config）。变更 iteration-5 #839：售后节点超时处理失败后的重试间隔与告警次数登记为运行参数（阈值一律可配置，#820）。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('aftersale.timeout.retry-backoff-minutes', '5,15,60,240', 'STRING', '售后节点超时处理失败后的重试间隔（分钟，逗号分隔）：第 N 次失败用第 N 个，用完沿用最后一个', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('aftersale.timeout.alert-after-failures', '5', 'INT', '售后节点超时处理连续失败达到此次数时记 ERROR 告警（之前只记 WARN）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
