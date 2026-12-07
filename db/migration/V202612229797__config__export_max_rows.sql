-- 归属：config（sys_config）。全局 review 决定 5（变更 iteration-5 #823）：同步导出的行数上限原来写死 10000，登记为运行参数（值不变）。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('admin.export.max-rows', '10000', 'INT', '后台同步导出（订单、商机 CSV）的行数上限，1–200000；超出时提示缩小筛选范围', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
