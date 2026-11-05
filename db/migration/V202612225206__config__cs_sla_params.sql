-- 归属：config（sys_config）。功能收尾 C（变更 iteration-5 #363）：节假日表（美国联邦假日 2026–2027）与再次升级间隔。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('cs.sla.holidays', '["2026-11-11","2026-11-26","2026-12-25","2027-01-01","2027-01-18","2027-02-15","2027-05-31","2027-06-18","2027-07-05","2027-09-06","2027-10-11","2027-11-11","2027-11-25","2027-12-24"]', 'JSON', '客服节假日表（yyyy-MM-dd）：服务时间计时的策略当天不计时', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('cs.sla.re-escalate-minutes', '240', 'INT', '工单升级后多久仍未处理再升一级（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
