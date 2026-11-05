-- 归属：config（sys_config）。小功能收尾 F2（变更 iteration-5 #491、#493）：分派要求在线、在线窗口、高峰档。
INSERT IGNORE INTO sys_config (config_key, config_value, value_type, description, version, updated_by, created_at, updated_at) VALUES
  ('cs.assign.require-online', 'true', 'BOOL', '自动分派只分给在线坐席；都不在线时工单留在队列，有人上线后由任务接手。false 退回不看在线', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('cs.assign.online-window-minutes', '5', 'INT', '坐席多久没有心跳算离线（分钟）', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
  ('cs.sla.peak', '{"multiplier":2,"windows":[{"from":"2026-11-27","to":"2026-11-30"},{"from":"2026-12-11","to":"2026-12-24"}]}', 'JSON', '高峰档：工单创建日（洛杉矶）落在窗口内时，首次响应与解决时限乘以 multiplier', 0, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
