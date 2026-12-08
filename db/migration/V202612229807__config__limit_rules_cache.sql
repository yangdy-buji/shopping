-- 归属：config（sys_config）。变更 iteration-5 #847：限购规则只读校验与展示的进程内缓存时长登记为运行参数（阈值一律可配置，#820）。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('trade.limit.rules-cache-seconds', '30', 'INT', '限购规则在详情页、购物车、结算页只读校验时的进程内缓存秒数（0 不缓存）；保存规则立即失效，提交下单始终读库', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
