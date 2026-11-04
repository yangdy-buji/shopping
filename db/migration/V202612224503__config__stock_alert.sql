-- 归属：config（sys_config）。到货通知分批（波次 3 切片 U1，变更 iteration-5 #203）。
INSERT INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('user.stock-alert.batch-size', '50', 'INT', '到货通知每个 offer 每分钟最多发送封数（按订阅顺序，避免补货量很少时大量买家同时扑空）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
